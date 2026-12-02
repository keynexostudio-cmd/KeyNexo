package com.androidremote.data.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

data class UsbEsp32InterfaceSummary(
    val interfaceId: Int,
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val hasBulkIn: Boolean,
    val hasBulkOut: Boolean
)

data class UsbEsp32DeviceInfo(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val productName: String?,
    val hasPermission: Boolean,
    val interfaces: List<UsbEsp32InterfaceSummary>
) {
    val isCdcAcmCompatible: Boolean
        get() {
            val hasComm = interfaces.any { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
            val hasData = interfaces.any {
                it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && it.hasBulkIn && it.hasBulkOut
            }
            return hasComm && hasData
        }

    val hasAnyBulkPair: Boolean
        get() = interfaces.any { it.hasBulkIn && it.hasBulkOut }

    fun describeInterfaces(): String {
        if (interfaces.isEmpty()) return "sin interfaces"
        return interfaces.joinToString("; ") { iface ->
            val cls = "0x%02X".format(iface.interfaceClass)
            val sub = "0x%02X".format(iface.interfaceSubclass)
            val proto = "0x%02X".format(iface.interfaceProtocol)
            val bulk = buildString {
                if (iface.hasBulkIn) append("IN")
                if (iface.hasBulkIn && iface.hasBulkOut) append("/")
                if (iface.hasBulkOut) append("OUT")
                if (isEmpty()) append("no-bulk")
            }
            "if#${iface.interfaceId}(cls=$cls,sub=$sub,p=$proto,$bulk)"
        }
    }
}

enum class UsbEsp32DiagnosticOutcome {
    IDLE,
    RUNNING,
    NO_USB_HOST_SUPPORT,
    NO_DEVICE_FOUND,
    PERMISSION_REQUIRED,
    PERMISSION_DENIED,
    OPEN_FAILED,
    PING_FAILED,
    STATUS_FAILED,
    VERIFIED_MOUNTED,
    VERIFIED_UNMOUNTED,
    CANCELLED
}

data class UsbEsp32DiagnosticResult(
    val outcome: UsbEsp32DiagnosticOutcome,
    val device: UsbEsp32DeviceInfo? = null,
    val pongReceived: Boolean = false,
    val status: Esp32StatusSnapshot? = null,
    val pingRttMs: Long? = null,
    val statusRttMs: Long? = null,
    val totalElapsedMs: Long = 0L,
    val dtrRtsDeasserted: Boolean = false,
    val detail: String = ""
)

data class UsbEsp32DiagnosticOptions(
    val baudRate: Int = UsbEsp32Protocol.DEFAULT_BAUD_RATE,
    val ioTimeoutMs: Int = 800,
    val maxNoiseLinesPerCommand: Int = 8
)

/**
 * Minimal line-oriented serial channel abstraction for deterministic JVM unit testing
 * and safe Android USB Host bulk I/O.
 */
interface UsbEsp32SerialChannel : Closeable {
    val deviceName: String
    val dtrRtsDeasserted: Boolean
    @Throws(IOException::class)
    fun writeLine(line: String, timeoutMs: Int)
    @Throws(IOException::class)
    fun readLine(timeoutMs: Int, shouldCancel: () -> Boolean = { false }): String?
}

interface UsbEsp32SerialChannelFactory {
    @Throws(IOException::class)
    fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel
}

/**
 * Pure diagnostic runner for Phase D.5.3.1:
 * Executes strictly read-only PING -> PONG and STATUS -> Esp32StatusSnapshot
 * with bounded timeouts, cancellation support, and guaranteed channel cleanup.
 */
object UsbEsp32DiagnosticRunner {

    suspend fun runDiagnostic(
        device: UsbEsp32DeviceInfo,
        channelFactory: UsbEsp32SerialChannelFactory,
        options: UsbEsp32DiagnosticOptions = UsbEsp32DiagnosticOptions(),
        clockMs: () -> Long = { System.currentTimeMillis() }
    ): UsbEsp32DiagnosticResult {
        if (!device.hasPermission) {
            return UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.PERMISSION_REQUIRED,
                device = device,
                detail = "Permiso USB requerido antes de abrir ${device.deviceName}."
            )
        }

        val startMs = clockMs()
        var channel: UsbEsp32SerialChannel? = null

        return try {
            currentCoroutineContext().ensureActive()
            channel = channelFactory.open(device.deviceName, options.baudRate, options.ioTimeoutMs)
            val dtrRtsOff = channel.dtrRtsDeasserted

            // Step 1: PING -> PONG
            currentCoroutineContext().ensureActive()
            val pingStartMs = clockMs()
            channel.writeLine(UsbEsp32Protocol.PING_COMMAND, options.ioTimeoutMs)
            val pongLine = readMatchingLine(
                channel = channel,
                timeoutMs = options.ioTimeoutMs,
                maxLines = options.maxNoiseLinesPerCommand,
                predicate = UsbEsp32Protocol::isPongResponse
            )
            val pingRttMs = (clockMs() - pingStartMs).coerceAtLeast(0L)

            if (pongLine == null) {
                return UsbEsp32DiagnosticResult(
                    outcome = UsbEsp32DiagnosticOutcome.PING_FAILED,
                    device = device,
                    pongReceived = false,
                    pingRttMs = pingRttMs,
                    totalElapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                    dtrRtsDeasserted = dtrRtsOff,
                    detail = "No se recibió PONG dentro de ${options.ioTimeoutMs} ms."
                )
            }

            // Step 2: STATUS -> STATUS|fw=...|mounted=...|mod=...|keys=...|btns=...
            currentCoroutineContext().ensureActive()
            val statusStartMs = clockMs()
            channel.writeLine(UsbEsp32Protocol.STATUS_COMMAND, options.ioTimeoutMs)
            var parsedStatus: Esp32StatusSnapshot? = null
            var parseError = "No se recibió respuesta STATUS dentro de ${options.ioTimeoutMs} ms."

            readMatchingLine(
                channel = channel,
                timeoutMs = options.ioTimeoutMs,
                maxLines = options.maxNoiseLinesPerCommand,
                predicate = { line ->
                    if (!line.trimStart().startsWith("STATUS|")) {
                        false
                    } else {
                        when (val parsed = UsbEsp32Protocol.parseStatusLine(line)) {
                            is StatusParseResult.Success -> {
                                parsedStatus = parsed.snapshot
                                true
                            }
                            is StatusParseResult.Failure -> {
                                parseError = parsed.reason
                                true
                            }
                        }
                    }
                }
            )
            val statusRttMs = (clockMs() - statusStartMs).coerceAtLeast(0L)
            val finalStatus = parsedStatus

            if (finalStatus == null) {
                return UsbEsp32DiagnosticResult(
                    outcome = UsbEsp32DiagnosticOutcome.STATUS_FAILED,
                    device = device,
                    pongReceived = true,
                    pingRttMs = pingRttMs,
                    statusRttMs = statusRttMs,
                    totalElapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                    dtrRtsDeasserted = dtrRtsOff,
                    detail = parseError
                )
            }

            val totalMs = (clockMs() - startMs).coerceAtLeast(0L)
            val outcome = if (finalStatus.isMounted) {
                UsbEsp32DiagnosticOutcome.VERIFIED_MOUNTED
            } else {
                UsbEsp32DiagnosticOutcome.VERIFIED_UNMOUNTED
            }

            val detail = if (finalStatus.isMounted) {
                "ESP32-S3 verificado (fw=${finalStatus.firmwareVersion}, mounted=1, neutral=${finalStatus.isNeutralHidState})."
            } else {
                "CH343 y firmware respondieron (fw=${finalStatus.firmwareVersion}, mounted=0, neutral=${finalStatus.isNeutralHidState}). Normal cuando solo el teléfono está conectado."
            }

            UsbEsp32DiagnosticResult(
                outcome = outcome,
                device = device,
                pongReceived = true,
                status = finalStatus,
                pingRttMs = pingRttMs,
                statusRttMs = statusRttMs,
                totalElapsedMs = totalMs,
                dtrRtsDeasserted = dtrRtsOff,
                detail = detail
            )
        } catch (ce: CancellationException) {
            UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.CANCELLED,
                device = device,
                totalElapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                detail = "Diagnóstico cancelado."
            )
        } catch (e: Exception) {
            UsbEsp32DiagnosticResult(
                outcome = if (channel == null) UsbEsp32DiagnosticOutcome.OPEN_FAILED else UsbEsp32DiagnosticOutcome.STATUS_FAILED,
                device = device,
                totalElapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                detail = e.message ?: "Error de comunicación USB serie."
            )
        } finally {
            try {
                channel?.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun readMatchingLine(
        channel: UsbEsp32SerialChannel,
        timeoutMs: Int,
        maxLines: Int,
        predicate: (String) -> Boolean
    ): String? {
        val ctx = currentCoroutineContext()
        val limit = maxLines.coerceAtLeast(1)
        for (i in 0 until limit) {
            ctx.ensureActive()
            val line = channel.readLine(timeoutMs) {
                try {
                    ctx.ensureActive()
                    false
                } catch (_: CancellationException) {
                    true
                }
            } ?: return null

            if (predicate(line)) return line
        }
        return null
    }
}

data class UsbHostCh343UiSnapshot(
    val usbHostSupported: Boolean = false,
    val detectedDevice: UsbEsp32DeviceInfo? = null,
    val lastResult: UsbEsp32DiagnosticResult = UsbEsp32DiagnosticResult(
        outcome = UsbEsp32DiagnosticOutcome.IDLE,
        detail = "Inactivo — pulsa 'Detectar USB' con el ESP32-S3 conectado al puerto derecho (CH343)."
    ),
    val lastEventMessage: String = ""
)

/**
 * Android USB Host manager for WCH CH343 (VID 0x1A86 / PID 0x55D3) using native CDC-ACM
 * control transfers and bulk transfers over Android's UsbManager without external libraries.
 *
 * Strictly opt-in: never opens USB devices automatically on app startup and never switches transports.
 */
class AndroidUsbCh343Manager(
    private val context: Context
) : UsbEsp32SerialChannelFactory, Closeable {

    companion object {
        const val ACTION_USB_PERMISSION = "com.androidremote.ACTION_USB_ESP32_CH343_PERMISSION"
        private const val REQUEST_CODE_PERMISSION = 53101
    }

    private val usbManager: UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val isHostSupported: Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) && usbManager != null

    private val _snapshot = MutableStateFlow(
        UsbHostCh343UiSnapshot(
            usbHostSupported = isHostSupported,
            lastResult = if (isHostSupported) {
                UsbEsp32DiagnosticResult(
                    outcome = UsbEsp32DiagnosticOutcome.IDLE,
                    detail = "Inactivo — conecta solo el Poco F5 al puerto USB-C derecho (CH343) y pulsa Detectar."
                )
            } else {
                UsbEsp32DiagnosticResult(
                    outcome = UsbEsp32DiagnosticOutcome.NO_USB_HOST_SUPPORT,
                    detail = "Este dispositivo Android no reporta soporte USB Host (OTG)."
                )
            }
        )
    )
    val snapshot: StateFlow<UsbHostCh343UiSnapshot> = _snapshot.asStateFlow()

    private val receiverRegistered = AtomicBoolean(false)

    @Volatile
    var onDeviceAttached: ((UsbEsp32DeviceInfo) -> Unit)? = null

    @Volatile
    var onDeviceDetached: ((String) -> Unit)? = null

    @Volatile
    var onPermissionResult: ((String?, Boolean) -> Unit)? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_USB_PERMISSION -> {
                    val device = extractUsbDevice(intent)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val info = findMatchingCh343DeviceInfo()
                    val outcome = if (granted) {
                        UsbEsp32DiagnosticOutcome.IDLE
                    } else {
                        UsbEsp32DiagnosticOutcome.PERMISSION_DENIED
                    }
                    val msg = if (granted) {
                        "Permiso USB concedido para ${device?.deviceName ?: info?.deviceName ?: "CH343"}. Ya puedes ejecutar PING/STATUS."
                    } else {
                        "Permiso USB denegado por el usuario."
                    }
                    _snapshot.value = _snapshot.value.copy(
                        detectedDevice = info,
                        lastResult = UsbEsp32DiagnosticResult(outcome = outcome, device = info, detail = msg),
                        lastEventMessage = msg
                    )
                    onPermissionResult?.invoke(device?.deviceName ?: info?.deviceName, granted)
                }

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = extractUsbDevice(intent)
                    if (device != null && isCh343(device)) {
                        val info = toDeviceInfo(device)
                        _snapshot.value = _snapshot.value.copy(
                            detectedDevice = info,
                            lastEventMessage = "CH343 conectado (${info.deviceName}, permiso=${info.hasPermission})."
                        )
                        onDeviceAttached?.invoke(info)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = extractUsbDevice(intent)
                    if (device != null && isCh343(device)) {
                        onDeviceDetached?.invoke(device.deviceName)
                        val remaining = findMatchingCh343DeviceInfo()
                        _snapshot.value = _snapshot.value.copy(
                            detectedDevice = remaining,
                            lastResult = UsbEsp32DiagnosticResult(
                                outcome = UsbEsp32DiagnosticOutcome.NO_DEVICE_FOUND,
                                device = remaining,
                                detail = "CH343 desconectado de forma segura."
                            ),
                            lastEventMessage = "CH343 desconectado (${device.deviceName})."
                        )
                    }
                }
            }
        }
    }

    fun startListening() {
        if (!isHostSupported) return
        if (receiverRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(
                context,
                usbReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        refreshDetectedDevice()
    }

    fun refreshDetectedDevice(): UsbEsp32DeviceInfo? {
        if (!isHostSupported) {
            _snapshot.value = _snapshot.value.copy(
                usbHostSupported = false,
                detectedDevice = null,
                lastResult = UsbEsp32DiagnosticResult(
                    outcome = UsbEsp32DiagnosticOutcome.NO_USB_HOST_SUPPORT,
                    detail = "Este dispositivo Android no reporta soporte USB Host."
                )
            )
            return null
        }

        val info = findMatchingCh343DeviceInfo()
        val msg = if (info != null) {
            "CH343 detectado en ${info.deviceName} (CDC-ACM=${info.isCdcAcmCompatible}, permiso=${info.hasPermission})."
        } else {
            "No se detectó ningún CH343 (VID 1A86 / PID 55D3). Verifica cable OTG y que OTG esté activo en ajustes de Xiaomi."
        }

        _snapshot.value = _snapshot.value.copy(
            usbHostSupported = true,
            detectedDevice = info,
            lastEventMessage = msg
        )
        return info
    }

    fun requestPermissionForDetectedDevice(): Boolean {
        val mgr = usbManager ?: return false
        val device = findMatchingRawDevice() ?: run {
            refreshDetectedDevice()
            return false
        }
        if (mgr.hasPermission(device)) {
            refreshDetectedDevice()
            return true
        }

        // Android 14 (targetSdk 34) requires explicit Intent when using PendingIntent.FLAG_MUTABLE.
        val permissionIntent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_PERMISSION,
            permissionIntent,
            flags
        )
        mgr.requestPermission(device, pendingIntent)
        _snapshot.value = _snapshot.value.copy(
            lastEventMessage = "Solicitando permiso USB del sistema para ${device.deviceName}..."
        )
        return true
    }

    suspend fun runReadOnlyDiagnostic(
        options: UsbEsp32DiagnosticOptions = UsbEsp32DiagnosticOptions()
    ): UsbEsp32DiagnosticResult {
        if (!isHostSupported) {
            val res = UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.NO_USB_HOST_SUPPORT,
                detail = "Soporte USB Host no disponible en este dispositivo."
            )
            _snapshot.value = _snapshot.value.copy(lastResult = res)
            return res
        }

        val info = refreshDetectedDevice()
        if (info == null) {
            val res = UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.NO_DEVICE_FOUND,
                detail = "No se encontró ESP32-S3 CH343 (VID 1A86 / PID 55D3)."
            )
            _snapshot.value = _snapshot.value.copy(lastResult = res)
            return res
        }

        if (!info.hasPermission) {
            val res = UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.PERMISSION_REQUIRED,
                device = info,
                detail = "Falta permiso USB. Pulsa 'Detectar / Pedir permiso' primero."
            )
            _snapshot.value = _snapshot.value.copy(lastResult = res)
            return res
        }

        _snapshot.value = _snapshot.value.copy(
            lastResult = UsbEsp32DiagnosticResult(
                outcome = UsbEsp32DiagnosticOutcome.RUNNING,
                device = info,
                detail = "Ejecutando PING y STATUS por USB Host (115200 8N1, DTR/RTS inactivos)..."
            )
        )

        val result = withContext(Dispatchers.IO) {
            UsbEsp32DiagnosticRunner.runDiagnostic(
                device = info,
                channelFactory = this@AndroidUsbCh343Manager,
                options = options
            )
        }

        _snapshot.value = _snapshot.value.copy(
            detectedDevice = findMatchingCh343DeviceInfo(),
            lastResult = result,
            lastEventMessage = result.detail
        )
        return result
    }

    override fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel {
        val mgr = usbManager ?: throw IOException("UsbManager no disponible.")
        val rawDevice = mgr.deviceList.values.firstOrNull { it.deviceName == deviceName }
            ?: throw IOException("Dispositivo USB $deviceName no encontrado.")
        if (!mgr.hasPermission(rawDevice)) {
            throw IOException("Sin permiso USB para $deviceName.")
        }

        val connection = mgr.openDevice(rawDevice)
            ?: throw IOException("No se pudo abrir UsbDeviceConnection en $deviceName.")

        return AndroidUsbCdcAcmChannel.open(rawDevice, connection, baudRate, ioTimeoutMs)
    }

    override fun close() {
        if (receiverRegistered.compareAndSet(true, false)) {
            try {
                context.unregisterReceiver(usbReceiver)
            } catch (_: Exception) {
            }
        }
    }

    private fun findMatchingRawDevice(): UsbDevice? =
        usbManager?.deviceList?.values?.firstOrNull { isCh343(it) }

    private fun findMatchingCh343DeviceInfo(): UsbEsp32DeviceInfo? =
        findMatchingRawDevice()?.let { toDeviceInfo(it) }

    private fun isCh343(device: UsbDevice): Boolean =
        device.vendorId == UsbEsp32Protocol.CH343_VENDOR_ID &&
            device.productId == UsbEsp32Protocol.CH343_PRODUCT_ID

    private fun toDeviceInfo(device: UsbDevice): UsbEsp32DeviceInfo {
        val interfaces = ArrayList<UsbEsp32InterfaceSummary>(device.interfaceCount)
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            var hasBulkIn = false
            var hasBulkOut = false
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) hasBulkIn = true
                    if (ep.direction == UsbConstants.USB_DIR_OUT) hasBulkOut = true
                }
            }
            interfaces.add(
                UsbEsp32InterfaceSummary(
                    interfaceId = iface.id,
                    interfaceClass = iface.interfaceClass,
                    interfaceSubclass = iface.interfaceSubclass,
                    interfaceProtocol = iface.interfaceProtocol,
                    hasBulkIn = hasBulkIn,
                    hasBulkOut = hasBulkOut
                )
            )
        }
        return UsbEsp32DeviceInfo(
            deviceName = device.deviceName,
            vendorId = device.vendorId,
            productId = device.productId,
            productName = device.productName,
            hasPermission = usbManager?.hasPermission(device) == true,
            interfaces = interfaces
        )
    }

    @Suppress("DEPRECATION")
    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }
}

