package com.androidremote.data.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidQosMode
import java.util.concurrent.Executors

enum class BluetoothHidLinkStage {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING
}

interface BluetoothHidGatewayListener {
    fun onProfileProxyConnected()
    fun onProfileProxyDisconnected()
    fun onAppStatusChanged(pluggedHostAddress: String?, registered: Boolean)
    fun onConnectionStateChanged(hostAddress: String, stage: BluetoothHidLinkStage)
    fun onGetReport(hostAddress: String, type: Byte, id: Byte, bufferSize: Int)
    fun onSetReport(hostAddress: String, type: Byte, id: Byte, data: ByteArray)
    fun onSetProtocol(hostAddress: String, protocol: Byte)
    fun onVirtualCableUnplug(hostAddress: String)
}

interface BluetoothHidGateway {
    fun getSdkInt(): Int
    fun isAdapterPresent(): Boolean
    fun isBluetoothEnabled(): Boolean
    fun hasRequiredRuntimePermissions(): Boolean
    fun getBondedHosts(): List<BondedBluetoothHost>

    fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean
    fun closeHidProfileProxy()
    fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean
    fun registerHidApp(
        name: String,
        description: String,
        provider: String,
        descriptor: ByteArray,
        qosMode: HidQosMode
    ): Boolean = registerHidApp(name, description, provider, descriptor)
    fun unregisterHidApp(): Boolean
    fun connectHost(address: String): Boolean
    fun disconnectHost(address: String): Boolean
    fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean
    fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean
    fun reportProtocolError(address: String, errorCode: Byte): Boolean
}

/**
 * Production Android implementation of BluetoothHidGateway.
 * Safely guards all API 28+ BluetoothHidDevice calls since production minSdk is 26.
 */
class AndroidBluetoothHidGateway(context: Context) : BluetoothHidGateway {

    private val appContext: Context = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var hidProxy: Any? = null

    @Volatile
    private var activeListener: BluetoothHidGatewayListener? = null

    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    override fun getSdkInt(): Int = Build.VERSION.SDK_INT

    override fun isAdapterPresent(): Boolean = adapter != null

    override fun isBluetoothEnabled(): Boolean = try {
        adapter?.isEnabled == true
    } catch (_: SecurityException) {
        false
    }

