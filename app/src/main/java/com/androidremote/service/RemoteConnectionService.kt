package com.androidremote.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.androidremote.MainActivity
import com.androidremote.R
import com.androidremote.data.security.DeviceKeystoreManager
import com.androidremote.data.security.TrustedReceiverStore
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.RemoteTransport
import com.androidremote.data.transport.WifiTcpTransport
import com.androidremote.ui.AppLocaleHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Servicio en primer plano (tipo `connectedDevice`) que es el ÚNICO propietario de la conexión TCP.
 *
 * - La Activity/ViewModel solo se enlazan (bind) para observar el estado y enviar eventos.
 * - Mantiene la notificación persistente con el estado y el PC conectado, y la acción "Desconectar".
 * - Se detiene solo cuando la conexión termina (desconexión manual o error sin reconexión).
 * - Mientras hay conexión mantiene un WifiLock (no mantiene la pantalla encendida).
 */
class RemoteConnectionService : Service() {

    inner class LocalBinder : Binder() {
        val transport: RemoteTransport get() = this@RemoteConnectionService.transport
    }

    private val binder = LocalBinder()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var transport: WifiTcpTransport
    private var observeJob: Job? = null
    private var isForeground = false
    private var pcName: String? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        val keystoreManager = DeviceKeystoreManager()
        val trustStore = TrustedReceiverStore(applicationContext, keystoreManager)
        transport = WifiTcpTransport(ioScope, keystoreManager, trustStore)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> handleConnect(intent)
            ACTION_DISCONNECT -> transport.disconnect(isUserInitiated = true)
            ACTION_REFRESH_LOCALE -> {
                createNotificationChannel()
                if (isForeground) {
                    updateNotificationFor(transport.connectionState.value)
                }
            }
            else -> if (!isForeground) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun handleConnect(intent: Intent) {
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

        // Android exige llamar a startForeground poco después de startForegroundService.
        if (!promoteToForeground(buildNotification(locCtx.getString(R.string.notif_connecting, labelFor(target))))) {
            stopSelf()
            return
        }

        if (host.isEmpty() || port !in 1..65535) {
            shutdown()
            return
        }

        val current = transport.connectionState.value
        val alreadyActive = when (current) {
            is ConnectionState.Connected -> current.target == target
            is ConnectionState.Connecting -> current.target == target
            else -> false
        }

        // Evita crear una segunda conexión TCP si ya hay una activa hacia el mismo PC.
        if (alreadyActive) {
            if (observeJob?.isActive != true) startObserving(ignoreInitial = null)
            updateNotificationFor(current)
            return
        }

        acquireWifiLock()
        transport.connect(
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

    /**
     * Observa el estado del transporte. El valor previo a connect() se ignora para no
     * detener el servicio por un estado antiguo (por ejemplo, un Error de una sesión anterior).
     */
    private fun startObserving(ignoreInitial: ConnectionState?) {
        observeJob?.cancel()
        var skipping = ignoreInitial != null
        observeJob = mainScope.launch {
            transport.connectionState.collect { state ->
                if (skipping) {
                    if (state == ignoreInitial) return@collect
                    skipping = false
                }
                handleState(state)
            }
        }
    }

    private fun handleState(state: ConnectionState) {
        when (state) {
            is ConnectionState.Connecting -> {
                acquireWifiLock()
                updateNotificationFor(state)
            }
            is ConnectionState.Connected -> {
                if (state.pcName.isNotBlank()) {
                    pcName = state.pcName
                }
                acquireWifiLock()
                updateNotificationFor(state)
            }
            is ConnectionState.Error -> {
                if (state.isRetrying) {
                    updateNotificationFor(state)
                } else {
                    shutdown()
                }
            }
            is ConnectionState.Disconnected -> shutdown()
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
        mainScope.cancel()
        releaseWifiLock()
        // Cierra el socket de forma ordenada SIN marcar desconexión manual del usuario (Fase D.2.5).
        transport.disconnect(isUserInitiated = false)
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

        fun refreshLocaleIntent(context: Context): Intent =
            Intent(context, RemoteConnectionService::class.java).apply {
                action = ACTION_REFRESH_LOCALE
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
    }
}
