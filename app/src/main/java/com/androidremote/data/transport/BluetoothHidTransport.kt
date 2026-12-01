package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BluetoothHidDiagnosticsState
import com.androidremote.domain.hid.BluetoothHidPerfTracker
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidCapabilityStatus
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidDiagnosticRow
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardCadencePreset
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.hid.HidKeyboardReliabilityDiagnostic
import com.androidremote.domain.hid.HidKeyboardTransmissionMetrics
import com.androidremote.domain.hid.HidLifecycleDiagnostics
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidRegistrationLifecycleState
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
    private val maxProxyRetries: Int = DEFAULT_MAX_PROXY_RETRIES,
    private val registrationTimeoutMs: Long = DEFAULT_REGISTRATION_TIMEOUT_MS,
    private val reconnectTimeoutMs: Long = DEFAULT_RECONNECT_TIMEOUT_MS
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

    // Explicit registration & QoS lifecycle state machine (Phase D.3.4.8)
    private val lifecycleLock = Any()
    private var lifecycleState: HidRegistrationLifecycleState = HidRegistrationLifecycleState.IDLE
    private var registrationGeneration: Long = 0L
    private var requestedQosMode: HidQosMode = qosMode
    private var previousQosMode: HidQosMode = qosMode
    private var activeRegisteringMode: HidQosMode = qosMode
    private var confirmedRegisteredMode: HidQosMode? = null
    private var confirmedConnectedMode: HidQosMode? = null
    private var qosFallbackAttempted: Boolean = false
    private var hostToRestoreAfterLifecycle: String? = null
    private var userAbortedRecovery: Boolean = false
    private var lifecycleTimeoutJob: Job? = null

    private val _diagnostics = MutableStateFlow(
        BluetoothHidDiagnosticsState(
            schedulingMode = schedulingMode,
            targetFrequency = targetFrequency,
            qosMode = qosMode,
            lifecycle = HidLifecycleDiagnostics(
                requestedMode = qosMode,
                previousMode = qosMode,
                persistedMode = qosMode
            )
        )
    )
    val diagnostics: StateFlow<BluetoothHidDiagnosticsState> = _diagnostics.asStateFlow()

    private val jobLock = Any()
    private var proxyWaitJob: Job? = null
    private var workerJob: Job? = null
    private var keyboardWorkerJob: Job? = null
    private val moveSignal = Channel<Unit>(Channel.CONFLATED)

    private data class QueuedKeyboardBatch(
        val host: String,
        val packets: List<HidReportPacket>,
        val charsSubmitted: Int
    )

    private val keyboardQueue = Channel<QueuedKeyboardBatch>(capacity = 128)
    private val keyboardQueueDepth = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var keyboardCadencePreset: HidKeyboardCadencePreset = HidKeyboardCadencePreset.DEFAULT

    private val _lastKeyboardMetrics = MutableStateFlow(HidKeyboardTransmissionMetrics())
    val lastKeyboardMetrics: StateFlow<HidKeyboardTransmissionMetrics> = _lastKeyboardMetrics.asStateFlow()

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

    fun getKeyboardCadencePreset(): HidKeyboardCadencePreset = keyboardCadencePreset

    fun setKeyboardCadencePreset(preset: HidKeyboardCadencePreset) {
        keyboardCadencePreset = preset
    }

    /**
     * Development-only deterministic Bluetooth HID keyboard test without microphone (Phase D.4.6.4).
     */
    fun runDeterministicKeyboardDiagnostic(repeatedChars: Boolean = false): Boolean {
        val host = _diagnostics.value.connectedHostAddress ?: return false
        if (_connectionState.value !is ConnectionState.Connected) return false
        val text = if (repeatedChars) {
            HidKeyboardReliabilityDiagnostic.REPEATED_CHARS_TEXT
        } else {
            HidKeyboardReliabilityDiagnostic.STANDARD_TEST_TEXT
        }
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText(text, trustRepo.getKeyboardLayout())
        val packets = inputState.enqueueKeyStrokes(strokes)
        if (packets.isEmpty()) return false
        enqueueKeyboardPacketsPaced(host, packets, charsSubmitted = text.length)
        return true
    }

    /**
     * Switches experimental Bluetooth HID L2CAP QoS mode using an explicit serialized lifecycle:
     * disconnect (internal) -> unregisterApp() -> wait for onAppStatusChanged(false) ->
     * registerApp(targetMode) -> wait for onAppStatusChanged(true) -> optional single-shot reconnect
     * to the previously connected authorized host. Never overlaps registerApp() with unregisterApp().
     */
    fun setQosMode(mode: HidQosMode) {
        val gen: Long
        val shouldDisconnectInternal: Boolean
        val shouldUnregisterFirst: Boolean
        synchronized(lifecycleLock) {
            if (requestedQosMode == mode && qosMode == mode &&
                lifecycleState != HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH &&
                lifecycleState != HidRegistrationLifecycleState.REGISTERING_REQUESTED &&
                lifecycleState != HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT
            ) {
                return
            }

            cancelLifecycleTimeoutLocked()
            previousQosMode = confirmedRegisteredMode ?: qosMode
            requestedQosMode = mode
            activeRegisteringMode = mode
            qosMode = mode
            trustRepo.setQosMode(mode)
            qosFallbackAttempted = false
            userAbortedRecovery = false
            registrationGeneration++
            gen = registrationGeneration

            val currentlyConnectedHost = _diagnostics.value.connectedHostAddress
            val authorized = trustRepo.getAuthorizedProfile()
            val wasConnected = _connectionState.value is ConnectionState.Connected
            hostToRestoreAfterLifecycle = if (
                wasConnected &&
                currentlyConnectedHost != null &&
                authorized != null &&
                authorized.address.equals(currentlyConnectedHost, ignoreCase = true)
            ) {
                authorized.address
            } else {
                null
            }

            shouldDisconnectInternal = isProxyConnected && (
                _connectionState.value is ConnectionState.Connected ||
                    _connectionState.value is ConnectionState.Connecting
                )
            shouldUnregisterFirst = isProxyConnected && isAppRegistered

            if (!isProxyConnected) {
                lifecycleState = HidRegistrationLifecycleState.IDLE
            } else if (shouldUnregisterFirst) {
                lifecycleState = HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH
            } else {
                lifecycleState = HidRegistrationLifecycleState.REGISTERING_REQUESTED
            }
        }

        _diagnostics.update { cur ->
            cur.copy(
                qosMode = mode,
                lastQosNote = if (mode == HidQosMode.EXPERIMENTAL_LOW_LATENCY) {
                    "QoS experimental (outQos Best-Effort 7.5ms) solicitado; iniciando secuencia serializada."
                } else {
                    "QoS predeterminado del sistema (null) solicitado."
                },
                lifecycle = cur.lifecycle.copy(
                    requestedMode = mode,
                    previousMode = previousQosMode,
                    persistedMode = mode,
                    lifecycleState = lifecycleState,
                    registrationGeneration = gen,
                    rollbackReason = "",
                    recoveryOutcome = if (hostToRestoreAfterLifecycle != null) "IN_PROGRESS" else "NONE"
                )
            )
        }

        if (!isProxyConnected) return

        if (shouldDisconnectInternal) {
            disconnectInternalForLifecycleSwitch()
        }

        if (shouldUnregisterFirst) {
            val unregAccepted = gateway.unregisterHidApp()
            _diagnostics.update { cur ->
                cur.copy(
                    lifecycle = cur.lifecycle.copy(
                        lastUnregisterReturned = unregAccepted,
                        lifecycleState = HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH
                    )
                )
            }
            if (unregAccepted) {
                // Wait cleanly for asynchronous onAppStatusChanged(null, false) before calling registerApp()
                scheduleLifecycleTimeout(gen, registrationTimeoutMs) {
                    onUnregisterTimeout(gen)
                }
            } else {
                // Stack did not accept unregisterApp(); proceed directly once to register target
                beginRegistrationForGeneration(gen, mode, isFallback = false)
            }
        } else {
            beginRegistrationForGeneration(gen, mode, isFallback = false)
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
        val abortedRecovery: Boolean
        synchronized(lifecycleLock) {
            abortedRecovery = isUserInitiated && (
                hostToRestoreAfterLifecycle != null ||
                    lifecycleState == HidRegistrationLifecycleState.RECONNECTING_HOST ||
                    lifecycleState == HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
                )
            if (isUserInitiated) {
                userAbortedRecovery = true
                hostToRestoreAfterLifecycle = null
                cancelLifecycleTimeoutLocked()
            }
            confirmedConnectedMode = null
            if (lifecycleState == HidRegistrationLifecycleState.CONNECTED ||
                lifecycleState == HidRegistrationLifecycleState.RECONNECTING_HOST ||
                lifecycleState == HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
            ) {
                lifecycleState = if (isAppRegistered) {
                    HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
                } else {
                    HidRegistrationLifecycleState.IDLE
                }
            }
        }
        performHostDisconnect(isUserInitiated = isUserInitiated, abortedRecovery = abortedRecovery)
    }

    private fun disconnectInternalForLifecycleSwitch() {
        synchronized(lifecycleLock) {
            confirmedConnectedMode = null
        }
        performHostDisconnect(isUserInitiated = false, abortedRecovery = false)
    }

    private fun performHostDisconnect(isUserInitiated: Boolean, abortedRecovery: Boolean) {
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
        _diagnostics.update { cur ->
            cur.copy(
                connectedHostAddress = null,
                lastCleanupNote = cleanupNote,
                perfSnapshot = perfTracker.snapshot(),
                stageCDSnapshot = stageCDTelemetry.snapshot(),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected"),
                lifecycle = cur.lifecycle.copy(
                    connectedMode = null,
                    lifecycleState = lifecycleState,
                    lastConnectionTransition = if (isUserInitiated) "USER_DISCONNECT" else "INTERNAL_DISCONNECT",
                    recoveryOutcome = if (abortedRecovery) "ABORTED_USER_DISCONNECT" else cur.lifecycle.recoveryOutcome
                )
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

    override fun abortPendingRecovery() {
        val aborted: Boolean
        synchronized(lifecycleLock) {
            aborted = hostToRestoreAfterLifecycle != null ||
                lifecycleState == HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH ||
                lifecycleState == HidRegistrationLifecycleState.REGISTERING_REQUESTED ||
                lifecycleState == HidRegistrationLifecycleState.RECONNECTING_HOST ||
                lifecycleState == HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT ||
                lifecycleState == HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
            userAbortedRecovery = true
            hostToRestoreAfterLifecycle = null
            cancelLifecycleTimeoutLocked()
        }
        if (aborted) {
            _diagnostics.update { cur ->
                cur.copy(
                    lifecycle = cur.lifecycle.copy(
                        recoveryOutcome = "ABORTED_TRANSPORT_SWITCH"
                    )
                )
            }
        }
    }

    override fun sendProductivityAction(action: ProductivityAction) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val stroke = HidKeyboardLayoutMapper.mapProductivityAction(action)
        enqueueKeyboardPacketsPaced(host, inputState.enqueueKeyStrokes(listOf(stroke)), charsSubmitted = 1)
    }

    override fun sendUnicodeText(text: String) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText(text, trustRepo.getKeyboardLayout())
        enqueueKeyboardPacketsPaced(host, inputState.enqueueKeyStrokes(strokes), charsSubmitted = text.length)
    }

    override fun sendVirtualKey(keyCode: String, modifierMask: Int) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val strokes = HidKeyboardLayoutMapper.mapVirtualKey(keyCode, modifierMask)
        enqueueKeyboardPacketsPaced(host, inputState.enqueueKeyStrokes(strokes), charsSubmitted = 1)
    }

    override fun setHeldModifiers(modifierMask: Int) {
        val host = _diagnostics.value.connectedHostAddress ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val hidMods = HidKeyboardLayoutMapper.toHidModifierMask(modifierMask)
        val packets = inputState.setHeldKeyboardModifiers(hidMods)
        if (packets.isNotEmpty()) {
            enqueueKeyboardPacketsPaced(host, packets, charsSubmitted = 0)
        }
    }

    // --- BluetoothHidGatewayListener ---

    override fun onProfileProxyConnected() {
        val gen: Long
        val modeToRegister: HidQosMode
        synchronized(lifecycleLock) {
            isProxyConnected = true
            qosFallbackAttempted = false
            registrationGeneration++
            gen = registrationGeneration
            modeToRegister = qosMode
            requestedQosMode = modeToRegister
            activeRegisteringMode = modeToRegister
            lifecycleState = HidRegistrationLifecycleState.REGISTERING_REQUESTED
        }
        proxyWaitJob?.cancel()
        _diagnostics.update { cur ->
            cur.copy(
                isProfileReady = true,
                hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.OK, "HID_DEVICE proxy ready"),
                hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Registering..."),
                lifecycle = cur.lifecycle.copy(
                    requestedMode = modeToRegister,
                    persistedMode = modeToRegister,
                    lifecycleState = HidRegistrationLifecycleState.REGISTERING_REQUESTED,
                    registrationGeneration = gen
                )
            )
        }
        beginRegistrationForGeneration(gen, modeToRegister, isFallback = false)
    }

    private fun beginRegistrationForGeneration(gen: Long, mode: HidQosMode, isFallback: Boolean) {
        synchronized(lifecycleLock) {
            if (gen != registrationGeneration || !isProxyConnected) return
            cancelLifecycleTimeoutLocked()
            activeRegisteringMode = mode
            lifecycleState = if (isFallback) {
                HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT
            } else {
                HidRegistrationLifecycleState.REGISTERING_REQUESTED
            }
        }

        val accepted = gateway.registerHidApp(
            name = "AndroidRemote",
            description = "Bluetooth HID Keyboard & Mouse",
            provider = "AndroidRemote",
            descriptor = HidDescriptor.COMPOSITE_DESCRIPTOR,
            qosMode = mode
        )

        _diagnostics.update { cur ->
            cur.copy(
                lifecycle = cur.lifecycle.copy(
                    lastRegisterReturned = accepted,
                    lifecycleState = lifecycleState,
                    registrationGeneration = gen
                )
            )
        }

        if (accepted) {
            scheduleLifecycleTimeout(gen, registrationTimeoutMs) {
                onRegistrationTimeout(gen, mode, isFallback)
            }
            return
        }

        // Synchronous registerApp() == false
        if (!isFallback && mode == HidQosMode.EXPERIMENTAL_LOW_LATENCY && !qosFallbackAttempted) {
            triggerSingleShotFallbackToDefault(
                gen = gen,
                reason = "registerApp() devolvió false de forma síncrona"
            )
            return
        }

        synchronized(lifecycleLock) {
            if (gen != registrationGeneration) return
            isAppRegistered = false
            confirmedRegisteredMode = null
            lifecycleState = HidRegistrationLifecycleState.RECOVERY_FAILED
        }
        _diagnostics.update { cur ->
            cur.copy(
                isAppRegistered = false,
                hidAppRegistration = HidDiagnosticRow(
                    HidCapabilityStatus.FAILED,
                    "registerApp() returned false — otra app Bluetooth HID (como el prototipo aislado) puede seguir registrada. Ciérrala y pulsa Reintentar HID."
                ),
                lifecycle = cur.lifecycle.copy(
                    registeredMode = null,
                    lifecycleState = HidRegistrationLifecycleState.RECOVERY_FAILED,
                    recoveryOutcome = if (isFallback) "FAILED" else cur.lifecycle.recoveryOutcome
                )
            )
        }
    }

    private fun triggerSingleShotFallbackToDefault(gen: Long, reason: String) {
        synchronized(lifecycleLock) {
            if (gen != registrationGeneration || qosFallbackAttempted || !isProxyConnected) return
            qosFallbackAttempted = true
            qosMode = HidQosMode.SYSTEM_DEFAULT
            activeRegisteringMode = HidQosMode.SYSTEM_DEFAULT
            trustRepo.setQosMode(HidQosMode.SYSTEM_DEFAULT)
            lifecycleState = HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT
        }
        _diagnostics.update { cur ->
            cur.copy(
                qosMode = HidQosMode.SYSTEM_DEFAULT,
                isAppRegistered = false,
                lastQosNote = "QoS experimental revertido a predeterminado del sistema ($reason).",
                hidAppRegistration = HidDiagnosticRow(
                    HidCapabilityStatus.IN_PROGRESS,
                    "Fallback SYSTEM_DEFAULT registering..."
                ),
                lifecycle = cur.lifecycle.copy(
                    persistedMode = HidQosMode.SYSTEM_DEFAULT,
                    registeredMode = null,
                    connectedMode = null,
                    lifecycleState = HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT,
                    rollbackReason = reason
                )
            )
        }
        beginRegistrationForGeneration(gen, HidQosMode.SYSTEM_DEFAULT, isFallback = true)
    }

    private fun onUnregisterTimeout(gen: Long) {
        val mode: HidQosMode
        synchronized(lifecycleLock) {
            if (gen != registrationGeneration || lifecycleState != HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH) return
            isAppRegistered = false
            confirmedRegisteredMode = null
            mode = activeRegisteringMode
        }
        _diagnostics.update { cur ->
            cur.copy(
                lifecycle = cur.lifecycle.copy(
                    timeoutCount = cur.lifecycle.timeoutCount + 1L
                )
            )
        }
        beginRegistrationForGeneration(gen, mode, isFallback = false)
    }

    private fun onRegistrationTimeout(gen: Long, mode: HidQosMode, isFallback: Boolean) {
        synchronized(lifecycleLock) {
            if (gen != registrationGeneration) return
            val expectedState = if (isFallback) {
                HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT
            } else {
                HidRegistrationLifecycleState.REGISTERING_REQUESTED
            }
            if (lifecycleState != expectedState) return
        }
        _diagnostics.update { cur ->
            cur.copy(
                lifecycle = cur.lifecycle.copy(
                    timeoutCount = cur.lifecycle.timeoutCount + 1L
                )
            )
        }
        if (!isFallback && mode == HidQosMode.EXPERIMENTAL_LOW_LATENCY && !qosFallbackAttempted) {
            triggerSingleShotFallbackToDefault(gen, reason = "Timeout esperando onAppStatusChanged(true)")
        } else {
            synchronized(lifecycleLock) {
                if (gen != registrationGeneration) return
                lifecycleState = HidRegistrationLifecycleState.RECOVERY_FAILED
            }
            _diagnostics.update { cur ->
                cur.copy(
                    lifecycle = cur.lifecycle.copy(
                        lifecycleState = HidRegistrationLifecycleState.RECOVERY_FAILED,
                        recoveryOutcome = "TIMEOUT"
                    )
                )
            }
        }
    }

    private fun onReconnectTimeout(gen: Long) {
        synchronized(lifecycleLock) {
            if (gen != registrationGeneration) return
            if (lifecycleState != HidRegistrationLifecycleState.RECONNECTING_HOST &&
                lifecycleState != HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
            ) {
                return
            }
            hostToRestoreAfterLifecycle = null
            lifecycleState = if (isAppRegistered) {
                HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
            } else {
                HidRegistrationLifecycleState.IDLE
            }
        }
        _connectionState.value = ConnectionState.Disconnected
        _diagnostics.update { cur ->
            cur.copy(
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Reconnect timeout — reconexión manual disponible"),
                lifecycle = cur.lifecycle.copy(
                    connectedMode = null,
                    lifecycleState = lifecycleState,
                    timeoutCount = cur.lifecycle.timeoutCount + 1L,
                    recoveryOutcome = "TIMEOUT"
                )
            )
        }
    }

    private fun scheduleLifecycleTimeout(gen: Long, delayMs: Long, onTimeout: () -> Unit) {
        if (delayMs <= 0L) return
        synchronized(lifecycleLock) {
            cancelLifecycleTimeoutLocked()
            lifecycleTimeoutJob = scope.launch {
                delay(delayMs)
                val stillValid = synchronized(lifecycleLock) { gen == registrationGeneration }
                if (stillValid) {
                    onTimeout()
                }
            }
        }
    }

    private fun cancelLifecycleTimeoutLocked() {
        lifecycleTimeoutJob?.cancel()
        lifecycleTimeoutJob = null
    }

    override fun onProfileProxyDisconnected() {
        synchronized(lifecycleLock) {
            isProxyConnected = false
            isAppRegistered = false
            confirmedRegisteredMode = null
            confirmedConnectedMode = null
            hostToRestoreAfterLifecycle = null
            cancelLifecycleTimeoutLocked()
            lifecycleState = HidRegistrationLifecycleState.IDLE
        }
        stopPersistentWorker()
        inputState.invalidateSessionImmediately()
        resetPendingMoveMeta()
        _connectionState.value = ConnectionState.Disconnected
        _diagnostics.update { cur ->
            cur.copy(
                isProfileReady = false,
                isAppRegistered = false,
                connectedHostAddress = null,
                hidProfileProxy = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Proxy disconnected"),
                hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Unregistered"),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected"),
                lifecycle = cur.lifecycle.copy(
                    registeredMode = null,
                    connectedMode = null,
                    lifecycleState = HidRegistrationLifecycleState.IDLE
                )
            )
        }
    }

    override fun onAppStatusChanged(pluggedHostAddress: String?, registered: Boolean) {
        if (registered) {
            val confirmedMode: HidQosMode
            val gen: Long
            val hostToRestore: String?
            val isFallbackReconnect: Boolean
            synchronized(lifecycleLock) {
                // Ignore duplicate onAppStatusChanged(true) when already confirmed for the same mode
                if (isAppRegistered &&
                    confirmedRegisteredMode == activeRegisteringMode &&
                    (lifecycleState == HidRegistrationLifecycleState.REGISTERED_DISCONNECTED ||
                        lifecycleState == HidRegistrationLifecycleState.CONNECTED ||
                        lifecycleState == HidRegistrationLifecycleState.RECONNECTING_HOST ||
                        lifecycleState == HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK)
                ) {
                    return
                }
                cancelLifecycleTimeoutLocked()
                isAppRegistered = true
                confirmedMode = activeRegisteringMode
                confirmedRegisteredMode = confirmedMode
                qosMode = confirmedMode
                gen = registrationGeneration
                isFallbackReconnect = lifecycleState == HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT

                val authorized = trustRepo.getAuthorizedProfile()
                val candidateHost = hostToRestoreAfterLifecycle
                hostToRestore = if (
                    !userAbortedRecovery &&
                    candidateHost != null &&
                    authorized != null &&
                    authorized.address.equals(candidateHost, ignoreCase = true)
                ) {
                    candidateHost
                } else {
                    null
                }
                hostToRestoreAfterLifecycle = null
                lifecycleState = if (hostToRestore != null) {
                    if (isFallbackReconnect) {
                        HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
                    } else {
                        HidRegistrationLifecycleState.RECONNECTING_HOST
                    }
                } else {
                    HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
                }
            }

            _diagnostics.update { cur ->
                cur.copy(
                    isAppRegistered = true,
                    qosMode = confirmedMode,
                    hidAppRegistration = HidDiagnosticRow(HidCapabilityStatus.OK, "Registered (callback confirmed)"),
                    lifecycle = cur.lifecycle.copy(
                        persistedMode = trustRepo.getQosMode(),
                        registeredMode = confirmedMode,
                        lastRegisterCallbackResult = true,
                        lifecycleState = lifecycleState,
                        recoveryAttemptCount = if (hostToRestore != null) {
                            cur.lifecycle.recoveryAttemptCount + 1L
                        } else {
                            cur.lifecycle.recoveryAttemptCount
                        }
                    )
                )
            }

            if (hostToRestore != null) {
                attemptSingleHostRestore(gen, hostToRestore)
                return
            }

            val target = pendingAutoConnectAddress
            pendingAutoConnectAddress = null
            if (!target.isNullOrBlank()) {
                connectAuthorizedBluetoothHost(target)
            }
            return
        }

        // registered == false
        val currentState: HidRegistrationLifecycleState
        val gen: Long
        val modeBeingRegistered: HidQosMode
        synchronized(lifecycleLock) {
            currentState = lifecycleState
            gen = registrationGeneration
            modeBeingRegistered = activeRegisteringMode
            isAppRegistered = false
            confirmedRegisteredMode = null
            confirmedConnectedMode = null
            cancelLifecycleTimeoutLocked()
        }

        // Case 1: Expected unregister confirmation during serialized QoS switch!
        if (currentState == HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH && isProxyConnected) {
            _diagnostics.update { cur ->
                cur.copy(
                    isAppRegistered = false,
                    lifecycle = cur.lifecycle.copy(
                        registeredMode = null,
                        connectedMode = null,
                        lastRegisterCallbackResult = false
                    )
                )
            }
            beginRegistrationForGeneration(gen, modeBeingRegistered, isFallback = false)
            return
        }

        stopPersistentWorker()
        inputState.invalidateSessionImmediately()
        resetPendingMoveMeta()
        _connectionState.value = ConnectionState.Disconnected

        // Case 2: Genuine asynchronous rejection during experimental QoS registration -> single-shot rollback
        if (currentState == HidRegistrationLifecycleState.REGISTERING_REQUESTED &&
            modeBeingRegistered == HidQosMode.EXPERIMENTAL_LOW_LATENCY &&
            !qosFallbackAttempted &&
            isProxyConnected
        ) {
            _diagnostics.update { cur ->
                cur.copy(
                    lifecycle = cur.lifecycle.copy(
                        lastRegisterCallbackResult = false
                    )
                )
            }
            triggerSingleShotFallbackToDefault(gen, reason = "Rechazo asíncrono en onAppStatusChanged(false)")
            return
        }

        // Case 3: Fallback itself rejected or unexpected external unregistration -> stop cleanly (zero loop)
        synchronized(lifecycleLock) {
            lifecycleState = if (currentState == HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT) {
                HidRegistrationLifecycleState.RECOVERY_FAILED
            } else {
                HidRegistrationLifecycleState.IDLE
            }
            hostToRestoreAfterLifecycle = null
        }

        _diagnostics.update { cur ->
            cur.copy(
                isAppRegistered = false,
                connectedHostAddress = null,
                hidAppRegistration = HidDiagnosticRow(
                    HidCapabilityStatus.FAILED,
                    "Registro HID perdido o reemplazado por otra app Bluetooth HID. Pulsa Reintentar HID."
                ),
                hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected"),
                lifecycle = cur.lifecycle.copy(
                    registeredMode = null,
                    connectedMode = null,
                    lastRegisterCallbackResult = false,
                    lifecycleState = lifecycleState,
                    recoveryOutcome = if (lifecycleState == HidRegistrationLifecycleState.RECOVERY_FAILED) "FAILED" else cur.lifecycle.recoveryOutcome
                )
            )
        }
    }

    private fun attemptSingleHostRestore(gen: Long, authorizedAddress: String) {
        val authorized = trustRepo.getAuthorizedProfile()
        if (authorized == null || !authorized.address.equals(authorizedAddress, ignoreCase = true) || userAbortedRecovery) {
            synchronized(lifecycleLock) {
                if (gen == registrationGeneration) {
                    lifecycleState = HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
                }
            }
            return
        }

        val accepted = gateway.connectHost(authorized.address)
        if (!accepted) {
            synchronized(lifecycleLock) {
                if (gen == registrationGeneration) {
                    lifecycleState = HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
                }
            }
            _connectionState.value = ConnectionState.Disconnected
            _diagnostics.update { cur ->
                cur.copy(
                    hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Host no disponible tras cambio QoS — reconexión manual disponible"),
                    lifecycle = cur.lifecycle.copy(
                        connectedMode = null,
                        lifecycleState = HidRegistrationLifecycleState.REGISTERED_DISCONNECTED,
                        recoveryOutcome = "HOST_UNAVAILABLE"
                    )
                )
            }
        } else {
            _connectionState.value = ConnectionState.Connecting(
                channel = ConnectionChannel.BLUETOOTH,
                target = authorized.displayName,
                attempt = 1
            )
            _diagnostics.update { cur ->
                cur.copy(
                    hidConnection = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Reconnecting (${authorized.displayName})..."),
                    lifecycle = cur.lifecycle.copy(
                        lastConnectionTransition = "RECONNECT_REQUESTED"
                    )
                )
            }
            scheduleLifecycleTimeout(gen, reconnectTimeoutMs) {
                onReconnectTimeout(gen)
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
                val activeConnectedMode: HidQosMode?
                val wasRecovering: Boolean
                synchronized(lifecycleLock) {
                    cancelLifecycleTimeoutLocked()
                    wasRecovering = lifecycleState == HidRegistrationLifecycleState.RECONNECTING_HOST ||
                        lifecycleState == HidRegistrationLifecycleState.RECONNECTING_DEFAULT_FALLBACK
                    activeConnectedMode = confirmedRegisteredMode ?: qosMode
                    confirmedConnectedMode = activeConnectedMode
                    hostToRestoreAfterLifecycle = null
                    lifecycleState = HidRegistrationLifecycleState.CONNECTED
                }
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
                _diagnostics.update { cur ->
                    cur.copy(
                        connectedHostAddress = hostAddress,
                        perfSnapshot = perfTracker.snapshot(),
                        stageCDSnapshot = stageCDTelemetry.snapshot(),
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.OK, "Connected (${authorized.displayName})"),
                        lifecycle = cur.lifecycle.copy(
                            connectedMode = activeConnectedMode,
                            lifecycleState = HidRegistrationLifecycleState.CONNECTED,
                            lastConnectionTransition = "CONNECTED",
                            recoveryOutcome = if (wasRecovering) "RECONNECTED" else cur.lifecycle.recoveryOutcome
                        )
                    )
                }
                ensurePersistentWorkerRunning(hostAddress)
            }
            BluetoothHidLinkStage.DISCONNECTING -> {
                _diagnostics.update { cur ->
                    cur.copy(
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.IN_PROGRESS, "Disconnecting..."),
                        lifecycle = cur.lifecycle.copy(lastConnectionTransition = "DISCONNECTING")
                    )
                }
            }
            BluetoothHidLinkStage.DISCONNECTED -> {
                val nextLifecycleState: HidRegistrationLifecycleState
                synchronized(lifecycleLock) {
                    confirmedConnectedMode = null
                    // Preserve active switch/registration states if disconnect happened during QoS switch
                    nextLifecycleState = when (lifecycleState) {
                        HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH,
                        HidRegistrationLifecycleState.REGISTERING_REQUESTED,
                        HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT -> lifecycleState
                        else -> {
                            cancelLifecycleTimeoutLocked()
                            if (isAppRegistered) HidRegistrationLifecycleState.REGISTERED_DISCONNECTED
                            else HidRegistrationLifecycleState.IDLE
                        }
                    }
                    lifecycleState = nextLifecycleState
                }
                stopPersistentWorker()
                inputState.invalidateSessionImmediately()
                resetPendingMoveMeta()
                _connectionState.value = ConnectionState.Disconnected
                _diagnostics.update { cur ->
                    cur.copy(
                        connectedHostAddress = null,
                        perfSnapshot = perfTracker.snapshot(),
                        stageCDSnapshot = stageCDTelemetry.snapshot(),
                        hidConnection = HidDiagnosticRow(HidCapabilityStatus.WARNING, "Disconnected"),
                        lifecycle = cur.lifecycle.copy(
                            connectedMode = null,
                            lifecycleState = nextLifecycleState,
                            lastConnectionTransition = "DISCONNECTED"
                        )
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
                            // Phase-locked monotonic deadline pacing (Phase D.4.6.4 Checkpoint C):
                            // avoids cumulative rounding drift while firing immediately after idle pauses.
                            val minIntervalNs = targetFrequency.minIntervalNs
                            val lastStart = synchronized(pendingMetaLock) { lastHybridDispatchStartNs }
                            if (lastStart > 0L) {
                                val remainingNs = (lastStart + minIntervalNs) - clockNs()
                                if (remainingNs >= 1_000_000L) {
                                    delay(remainingNs / 1_000_000L)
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

                        val dispatchNowNs = clockNs()
                        synchronized(pendingMetaLock) {
                            val prev = lastHybridDispatchStartNs
                            val minInt = targetFrequency.minIntervalNs
                            lastHybridDispatchStartNs = if (prev == 0L || dispatchNowNs - prev > minInt * 2L) {
                                dispatchNowNs
                            } else {
                                prev + minInt
                            }
                        }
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

    private fun enqueueKeyboardPacketsPaced(
        host: String,
        packets: List<HidReportPacket>,
        charsSubmitted: Int
    ) {
        if (packets.isEmpty()) return
        ensureKeyboardWorkerRunning()
        keyboardQueueDepth.incrementAndGet()
        val res = keyboardQueue.trySend(QueuedKeyboardBatch(host, packets, charsSubmitted))
        if (!res.isSuccess) {
            keyboardQueueDepth.decrementAndGet().coerceAtLeast(0)
            // Bounded backpressure fallback: launch suspending send on reportDispatcher without dropping keys
            scope.launch(reportDispatcher) {
                keyboardQueueDepth.incrementAndGet()
                keyboardQueue.send(QueuedKeyboardBatch(host, packets, charsSubmitted))
            }
        }
    }

    /**
     * Serialized, per-report paced keyboard worker on [reportDispatcher] (Phase D.4.6.4 Checkpoint B/D).
     * Because `delay(interReportDelayMs)` suspends rather than blocking the single-threaded dispatcher,
     * coalesced mouse movement and button transitions interleave cleanly between keyboard reports
     * while preventing L2CAP HID TX buffer overflows and character loss.
     */
    private fun ensureKeyboardWorkerRunning() {
        synchronized(jobLock) {
            if (keyboardWorkerJob?.isActive == true) return
            keyboardWorkerJob = scope.launch(reportDispatcher) {
                for (batch in keyboardQueue) {
                    val depthNow = keyboardQueueDepth.decrementAndGet().coerceAtLeast(0)
                    if (!isActive || _connectionState.value !is ConnectionState.Connected) continue
                    submitKeyboardBatchPaced(batch, queueDepthAtStart = depthNow + 1)
                }
            }
        }
    }

    private suspend fun submitKeyboardBatchPaced(
        batch: QueuedKeyboardBatch,
        queueDepthAtStart: Int
    ) {
        val interReportMs = keyboardCadencePreset.interReportDelayMs.coerceAtLeast(1L)
        val batchStartNs = clockNs()
        val submitTimestamps = ArrayList<Long>(batch.packets.size)
        var pressCount = 0
        var releaseCount = 0
        var succeeded = 0
        var failed = 0
        var hasUnreleasedKey = false
        var abortedByDisconnect = false

        try {
            for (i in batch.packets.indices) {
                val pkt = batch.packets[i]
                if (!inputState.isPacketValidForCurrentSession(pkt) || _connectionState.value !is ConnectionState.Connected) {
                    abortedByDisconnect = true
                    break
                }
                if (!HidDescriptor.validateReport(pkt.reportId, pkt.payload)) {
                    failed++
                    continue
                }
                val isKeyboardReport = pkt.reportId == HidDescriptor.REPORT_ID_KEYBOARD
                val isNeutralRelease = isKeyboardReport &&
                    pkt.payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT)
                if (isKeyboardReport) {
                    if (isNeutralRelease) releaseCount++ else pressCount++
                }

                var ok = gateway.sendInputReport(batch.host, pkt.reportId, pkt.payload)
                if (!ok && isKeyboardReport) {
                    // Bounded retry with brief backoff for transient L2CAP backpressure
                    repeat(2) {
                        if (!ok && inputState.isPacketValidForCurrentSession(pkt)) {
                            delay(interReportMs)
                            ok = gateway.sendInputReport(batch.host, pkt.reportId, pkt.payload)
                        }
                    }
                }
                submitTimestamps.add(clockNs())

                if (ok) {
                    succeeded++
                    if (isKeyboardReport) {
                        hasUnreleasedKey = !isNeutralRelease
                    }
                    stageCDTelemetry.recordNonMoveSubmission(accepted = true)
                } else {
                    failed++
                    stageCDTelemetry.recordNonMoveSubmission(accepted = false)
                }

                // Pace EVERY keyboard HID report for multi-character bursts or queued sequences
                // using suspending delay so L2CAP TX never overflows and mouse movement interleaves.
                // Single-key atomic shortcuts (2 reports, empty queue) remain zero-latency.
                val needsInterReportPacing = batch.packets.size > 2 || keyboardQueueDepth.get() > 0
                if (isKeyboardReport && needsInterReportPacing && (i < batch.packets.lastIndex || keyboardQueueDepth.get() > 0)) {
                    delay(interReportMs)
                }
            }
        } finally {
            if (hasUnreleasedKey && _connectionState.value is ConnectionState.Connected) {
                gateway.sendInputReport(
                    batch.host,
                    HidDescriptor.REPORT_ID_KEYBOARD,
                    HidDescriptor.NEUTRAL_KEYBOARD_REPORT
                )
            }
        }

        val totalDurationNs = (clockNs() - batchStartNs).coerceAtLeast(0L)
        _lastKeyboardMetrics.value = HidKeyboardReliabilityDiagnostic.buildMetrics(
            charsSubmitted = batch.charsSubmitted,
            pressReports = pressCount,
            releaseReports = releaseCount,
            reportsSucceeded = succeeded,
            reportsFailed = failed,
            submitTimestampsNs = submitTimestamps,
            totalDurationNs = totalDurationNs,
            maxQueueDepth = queueDepthAtStart,
            abortedByDisconnect = abortedByDisconnect
        )

        if (succeeded > 0 || failed > 0) {
            val snap = inputState.snapshot()
            _diagnostics.update { cur ->
                val okTotal = cur.reportsAccepted + succeeded
                val errTotal = cur.reportsFailed + failed
                perfTracker.updateCounters(
                    coalesced = snap.coalescedMoveEvents,
                    splits = snap.movementSplitCount,
                    dropped = snap.droppedPacketCount,
                    failed = errTotal
                )
                cur.copy(
                    reportsAccepted = okTotal,
                    reportsFailed = errTotal,
                    perfSnapshot = perfTracker.snapshot(),
                    stageCDSnapshot = stageCDTelemetry.snapshot(),
                    reportSubmission = HidDiagnosticRow(
                        if (errTotal == 0L) HidCapabilityStatus.OK else HidCapabilityStatus.WARNING,
                        "OK=$okTotal, Failed=$errTotal"
                    )
                )
            }
        }
    }

    private fun stopPersistentWorker() {
        synchronized(jobLock) {
            workerJob?.cancel()
            workerJob = null
            keyboardWorkerJob?.cancel()
            keyboardWorkerJob = null
        }
        while (keyboardQueue.tryReceive().isSuccess) {
            keyboardQueueDepth.decrementAndGet().coerceAtLeast(0)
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
        var hasUnreleasedKeyboardKey = false

        for (pkt in packets) {
            if (!inputState.isPacketValidForCurrentSession(pkt)) continue
            if (!HidDescriptor.validateReport(pkt.reportId, pkt.payload)) {
                failed++
                continue
            }
            val isKeyboardReport = pkt.reportId == HidDescriptor.REPORT_ID_KEYBOARD
            val isNeutralKeyboardRelease = isKeyboardReport &&
                pkt.payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT)

            val startNs = clockNs()
            var ok = gateway.sendInputReport(host, pkt.reportId, pkt.payload)
            // Phase D.4.4.1 Checkpoint A: a dropped keyboard release report (especially after SPACE 0x2C
            // or SHIFT) causes Windows key auto-repeat (repeated Spaces). Retry boundedly to guarantee release.
            if (!ok && isNeutralKeyboardRelease) {
                repeat(2) {
                    if (!ok && inputState.isPacketValidForCurrentSession(pkt)) {
                        ok = gateway.sendInputReport(host, pkt.reportId, pkt.payload)
                    }
                }
            }
            val endNs = clockNs()
            if (isKeyboardReport && ok) {
                hasUnreleasedKeyboardKey = !isNeutralKeyboardRelease
            }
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

        // Phase D.4.4.1 Checkpoint A: safety release if a keyboard press was accepted without a confirmed release
        if (hasUnreleasedKeyboardKey) {
            gateway.sendInputReport(host, HidDescriptor.REPORT_ID_KEYBOARD, HidDescriptor.NEUTRAL_KEYBOARD_REPORT)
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
        const val DEFAULT_REGISTRATION_TIMEOUT_MS = 3500L
        const val DEFAULT_RECONNECT_TIMEOUT_MS = 5000L
        const val HID_ERR_INVALID_REPORT_ID: Byte = 0x02
        const val HID_ERR_UNSUPPORTED_REQUEST: Byte = 0x03
    }
}