/**
 * Minimal control-transfer transport abstraction for deterministic JVM unit testing of
 * USB CDC-ACM initialization requests (GET_LINE_CODING, SET_CONTROL_LINE_STATE, SET_LINE_CODING).
 */
fun interface UsbControlTransferTransport {
    fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray?,
        length: Int,
        timeoutMs: Int
    ): Int
}

data class CdcAcmInitReport(
    val succeeded: Boolean,
    val controlIndex: Int,
    val getLineCodingRc: Int,
    val initialLineCoding: CdcLineCoding?,
    val setControlLineStateRc: Int,
    val setLineCodingFirstRc: Int,
    val setLineCodingRetryRc: Int?,
    val descriptorInfo: UsbCdcDescriptorInfo
) {
    val dtrRtsDeasserted: Boolean
        get() = setControlLineStateRc >= 0

    fun formatDiagnostic(): String {
        val initCoding = initialLineCoding?.formatShort() ?: "n/a"
        val retryPart = setLineCodingRetryRc?.let { ",retry=$it" } ?: ""
        return "if#$controlIndex [${descriptorInfo.formatSummary()}] " +
            "GET_LC=$getLineCodingRc($initCoding), " +
            "SET_CTRL(DTR=0,RTS=0)=$setControlLineStateRc, " +
            "SET_LC(115200/8N1)=$setLineCodingFirstRc$retryPart"
    }
}