    override fun hasRequiredRuntimePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    override fun getBondedHosts(): List<BondedBluetoothHost> {
        if (!hasRequiredRuntimePermissions() || !isBluetoothEnabled()) return emptyList()
        return try {
            adapter?.bondedDevices.orEmpty()
                .map { dev ->
                    BondedBluetoothHost(
                        address = dev.address.orEmpty(),
                        name = dev.name?.takeIf { it.isNotBlank() } ?: "Bluetooth PC",
                        isBonded = dev.bondState == BluetoothDevice.BOND_BONDED
                    )
                }
                .sortedBy { it.name.lowercase() }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean {
        activeListener = listener
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (!hasRequiredRuntimePermissions() || !isBluetoothEnabled()) return false
        return requestHidProfileProxyApi28()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @SuppressLint("MissingPermission")
    private fun requestHidProfileProxyApi28(): Boolean {
        val serviceListener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                if (profile == BluetoothProfile.HID_DEVICE && proxy is BluetoothHidDevice) {
                    hidProxy = proxy
                    activeListener?.onProfileProxyConnected()
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidProxy = null
                    activeListener?.onProfileProxyDisconnected()
                }
            }
        }
        return try {
            adapter?.getProfileProxy(appContext, serviceListener, BluetoothProfile.HID_DEVICE) == true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun closeHidProfileProxy() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val proxy = hidProxy as? BluetoothHidDevice
        hidProxy = null
        if (proxy != null) {
            try {
                adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun registerHidApp(
        name: String,
        description: String,
        provider: String,
        descriptor: ByteArray
    ): Boolean = registerHidApp(name, description, provider, descriptor, HidQosMode.SYSTEM_DEFAULT)

    @SuppressLint("MissingPermission")
    override fun registerHidApp(
        name: String,
        description: String,
        provider: String,
        descriptor: ByteArray,
        qosMode: HidQosMode
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val sdp = BluetoothHidDeviceAppSdpSettings(
            name,
            description,
            provider,
            BluetoothHidDevice.SUBCLASS1_COMBO,
            descriptor
        )
        // Per official Android BluetoothHidDevice API / AOSP HidDeviceService:
        // - inQos  = Host -> Android HID Device (incoming to Android)
        // - outQos = Android HID Device -> Windows HID Host (outgoing mouse/keyboard reports)
        val outQos: BluetoothHidDeviceAppQosSettings? = when (qosMode) {
            HidQosMode.SYSTEM_DEFAULT -> null
            HidQosMode.EXPERIMENTAL_LOW_LATENCY -> BluetoothHidDeviceAppQosSettings(
                BluetoothHidDeviceAppQosSettings.SERVICE_BEST_EFFORT,
                QOS_TOKEN_RATE_BYTES_PER_SEC,
                QOS_TOKEN_BUCKET_BYTES,
                QOS_PEAK_BANDWIDTH_UNSPECIFIED,
                QOS_LATENCY_US,
                QOS_DELAY_VARIATION_US
            )
        }
        val callback = object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                activeListener?.onAppStatusChanged(pluggedDevice?.address, registered)
            }

            override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                val addr = device?.address ?: return
                val stage = when (state) {
                    BluetoothProfile.STATE_CONNECTING -> BluetoothHidLinkStage.CONNECTING
                    BluetoothProfile.STATE_CONNECTED -> BluetoothHidLinkStage.CONNECTED
                    BluetoothProfile.STATE_DISCONNECTING -> BluetoothHidLinkStage.DISCONNECTING
                    else -> BluetoothHidLinkStage.DISCONNECTED
                }
                activeListener?.onConnectionStateChanged(addr, stage)
            }

            override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
                val addr = device?.address ?: return
                activeListener?.onGetReport(addr, type, id, bufferSize)
            }

            override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
                val addr = device?.address ?: return
                activeListener?.onSetReport(addr, type, id, data ?: ByteArray(0))
            }

            override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
                val addr = device?.address ?: return
                activeListener?.onSetProtocol(addr, protocol)
            }

            override fun onVirtualCableUnplug(device: BluetoothDevice?) {
                val addr = device?.address ?: return
                activeListener?.onVirtualCableUnplug(addr)
            }
        }
        return try {
            proxy.registerApp(sdp, null, outQos, callbackExecutor, callback)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun unregisterHidApp(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        return try {
            proxy.unregisterApp()
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun connectHost(address: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val dev = findDevice(address) ?: return false
        return try {
            proxy.connect(dev)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnectHost(address: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val dev = findDevice(address) ?: return false
        return try {
            proxy.disconnect(dev)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val dev = findDevice(address) ?: return false
        return try {
            proxy.sendReport(dev, reportId, payload)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val dev = findDevice(address) ?: return false
        return try {
            proxy.replyReport(dev, type, id, data)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun reportProtocolError(address: String, errorCode: Byte): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val proxy = hidProxy as? BluetoothHidDevice ?: return false
        if (!hasRequiredRuntimePermissions()) return false
        val dev = findDevice(address) ?: return false
        return try {
            proxy.reportError(dev, errorCode)
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun findDevice(address: String): BluetoothDevice? = try {
        adapter?.getRemoteDevice(address)
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        // Documented Best-Effort L2CAP QoS hint for HID mouse reports (~125 Hz x 6B HIDP packet)
        const val QOS_TOKEN_RATE_BYTES_PER_SEC: Int = 800
        const val QOS_TOKEN_BUCKET_BYTES: Int = 9
        const val QOS_PEAK_BANDWIDTH_UNSPECIFIED: Int = 0
        const val QOS_LATENCY_US: Int = 7500
        const val QOS_DELAY_VARIATION_US: Int = 7500
    }
}
