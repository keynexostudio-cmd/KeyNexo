package com.androidremote.data.usb

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UsbEsp32AutoConnectPhase {
    INACTIVE_OTHER_CHANNEL,
    AUTO_CONNECT_DISABLED,
    WAITING_FOR_DEVICE,
    PERMISSION_REQUIRED,
    PERMISSION_REQUESTED,
    PERMISSION_DENIED,
    CONNECTING,
    CONNECTED,
    MANUAL_DISCONNECT_PAUSED,
    ERROR
}

data class UsbEsp32AutoConnectStatus(
    val phase: UsbEsp32AutoConnectPhase = UsbEsp32AutoConnectPhase.INACTIVE_OTHER_CHANNEL,
    val deviceName: String? = null,
    val detail: String = ""
)

/**
 * Deterministic, idempotent state machine governing automatic CH343 (VID 0x1A86 / PID 0x55D3)
 * connection for ESP32-S3 USB HID direct mode (Phase D.5.3.4).
 *
 * Guarantees:
 * - Never hijacks Wi-Fi, USB tethering, or Bluetooth HID when another channel is selected.
 * - Never triggers duplicate connection attempts from repeated attach/resume/permission callbacks.
 * - Never loops Android USB permission dialogs after user denial.
 * - Respects manual Disconnect until the next physical USB attachment or explicit manual Connect.
 * - Clears suppression cleanly on physical USB detach so rapid detach/reconnect works reliably.
 */
