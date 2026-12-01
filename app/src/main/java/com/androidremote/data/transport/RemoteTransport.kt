package com.androidremote.data.transport

import kotlinx.coroutines.flow.StateFlow
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction

/**
 * Cuatro modalidades independientes de conexión contempladas en la arquitectura de Android Remote:
 * - WIFI: Conexión inalámbrica TCP/UDP con el receptor Windows (búsqueda automática + IP manual).
 * - BLUETOOTH: Conexión Bluetooth (evaluando Bluetooth clásico RFCOMM y perfil Bluetooth HID).
 * - USB_ROOT_HID: Conexión por cable USB directo usando funciones root en Android (USB HID Gadget).
 * - USB_WINDOWS_RECEIVER: Conexión por cable USB hacia el receptor Windows (sin exigir root en Android).
 */
enum class ConnectionChannel(val displayName: String, val requiresRoot: Boolean = false) {
    WIFI(displayName = "Wi-Fi"),
    BLUETOOTH(displayName = "Bluetooth"),
    USB_ROOT_HID(displayName = "USB Directo (Root HID)", requiresRoot = true),
    USB_WINDOWS_RECEIVER(displayName = "USB (Receptor Windows)", requiresRoot = false),
    USB_ESP32_HID(displayName = "ESP32-S3 — USB HID directo", requiresRoot = false)
}

/**
 * Configuraciones específicas por modalidad de conexión para la futura pantalla de Ajustes de Conexión.
 */
sealed interface ConnectionModalityConfig {
    val channel: ConnectionChannel

    data class Wifi(
        val host: String,
        val port: Int,
        val autoReconnect: Boolean = true
    ) : ConnectionModalityConfig {
        override val channel: ConnectionChannel = ConnectionChannel.WIFI
    }

    data class Bluetooth(
        val deviceAddress: String = "",
        val deviceName: String = "",
        val preferHidProfile: Boolean = true
    ) : ConnectionModalityConfig {
        override val channel: ConnectionChannel = ConnectionChannel.BLUETOOTH
    }

    data class UsbRootHid(
        val gadgetDevicePath: String = "/dev/hidg0"
    ) : ConnectionModalityConfig {
        override val channel: ConnectionChannel = ConnectionChannel.USB_ROOT_HID
    }

    data class UsbWindowsReceiver(
        val localForwardedPort: Int = 45678
    ) : ConnectionModalityConfig {
        override val channel: ConnectionChannel = ConnectionChannel.USB_WINDOWS_RECEIVER
    }
}

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(
        val channel: ConnectionChannel,
        val target: String,
        val attempt: Int = 1
    ) : ConnectionState

    data class Connected(
        val channel: ConnectionChannel,
        val target: String,
        val serverInfo: String = "",
        val host: String = "",
        val port: Int = 0,
        val pcName: String = "",
        val receiverId: String = ""
    ) : ConnectionState

    data class Error(
        val message: String,
        val isRetrying: Boolean = false,
        val isIdentityMismatch: Boolean = false,
        val isServerBusy: Boolean = false,
        val isAuthRequired: Boolean = false,
        val isCertificateMismatch: Boolean = false
    ) : ConnectionState
}

sealed interface PingState {
    data object Idle : PingState
    data object Sending : PingState
    data class PongReceived(
        val latencyMs: Long,
        val timeFormatted: String,
        val totalPongs: Int
    ) : PingState

    data class Failed(val reason: String) : PingState
}

/**
 * Estado no intrusivo de la inyección de entrada en Windows (Fase D.2.3).
 */
enum class RemoteInputStatus {
    NORMAL,
    RESTRICTED,
    ELEVATED_ACTIVE,
    RECOVERING;

    companion object {
        fun fromProtocol(raw: String?): RemoteInputStatus = when (raw?.trim()?.uppercase()) {
            "RESTRICTED" -> RESTRICTED
            "ELEVATED_ACTIVE" -> ELEVATED_ACTIVE
            "RECOVERING" -> RECOVERING
            else -> NORMAL
        }
    }
}

