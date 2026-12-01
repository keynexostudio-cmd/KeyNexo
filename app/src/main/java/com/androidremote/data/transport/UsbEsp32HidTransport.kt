package com.androidremote.data.transport

import com.androidremote.data.usb.AndroidUsbCh343Manager
import com.androidremote.data.usb.Esp32StatusSnapshot
import com.androidremote.data.usb.StatusParseResult
import com.androidremote.data.usb.UsbEsp32DeviceInfo
import com.androidremote.data.usb.UsbEsp32Protocol
import com.androidremote.data.usb.UsbEsp32SerialChannel
import com.androidremote.data.usb.UsbEsp32SerialChannelFactory
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Pure UART command serializer and movement/scroll fragmenter matching the verified
 * ESP32-S3 firmware parser in `Experimental/ESP32-S3/AndroidRemote-D5.2.1-HID/main/uart_protocol.c`.
 */
object UsbEsp32UartCommands {
    const val MAX_HID_STEP: Int = 127

    fun mouseMove(dx: Int, dy: Int): String {
        val cx = dx.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
        val cy = dy.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
        return "MOUSE_MOVE|$cx|$cy"
    }

    fun mouseButton(button: MouseButton, down: Boolean): String {
        val code = when (button) {
            MouseButton.LEFT -> "L"
            MouseButton.RIGHT -> "R"
            MouseButton.MIDDLE -> "M"
        }
        return if (down) "MOUSE_BUTTON_DOWN|$code" else "MOUSE_BUTTON_UP|$code"
    }

    fun mouseWheel(delta: Int): String {
        val clamped = delta.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
        return "MOUSE_WHEEL|$clamped"
    }

    fun modifierState(hidModifierMask: Int): String {
        val clamped = hidModifierMask and 0xFF
        return "MODIFIER_STATE|$clamped"
    }

    fun keyDown(usageId: Int): String = "KEY_DOWN|$usageId"

    fun keyUp(usageId: Int): String = "KEY_UP|$usageId"

    fun releaseAll(): String = "RELEASE_ALL"

    /**
     * Fragments an arbitrary relative displacement into signed 8-bit HID steps [-127, +127]
     * while conserving the exact sum (dx, dy).
     */
    fun fragmentMove(dx: Int, dy: Int): List<Pair<Int, Int>> {
        if (dx == 0 && dy == 0) return emptyList()
        val out = ArrayList<Pair<Int, Int>>()
        var remX = dx
        var remY = dy
        while (remX != 0 || remY != 0) {
            val sx = remX.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
            val sy = remY.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
            out.add(sx to sy)
            remX -= sx
            remY -= sy
        }
        return out
    }

    fun fragmentWheel(notches: Int): List<Int> {
        if (notches == 0) return emptyList()
        val out = ArrayList<Int>()
        var rem = notches
        while (rem != 0) {
            val step = rem.coerceIn(-MAX_HID_STEP, MAX_HID_STEP)
            out.add(step)
            rem -= step
        }
        return out
    }
}

/**
 * Abstraction for CH343 device lookup, permission requests, and serial channel opening,
 * enabling 100% deterministic JVM unit tests without physical USB hardware.
 */
interface UsbEsp32HostBridge : UsbEsp32SerialChannelFactory {
    val isUsbHostSupported: Boolean
    fun findCh343Device(): UsbEsp32DeviceInfo?
    fun requestPermission(): Boolean
    fun startListening()
    fun stopListening()
}

class AndroidUsbEsp32HostBridge(
    private val manager: AndroidUsbCh343Manager
) : UsbEsp32HostBridge {
    override val isUsbHostSupported: Boolean
        get() = manager.snapshot.value.usbHostSupported

    override fun findCh343Device(): UsbEsp32DeviceInfo? = manager.refreshDetectedDevice()

    override fun requestPermission(): Boolean = manager.requestPermissionForDetectedDevice()

    override fun startListening() = manager.startListening()

    override fun stopListening() = manager.close()

    override fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel =
        manager.open(deviceName, baudRate, ioTimeoutMs)
}