/**
 * Spec-compliant USB CDC-ACM (PSTN 1.2) initialization sequence (Phase D.5.3.1.1):
 * 1. Resolves target control interface index from CDC Union functional descriptor when present.
 * 2. Probes GET_LINE_CODING (0xA1 / 0x21) to inspect current UART configuration and verify EP0 class requests.
 * 3. Sends SET_CONTROL_LINE_STATE (0x21 / 0x22, wValue=0x0000) to explicitly keep DTR=0 and RTS=0.
 * 4. Sends SET_LINE_CODING (0x21 / 0x20, wValue=0, 7-byte 115200 8N1) with 5000ms timeout and one bounded retry.
 * Never asserts DTR/RTS and never invents undocumented vendor-specific requests.
 */
object CdcAcmInitCoordinator {
    fun resolveControlInterfaceIndex(
        claimedInterfaceIds: Set<Int>,
        commInterfaceId: Int?,
        dataInterfaceId: Int,
        descriptorInfo: UsbCdcDescriptorInfo
    ): Int {
        val unionCtrl = descriptorInfo.unionControlInterface
        if (unionCtrl != null && claimedInterfaceIds.contains(unionCtrl)) {
            return unionCtrl
        }
        return commInterfaceId ?: dataInterfaceId
    }

    fun initialize(
        transport: UsbControlTransferTransport,
        controlIndex: Int,
        baudRate: Int,
        descriptorInfo: UsbCdcDescriptorInfo,
        timeoutMs: Int = UsbEsp32Protocol.CDC_CONTROL_TIMEOUT_MS,
        sleepMs: (Long) -> Unit = { Thread.sleep(it) }
    ): CdcAcmInitReport {
        val effectiveTimeout = timeoutMs.coerceIn(500, 5000)

        // 1. Probe GET_LINE_CODING (0xA1 / 0x21) — read-only check of current line coding
        val currentBuf = ByteArray(7)
        val getLcRc = transport.controlTransfer(
            UsbEsp32Protocol.CDC_REQ_TYPE_INTERFACE_TO_HOST,
            UsbEsp32Protocol.CDC_GET_LINE_CODING,
            0,
            controlIndex,
            currentBuf,
            currentBuf.size,
            effectiveTimeout
        )
        val initialCoding = if (getLcRc >= 7) UsbEsp32Protocol.decodeCdcAcmLineCoding(currentBuf) else null

        // 2. Explicitly de-assert DTR=0 and RTS=0 (0x21 / 0x22, wValue=0x0000) before SET_LINE_CODING
        val setCtrlRc = transport.controlTransfer(
            UsbEsp32Protocol.CDC_REQ_TYPE_HOST_TO_INTERFACE,
            UsbEsp32Protocol.CDC_SET_CONTROL_LINE_STATE,
            UsbEsp32Protocol.CDC_CONTROL_LINE_DTR_RTS_OFF,
            controlIndex,
            null,
            0,
            effectiveTimeout
        )

        // 3. Configure 115200 8N1 via SET_LINE_CODING (0x21 / 0x20, 7-byte payload)
        val lineCoding = UsbEsp32Protocol.buildCdcAcmLineCoding(baudRate = baudRate)
        val firstSetRc = transport.controlTransfer(
            UsbEsp32Protocol.CDC_REQ_TYPE_HOST_TO_INTERFACE,
            UsbEsp32Protocol.CDC_SET_LINE_CODING,
            0,
            controlIndex,
            lineCoding,
            lineCoding.size,
            effectiveTimeout
        )

        var retrySetRc: Int? = null
        var succeeded = firstSetRc >= 0
        if (!succeeded) {
            // Bounded single retry after brief settle pause (handles transient EP0 stall after kernel cdc_acm detach)
            try {
                sleepMs(50L)
            } catch (_: InterruptedException) {
            }
            val retryRc = transport.controlTransfer(
                UsbEsp32Protocol.CDC_REQ_TYPE_HOST_TO_INTERFACE,
                UsbEsp32Protocol.CDC_SET_LINE_CODING,
                0,
                controlIndex,
                lineCoding,
                lineCoding.size,
                effectiveTimeout
            )
            retrySetRc = retryRc
            succeeded = retryRc >= 0
        }

        return CdcAcmInitReport(
            succeeded = succeeded,
            controlIndex = controlIndex,
            getLineCodingRc = getLcRc,
            initialLineCoding = initialCoding,
            setControlLineStateRc = setCtrlRc,
            setLineCodingFirstRc = firstSetRc,
            setLineCodingRetryRc = retrySetRc,
            descriptorInfo = descriptorInfo
        )
    }
}

