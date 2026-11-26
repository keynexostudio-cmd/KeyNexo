package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BluetoothHidDiagnosticsState
import com.androidremote.domain.hid.BluetoothHidPerfTracker
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidCapabilityStatus
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidDiagnosticRow
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidReportPacket
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.MotionSpeedCategory
import com.androidremote.domain.hid.ScrollDiagnosticsSnapshot
import com.androidremote.domain.hid.ScrollPipelineTelemetry
import com.androidremote.domain.hid.SpeedBreakdownSnapshot
import com.androidremote.domain.hid.SpeedBucketedTelemetry
import com.androidremote.domain.hid.StageCDSnapshot
import com.androidremote.domain.hid.TransportSubmissionTelemetry
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Production native Bluetooth HID transport implementing RemoteTransport (Phase D.3.4.3).
 *
 * Uses a persistent serialized single-consumer submission worker (Channel.CONFLATED signal) on
 * a dedicated single-threaded IO dispatcher, eliminating per-burst coroutine launches, busy-waits,
 * and concurrent sendReport() calls. Supports two reversible scheduling modes:
 * - HYBRID (default): monotonic deadline-based pacing (nextDeadlineNs = startNs + minIntervalNs)
 *   eliminating cumulative drift from sendReport() Binder IPC duration.
 * - DIRECT_EVENT_DRIVEN: dispatches processed movement immediately whenever the serialized
 *   submission pipeline is free, with zero artificial periodic delay.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothHidTransport(
    private val gateway: BluetoothHidGateway,
    private val trustRepo: BluetoothHostTrustRepository,
    private val scope: CoroutineScope,
    val inputState: HidInputStateManager = HidInputStateManager(),
    private val reportDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val clockNs: () -> Long = { System.nanoTime() },
    private val proxyTimeoutMs: Long = DEFAULT_PROXY_TIMEOUT_MS,
    private val maxProxyRetries: Int = DEFAULT_MAX_PROXY_RETRIES
) : RemoteTransport, BluetoothHidGatewayListener {

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pingState = MutableStateFlow<PingState>(PingState.Idle)
    override val pingState: StateFlow<PingState> = _pingState.asStateFlow()

    private val _remoteInputStatus = MutableStateFlow(RemoteInputStatus.NORMAL)
    override val remoteInputStatus: StateFlow<RemoteInputStatus> = _remoteInputStatus.asStateFlow()

    private val _lastDisconnectWasManual = MutableStateFlow(false)
    override val lastDisconnectWasManual: StateFlow<Boolean> = _lastDisconnectWasManual.asStateFlow()

    private val perfTracker = BluetoothHidPerfTracker()
    private val stageCDTelemetry = TransportSubmissionTelemetry(clockNs = clockNs)
    private val scrollTelemetry = ScrollPipelineTelemetry()
    private val speedTelemetry = SpeedBucketedTelemetry(clockNs = clockNs)

    @Volatile
    private var lastInputSpeedCategory: MotionSpeedCategory = MotionSpeedCategory.MEDIUM

    @Volatile
    private var schedulingMode: HidSchedulingMode = trustRepo.getSchedulingMode()

    @Volatile
    private var targetFrequency: HidReportFrequency = trustRepo.getReportFrequency()

    @Volatile
    private var qosMode: HidQosMode = trustRepo.getQosMode()

    @Volatile
    private var awaitingExperimentalQosCallback: Boolean = false

    @Volatile
    private var qosFallbackAttempted: Boolean = false

    private val _diagnostics = MutableStateFlow(
        BluetoothHidDiagnosticsState(
            schedulingMode = schedulingMode,
            targetFrequency = targetFrequency,
            qosMode = qosMode
        )
    )
    val diagnostics: StateFlow<BluetoothHidDiagnosticsState> = _diagnostics.asStateFlow()

    private val jobLock = Any()
    private var proxyWaitJob: Job? = null
    private var workerJob: Job? = null
    private val moveSignal = Channel<Unit>(Channel.CONFLATED)

    // Tracks pending-movement metadata for Stage C instrumentation
    private val pendingMetaLock = Any()
    private var firstPendingMoveNs: Long = 0L
    private var pendingMoveSampleCount: Int = 0
    private var lastHybridDispatchStartNs: Long = 0L

    @Volatile
    private var isProxyConnected: Boolean = false
    @Volatile
    private var isAppRegistered: Boolean = false
    @Volatile
    private var pendingAutoConnectAddress: String? = null

    fun isReadyForStartupAutoConnect(): Boolean =
        gateway.getSdkInt() >= 28 &&
            gateway.isAdapterPresent() &&
            gateway.isBluetoothEnabled() &&
            gateway.hasRequiredRuntimePermissions() &&
            trustRepo.getAuthorizedProfile() != null

    fun getReportFrequency(): HidReportFrequency = targetFrequency

    fun setReportFrequency(frequency: HidReportFrequency) {
        targetFrequency = frequency
        trustRepo.setReportFrequency(frequency)
        _diagnostics.update { it.copy(targetFrequency = frequency) }
    }

    fun getSchedulingMode(): HidSchedulingMode = schedulingMode

    fun getQosMode(): HidQosMode = qosMode

    /**
     * Switches experimental Bluetooth HID L2CAP QoS mode with a single controlled re-registration
     * when the HID proxy is already connected. Preserves trusted-host authorization, pairing,
     * calibration and descriptor, and never enters uncontrolled retry loops.
     */
    fun setQosMode(mode: HidQosMode) {
        if (qosMode == mode) return
        qosMode = mode
        trustRepo.setQosMode(mode)
        qosFallbackAttempted = false
        awaitingExperimentalQosCallback = false
        _diagnostics.update {
            it.copy(
                qosMode = mode,
                lastQosNote = if (mode == HidQosMode.EXPERIMENTAL_LOW_LATENCY) {
                    "QoS experimental (Best-Effort 7.5ms) seleccionado; re-registrando perfil HID."
                } else {
                    "QoS predeterminado del sistema (null) restaurado."
                }
            )
        }

        if (isProxyConnected) {
            if (_connectionState.value is ConnectionState.Connected || _connectionState.value is ConnectionState.Connecting) {
                disconnect(isUserInitiated = true)
            }
            if (isAppRegistered) {
                gateway.unregisterHidApp()
                isAppRegistered = false
            }
            registerHidAppWithCurrentQos()
        }
    }

    /**
     * Safely switches scheduling mode without disconnecting, duplicating input, or dropping
     * held mouse buttons; clears any un-emitted stale pending movement cleanly.
     */
    fun setSchedulingMode(mode: HidSchedulingMode) {
        if (schedulingMode == mode) return
        schedulingMode = mode
        trustRepo.setSchedulingMode(mode)
        synchronized(pendingMetaLock) {
            firstPendingMoveNs = 0L
            pendingMoveSampleCount = 0
            lastHybridDispatchStartNs = 0L
        }
        // Drain any un-emitted movement cleanly so mode change does not replay stale bursts
        inputState.flushPendingMovementAndScroll()
        _diagnostics.update { it.copy(schedulingMode = mode) }
    }

    fun startNewMeasurementSession() {
        perfTracker.reset()
        stageCDTelemetry.resetSession()
        scrollTelemetry.reset()
        speedTelemetry.reset()
        _diagnostics.update {
            it.copy(
                perfSnapshot = perfTracker.snapshot(),
                stageCDSnapshot = stageCDTelemetry.snapshot(),
                scrollSnapshot = scrollTelemetry.snapshot(),
                speedBreakdown = speedTelemetry.snapshot()
            )
        }
    }

    fun recordInputSpeedCategory(category: MotionSpeedCategory) {
        lastInputSpeedCategory = category
    }

    fun getStageCDSnapshot(): StageCDSnapshot = stageCDTelemetry.snapshot()

    fun getScrollDiagnosticsSnapshot(): ScrollDiagnosticsSnapshot = scrollTelemetry.snapshot()

    fun getSpeedBreakdownSnapshot(): SpeedBreakdownSnapshot = speedTelemetry.snapshot()

    fun refreshDiagnostics() {
        val sdk = gateway.getSdkInt()
        val apiOk = sdk >= 28
        val adapterOk = gateway.isAdapterPresent()
        val btOn = adapterOk && gateway.isBluetoothEnabled()
        val permsOk = gateway.hasRequiredRuntimePermissions()

        val saved = trustRepo.getAuthorizedProfile()
        val bonded = if (btOn && permsOk) {
            gateway.getBondedHosts().map { h ->
                h.copy(isAuthorized = saved != null && h.address.equals(saved.address, ignoreCase = true))
            }
        } else {
            emptyList()
        }
        val selectedBonded = saved?.let { s ->
            bonded.firstOrNull { it.address.equals(s.address, ignoreCase = true) }
        }

        _diagnostics.update { cur ->
            cur.copy(
                apiSupport = HidDiagnosticRow(
                    if (apiOk) HidCapabilityStatus.OK else HidCapabilityStatus.UNAVAILABLE,
                    if (apiOk) "API $sdk (>= 28)" else "API $sdk (< 28)"
                ),
                adapterAvailable = HidDiagnosticRow(
                    if (adapterOk) HidCapabilityStatus.OK else HidCapabilityStatus.UNAVAILABLE,
                    if (adapterOk) "OK" else "N/A"
                ),
                bluetoothEnabled = HidDiagnosticRow(
                    if (btOn) HidCapabilityStatus.OK else HidCapabilityStatus.WARNING,
                    if (btOn) "ON" else "OFF"
                ),
                runtimePermissions = HidDiagnosticRow(
                    if (permsOk) HidCapabilityStatus.OK else HidCapabilityStatus.FAILED,
                    if (permsOk) "BLUETOOTH_CONNECT OK" else "BLUETOOTH_CONNECT missing"
                ),
                bondedHosts = bonded,
                authorizedHostAddress = saved?.address,
                authorizedHostName = selectedBonded?.name ?: saved?.displayName,
                hostAuthorization = if (saved != null) {
                    HidDiagnosticRow(HidCapabilityStatus.OK, selectedBonded?.name ?: saved.displayName)
                } else {
                    HidDiagnosticRow(HidCapabilityStatus.WARNING, "None")
                },
                hostBonding = when {
                    saved == null -> HidDiagnosticRow(HidCapabilityStatus.UNKNOWN, "-")
                    !btOn || !permsOk -> HidDiagnosticRow(HidCapabilityStatus.WARNING, "Unverifiable")
                    selectedBonded?.isBonded == true -> HidDiagnosticRow(HidCapabilityStatus.OK, "BONDED")
                    else -> HidDiagnosticRow(HidCapabilityStatus.FAILED, "Not bonded")
                },
                isProfileReady = isProxyConnected,
                isAppRegistered = isAppRegistered,
                schedulingMode = schedulingMode,
                targetFrequency = targetFrequency,
                qosMode = qosMode,
                perfSnapshot = perfTracker.snapshot(),
                stageCDSnapshot = stageCDTelemetry.snapshot()
            )
        }
    }

    fun initializeProfileWithRetries(connectAddressAfterRegister: String? = null) {
        if (!connectAddressAfterRegister.isNullOrBlank()) {
            pendingAutoConnectAddress = connectAddressAfterRegister
        }
        refreshDiagnostics()
        val d = _diagnostics.value
        if (d.apiSupport.status != HidCapabilityStatus.OK ||
            d.adapterAvailable.status != HidCapabilityStatus.OK ||
            d.bluetoothEnabled.status != HidCapabilityStatus.OK ||
            d.runtimePermissions.status != HidCapabilityStatus.OK
        ) {
            _diagnostics.update {
                it.copy(hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Preconditions missing"))
            }
            return
        }

        if (isProxyConnected && isAppRegistered) {
            val target = pendingAutoConnectAddress
            pendingAutoConnectAddress = null
            if (!target.isNullOrBlank()) {
                connectAuthorizedBluetoothHost(target)
            }
            return
        }

        proxyWaitJob?.cancel()
        proxyWaitJob = scope.launch {
            var attempt = 0
            while (attempt < maxProxyRetries && isActive) {
                attempt++
                _diagnostics.update {
                    it.copy(
                        proxyRetryCount = attempt,
                        hidProfileProxy = HidDiagnosticRow(
                            HidCapabilityStatus.IN_PROGRESS,
                            "Attempt $attempt/$maxProxyRetries"
                        )
                    )
                }
                val accepted = gateway.requestHidProfileProxy(this@BluetoothHidTransport)
                if (accepted) {
                    val steps = (proxyTimeoutMs / 50L).coerceAtLeast(1L)
                    for (i in 0 until steps) {
                        if (isProxyConnected) return@launch
                        delay(50L)
                    }
                }
                if (attempt < maxProxyRetries) delay(250L)
            }
            if (!isProxyConnected) {
                _diagnostics.update {
                    it.copy(
                        hidProfileProxy = HidDiagnosticRow(
                            HidCapabilityStatus.WARNING,
                            "No HID_DEVICE proxy callback after $maxProxyRetries attempts"
                        )
                    )
                }
            }
        }
    }

    fun selectAndAuthorizeHost(host: BondedBluetoothHost) {
        val currentConnected = _diagnostics.value.connectedHostAddress
        if (currentConnected != null && !currentConnected.equals(host.address, ignoreCase = true)) {
            disconnect(isUserInitiated = true)
        }
        trustRepo.saveAuthorizedProfile(host.address, host.name)
        refreshDiagnostics()
    }

    fun revokeAuthorizedHost() {
        if (_connectionState.value is ConnectionState.Connected || _connectionState.value is ConnectionState.Connecting) {
            disconnect(isUserInitiated = true)
        }
        trustRepo.clearAuthorizedProfile()
        refreshDiagnostics()
    }

    fun setKeyboardLayout(layout: HidKeyboardLayout) {
        trustRepo.setKeyboardLayout(layout)
    }

    fun getKeyboardLayout(): HidKeyboardLayout = trustRepo.getKeyboardLayout()

    override fun connect(
        host: String,
        port: Int,
        autoReconnect: Boolean,
        expectedReceiverId: String?,
        maxInitialAttempts: Int,
        connectTimeoutMs: Int,
        pinnedServerSpkiSha256: String?
    ) {
        _lastDisconnectWasManual.value = false
        val targetAddress = host.trim().ifEmpty { trustRepo.getAuthorizedProfile()?.address.orEmpty() }
        if (targetAddress.isBlank()) {
            _connectionState.value = ConnectionState.Error("No authorized Bluetooth host selected")
            return
        }
        if (!isProxyConnected || !isAppRegistered) {
            _connectionState.value = ConnectionState.Connecting(
                channel = ConnectionChannel.BLUETOOTH,
                target = trustRepo.getAuthorizedProfile()?.displayName ?: targetAddress,
                attempt = 1
            )
            initializeProfileWithRetries(connectAddressAfterRegister = targetAddress)
            return
        }
        connectAuthorizedBluetoothHost(targetAddress)
    }

    private fun connectAuthorizedBluetoothHost(address: String) {
        refreshDiagnostics()
        val authorized = trustRepo.getAuthorizedProfile()
        if (authorized == null || !authorized.address.equals(address, ignoreCase = true)) {
            _connectionState.value = ConnectionState.Error("Bluetooth host not authorized")
            return
        }
        val accepted = gateway.connectHost(authorized.address)
        if (!accepted) {
            _diagnostics.update {
                it.copy(hidConnection = HidDiagnosticRow(HidCapabilityStatus.FAILED, "connect() returned false"))
            }
            _connectionState.value = ConnectionState.Error("Bluetooth HID connect() rejected")
        } else {
            _diagnostics.update {
                it.copy(hidConnection = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "connect() accepted"))
            }
            _connectionState.value = ConnectionState.Connecting(
                channel = ConnectionChannel.BLUETOOTH,
                target = authorized.displayName,
                attempt = 1
            )
        }
    }

    override fun disconnect(isUserInitiated: Boolean) {
        pendingAutoConnectAddress = null
        stopPersistentWorker()
        val host = _diagnostics.value.connectedHostAddress ?: trustRepo.getAuthorizedProfile()?.address
        val (_, neutralReports) = inputState.prepareControlledCleanupAndInvalidate()
        resetPendingMoveMeta()

        var failed = 0
        if (host != null && _connectionState.value is ConnectionState.Connected) {
            for (pkt in neutralReports) {
                if (!gateway.sendInputReport(host, pkt.reportId, pkt.payload)) {
                    failed++
                }
            }
        }
        if (host != null) {
            gateway.disconnectHost(host)
        }

        val cleanupNote = if (failed == 0) {
            "Neutral reports submitted (sendReport()==true does not guarantee host delivery); local state cleared."
        } else {
            "Failed to submit $failed neutral report(s); local state cleared and replay blocked."
        }

        _lastDisconnectWasManual.value = isUserInitiated
        _connectionState.value = ConnectionState.Disconnected
        _diagnostics.update {
            it.copy(
                connectedHostAddress = null,
                lastCleanupNote = cleanupNote,
                perfSnapshot = perfTracker.snapshot(),
                stageCDSnapshot = stageCDTelemetry.snapshot(),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
            )
        }
    }

    fun onBluetoothTurnedOff() {
        pendingAutoConnectAddress = null
        stopPersistentWorker()
        isProxyConnected = false
        isAppRegistered = false
        inputState.invalidateSessionImmediately()
        resetPendingMoveMeta()
        _connectionState.value = ConnectionState.Disconnected
        refreshDiagnostics()
        _diagnostics.update {
            it.copy(
                connectedHostAddress = null,
                isProfileReady = false,
                isAppRegistered = false,
                hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Bluetooth OFF"),
                hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Unregistered"),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
            )
        }
    }

    fun onScreenOffOrBackground() {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val snap = inputState.snapshot()
        if (snap.mouseButtonMask != 0) {
            val packets = inputState.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.UP) +
                inputState.enqueueMouseButtonAction(MouseButton.RIGHT, MouseButtonAction.UP) +
                inputState.enqueueMouseButtonAction(MouseButton.MIDDLE, MouseButtonAction.UP)
            submitPacketsAsync(host, packets, isMovementBatch = false)
        }
    }

    fun shutdown() {
        proxyWaitJob?.cancel()
        disconnect(isUserInitiated = false)
        if (isAppRegistered) {
            gateway.unregisterHidApp()
            isAppRegistered = false
        }
        if (isProxyConnected) {
            gateway.closeHidProfileProxy()
            isProxyConnected = false
        }
    }

    override fun sendPing() {
        _pingState.value = PingState.Failed("Ping N/A in Bluetooth HID mode")
    }

    /**
     * Accumulates movement and wakes the persistent serialized worker via CONFLATED signal.
     * Zero per-event coroutine allocation, zero busy-wait.
     */
    override fun sendPointerDelta(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        if (_connectionState.value !is ConnectionState.Connected) return
        val host = _diagnostics.value.connectedHostAddress ?: return

        val nowNs = clockNs()
        stageCDTelemetry.recordInputEnqueued(dx, dy)
        synchronized(pendingMetaLock) {
            if (firstPendingMoveNs == 0L) firstPendingMoveNs = nowNs
            pendingMoveSampleCount++
        }
        inputState.accumulatePointerDelta(dx, dy)
        ensurePersistentWorkerRunning(host)
        moveSignal.trySend(Unit)
    }

    override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val packets = inputState.enqueueMouseButtonAction(button, action)
        resetPendingMoveMeta()
        submitPacketsAsync(host, packets, isMovementBatch = false)
    }

    override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        if (wheelDelta == 0) return

        val packets = if (isIntentionalTap) {
            inputState.enqueueIntentionalScrollTap(wheelDelta)
        } else if (isTouchScroll) {
            scrollTelemetry.recordTouchScrollDelta(wheelDelta)
            inputState.accumulateTouchScrollDelta(wheelDelta)
            inputState.flushPendingMovementAndScroll()
        } else {
            inputState.accumulateWheelDelta(wheelDelta)
            inputState.flushPendingMovementAndScroll()
        }
        if (packets.isNotEmpty()) {
            submitPacketsAsync(
                host = host,
                packets = packets,
                isMovementBatch = false,
                scrollOrigin = if (isTouchScroll) ScrollReportOrigin.TOUCH_SCROLL else ScrollReportOrigin.SCROLL_ARROW
            )
        }
    }

    override fun discardPendingScrollBatch() {
        inputState.discardPendingScrollBatch()
    }

    override fun sendProductivityAction(action: ProductivityAction) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val stroke = HidKeyboardLayoutMapper.mapProductivityAction(action)
        submitPacketsAsync(host, inputState.enqueueKeyStrokes(listOf(stroke)), isMovementBatch = false)
    }

    override fun sendUnicodeText(text: String) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText(text, trustRepo.getKeyboardLayout())
        submitPacketsAsync(host, inputState.enqueueKeyStrokes(strokes), isMovementBatch = false)
    }

    override fun sendVirtualKey(keyCode: String, modifierMask: Int) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val strokes = HidKeyboardLayoutMapper.mapVirtualKey(keyCode, modifierMask)
        submitPacketsAsync(host, inputState.enqueueKeyStrokes(strokes), isMovementBatch = false)
    }

    // --- BluetoothHidGatewayListener ---

    override fun onProfileProxyConnected() {
        isProxyConnected = true
        proxyWaitJob?.cancel()
        qosFallbackAttempted = false
        _diagnostics.update {
            it.copy(
                isProfileReady = true,
                hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.OK, "HID_DEVICE proxy ready"),
                hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Registering...")
            )
        }
        registerHidAppWithCurrentQos()
    }

    private fun registerHidAppWithCurrentQos() {
        val requestedMode = qosMode
        awaitingExperimentalQosCallback = requestedMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY
        val accepted = gateway.registerHidApp(
            name = "AndroidRemote",
            description = "Bluetooth HID Keyboard & Mouse",
            provider = "AndroidRemote",
            descriptor = HidDescriptor.COMPOSITE_DESCRIPTOR,
            qosMode = requestedMode
        )
        if (!accepted) {
            awaitingExperimentalQosCallback = false
            if (requestedMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY && !qosFallbackAttempted) {
                // Single-shot automatic rollback to SYSTEM_DEFAULT (never loops)
                qosFallbackAttempted = true
                qosMode = HidQosMode.SYSTEM_DEFAULT
                trustRepo.setQosMode(HidQosMode.SYSTEM_DEFAULT)
                val fallbackAccepted = gateway.registerHidApp(
                    name = "AndroidRemote",
                    description = "Bluetooth HID Keyboard & Mouse",
                    provider = "AndroidRemote",
                    descriptor = HidDescriptor.COMPOSITE_DESCRIPTOR,
                    qosMode = HidQosMode.SYSTEM_DEFAULT
                )
                _diagnostics.update {
                    it.copy(
                        qosMode = HidQosMode.SYSTEM_DEFAULT,
                        isAppRegistered = false,
                        lastQosNote = if (fallbackAccepted) {
                            "QoS experimental rechazado en registerApp(); revertido automáticamente a predeterminado del sistema."
                        } else {
                            "QoS experimental rechazado y respaldo predeterminado también rechazado en registerApp()."
                        },
                        hidAppRegistration = HidDiagnosticRow(
                            if (fallbackAccepted) HidCapabilityStatus.IN_PROGRESS else HidCapabilityStatus.FAILED,
                            if (fallbackAccepted) "Fallback SYSTEM_DEFAULT registering..."
                            else "registerApp() returned false — otra app Bluetooth HID puede seguir registrada."
                        )
                    )
                }
                return
            }

            isAppRegistered = false
            _diagnostics.update {
                it.copy(
                    isAppRegistered = false,
                    hidAppRegistration = HidDiagnosticRow(
                        HidCapabilityStatus.FAILED,
                        "registerApp() returned false — otra app Bluetooth HID (como el prototipo aislado) puede seguir registrada. Ciérrala y pulsa Reintentar HID."
                    )
                )
            }
        }
    }

    override fun onProfileProxyDisconnected() {
        isProxyConnected = false
        isAppRegistered = false
        stopPersistentWorker()
        inputState.invalidateSessionImmediately()
        resetPendingMoveMeta()
        _connectionState.value = ConnectionState.Disconnected
        _diagnostics.update {
            it.copy(
                isProfileReady = false,
                isAppRegistered = false,
                connectedHostAddress = null,
                hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Proxy disconnected"),
                hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Unregistered"),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
            )
        }
    }

    override fun onAppStatusChanged(pluggedHostAddress: String?, registered: Boolean) {
        isAppRegistered = registered
        if (registered) {
            awaitingExperimentalQosCallback = false
            qosFallbackAttempted = false
            _diagnostics.update {
                it.copy(
                    isAppRegistered = true,
                    qosMode = qosMode,
                    hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.OK, "Registered (callback confirmed)")
                )
            }
            val target = pendingAutoConnectAddress
            pendingAutoConnectAddress = null
            if (!target.isNullOrBlank()) {
                connectAuthorizedBluetoothHost(target)
            }
        } else {
            val shouldFallbackFromExperimentalQos =
                awaitingExperimentalQosCallback &&
                    qosMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY &&
                    !qosFallbackAttempted &&
                    isProxyConnected
            awaitingExperimentalQosCallback = false

            stopPersistentWorker()
            inputState.invalidateSessionImmediately()
            resetPendingMoveMeta()
            _connectionState.value = ConnectionState.Disconnected

            if (shouldFallbackFromExperimentalQos) {
                qosFallbackAttempted = true
                qosMode = HidQosMode.SYSTEM_DEFAULT
                trustRepo.setQosMode(HidQosMode.SYSTEM_DEFAULT)
                val fallbackAccepted = gateway.registerHidApp(
                    name = "AndroidRemote",
                    description = "Bluetooth HID Keyboard & Mouse",
                    provider = "AndroidRemote",
                    descriptor = HidDescriptor.COMPOSITE_DESCRIPTOR,
                    qosMode = HidQosMode.SYSTEM_DEFAULT
                )
                _diagnostics.update {
                    it.copy(
                        isAppRegistered = false,
                        connectedHostAddress = null,
                        qosMode = HidQosMode.SYSTEM_DEFAULT,
                        lastQosNote = "QoS experimental rechazado en callback; revertido automáticamente a predeterminado del sistema.",
                        hidAppRegistration = HidDiagnosticRow(
                            if (fallbackAccepted) HidCapabilityStatus.IN_PROGRESS else HidCapabilityStatus.FAILED,
                            if (fallbackAccepted) "Fallback SYSTEM_DEFAULT registering..." else "Fallback registerApp() failed"
                        ),
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
                    )
                }
                return
            }

            _diagnostics.update {
                it.copy(
                    isAppRegistered = false,
                    connectedHostAddress = null,
                    hidAppRegistration = HidDiagnosticRow(
                        HidCapabilityStatus.FAILED,
                        "Registro HID perdido o reemplazado por otra app Bluetooth HID. Pulsa Reintentar HID."
                    ),
                    hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
                )
            }
        }
    }

    override fun onConnectionStateChanged(hostAddress: String, stage: BluetoothHidLinkStage) {
        val authorized = trustRepo.getAuthorizedProfile()
        if (authorized == null || !authorized.address.equals(hostAddress, ignoreCase = true)) {
            if (stage == BluetoothHidLinkStage.CONNECTED || stage == BluetoothHidLinkStage.CONNECTING) {
                inputState.invalidateSessionImmediately()
                gateway.disconnectHost(hostAddress)
                _connectionState.value = ConnectionState.Disconnected
                _diagnostics.update {
                    it.copy(
                        connectedHostAddress = null,
                        hidConnection = HidDiagnosticRow(
                            HidCapabilityStatus.WARNING,
                            "Unauthorized host rejected and disconnected"
                        )
                    )
                }
            }
            return
        }

        when (stage) {
            BluetoothHidLinkStage.CONNECTING -> {
                _connectionState.value = ConnectionState.Connecting(
                    channel = ConnectionChannel.BLUETOOTH,
                    target = authorized.displayName,
                    attempt = 1
                )
                _diagnostics.update {
                    it.copy(hidConnection = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Connecting..."))
                }
            }
            BluetoothHidLinkStage.CONNECTED -> {
                inputState.onAuthorizedHostConnected(hostAddress)
                resetPendingMoveMeta()
                perfTracker.reset()
                stageCDTelemetry.resetSession()
                scrollTelemetry.reset()
                speedTelemetry.reset()
                _connectionState.value = ConnectionState.Connected(
                    channel = ConnectionChannel.BLUETOOTH,
                    target = authorized.displayName,
                    serverInfo = "Bluetooth HID",
                    host = hostAddress,
                    port = 0,
                    pcName = authorized.displayName,
                    receiverId = hostAddress
                )
                _diagnostics.update {
                    it.copy(
                        connectedHostAddress = hostAddress,
                        perfSnapshot = perfTracker.snapshot(),
                        stageCDSnapshot = stageCDTelemetry.snapshot(),
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.OK, "Connected (${authorized.displayName})")
                    )
                }
                ensurePersistentWorkerRunning(hostAddress)
            }
            BluetoothHidLinkStage.DISCONNECTING -> {
                _diagnostics.update {
                    it.copy(hidConnection = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Disconnecting..."))
                }
            }
            BluetoothHidLinkStage.DISCONNECTED -> {
                stopPersistentWorker()
                inputState.invalidateSessionImmediately()
                resetPendingMoveMeta()
                _connectionState.value = ConnectionState.Disconnected
                _diagnostics.update {
                    it.copy(
                        connectedHostAddress = null,
                        perfSnapshot = perfTracker.snapshot(),
                        stageCDSnapshot = stageCDTelemetry.snapshot(),
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected")
                    )
                }
            }
        }
    }

    override fun onGetReport(hostAddress: String, type: Byte, id: Byte, bufferSize: Int) {
        if (!inputState.isAuthorizedActiveHost(hostAddress)) {
            gateway.reportProtocolError(hostAddress, HID_ERR_UNSUPPORTED_REQUEST)
            return
        }
        when (id.toInt()) {
            HidDescriptor.REPORT_ID_MOUSE -> gateway.replyGetReport(hostAddress, type, id, HidDescriptor.NEUTRAL_MOUSE_REPORT)
            HidDescriptor.REPORT_ID_KEYBOARD -> gateway.replyGetReport(hostAddress, type, id, HidDescriptor.NEUTRAL_KEYBOARD_REPORT)
            else -> gateway.reportProtocolError(hostAddress, HID_ERR_INVALID_REPORT_ID)
        }
    }

    override fun onSetReport(hostAddress: String, type: Byte, id: Byte, data: ByteArray) {}

    override fun onSetProtocol(hostAddress: String, protocol: Byte) {
        if (protocol.toInt() == HidDescriptor.PROTOCOL_BOOT) {
            gateway.reportProtocolError(hostAddress, HID_ERR_UNSUPPORTED_REQUEST)
            _diagnostics.update { it.copy(protocolMode = "BOOT rejected -> REPORT (1)") }
        } else {
            _diagnostics.update { it.copy(protocolMode = "REPORT (1)") }
        }
    }

    override fun onVirtualCableUnplug(hostAddress: String) {
        stopPersistentWorker()
        inputState.invalidateSessionImmediately()
        resetPendingMoveMeta()
        _connectionState.value = ConnectionState.Disconnected
        _diagnostics.update {
            it.copy(
                connectedHostAddress = null,
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Virtual cable unplugged")
            )
        }
    }

    private fun ensurePersistentWorkerRunning(host: String) {
        synchronized(jobLock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch(reportDispatcher) {
                for (signal in moveSignal) {
                    if (!isActive || _connectionState.value !is ConnectionState.Connected) break
                    while (isActive && _connectionState.value is ConnectionState.Connected && inputState.hasPendingMovementOrScroll()) {
                        if (schedulingMode == HidSchedulingMode.HYBRID) {
                            // Deadline-based monotonic pacing: wait ONLY remaining time from last dispatch START,
                            // eliminating cumulative drift from sendReport() Binder IPC duration.
                            val minIntervalNs = targetFrequency.minIntervalNs
                            val lastStart = synchronized(pendingMetaLock) { lastHybridDispatchStartNs }
                            if (lastStart > 0L) {
                                val remainingNs = (lastStart + minIntervalNs) - clockNs()
                                if (remainingNs > 500_000L) {
                                    delay((remainingNs + 500_000L) / 1_000_000L)
                                }
                            }
                        }

                        val (firstPendingNs, mergedCount) = synchronized(pendingMetaLock) {
                            val fp = firstPendingMoveNs
                            val mc = pendingMoveSampleCount
                            firstPendingMoveNs = 0L
                            pendingMoveSampleCount = 0
                            fp to mc
                        }
                        val packets = inputState.flushPendingMovementAndScroll()
                        if (packets.isEmpty()) break

                        synchronized(pendingMetaLock) { lastHybridDispatchStartNs = clockNs() }
                        submitPacketsSync(
                            host = host,
                            packets = packets,
                            isMovementBatch = true,
                            firstPendingNs = firstPendingNs,
                            mergedSamples = mergedCount
                        )
                    }
                }
            }
        }
    }

    private fun stopPersistentWorker() {
        synchronized(jobLock) {
            workerJob?.cancel()
            workerJob = null
        }
    }

    private fun resetPendingMoveMeta() {
        synchronized(pendingMetaLock) {
            firstPendingMoveNs = 0L
            pendingMoveSampleCount = 0
            lastHybridDispatchStartNs = 0L
        }
    }

    private enum class ScrollReportOrigin {
        NONE,
        TOUCH_SCROLL,
        SCROLL_ARROW
    }

    private fun submitPacketsAsync(
        host: String,
        packets: List<HidReportPacket>,
        isMovementBatch: Boolean,
        scrollOrigin: ScrollReportOrigin = ScrollReportOrigin.NONE
    ) {
        if (packets.isEmpty()) return
        scope.launch(reportDispatcher) {
            submitPacketsSync(
                host = host,
                packets = packets,
                isMovementBatch = isMovementBatch,
                firstPendingNs = 0L,
                mergedSamples = 1,
                scrollOrigin = scrollOrigin
            )
        }
    }

    private fun submitPacketsSync(
        host: String,
        packets: List<HidReportPacket>,
        isMovementBatch: Boolean,
        firstPendingNs: Long,
        mergedSamples: Int,
        scrollOrigin: ScrollReportOrigin = ScrollReportOrigin.NONE
    ) {
        if (packets.isEmpty()) return
        var accepted = 0L
        var failed = 0L
        val batchSize = packets.size

        for (pkt in packets) {
            if (!inputState.isPacketValidForCurrentSession(pkt)) continue
            if (!HidDescriptor.validateReport(pkt.reportId, pkt.payload)) {
                failed++
                continue
            }
            val startNs = clockNs()
            val ok = gateway.sendInputReport(host, pkt.reportId, pkt.payload)
            val endNs = clockNs()
            if (ok) {
                accepted++
                if (isMovementBatch && pkt.reportId == HidDescriptor.REPORT_ID_MOUSE && !pkt.isCriticalTransition) {
                    val dx = pkt.payload[1].toInt()
                    val dy = pkt.payload[2].toInt()
                    perfTracker.recordMovementReportTiming(
                        nowNs = endNs,
                        submitDurationNs = endNs - startNs,
                        queueDepth = batchSize
                    )
                    stageCDTelemetry.recordMoveSubmission(
                        submitStartNs = startNs,
                        submitEndNs = endNs,
                        firstPendingEventNs = firstPendingNs,
                        mergedSamples = mergedSamples,
                        dx = dx,
                        dy = dy,
                        accepted = true
                    )
                    speedTelemetry.recordHidSubmission(
                        category = lastInputSpeedCategory,
                        submitStartNs = startNs,
                        submitEndNs = endNs,
                        firstPendingNs = firstPendingNs,
                        mergedSamples = mergedSamples,
                        dx = dx,
                        dy = dy,
                        wasSplitBatch = batchSize > 1,
                        accepted = true
                    )
                } else {
                    stageCDTelemetry.recordNonMoveSubmission(accepted = true)
                    if (pkt.reportId == HidDescriptor.REPORT_ID_MOUSE && pkt.payload.size >= 4) {
                        val wheel = pkt.payload[3].toInt()
                        if (wheel != 0) {
                            when (scrollOrigin) {
                                ScrollReportOrigin.TOUCH_SCROLL -> scrollTelemetry.recordTouchWheelReport(wheel, accepted = true)
                                ScrollReportOrigin.SCROLL_ARROW -> scrollTelemetry.recordArrowWheelReport(accepted = true)
                                ScrollReportOrigin.NONE -> Unit
                            }
                        }
                    }
                }
            } else {
                failed++
                if (isMovementBatch) {
                    stageCDTelemetry.recordMoveSubmission(
                        submitStartNs = startNs,
                        submitEndNs = endNs,
                        firstPendingEventNs = firstPendingNs,
                        mergedSamples = mergedSamples,
                        dx = 0,
                        dy = 0,
                        accepted = false
                    )
                    speedTelemetry.recordHidSubmission(
                        category = lastInputSpeedCategory,
                        submitStartNs = startNs,
                        submitEndNs = endNs,
                        firstPendingNs = firstPendingNs,
                        mergedSamples = mergedSamples,
                        dx = 0,
                        dy = 0,
                        wasSplitBatch = batchSize > 1,
                        accepted = false
                    )
                } else if (pkt.reportId == HidDescriptor.REPORT_ID_MOUSE && pkt.payload.size >= 4) {
                    val wheel = pkt.payload[3].toInt()
                    if (wheel != 0) {
                        when (scrollOrigin) {
                            ScrollReportOrigin.TOUCH_SCROLL -> scrollTelemetry.recordTouchWheelReport(wheel, accepted = false)
                            ScrollReportOrigin.SCROLL_ARROW -> scrollTelemetry.recordArrowWheelReport(accepted = false)
                            ScrollReportOrigin.NONE -> Unit
                        }
                    }
                }
            }
        }

        if (accepted > 0 || failed > 0) {
            val snap = inputState.snapshot()
            _diagnostics.update { cur ->
                val ok = cur.reportsAccepted + accepted
                val err = cur.reportsFailed + failed
                perfTracker.updateCounters(
                    coalesced = snap.coalescedMoveEvents,
                    splits = snap.movementSplitCount,
                    dropped = snap.droppedPacketCount,
                    failed = err
                )
                cur.copy(
                    reportsAccepted = ok,
                    reportsFailed = err,
                    perfSnapshot = perfTracker.snapshot(),
                    stageCDSnapshot = stageCDTelemetry.snapshot(),
                    scrollSnapshot = scrollTelemetry.snapshot(),
                    speedBreakdown = speedTelemetry.snapshot(),
                    reportSubmission = HidDiagnosticRow(
                        if (err == 0L) HidCapabilityStatus.OK else HidCapabilityStatus.WARNING,
                        "OK=$ok, Failed=$err"
                    )
                )
            }
        }
    }

    companion object {
        const val DEFAULT_PROXY_TIMEOUT_MS = 2500L
        const val DEFAULT_MAX_PROXY_RETRIES = 3
        const val HID_ERR_INVALID_REPORT_ID: Byte = 0x02
        const val HID_ERR_UNSUPPORTED_REQUEST: Byte = 0x03
    }
}