data class UsbEsp32TransportStats(
    val deviceName: String? = null,
    val firmwareVersion: String? = null,
    val isHidMountedOnHost: Boolean = false,
    val dtrRtsDeasserted: Boolean = false,
    val lastPingRttMs: Long? = null,
    val lastStatusRttMs: Long? = null,
    val uartAcknowledgedCommands: Long = 0L,
    val queueOverflowDrops: Long = 0L,
    val heldMouseButtonsCount: Int = 0,
    val heldHidModifierMask: Int = 0,
    val lastError: String? = null
)

/**
 * Direct Android USB Host -> CH343 -> ESP32-S3 -> Native USB HID transport (Phase D.5.3.3).
 *
 * Guarantees:
 * - Zero dependency on AndroidRemote Windows Receiver; never silently falls back to Wi-Fi/USB tethering/BT.
 * - Reuses the validated D.5.3.1.1 CDC-ACM driver (115200 8N1, DTR=0, RTS=0).
 * - Non-blocking O(1) movement coalescing with bounded accumulator and exact [-127, +127] fragmentation.
 * - Bounded FIFO critical queue preserving exact ordering of mouse buttons, modifiers, and keystrokes.
 * - Preserves persistent mouse-button locks and latched modifiers across screen/background transitions;
 *   only releases on explicit disconnect, channel switch, or physical USB detach.
 * - Never assumes UART `OK|...` guarantees USB HID endpoint delivery when `!tud_hid_ready()`.
 */