/**
 * Direct Android USB Host CDC-ACM serial channel for WCH CH343 (115200 8N1, DTR=0, RTS=0).
 */
private class AndroidUsbCdcAcmChannel(
    override val deviceName: String,
    private val connection: UsbDeviceConnection,
    private val claimedInterfaces: List<UsbInterface>,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    override val dtrRtsDeasserted: Boolean
) : UsbEsp32SerialChannel {

    private val closed = AtomicBoolean(false)
    private val rxQueue = ArrayDeque<Byte>()

    companion object {
        fun open(
            device: UsbDevice,
            connection: UsbDeviceConnection,
            baudRate: Int,
            ioTimeoutMs: Int
        ): AndroidUsbCdcAcmChannel {
            var controlIface: UsbInterface? = null
            var dataIface: UsbInterface? = null
            var bulkInEp: UsbEndpoint? = null
            var bulkOutEp: UsbEndpoint? = null

            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_COMM && controlIface == null) {
                    controlIface = iface
                }
                var epIn: UsbEndpoint? = null
                var epOut: UsbEndpoint? = null
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep
                        if (ep.direction == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep
                    }
                }
                if (epIn != null && epOut != null) {
                    // Prefer standard CDC Data interface (0x0A), fallback to first bulk pair
                    if (dataIface == null || iface.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) {
                        dataIface = iface
                        bulkInEp = epIn
                        bulkOutEp = epOut
                    }
                }
            }

            if (dataIface == null || bulkInEp == null || bulkOutEp == null) {
                connection.close()
                throw IOException("No se encontraron endpoints Bulk IN/OUT compatibles en ${device.deviceName}.")
            }

            val claimed = ArrayList<UsbInterface>(2)
            try {
                if (controlIface != null && controlIface.id != dataIface.id) {
                    if (!connection.claimInterface(controlIface, true)) {
                        throw IOException("No se pudo reclamar la interfaz de control CDC-ACM #${controlIface.id}.")
                    }
                    claimed.add(controlIface)
                }
                if (!connection.claimInterface(dataIface, true)) {
                    throw IOException("No se pudo reclamar la interfaz de datos USB #${dataIface.id}.")
                }
                claimed.add(dataIface)

                // Brief settle pause after detaching Android's kernel cdc_acm driver via claimInterface(..., true)
                try {
                    Thread.sleep(50L)
                } catch (_: InterruptedException) {
                }

                val rawDescriptors = try {
                    connection.rawDescriptors
                } catch (_: Exception) {
                    null
                }
                val descInfo = UsbEsp32Protocol.parseCdcAcmDescriptors(rawDescriptors)
                val claimedIds = claimed.map { it.id }.toSet()
                val controlIndex = CdcAcmInitCoordinator.resolveControlInterfaceIndex(
                    claimedInterfaceIds = claimedIds,
                    commInterfaceId = controlIface?.id,
                    dataInterfaceId = dataIface.id,
                    descriptorInfo = descInfo
                )

                val initReport = CdcAcmInitCoordinator.initialize(
                    transport = UsbControlTransferTransport { reqType, req, value, index, buf, len, timeout ->
                        connection.controlTransfer(reqType, req, value, index, buf, len, timeout)
                    },
                    controlIndex = controlIndex,
                    baudRate = baudRate,
                    descriptorInfo = descInfo,
                    timeoutMs = UsbEsp32Protocol.CDC_CONTROL_TIMEOUT_MS
                )

                if (!initReport.succeeded) {
                    throw IOException(
                        "Fallo CDC-ACM SET_LINE_CODING ($baudRate 8N1): ${initReport.formatDiagnostic()}"
                    )
                }

                val dtrRtsOff = initReport.dtrRtsDeasserted

                // Drain any stale RX bytes briefly (bounded to 4 chunks * 20ms)
                val drainBuf = ByteArray(bulkInEp.maxPacketSize.coerceIn(64, 512))
                for (i in 0 until 4) {
                    val n = connection.bulkTransfer(bulkInEp, drainBuf, drainBuf.size, 20)
                    if (n <= 0) break
                }

                return AndroidUsbCdcAcmChannel(
                    deviceName = device.deviceName,
                    connection = connection,
                    claimedInterfaces = claimed,
                    bulkIn = bulkInEp,
                    bulkOut = bulkOutEp,
                    dtrRtsDeasserted = dtrRtsOff
                )
            } catch (e: Exception) {
                for (iface in claimed) {
                    try {
                        connection.releaseInterface(iface)
                    } catch (_: Exception) {
                    }
                }
                try {
                    connection.close()
                } catch (_: Exception) {
                }
                throw e
            }
        }
    }

    override fun writeLine(line: String, timeoutMs: Int) {
        if (closed.get()) throw IOException("Canal USB cerrado.")
        val payload = (line.trimEnd('\r', '\n') + "\n").toByteArray(StandardCharsets.US_ASCII)
        val written = connection.bulkTransfer(bulkOut, payload, payload.size, timeoutMs.coerceIn(50, 5000))
        if (written != payload.size) {
            throw IOException("Error de escritura USB bulkTransfer (escritos=$written/${payload.size}).")
        }
    }

    override fun readLine(timeoutMs: Int, shouldCancel: () -> Boolean): String? {
        if (closed.get()) throw IOException("Canal USB cerrado.")
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(50)
        val lineBytes = ByteArray(UsbEsp32Protocol.MAX_LINE_BYTES)
        var count = 0
        val rxChunk = ByteArray(bulkIn.maxPacketSize.coerceIn(64, 512))

        while (System.currentTimeMillis() < deadline) {
            if (shouldCancel() || closed.get()) return null

            while (rxQueue.isNotEmpty()) {
                val b = rxQueue.removeFirst()
                if (b == '\r'.code.toByte()) continue
                if (b == '\n'.code.toByte()) {
                    if (count == 0) continue
                    return String(lineBytes, 0, count, StandardCharsets.US_ASCII)
                }
                if (count < lineBytes.size) {
                    lineBytes[count++] = b
                } else {
                    return String(lineBytes, 0, count, StandardCharsets.US_ASCII)
                }
            }

            val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1)
            val sliceTimeout = remaining.coerceAtMost(100)
            val n = connection.bulkTransfer(bulkIn, rxChunk, rxChunk.size, sliceTimeout)
            if (n > 0) {
                for (i in 0 until n) {
                    rxQueue.addLast(rxChunk[i])
                }
            }
        }

        return if (count > 0) String(lineBytes, 0, count, StandardCharsets.US_ASCII) else null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        for (iface in claimedInterfaces) {
            try {
                connection.releaseInterface(iface)
            } catch (_: Exception) {
            }
        }
        try {
            connection.close()
        } catch (_: Exception) {
        }
    }
}