/**
 * Contrato unificado de transporte de Android Remote.
 * Permite cambiar entre Wi-Fi, Bluetooth, USB con Root y USB con Receptor Windows
 * manteniendo la misma interfaz para el Trackpad, Teclado y botones de productividad.
 */
interface RemoteTransport {
    val connectionState: StateFlow<ConnectionState>
    val pingState: StateFlow<PingState>
    val remoteInputStatus: StateFlow<RemoteInputStatus>
    val lastDisconnectWasManual: StateFlow<Boolean>

    fun connect(
        host: String,
        port: Int,
        autoReconnect: Boolean = true,
        expectedReceiverId: String? = null,
        maxInitialAttempts: Int = 0,
        connectTimeoutMs: Int = 5000,
        pinnedServerSpkiSha256: String? = null
    )
    fun disconnect(isUserInitiated: Boolean = true)
    fun sendPing()

    /**
     * Envía desplazamiento relativo del cursor (dx, dy).
     * No realiza ningún envío si (dx == 0 && dy == 0) o si no hay sesión activa.
     */
    fun sendPointerDelta(dx: Int, dy: Int)

    /**
     * Envía una acción de botón del mouse (BTN|<L|R|M>|<D|U|C>).
     * Las acciones se entregan en el mismo orden en que se solicitan.
     */
    fun sendMouseButton(button: MouseButton, action: MouseButtonAction)

    /**
     * Envía desplazamiento vertical de rueda (SCROLL|<wheelDelta>).
     * Valores positivos desplazan hacia arriba; negativos hacia abajo (120 = 1 muesca estándar).
     * [isIntentionalTap] indica un toque discreto intencional en las flechas de scroll para que
     * transportes HID discretos garanticen al menos 1 muesca perceptible sin alterar Wi-Fi.
     * [isTouchScroll] indica desplazamiento táctil continuo en la franja de scroll para que
     * transportes HID discretos usen acumulación fraccional dedicada sin alterar flechas ni Wi-Fi.
     */
    fun sendVerticalScroll(
        wheelDelta: Int,
        isIntentionalTap: Boolean = false,
        isTouchScroll: Boolean = false
    )

    /**
     * Descarta únicamente el lote de desplazamiento vertical aún no transmitido al soltar un botón de flecha,
     * sin afectar eventos pendientes de puntero, clics ni teclado.
     */
    fun discardPendingScrollBatch() {}

    /**
     * Aborta cualquier recuperación o reconexión automática pendiente (por ejemplo al cambiar de transporte).
     */
    fun abortPendingRecovery() {}

    /**
     * Envía una acción rápida atómica (ACTION|<COPY|PASTE|SWITCH_WINDOW>).
     * Se entrega en orden FIFO estricto dentro de la sesión activa.
     */
    fun sendProductivityAction(action: ProductivityAction)

    /**
     * Envía texto Unicode (español, tildes, ñ, ¿, ¡, símbolos) codificado en Base64 UTF-8
     * (TEXT_B64|<base64>) para inserción independiente del idioma del teclado en Windows.
     */
    fun sendUnicodeText(text: String)

    /**
     * Envía una pulsación física de tecla virtual con máscara opcional de modificadores
     * (KEY|<keyCode>|<modifierMask>) en orden FIFO estricto dentro de la sesión activa.
     */
    fun sendVirtualKey(keyCode: String, modifierMask: Int = 0)

    /**
     * Sincroniza el estado real de modificadores físicos mantenidos (Ctrl/Alt/Shift/Win)
     * con el destino remoto (MOD|<mask> en Wi-Fi/USB; Report ID teclado en Bluetooth HID)
     * en orden FIFO estricto para soportar combinaciones como Ctrl+clic y Shift+clic (Fase D.5.1.2).
     */
    fun setHeldModifiers(modifierMask: Int) {}
}