class UsbEsp32HidTransport(
    private val hostBridge: UsbEsp32HostBridge,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ioTimeoutMs: Int = DEFAULT_IO_TIMEOUT_MS,
    private val maxCriticalQueueSize: Int = DEFAULT_MAX_CRITICAL_QUEUE_SIZE,
    private val maxPendingMoveMagnitude: Int = DEFAULT_MAX_PENDING_MOVE_MAGNITUDE,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : RemoteTransport {

    companion object {
        const val DEFAULT_IO_TIMEOUT_MS: Int = 500
        const val DEFAULT_MAX_CRITICAL_QUEUE_SIZE: Int = 256
        const val DEFAULT_MAX_PENDING_MOVE_MAGNITUDE: Int = 4096
        private const val WHEEL_UNITS_PER_NOTCH: Int = 120
        private const val TOUCH_WHEEL_UNITS_PER_NOTCH: Int = 120
        private const val MAX_BOOT_NOISE_LINES: Int = 8
    }

    private data class QueuedCommand(
        val generation: Long,
        val line: String,
        val expectedReplyPrefix: String,
        val isReleaseTransition: Boolean = false,
        val isPing: Boolean = false,
        val isStatus: Boolean = false
    )

    private val stateLock = Any()
    private val generationCounter = AtomicLong(0L)
    private val pongCounter = AtomicInteger(0)
    private val uartAckCounter = AtomicLong(0L)
    private val overflowDropCounter = AtomicLong(0L)

    @Volatile
    var keyboardLayout: HidKeyboardLayout = HidKeyboardLayout.DEFAULT

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pingState = MutableStateFlow<PingState>(PingState.Idle)
    override val pingState: StateFlow<PingState> = _pingState.asStateFlow()

    private val _remoteInputStatus = MutableStateFlow(RemoteInputStatus.NORMAL)
    override val remoteInputStatus: StateFlow<RemoteInputStatus> = _remoteInputStatus.asStateFlow()

    private val _lastDisconnectWasManual = MutableStateFlow(false)
    override val lastDisconnectWasManual: StateFlow<Boolean> = _lastDisconnectWasManual.asStateFlow()

    private val _stats = MutableStateFlow(UsbEsp32TransportStats())
    val stats: StateFlow<UsbEsp32TransportStats> = _stats.asStateFlow()

    // Bounded coalesced accumulators (O(1) memory, never unbounded queues)
    private var pendingMoveX: Int = 0
    private var pendingMoveY: Int = 0
    private var scrollWheelAccumulator: Int = 0
    private var touchScrollAccumulator: Int = 0

    // Bounded FIFO critical queue (buttons, modifiers, keys, explicit PING/STATUS)
    private val criticalQueue = ArrayDeque<QueuedCommand>()

    // Persistent active session input state (preserved across screen/background changes)
    private val heldMouseButtons = mutableSetOf<MouseButton>()
    private var heldHidModifierMask: Int = 0
    private var lastSentHidModifierMask: Int = 0

    private var activeGeneration: Long = 0L
    private var activeChannel: UsbEsp32SerialChannel? = null
    private var workerJob: Job? = null
    private var workSignal = Channel<Unit>(Channel.CONFLATED)

    fun refreshDeviceInfo(): UsbEsp32DeviceInfo? {
        hostBridge.startListening()
        return hostBridge.findCh343Device()
    }

    fun requestUsbPermission(): Boolean {
        hostBridge.startListening()
        return hostBridge.requestPermission()
    }

    override fun connect(
        host: String,
        port: Int,
        autoReconnect: Boolean,
        expectedReceiverId: String?,
        maxInitialAttempts: Int,
        connectTimeoutMs: Int,
        pinnedServerSpkiSha256: String?
    ) {
        hostBridge.startListening()
        if (!hostBridge.isUsbHostSupported) {
            val msg = "Este dispositivo Android no soporta USB Host (OTG)."
            _connectionState.value = ConnectionState.Error(message = msg)
            _stats.value = _stats.value.copy(lastError = msg)
            return
        }

        val device = hostBridge.findCh343Device()
        if (device == null) {
            val msg = "No se detectó ningún ESP32-S3 CH343 (VID 1A86 / PID 55D3). Conecta el puerto derecho por OTG."
            _connectionState.value = ConnectionState.Error(message = msg)
            _stats.value = _stats.value.copy(deviceName = null, lastError = msg)
            return
        }

        if (!device.hasPermission) {
            hostBridge.requestPermission()
            val msg = "Permiso USB requerido para ${device.deviceName}. Acepta el diálogo del sistema y vuelve a conectar."
            _connectionState.value = ConnectionState.Error(message = msg)
            _stats.value = _stats.value.copy(deviceName = device.deviceName, lastError = msg)
            return
        }

        // Tear down any previous session cleanly before starting a fresh generation
        val gen: Long
        synchronized(stateLock) {
            if (_connectionState.value is ConnectionState.Connected && activeChannel != null) {
                return
            }
            workerJob?.cancel()
            workerJob = null
            closeChannelQuietlyLocked()
            clearAllPendingQueuesLocked()
            resetHeldInputStateLocked()
            gen = generationCounter.incrementAndGet()
            activeGeneration = gen
            workSignal = Channel(Channel.CONFLATED)
            _lastDisconnectWasManual.value = false
            _connectionState.value = ConnectionState.Connecting(
                channel = ConnectionChannel.USB_ESP32_HID,
                target = device.deviceName,
                attempt = 1
            )
            _pingState.value = PingState.Idle
        }

        val signalForSession = workSignal
        workerJob = scope.launch(ioDispatcher) {
            runSessionLoop(gen, device, signalForSession)
        }
    }

    override fun disconnect(isUserInitiated: Boolean) {
        val channelToRelease: UsbEsp32SerialChannel?
        val jobToCancel: Job?
        val hadHeldInputs: Boolean

        synchronized(stateLock) {
            _lastDisconnectWasManual.value = isUserInitiated
            activeGeneration = generationCounter.incrementAndGet()
            jobToCancel = workerJob
            workerJob = null
            channelToRelease = activeChannel
            activeChannel = null
            hadHeldInputs = heldMouseButtons.isNotEmpty() || heldHidModifierMask != 0 || lastSentHidModifierMask != 0
            clearAllPendingQueuesLocked()
            resetHeldInputStateLocked()
            _connectionState.value = ConnectionState.Disconnected
            _pingState.value = PingState.Idle
            _remoteInputStatus.value = RemoteInputStatus.NORMAL
            updateStatsLocked(deviceName = _stats.value.deviceName, lastError = null)
        }

        jobToCancel?.cancel()
        if (channelToRelease != null) {
            scope.launch(ioDispatcher) {
                try {
                    jobToCancel?.join()
                } catch (_: Exception) {
                }
                if (hadHeldInputs && isUserInitiated) {
                    try {
                        channelToRelease.writeLine(UsbEsp32UartCommands.releaseAll(), 250)
                        channelToRelease.readLine(250)
                    } catch (_: Exception) {
                    }
                }
                try {
                    channelToRelease.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun onUsbDeviceDetached(detachedDeviceName: String?) {
        val shouldDisconnect = synchronized(stateLock) {
            val current = _stats.value.deviceName
            activeChannel != null && (detachedDeviceName == null || current == null || current == detachedDeviceName)
        }
        if (shouldDisconnect) {
            handleUnexpectedFailure("Dispositivo USB CH343 desconectado físicamente.")
        }
    }

    override fun sendPing() {
        val gen = synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) {
                _pingState.value = PingState.Failed("ESP32-S3 no conectado.")
                return
            }
            _pingState.value = PingState.Sending
            val g = activeGeneration
            enqueueCriticalLocked(
                QueuedCommand(
                    generation = g,
                    line = UsbEsp32Protocol.PING_COMMAND,
                    expectedReplyPrefix = UsbEsp32Protocol.EXPECTED_PONG,
                    isPing = true
                )
            )
            g
        }
        if (gen > 0L) signalWorker()
    }

    fun requestStatusRefresh() {
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            enqueueCriticalLocked(
                QueuedCommand(
                    generation = activeGeneration,
                    line = UsbEsp32Protocol.STATUS_COMMAND,
                    expectedReplyPrefix = "STATUS|",
                    isStatus = true
                )
            )
        }
        signalWorker()
    }

    override fun sendPointerDelta(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            pendingMoveX = (pendingMoveX + dx).coerceIn(-maxPendingMoveMagnitude, maxPendingMoveMagnitude)
            pendingMoveY = (pendingMoveY + dy).coerceIn(-maxPendingMoveMagnitude, maxPendingMoveMagnitude)
        }
        signalWorker()
    }

    override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            val gen = activeGeneration
            // Preserve exact spatial ordering: seal pending movement into FIFO before button transition.
            flushPendingMoveIntoCriticalQueueLocked(gen)

            when (action) {
                MouseButtonAction.DOWN -> {
                    if (heldMouseButtons.add(button)) {
                        val enqueued = enqueueCriticalLocked(
                            QueuedCommand(
                                generation = gen,
                                line = UsbEsp32UartCommands.mouseButton(button, down = true),
                                expectedReplyPrefix = "OK|MOUSE_BUTTON_DOWN"
                            )
                        )
                        if (!enqueued) {
                            heldMouseButtons.remove(button)
                        }
                    }
                }
                MouseButtonAction.UP -> {
                    heldMouseButtons.remove(button)
                    enqueueCriticalLocked(
                        QueuedCommand(
                            generation = gen,
                            line = UsbEsp32UartCommands.mouseButton(button, down = false),
                            expectedReplyPrefix = "OK|MOUSE_BUTTON_UP",
                            isReleaseTransition = true
                        )
                    )
                }
                MouseButtonAction.CLICK -> {
                    val downOk = enqueueCriticalLocked(
                        QueuedCommand(
                            generation = gen,
                            line = UsbEsp32UartCommands.mouseButton(button, down = true),
                            expectedReplyPrefix = "OK|MOUSE_BUTTON_DOWN"
                        )
                    )
                    if (downOk) {
                        enqueueCriticalLocked(
                            QueuedCommand(
                                generation = gen,
                                line = UsbEsp32UartCommands.mouseButton(button, down = false),
                                expectedReplyPrefix = "OK|MOUSE_BUTTON_UP",
                                isReleaseTransition = true
                            )
                        )
                    }
                }
            }
            updateStatsLocked()
        }
        signalWorker()
    }

    override fun sendVerticalScroll(
        wheelDelta: Int,
        isIntentionalTap: Boolean,
        isTouchScroll: Boolean
    ) {
        if (wheelDelta == 0) return
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            if (isIntentionalTap) {
                // Discrete intentional tap guarantees at least 1 perceptible notch.
                val notches = if (abs(wheelDelta) >= WHEEL_UNITS_PER_NOTCH) {
                    wheelDelta / WHEEL_UNITS_PER_NOTCH
                } else {
                    if (wheelDelta > 0) 1 else -1
                }
                for (step in UsbEsp32UartCommands.fragmentWheel(notches)) {
                    enqueueCriticalLocked(
                        QueuedCommand(
                            generation = activeGeneration,
                            line = UsbEsp32UartCommands.mouseWheel(step),
                            expectedReplyPrefix = "OK|MOUSE_WHEEL"
                        )
                    )
                }
            } else if (isTouchScroll) {
                if ((touchScrollAccumulator > 0 && wheelDelta < 0) || (touchScrollAccumulator < 0 && wheelDelta > 0)) {
                    touchScrollAccumulator = 0
                }
                touchScrollAccumulator = (touchScrollAccumulator + wheelDelta).coerceIn(-12000, 12000)
            } else {
                if ((scrollWheelAccumulator > 0 && wheelDelta < 0) || (scrollWheelAccumulator < 0 && wheelDelta > 0)) {
                    scrollWheelAccumulator = 0
                }
                scrollWheelAccumulator = (scrollWheelAccumulator + wheelDelta).coerceIn(-12000, 12000)
            }
        }
        signalWorker()
    }

    override fun discardPendingScrollBatch() {
        synchronized(stateLock) {
            scrollWheelAccumulator = 0
            touchScrollAccumulator = 0
        }
    }

    override fun setHeldModifiers(modifierMask: Int) {
        val hidMask = HidKeyboardLayoutMapper.toHidModifierMask(modifierMask)
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            if (heldHidModifierMask == hidMask && lastSentHidModifierMask == hidMask) return
            heldHidModifierMask = hidMask
            lastSentHidModifierMask = hidMask
            enqueueCriticalLocked(
                QueuedCommand(
                    generation = activeGeneration,
                    line = UsbEsp32UartCommands.modifierState(hidMask),
                    expectedReplyPrefix = "OK|MOD|",
                    isReleaseTransition = (hidMask == 0)
                )
            )
            updateStatsLocked()
        }
        signalWorker()
    }

    override fun sendProductivityAction(action: ProductivityAction) {
        val stroke = HidKeyboardLayoutMapper.mapProductivityAction(action)
        enqueueKeyStrokes(listOf(stroke))
    }

    override fun sendVirtualKey(keyCode: String, modifierMask: Int) {
        val strokes = HidKeyboardLayoutMapper.mapVirtualKey(keyCode, modifierMask)
        if (strokes.isEmpty()) return
        enqueueKeyStrokes(strokes)
    }

    override fun sendUnicodeText(text: String) {
        if (text.isEmpty()) return
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText(text, keyboardLayout)
        if (strokes.isEmpty()) return
        enqueueKeyStrokes(strokes)
    }

    private fun enqueueKeyStrokes(strokes: List<com.androidremote.domain.hid.HidKeyStroke>) {
        synchronized(stateLock) {
            if (_connectionState.value !is ConnectionState.Connected || activeChannel == null) return
            val gen = activeGeneration
            for (stroke in strokes) {
                if (stroke.usageId !in 0x04..0xE7) continue
                val effectiveMod = (heldHidModifierMask or stroke.modifierMask) and 0xFF
                if (effectiveMod != lastSentHidModifierMask) {
                    val modOk = enqueueCriticalLocked(
                        QueuedCommand(
                            generation = gen,
                            line = UsbEsp32UartCommands.modifierState(effectiveMod),
                            expectedReplyPrefix = "OK|MOD|"
                        )
                    )
                    if (!modOk) break
                    lastSentHidModifierMask = effectiveMod
                }

                val downOk = enqueueCriticalLocked(
                    QueuedCommand(
                        generation = gen,
                        line = UsbEsp32UartCommands.keyDown(stroke.usageId),
                        expectedReplyPrefix = "OK|KEY_DOWN|"
                    )
                )
                if (!downOk) break

                enqueueCriticalLocked(
                    QueuedCommand(
                        generation = gen,
                        line = UsbEsp32UartCommands.keyUp(stroke.usageId),
                        expectedReplyPrefix = "OK|KEY_UP|",
                        isReleaseTransition = true
                    )
                )
            }

            // Restore intentionally latched modifier mask after stroke sequence!
            if (lastSentHidModifierMask != heldHidModifierMask) {
                enqueueCriticalLocked(
                    QueuedCommand(
                        generation = gen,
                        line = UsbEsp32UartCommands.modifierState(heldHidModifierMask),
                        expectedReplyPrefix = "OK|MOD|",
                        isReleaseTransition = true
                    )
                )
                lastSentHidModifierMask = heldHidModifierMask
            }
        }
        signalWorker()
    }

    private suspend fun runSessionLoop(
        gen: Long,
        device: UsbEsp32DeviceInfo,
        signal: Channel<Unit>
    ) {
        var channel: UsbEsp32SerialChannel? = null
        try {
            channel = hostBridge.open(device.deviceName, UsbEsp32Protocol.DEFAULT_BAUD_RATE, ioTimeoutMs)

            // 1. Handshake: PING -> PONG
            val pingStart = clockMs()
            channel.writeLine(UsbEsp32Protocol.PING_COMMAND, ioTimeoutMs)
            val pong = readMatchingLine(channel, ioTimeoutMs, UsbEsp32Protocol::isPongResponse)
                ?: throw IOException("ESP32-S3 no respondió PONG dentro de $ioTimeoutMs ms.")
            val pingRtt = (clockMs() - pingStart).coerceAtLeast(0L)

            // 2. Handshake: STATUS -> Esp32StatusSnapshot
            val statusStart = clockMs()
            channel.writeLine(UsbEsp32Protocol.STATUS_COMMAND, ioTimeoutMs)
            var parsedStatus: Esp32StatusSnapshot? = null
            var parseErr = "Sin respuesta STATUS dentro de $ioTimeoutMs ms."
            readMatchingLine(channel, ioTimeoutMs) { line ->
                if (!line.trimStart().startsWith("STATUS|")) {
                    false
                } else {
                    when (val res = UsbEsp32Protocol.parseStatusLine(line)) {
                        is StatusParseResult.Success -> {
                            parsedStatus = res.snapshot
                            true
                        }
                        is StatusParseResult.Failure -> {
                            parseErr = res.reason
                            true
                        }
                    }
                }
            }
            val statusRtt = (clockMs() - statusStart).coerceAtLeast(0L)
            val status = parsedStatus ?: throw IOException(parseErr)

            val activated = synchronized(stateLock) {
                if (activeGeneration != gen) {
                    false
                } else {
                    activeChannel = channel
                    val mountText = if (status.isMounted) "HID montado" else "HID no montado (solo teléfono)"
                    _connectionState.value = ConnectionState.Connected(
                        channel = ConnectionChannel.USB_ESP32_HID,
                        target = device.deviceName,
                        serverInfo = "fw=${status.firmwareVersion} | $mountText | PING=${pingRtt}ms",
                        pcName = "ESP32-S3 HID"
                    )
                    _stats.value = UsbEsp32TransportStats(
                        deviceName = device.deviceName,
                        firmwareVersion = status.firmwareVersion,
                        isHidMountedOnHost = status.isMounted,
                        dtrRtsDeasserted = channel.dtrRtsDeasserted,
                        lastPingRttMs = pingRtt,
                        lastStatusRttMs = statusRtt,
                        uartAcknowledgedCommands = uartAckCounter.get(),
                        queueOverflowDrops = overflowDropCounter.get(),
                        heldMouseButtonsCount = heldMouseButtons.size,
                        heldHidModifierMask = heldHidModifierMask,
                        lastError = null
                    )
                    true
                }
            }

            if (!activated) {
                try { channel.close() } catch (_: Exception) {}
                return
            }

            // 3. Steady-state command drain loop
            while (true) {
                val nextCmd = dequeueNextCommand(gen)
                if (nextCmd == null) {
                    signal.receive()
                    continue
                }

                val cmdStart = clockMs()
                channel.writeLine(nextCmd.line, ioTimeoutMs)

                val reply = readMatchingLine(channel, ioTimeoutMs) { line ->
                    val t = line.trim()
                    t.startsWith(nextCmd.expectedReplyPrefix) || t.startsWith("ERR|")
                } ?: throw IOException("Timeout UART esperando respuesta a '${nextCmd.line}'.")

                val rtt = (clockMs() - cmdStart).coerceAtLeast(0L)
                val trimmed = reply.trim()
                if (trimmed.startsWith("ERR|")) {
                    throw IOException("ESP32-S3 rechazó '${nextCmd.line}': $trimmed")
                }

                // Note: OK|... confirms UART parsing, NOT guaranteed TinyUSB HID delivery when !tud_hid_ready().
                uartAckCounter.incrementAndGet()

                if (nextCmd.isPing) {
                    val count = pongCounter.incrementAndGet()
                    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(clockMs()))
                    _pingState.value = PingState.PongReceived(
                        latencyMs = rtt,
                        timeFormatted = fmt,
                        totalPongs = count
                    )
                    synchronized(stateLock) {
                        _stats.value = _stats.value.copy(
                            lastPingRttMs = rtt,
                            uartAcknowledgedCommands = uartAckCounter.get()
                        )
                    }
                } else if (nextCmd.isStatus) {
                    val parsed = UsbEsp32Protocol.parseStatusLine(trimmed)
                    if (parsed is StatusParseResult.Success) {
                        val st = parsed.snapshot
                        synchronized(stateLock) {
                            if (activeGeneration == gen) {
                                val mountText = if (st.isMounted) "HID montado" else "HID no montado (solo teléfono)"
                                _connectionState.value = ConnectionState.Connected(
                                    channel = ConnectionChannel.USB_ESP32_HID,
                                    target = device.deviceName,
                                    serverInfo = "fw=${st.firmwareVersion} | $mountText",
                                    pcName = "ESP32-S3 HID"
                                )
                                _stats.value = _stats.value.copy(
                                    firmwareVersion = st.firmwareVersion,
                                    isHidMountedOnHost = st.isMounted,
                                    lastStatusRttMs = rtt,
                                    uartAcknowledgedCommands = uartAckCounter.get()
                                )
                            }
                        }
                    }
                } else {
                    synchronized(stateLock) {
                        _stats.value = _stats.value.copy(uartAcknowledgedCommands = uartAckCounter.get())
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal disconnect/shutdown cancellation.
        } catch (e: Exception) {
            handleUnexpectedFailure(e.message ?: "Error de comunicación USB con ESP32-S3.")
        } finally {
            val shouldCloseHere = synchronized(stateLock) {
                if (activeChannel === channel) {
                    activeChannel = null
                    true
                } else {
                    // Either handshake failed before activation (activeChannel == null && activeGeneration == gen),
                    // or disconnect() took ownership of sending RELEASE_ALL + closing the channel.
                    activeGeneration == gen
                }
            }
            if (shouldCloseHere) {
                try {
                    channel?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun dequeueNextCommand(expectedGeneration: Long): QueuedCommand? = synchronized(stateLock) {
        if (activeGeneration != expectedGeneration) return@synchronized null

        // 1. Critical FIFO commands first (buttons, modifiers, keys, sealed moves before buttons, PING/STATUS)
        while (criticalQueue.isNotEmpty()) {
            val head = criticalQueue.removeFirst()
            if (head.generation == expectedGeneration) return@synchronized head
        }

        // 2. Coalesced relative mouse movement (fragmented in [-127, +127])
        if (pendingMoveX != 0 || pendingMoveY != 0) {
            val stepX = pendingMoveX.coerceIn(-UsbEsp32UartCommands.MAX_HID_STEP, UsbEsp32UartCommands.MAX_HID_STEP)
            val stepY = pendingMoveY.coerceIn(-UsbEsp32UartCommands.MAX_HID_STEP, UsbEsp32UartCommands.MAX_HID_STEP)
            pendingMoveX -= stepX
            pendingMoveY -= stepY
            return@synchronized QueuedCommand(
                generation = expectedGeneration,
                line = UsbEsp32UartCommands.mouseMove(stepX, stepY),
                expectedReplyPrefix = "OK|MOUSE_MOVE"
            )
        }

        // 3. Coalesced vertical scroll wheel notches
        val scrollNotch = extractWheelNotchLocked()
        if (scrollNotch != 0) {
            return@synchronized QueuedCommand(
                generation = expectedGeneration,
                line = UsbEsp32UartCommands.mouseWheel(scrollNotch),
                expectedReplyPrefix = "OK|MOUSE_WHEEL"
            )
        }

        null
    }

    private fun extractWheelNotchLocked(): Int {
        if (abs(scrollWheelAccumulator) >= WHEEL_UNITS_PER_NOTCH) {
            val notches = (scrollWheelAccumulator / WHEEL_UNITS_PER_NOTCH)
                .coerceIn(-UsbEsp32UartCommands.MAX_HID_STEP, UsbEsp32UartCommands.MAX_HID_STEP)
            scrollWheelAccumulator -= notches * WHEEL_UNITS_PER_NOTCH
            return notches
        }
        if (abs(touchScrollAccumulator) >= TOUCH_WHEEL_UNITS_PER_NOTCH) {
            val notches = (touchScrollAccumulator / TOUCH_WHEEL_UNITS_PER_NOTCH)
                .coerceIn(-UsbEsp32UartCommands.MAX_HID_STEP, UsbEsp32UartCommands.MAX_HID_STEP)
            touchScrollAccumulator -= notches * TOUCH_WHEEL_UNITS_PER_NOTCH
            return notches
        }
        return 0
    }

    private fun flushPendingMoveIntoCriticalQueueLocked(gen: Long) {
        if (pendingMoveX == 0 && pendingMoveY == 0) return
        val steps = UsbEsp32UartCommands.fragmentMove(pendingMoveX, pendingMoveY)
        pendingMoveX = 0
        pendingMoveY = 0
        for ((sx, sy) in steps) {
            enqueueCriticalLocked(
                QueuedCommand(
                    generation = gen,
                    line = UsbEsp32UartCommands.mouseMove(sx, sy),
                    expectedReplyPrefix = "OK|MOUSE_MOVE"
                )
            )
        }
    }

    private fun enqueueCriticalLocked(cmd: QueuedCommand): Boolean {
        if (criticalQueue.size < maxCriticalQueueSize) {
            criticalQueue.addLast(cmd)
            return true
        }

        // Explicit bounded overflow policy:
        // Never drop release transitions (UP / MODIFIER_STATE|0 / RELEASE_ALL) to avoid stuck inputs.
        if (cmd.isReleaseTransition) {
            val idxToEvict = criticalQueue.indexOfFirst { !it.isReleaseTransition }
            if (idxToEvict >= 0) {
                criticalQueue.removeAt(idxToEvict)
                overflowDropCounter.incrementAndGet()
                criticalQueue.addLast(cmd)
                updateStatsLocked()
                return true
            }
        }

        overflowDropCounter.incrementAndGet()
        updateStatsLocked()
        return false
    }

    private fun handleUnexpectedFailure(message: String) {
        val channelToClose: UsbEsp32SerialChannel?
        synchronized(stateLock) {
            activeGeneration = generationCounter.incrementAndGet()
            channelToClose = activeChannel
            activeChannel = null
            workerJob = null
            clearAllPendingQueuesLocked()
            resetHeldInputStateLocked()
            _connectionState.value = ConnectionState.Error(message = message, isRetrying = false)
            if (_pingState.value is PingState.Sending) {
                _pingState.value = PingState.Failed(message)
            }
            updateStatsLocked(lastError = message)
        }
        try {
            channelToClose?.close()
        } catch (_: Exception) {
        }
    }

    private fun readMatchingLine(
        channel: UsbEsp32SerialChannel,
        timeoutMs: Int,
        predicate: (String) -> Boolean
    ): String? {
        for (i in 0 until MAX_BOOT_NOISE_LINES) {
            val line = channel.readLine(timeoutMs) ?: return null
            if (predicate(line)) return line
        }
        return null
    }

    private fun signalWorker() {
        workSignal.trySend(Unit)
    }

    private fun clearAllPendingQueuesLocked() {
        pendingMoveX = 0
        pendingMoveY = 0
        scrollWheelAccumulator = 0
        touchScrollAccumulator = 0
        criticalQueue.clear()
    }

    private fun resetHeldInputStateLocked() {
        heldMouseButtons.clear()
        heldHidModifierMask = 0
        lastSentHidModifierMask = 0
    }

    private fun closeChannelQuietlyLocked() {
        val ch = activeChannel
        activeChannel = null
        try {
            ch?.close()
        } catch (_: Exception) {
        }
    }

    private fun updateStatsLocked(
        deviceName: String? = _stats.value.deviceName,
        lastError: String? = _stats.value.lastError
    ) {
        _stats.value = _stats.value.copy(
            deviceName = deviceName,
            uartAcknowledgedCommands = uartAckCounter.get(),
            queueOverflowDrops = overflowDropCounter.get(),
            heldMouseButtonsCount = heldMouseButtons.size,
            heldHidModifierMask = heldHidModifierMask,
            lastError = lastError
        )
    }
}