class UsbEsp32AutoConnectCoordinator(
    private val isUsbHostSupported: () -> Boolean,
    private val findCh343Device: () -> UsbEsp32DeviceInfo?,
    private val requestPermissionAction: () -> Boolean,
    private val connectAction: () -> Unit,
    private val currentConnectionState: () -> ConnectionState
) {
    private val lock = Any()

    private var selectedChannel: ConnectionChannel = ConnectionChannel.WIFI
    private var autoConnectEnabled: Boolean = true
    private var manualDisconnectSuppressed: Boolean = false
    private var permissionDeniedDeviceName: String? = null
    private var permissionRequestedDeviceName: String? = null
    private var connectDispatchedForDeviceName: String? = null

    private val _status = MutableStateFlow(UsbEsp32AutoConnectStatus())
    val status: StateFlow<UsbEsp32AutoConnectStatus> = _status.asStateFlow()

    fun isMatchingCh343(vendorId: Int, productId: Int): Boolean =
        vendorId == UsbEsp32Protocol.CH343_VENDOR_ID &&
            productId == UsbEsp32Protocol.CH343_PRODUCT_ID

    fun setChannelAndPreference(channel: ConnectionChannel, enabled: Boolean) {
        synchronized(lock) {
            val channelChanged = selectedChannel != channel
            selectedChannel = channel
            autoConnectEnabled = enabled
            if (channelChanged) {
                // Fresh selection of ESP32-S3 clears prior manual-disconnect pause,
                // while preserving denial state for the same attached device if any.
                manualDisconnectSuppressed = false
                connectDispatchedForDeviceName = null
            }
        }
        evaluateAndAct(triggerReason = "channel_or_pref_change")
    }

    /**
     * Called when Android delivers USB_DEVICE_ATTACHED (via Activity intent or BroadcastReceiver).
     * Physical attachment clears manual-disconnect pause and previous permission denial.
     */
    fun onUsbDeviceAttached(vendorId: Int, productId: Int, deviceName: String?) {
        if (!isMatchingCh343(vendorId, productId)) return
        synchronized(lock) {
            manualDisconnectSuppressed = false
            permissionDeniedDeviceName = null
            permissionRequestedDeviceName = null
            connectDispatchedForDeviceName = null
        }
        evaluateAndAct(triggerReason = "usb_attached:${deviceName.orEmpty()}")
    }

    /**
     * Called when Android delivers USB_DEVICE_DETACHED for CH343.
     * Resets all per-attachment latches so the next physical reconnection starts cleanly.
     */
    fun onUsbDeviceDetached(vendorId: Int, productId: Int, deviceName: String?) {
        if (!isMatchingCh343(vendorId, productId)) return
        synchronized(lock) {
            manualDisconnectSuppressed = false
            permissionDeniedDeviceName = null
            permissionRequestedDeviceName = null
            connectDispatchedForDeviceName = null
            if (selectedChannel == ConnectionChannel.USB_ESP32_HID) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.WAITING_FOR_DEVICE,
                    deviceName = null,
                    detail = "ESP32-S3 desconectado."
                )
            }
        }
    }

    /**
     * Called when Android delivers the USB permission BroadcastReceiver result.
     */
    fun onPermissionResult(deviceName: String?, granted: Boolean) {
        synchronized(lock) {
            permissionRequestedDeviceName = null
            if (granted) {
                permissionDeniedDeviceName = null
                connectDispatchedForDeviceName = null
            } else {
                permissionDeniedDeviceName = deviceName ?: findCh343Device()?.deviceName ?: "CH343"
                connectDispatchedForDeviceName = null
            }
        }
        evaluateAndAct(triggerReason = "permission_result:$granted")
    }

    /**
     * Called when the user explicitly clicks Disconnect.
     * Suppresses automatic reconnection until the next physical USB attachment or manual Connect.
     */
    fun onManualDisconnect() {
        synchronized(lock) {
            manualDisconnectSuppressed = true
            connectDispatchedForDeviceName = null
            permissionRequestedDeviceName = null
            if (selectedChannel == ConnectionChannel.USB_ESP32_HID) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.MANUAL_DISCONNECT_PAUSED,
                    deviceName = findCh343Device()?.deviceName,
                    detail = "Desconectado manualmente. Reconecta el cable USB o pulsa Conectar."
                )
            }
        }
    }

    /**
     * Called when the user explicitly clicks Connect (clears manual-disconnect pause & denial latch).
     */
    fun onManualConnectRequested() {
        synchronized(lock) {
            manualDisconnectSuppressed = false
            permissionDeniedDeviceName = null
            permissionRequestedDeviceName = null
            connectDispatchedForDeviceName = null
        }
    }

    /**
     * Called on app launch, onResume, or service bind to handle already-attached CH343 devices.
     */
    fun onAppOrServiceReady() {
        evaluateAndAct(triggerReason = "app_or_service_ready")
    }

    /**
     * Mirrors transport ConnectionState updates so the coordinator stays in sync
     * (e.g., resets connectDispatched latch if connection finishes or errors out).
     */
    fun onTransportConnectionStateChanged(state: ConnectionState) {
        synchronized(lock) {
            if (selectedChannel != ConnectionChannel.USB_ESP32_HID) return
            when (state) {
                is ConnectionState.Connected -> {
                    if (state.channel == ConnectionChannel.USB_ESP32_HID) {
                        connectDispatchedForDeviceName = state.target
                        _status.value = UsbEsp32AutoConnectStatus(
                            phase = UsbEsp32AutoConnectPhase.CONNECTED,
                            deviceName = state.target,
                            detail = state.serverInfo
                        )
                    }
                }
                is ConnectionState.Connecting -> {
                    if (state.channel == ConnectionChannel.USB_ESP32_HID) {
                        connectDispatchedForDeviceName = state.target
                        _status.value = UsbEsp32AutoConnectStatus(
                            phase = UsbEsp32AutoConnectPhase.CONNECTING,
                            deviceName = state.target,
                            detail = "Conectando con ESP32-S3..."
                        )
                    }
                }
                is ConnectionState.Error -> {
                    connectDispatchedForDeviceName = null
                    _status.value = UsbEsp32AutoConnectStatus(
                        phase = UsbEsp32AutoConnectPhase.ERROR,
                        deviceName = findCh343Device()?.deviceName,
                        detail = state.message
                    )
                }
                ConnectionState.Disconnected -> {
                    connectDispatchedForDeviceName = null
                    if (manualDisconnectSuppressed) {
                        _status.value = UsbEsp32AutoConnectStatus(
                            phase = UsbEsp32AutoConnectPhase.MANUAL_DISCONNECT_PAUSED,
                            deviceName = findCh343Device()?.deviceName,
                            detail = "Desconectado manualmente."
                        )
                    }
                }
            }
        }
    }

    fun evaluateAndAct(triggerReason: String = "manual") {
        var shouldRequestPermission = false
        var shouldConnect = false

        synchronized(lock) {
            if (selectedChannel != ConnectionChannel.USB_ESP32_HID) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.INACTIVE_OTHER_CHANNEL,
                    detail = ""
                )
                return
            }

            if (!isUsbHostSupported()) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.ERROR,
                    detail = "Este dispositivo Android no soporta USB Host (OTG)."
                )
                return
            }

            val connState = currentConnectionState()
            if (connState is ConnectionState.Connected && connState.channel == ConnectionChannel.USB_ESP32_HID) {
                connectDispatchedForDeviceName = connState.target
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.CONNECTED,
                    deviceName = connState.target,
                    detail = connState.serverInfo
                )
                return
            }
            if (connState is ConnectionState.Connecting && connState.channel == ConnectionChannel.USB_ESP32_HID) {
                connectDispatchedForDeviceName = connState.target
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.CONNECTING,
                    deviceName = connState.target,
                    detail = "Conectando con ESP32-S3..."
                )
                return
            }

            val device = findCh343Device()
            if (device == null) {
                permissionDeniedDeviceName = null
                permissionRequestedDeviceName = null
                connectDispatchedForDeviceName = null
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.WAITING_FOR_DEVICE,
                    deviceName = null,
                    detail = "Esperando conexión USB del ESP32-S3 (CH343)..."
                )
                return
            }

            if (!autoConnectEnabled) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = if (device.hasPermission) {
                        UsbEsp32AutoConnectPhase.AUTO_CONNECT_DISABLED
                    } else {
                        UsbEsp32AutoConnectPhase.PERMISSION_REQUIRED
                    },
                    deviceName = device.deviceName,
                    detail = if (device.hasPermission) {
                        "CH343 listo. Conexión automática desactivada."
                    } else {
                        "Permiso USB requerido para conectar."
                    }
                )
                return
            }

            if (manualDisconnectSuppressed) {
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.MANUAL_DISCONNECT_PAUSED,
                    deviceName = device.deviceName,
                    detail = "Desconectado manualmente. Vuelve a conectar el cable o pulsa Conectar."
                )
                return
            }

            if (!device.hasPermission) {
                if (permissionDeniedDeviceName == device.deviceName) {
                    _status.value = UsbEsp32AutoConnectStatus(
                        phase = UsbEsp32AutoConnectPhase.PERMISSION_DENIED,
                        deviceName = device.deviceName,
                        detail = "Permiso USB denegado. Pulsa 'Pedir permiso' para autorizar el ESP32-S3."
                    )
                    return
                }
                if (permissionRequestedDeviceName == device.deviceName) {
                    _status.value = UsbEsp32AutoConnectStatus(
                        phase = UsbEsp32AutoConnectPhase.PERMISSION_REQUESTED,
                        deviceName = device.deviceName,
                        detail = "Esperando confirmación de permiso USB en Android..."
                    )
                    return
                }
                permissionRequestedDeviceName = device.deviceName
                shouldRequestPermission = true
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.PERMISSION_REQUESTED,
                    deviceName = device.deviceName,
                    detail = "Solicitando permiso USB del sistema..."
                )
            } else {
                // Permission confirmed! Dedupe against already-dispatched connect for this attachment.
                if (connectDispatchedForDeviceName == device.deviceName) {
                    return
                }
                connectDispatchedForDeviceName = device.deviceName
                shouldConnect = true
                _status.value = UsbEsp32AutoConnectStatus(
                    phase = UsbEsp32AutoConnectPhase.CONNECTING,
                    deviceName = device.deviceName,
                    detail = "Iniciando conexión automática ($triggerReason)..."
                )
            }
        }

        if (shouldRequestPermission) {
            requestPermissionAction()
        } else if (shouldConnect) {
            connectAction()
        }
    }
}
