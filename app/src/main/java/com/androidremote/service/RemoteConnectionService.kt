package com.androidremote.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidremote.MainActivity
import com.androidremote.R
import com.androidremote.data.security.DeviceKeystoreManager
import com.androidremote.data.security.TrustedBluetoothHostStore
import com.androidremote.data.security.TrustedReceiverStore
import com.androidremote.data.transport.ActiveTransportRouter
import com.androidremote.data.transport.AndroidBluetoothHidGateway
import com.androidremote.data.transport.AndroidUsbEsp32HostBridge
import com.androidremote.data.transport.BluetoothHidTransport
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.RemoteTransport
import com.androidremote.data.transport.UsbEsp32HidTransport
import com.androidremote.data.transport.WifiTcpTransport
import com.androidremote.data.usb.AndroidUsbCh343Manager
import com.androidremote.ui.AppLocaleHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Servicio en primer plano (tipo `connectedDevice`) que es el ÚNICO propietario de la conexión
 * activa (Wi-Fi TCP o Bluetooth HID nativo), coordinados mediante [ActiveTransportRouter].
 */
class RemoteConnectionService : Service() {

    inner class LocalBinder : Binder() {
        val transport: RemoteTransport get() = this@RemoteConnectionService.router
        val router: ActiveTransportRouter get() = this@RemoteConnectionService.router
        val wifiTransport: WifiTcpTransport get() = this@RemoteConnectionService.wifiTransport
        val usbTransport: WifiTcpTransport get() = this@RemoteConnectionService.usbTransport
        val bluetoothTransport: BluetoothHidTransport get() = this@RemoteConnectionService.bluetoothTransport
        val usbEsp32HidTransport: UsbEsp32HidTransport get() = this@RemoteConnectionService.usbEsp32HidTransport
        val usbEsp32Ch343Manager: AndroidUsbCh343Manager get() = this@RemoteConnectionService.usbEsp32Manager
    }

    private val binder = LocalBinder()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var wifiTransport: WifiTcpTransport
    private lateinit var usbTransport: WifiTcpTransport
    private lateinit var bluetoothTransport: BluetoothHidTransport
    private lateinit var usbEsp32Manager: AndroidUsbCh343Manager
    private lateinit var usbEsp32HidTransport: UsbEsp32HidTransport
    private lateinit var router: ActiveTransportRouter

    private var observeJob: Job? = null
    private var isForeground = false
    private var pcName: String? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var btReceiverRegistered = false

    private val bluetoothSystemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                        bluetoothTransport.onBluetoothTurnedOff()
                    } else if (state == BluetoothAdapter.STATE_ON) {
                        bluetoothTransport.refreshDiagnostics()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    bluetoothTransport.refreshDiagnostics()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    if (router.activeChannel.value == ConnectionChannel.BLUETOOTH) {
                        bluetoothTransport.onScreenOffOrBackground()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val keystoreManager = DeviceKeystoreManager()
        val trustStore = TrustedReceiverStore(applicationContext, keystoreManager)
        wifiTransport = WifiTcpTransport(ioScope, keystoreManager, trustStore, transportChannel = ConnectionChannel.WIFI)
        usbTransport = WifiTcpTransport(ioScope, keystoreManager, trustStore, transportChannel = ConnectionChannel.USB_WINDOWS_RECEIVER)

        val btGateway = AndroidBluetoothHidGateway(applicationContext)
        val btTrustStore = TrustedBluetoothHostStore(applicationContext)
        bluetoothTransport = BluetoothHidTransport(
            gateway = btGateway,
            trustRepo = btTrustStore,
            scope = mainScope
        )

        usbEsp32Manager = AndroidUsbCh343Manager(applicationContext)
        usbEsp32HidTransport = UsbEsp32HidTransport(
            hostBridge = AndroidUsbEsp32HostBridge(usbEsp32Manager),
            scope = ioScope
        )
        usbEsp32Manager.onDeviceDetached = { devName ->
            usbEsp32HidTransport.onUsbDeviceDetached(devName)
        }

        router = ActiveTransportRouter(
            wifiTransport = wifiTransport,
            bluetoothTransport = bluetoothTransport,
            scope = mainScope,
            initialChannel = ConnectionChannel.WIFI,
            usbTransport = usbTransport,
            usbEsp32HidTransport = usbEsp32HidTransport
        )

        createNotificationChannel()
        registerBluetoothReceiver()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> handleConnectWifi(intent)
            ACTION_CONNECT_USB -> handleConnectUsb(intent)
            ACTION_CONNECT_USB_ESP32 -> handleConnectUsbEsp32()
            ACTION_CONNECT_BLUETOOTH -> handleConnectBluetooth(intent)
            ACTION_PREPARE_BLUETOOTH -> handlePrepareBluetooth()
            ACTION_DISCONNECT -> {
                isPreparingBluetooth = false
                router.disconnect(isUserInitiated = true)
            }
            ACTION_REFRESH_LOCALE -> {
                createNotificationChannel()
                if (isForeground) {
                    updateNotificationFor(router.connectionState.value)
                }
            }
            else -> if (!isForeground) stopSelf()
        }
        return START_NOT_STICKY
    }

    private var isPreparingBluetooth = false

    private fun handleConnectUsbEsp32() {
        isPreparingBluetooth = false
        pcName = "ESP32-S3 HID"
        router.switchChannelSafely(ConnectionChannel.USB_ESP32_HID)
        val locCtx = AppLocaleHelper.localizedContext(this)
        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.notif_connecting, "ESP32-S3 HID")))) {
            stopSelf()
            return
        }
        releaseWifiLock()
        val current = usbEsp32HidTransport.connectionState.value
        val alreadyActive = current is ConnectionState.Connected || current is ConnectionState.Connecting
        if (alreadyActive) {
            if (observeJob?.isActive != true) startObserving(ignoreInitial = null)
            updateNotificationFor(current)
            return
        }
        usbEsp32HidTransport.connect(host = "esp32-ch343", port = 0)
        startObserving(ignoreInitial = current)
    }

    private fun handlePrepareBluetooth() {
        router.switchChannelSafely(ConnectionChannel.BLUETOOTH)
        val locCtx = AppLocaleHelper.localizedContext(this)
        isPreparingBluetooth = true
        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.bt_notif_preparing)))) {
            isPreparingBluetooth = false
            bluetoothTransport.refreshDiagnostics()
            stopSelf()
            return
        }
        releaseWifiLock()
        bluetoothTransport.initializeProfileWithRetries()
        if (observeJob?.isActive != true) {
            startObserving(ignoreInitial = router.connectionState.value)
        }
    }

    private fun handleConnectBluetooth(intent: Intent) {
        val address = intent.getStringExtra(EXTRA_BT_ADDRESS).orEmpty().trim()
        pcName = intent.getStringExtra(EXTRA_PC_NAME)?.takeIf { it.isNotBlank() }
        val locCtx = AppLocaleHelper.localizedContext(this)

        router.switchChannelSafely(ConnectionChannel.BLUETOOTH)
        isPreparingBluetooth = true
        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.notif_connecting, labelFor(address))))) {
            isPreparingBluetooth = false
            bluetoothTransport.refreshDiagnostics()
            stopSelf()
            return
        }
        releaseWifiLock()
        val current = router.connectionState.value
        bluetoothTransport.connect(host = address, port = 0)
        startObserving(ignoreInitial = current)
    }

    private fun handleConnectWifi(intent: Intent) {
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty().trim()
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val autoReconnect = intent.getBooleanExtra(EXTRA_AUTO_RECONNECT, true)
        val expectedReceiverId = intent.getStringExtra(EXTRA_EXPECTED_RECEIVER_ID)?.takeIf { it.isNotBlank() }
        val pinnedSpki = intent.getStringExtra(EXTRA_PINNED_SERVER_SPKI)?.takeIf { it.isNotBlank() }
        val maxInitialAttempts = intent.getIntExtra(EXTRA_MAX_INITIAL_ATTEMPTS, 0)
        val connectTimeoutMs = intent.getIntExtra(EXTRA_CONNECT_TIMEOUT_MS, 5000)
        pcName = intent.getStringExtra(EXTRA_PC_NAME)?.takeIf { it.isNotBlank() }
        val target = "$host:$port"
        val locCtx = AppLocaleHelper.localizedContext(this)

        isPreparingBluetooth = false
        router.switchChannelSafely(ConnectionChannel.WIFI)

        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.notif_connecting, labelFor(target))))) {
            stopSelf()
            return
        }

        if (host.isEmpty() || port !in 1..65535) {
            shutdown()
            return
        }

        val current = wifiTransport.connectionState.value
        val alreadyActive = when (current) {
            is ConnectionState.Connected -> current.target == target
            is ConnectionState.Connecting -> current.target == target
            else -> false
        }

        if (alreadyActive) {
            if (observeJob?.isActive != true) startObserving(ignoreInitial = null)
            updateNotificationFor(current)
            return
        }

        acquireWifiLock()
        wifiTransport.connect(
            host = host,
            port = port,
            autoReconnect = autoReconnect,
            expectedReceiverId = expectedReceiverId,
            maxInitialAttempts = maxInitialAttempts,
            connectTimeoutMs = connectTimeoutMs,
            pinnedServerSpkiSha256 = pinnedSpki
        )
        startObserving(ignoreInitial = current)
    }

    private fun handleConnectUsb(intent: Intent) {
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty().trim()
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val autoReconnect = intent.getBooleanExtra(EXTRA_AUTO_RECONNECT, true)
        val expectedReceiverId = intent.getStringExtra(EXTRA_EXPECTED_RECEIVER_ID)?.takeIf { it.isNotBlank() }
        val pinnedSpki = intent.getStringExtra(EXTRA_PINNED_SERVER_SPKI)?.takeIf { it.isNotBlank() }
        val maxInitialAttempts = intent.getIntExtra(EXTRA_MAX_INITIAL_ATTEMPTS, 2)
        val connectTimeoutMs = intent.getIntExtra(EXTRA_CONNECT_TIMEOUT_MS, 5000)
        pcName = intent.getStringExtra(EXTRA_PC_NAME)?.takeIf { it.isNotBlank() }
        val target = "$host:$port"
        val locCtx = AppLocaleHelper.localizedContext(this)

        isPreparingBluetooth = false
        router.switchChannelSafely(ConnectionChannel.USB_WINDOWS_RECEIVER)

        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.notif_connecting, labelFor(target))))) {
            stopSelf()
            return
        }

        if (host.isEmpty() || port !in 1..65535) {
            shutdown()
            return
        }

        releaseWifiLock()
        val current = usbTransport.connectionState.value
        val alreadyActive = when (current) {
            is ConnectionState.Connected -> current.target == target
            is ConnectionState.Connecting -> current.target == target
            else -> false
        }

        if (alreadyActive) {
            if (observeJob?.isActive != true) startObserving(ignoreInitial = null)
            updateNotificationFor(current)
            return
        }

        usbTransport.connect(
            host = host,
            port = port,
            autoReconnect = autoReconnect,
            expectedReceiverId = expectedReceiverId,
            maxInitialAttempts = maxInitialAttempts,
            connectTimeoutMs = connectTimeoutMs,
            pinnedServerSpkiSha256 = pinnedSpki
        )
        startObserving(ignoreInitial = current)
    }

    private fun startObserving(ignoreInitial: ConnectionState?) {
        observeJob?.cancel()
        var skipping = ignoreInitial != null
        observeJob = mainScope.launch {
            router.connectionState.collect { state ->
                if (skipping) {
                    if (state == ignoreInitial) return@collect
                    skipping = false
                }
                handleState(state)
            }
        }
    }

    private fun handleState(state: ConnectionState) {
        val channel = router.activeChannel.value
        val isBt = channel == ConnectionChannel.BLUETOOTH
        val isWifi = channel == ConnectionChannel.WIFI
        when (state) {
            is ConnectionState.Connecting -> {
                if (isWifi) acquireWifiLock() else releaseWifiLock()
                updateNotificationFor(state)
            }
            is ConnectionState.Connected -> {
                if (state.pcName.isNotBlank()) {
                    pcName = state.pcName
                }
                if (isWifi) acquireWifiLock() else releaseWifiLock()
                updateNotificationFor(state)
            }
            is ConnectionState.Error -> {
                if (state.isRetrying) {
                    updateNotificationFor(state)
                } else if (!isBt) {
                    shutdown()
                } else {
                    updateNotificationFor(state)
                }
            }
            is ConnectionState.Disconnected -> {
                // Keep foreground alive while Bluetooth HID is actively preparing or registered
                val btKeepAlive = isBt && (isPreparingBluetooth || bluetoothTransport.diagnostics.value.isAppRegistered)
                if (!btKeepAlive) {
                    shutdown()
                } else {
                    updateNotificationFor(state)
                }
            }
        }
    }

    private fun updateNotificationFor(state: ConnectionState) {
        val locCtx = AppLocaleHelper.localizedContext(this)
        val text = when (state) {
            is ConnectionState.Connected -> locCtx.getString(R.string.notif_connected, labelFor(state.target))
            is ConnectionState.Connecting ->
                locCtx.getString(R.string.notif_connecting_attempt, labelFor(state.target), state.attempt)
            is ConnectionState.Error -> locCtx.getString(R.string.notif_reconnecting)
            is ConnectionState.Disconnected -> locCtx.getString(R.string.notif_disconnected)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun labelFor(target: String): String {
        val name = pcName
        return if (name != null) "$name ($target)" else target
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
            isForeground = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo iniciar el servicio en primer plano", e)
            false
        }
    }

    private fun shutdown() {
        isPreparingBluetooth = false
        observeJob?.cancel()
        releaseWifiLock()
        if (isForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForeground = false
        }
        stopSelf()
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, RemoteConnectionService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this, 1, disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val locCtx = AppLocaleHelper.localizedContext(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(locCtx.getString(R.string.app_name))
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(openPending)
            .addAction(0, locCtx.getString(R.string.notif_action_disconnect), disconnectPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createNotificationChannel() {
        val locCtx = AppLocaleHelper.localizedContext(this)
        val channel = NotificationChannel(
            CHANNEL_ID,
            locCtx.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = locCtx.getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun registerBluetoothReceiver() {
        if (btReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        try {
            ContextCompat.registerReceiver(
                this,
                bluetoothSystemReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            btReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo registrar el receptor de eventos Bluetooth", e)
            btReceiverRegistered = false
        }
    }

    private fun unregisterBluetoothReceiver() {
        if (!btReceiverRegistered) return
        try {
            unregisterReceiver(bluetoothSystemReceiver)
        } catch (_: Exception) {
        }
        btReceiverRegistered = false
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager?.createWifiLock(mode, "AndroidRemote:connection")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo adquirir el WifiLock", e)
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    override fun onDestroy() {
        unregisterBluetoothReceiver()
        mainScope.cancel()
        releaseWifiLock()
        router.setHeldModifiers(0)
        wifiTransport.disconnect(isUserInitiated = false)
        usbTransport.disconnect(isUserInitiated = false)
        usbEsp32HidTransport.disconnect(isUserInitiated = false)
        usbEsp32Manager.close()
        bluetoothTransport.shutdown()
        ioScope.launch {
            delay(1000L)
            ioScope.cancel()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RemoteConnectionService"
        private const val CHANNEL_ID = "android_remote_connection"
        private const val NOTIFICATION_ID = 4501

        const val ACTION_CONNECT = "com.androidremote.action.CONNECT"
        const val ACTION_CONNECT_USB = "com.androidremote.action.CONNECT_USB"
        const val ACTION_CONNECT_USB_ESP32 = "com.androidremote.action.CONNECT_USB_ESP32"
        const val ACTION_CONNECT_BLUETOOTH = "com.androidremote.action.CONNECT_BLUETOOTH"
        const val ACTION_PREPARE_BLUETOOTH = "com.androidremote.action.PREPARE_BLUETOOTH"
        const val ACTION_DISCONNECT = "com.androidremote.action.DISCONNECT"
        const val ACTION_REFRESH_LOCALE = "com.androidremote.action.REFRESH_LOCALE"
        private const val EXTRA_HOST = "extra_host"
        private const val EXTRA_PORT = "extra_port"
        private const val EXTRA_AUTO_RECONNECT = "extra_auto_reconnect"
        private const val EXTRA_PC_NAME = "extra_pc_name"
        private const val EXTRA_EXPECTED_RECEIVER_ID = "extra_expected_receiver_id"
        private const val EXTRA_PINNED_SERVER_SPKI = "extra_pinned_server_spki"
        private const val EXTRA_MAX_INITIAL_ATTEMPTS = "extra_max_initial_attempts"
        private const val EXTRA_CONNECT_TIMEOUT_MS = "extra_connect_timeout_ms"
        private const val EXTRA_BT_ADDRESS = "extra_bt_address"

        fun refreshLocaleIntent(context: Context): Intent =
            Intent(context, RemoteConnectionService::class.java).apply {
                action = ACTION_REFRESH_LOCALE
            }

        fun prepareBluetoothIntent(context: Context): Intent =
            Intent(context, RemoteConnectionService::class.java).apply {
                action = ACTION_PREPARE_BLUETOOTH
            }

        fun connectBluetoothIntent(
            context: Context,
            address: String,
            pcName: String?
        ): Intent = Intent(context, RemoteConnectionService::class.java).apply {
            action = ACTION_CONNECT_BLUETOOTH
            putExtra(EXTRA_BT_ADDRESS, address)
            putExtra(EXTRA_PC_NAME, pcName)
        }

        fun connectIntent(
            context: Context,
            host: String,
            port: Int,
            autoReconnect: Boolean,
            pcName: String?,
            expectedReceiverId: String? = null,
            maxInitialAttempts: Int = 0,
            connectTimeoutMs: Int = 5000,
            pinnedServerSpkiSha256: String? = null
        ): Intent = Intent(context, RemoteConnectionService::class.java).apply {
            action = ACTION_CONNECT
            putExtra(EXTRA_HOST, host)
            putExtra(EXTRA_PORT, port)
            putExtra(EXTRA_AUTO_RECONNECT, autoReconnect)
            putExtra(EXTRA_PC_NAME, pcName)
            putExtra(EXTRA_EXPECTED_RECEIVER_ID, expectedReceiverId)
            putExtra(EXTRA_PINNED_SERVER_SPKI, pinnedServerSpkiSha256)
            putExtra(EXTRA_MAX_INITIAL_ATTEMPTS, maxInitialAttempts)
            putExtra(EXTRA_CONNECT_TIMEOUT_MS, connectTimeoutMs)
        }

        fun connectUsbEsp32Intent(context: Context): Intent =
            Intent(context, RemoteConnectionService::class.java).apply {
                action = ACTION_CONNECT_USB_ESP32
            }

        fun connectUsbIntent(
            context: Context,
            host: String,
            port: Int,
            autoReconnect: Boolean,
            pcName: String?,
            expectedReceiverId: String? = null,
            maxInitialAttempts: Int = 2,
            connectTimeoutMs: Int = 5000,
            pinnedServerSpkiSha256: String? = null
        ): Intent = Intent(context, RemoteConnectionService::class.java).apply {
            action = ACTION_CONNECT_USB
            putExtra(EXTRA_HOST, host)
            putExtra(EXTRA_PORT, port)
            putExtra(EXTRA_AUTO_RECONNECT, autoReconnect)
            putExtra(EXTRA_PC_NAME, pcName)
            putExtra(EXTRA_EXPECTED_RECEIVER_ID, expectedReceiverId)
            putExtra(EXTRA_PINNED_SERVER_SPKI, pinnedServerSpkiSha256)
            putExtra(EXTRA_MAX_INITIAL_ATTEMPTS, maxInitialAttempts)
            putExtra(EXTRA_CONNECT_TIMEOUT_MS, connectTimeoutMs)
        }
    }
}
