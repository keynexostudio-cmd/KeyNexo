package com.androidremote.domain.hid

enum class HidCapabilityStatus {
    UNKNOWN,
    IN_PROGRESS,
    OK,
    WARNING,
    FAILED,
    UNAVAILABLE
}

/**
 * Target scheduling frequencies for Bluetooth HID pointer movement reports (Phase D.3.4.2).
 * Uses hybrid event-driven + monotonic-clock pacing on a dedicated dispatcher.
 */
enum class HidReportFrequency(val hz: Int, val minIntervalNs: Long) {
    HZ_60(60, 16_666_667L),
    HZ_90(90, 11_111_111L),
    HZ_120(120, 8_333_333L),
    HZ_125(125, 8_000_000L);

    companion object {
        val DEFAULT: HidReportFrequency = HZ_120

        fun fromHz(hz: Int): HidReportFrequency =
            entries.firstOrNull { it.hz == hz } ?: DEFAULT
    }
}

/**
 * Reversible experimental Bluetooth HID movement scheduling modes (Phase D.3.4.3):
 * - HYBRID: deadline-based monotonic pacing at target frequency (default reference).
 * - DIRECT_EVENT_DRIVEN: dispatches immediately whenever the serialized BT pipeline is free
 *   with zero artificial periodic delay (matches Wi-Fi's event-driven architecture).
 */
enum class HidSchedulingMode(val prefValue: String) {
    HYBRID("HYBRID"),
    DIRECT_EVENT_DRIVEN("DIRECT_EVENT_DRIVEN");

    companion object {
        val DEFAULT: HidSchedulingMode = DIRECT_EVENT_DRIVEN

        fun fromPrefValue(value: String?): HidSchedulingMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Reversible experimental Bluetooth HID L2CAP QoS registration modes (Phase D.3.4.7):
 * - SYSTEM_DEFAULT: passes null inQos/outQos to registerApp() (default, proven compatible).
 * - EXPERIMENTAL_LOW_LATENCY: opt-in Best-Effort L2CAP QoS hint (tokenRate=800 B/s, bucket=9 B,
 *   latency=7500 us, delayVariation=7500 us) on inQos with automatic single-shot fallback to
 *   SYSTEM_DEFAULT if registration is rejected.
 */
enum class HidQosMode(val prefValue: String) {
    SYSTEM_DEFAULT("SYSTEM_DEFAULT"),
    EXPERIMENTAL_LOW_LATENCY("EXPERIMENTAL_LOW_LATENCY");

    companion object {
        val DEFAULT: HidQosMode = SYSTEM_DEFAULT

        fun fromPrefValue(value: String?): HidQosMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Explicit registration & QoS switch lifecycle states (Phase D.3.4.8).
 * Guarantees serialized unregister -> callback -> register -> callback -> optional single reconnect.
 */
enum class HidRegistrationLifecycleState {
    IDLE,
    REGISTERED_DISCONNECTED,
    CONNECTED,
    UNREGISTERING_FOR_SWITCH,
    REGISTERING_REQUESTED,
    RECONNECTING_HOST,
    REGISTERING_FALLBACK_DEFAULT,
    RECONNECTING_DEFAULT_FALLBACK,
    RECOVERY_FAILED
}

data class HidLifecycleDiagnostics(
    val requestedMode: HidQosMode = HidQosMode.DEFAULT,
    val previousMode: HidQosMode = HidQosMode.DEFAULT,
    val persistedMode: HidQosMode = HidQosMode.DEFAULT,
    val registeredMode: HidQosMode? = null,
    val connectedMode: HidQosMode? = null,
    val lifecycleState: HidRegistrationLifecycleState = HidRegistrationLifecycleState.IDLE,
    val registrationGeneration: Long = 0L,
    val lastUnregisterReturned: Boolean? = null,
    val lastRegisterReturned: Boolean? = null,
    val lastRegisterCallbackResult: Boolean? = null,
    val lastConnectionTransition: String = "-",
    val timeoutCount: Long = 0L,
    val rollbackReason: String = "",
    val recoveryAttemptCount: Long = 0L,
    val recoveryOutcome: String = "NONE"
) {
    fun formatSpanishCompact(): String = buildString {
        appendLine("Ciclo HID: estado=$lifecycleState | gen=$registrationGeneration | unregRet=${lastUnregisterReturned ?: "-"} | regRet=${lastRegisterReturned ?: "-"} | regCb=${lastRegisterCallbackResult ?: "-"} | conn=$lastConnectionTransition")
        appendLine("Modos QoS: Solicitado=$requestedMode | Persistido=$persistedMode | Registrado=${registeredMode ?: "NINGUNO"} | Conectado=${connectedMode ?: "NINGUNO"} (prev=$previousMode)")
        appendLine("Recuperación: intentos=$recoveryAttemptCount | resultado=$recoveryOutcome | timeouts=$timeoutCount${if (rollbackReason.isNotBlank()) " | rollback=$rollbackReason" else ""}")
    }.trimEnd()
}

data class BondedBluetoothHost(
    val address: String,
    val name: String,
    val isBonded: Boolean = true,
    val isAuthorized: Boolean = false
)

data class SavedBluetoothProfile(
    val address: String,
    val displayName: String,
    val keyboardLayout: HidKeyboardLayout = HidKeyboardLayout.DEFAULT
)

data class HidDiagnosticRow(
    val status: HidCapabilityStatus = HidCapabilityStatus.UNKNOWN,
    val detail: String = ""
)

data class BluetoothHidDiagnosticsState(
    val apiSupport: HidDiagnosticRow = HidDiagnosticRow(),
    val adapterAvailable: HidDiagnosticRow = HidDiagnosticRow(),
    val bluetoothEnabled: HidDiagnosticRow = HidDiagnosticRow(),
    val runtimePermissions: HidDiagnosticRow = HidDiagnosticRow(),
    val hidProfileProxy: HidDiagnosticRow = HidDiagnosticRow(),
    val hidAppRegistration: HidDiagnosticRow = HidDiagnosticRow(),
    val hostBonding: HidDiagnosticRow = HidDiagnosticRow(),
    val hostAuthorization: HidDiagnosticRow = HidDiagnosticRow(),
    val hidConnection: HidDiagnosticRow = HidDiagnosticRow(),
    val reportSubmission: HidDiagnosticRow = HidDiagnosticRow(),
    val bondedHosts: List<BondedBluetoothHost> = emptyList(),
    val authorizedHostAddress: String? = null,
    val authorizedHostName: String? = null,
    val connectedHostAddress: String? = null,
    val isProfileReady: Boolean = false,
    val isAppRegistered: Boolean = false,
    val proxyRetryCount: Int = 0,
    val protocolMode: String = "REPORT (1)",
    val schedulingMode: HidSchedulingMode = HidSchedulingMode.DEFAULT,
    val targetFrequency: HidReportFrequency = HidReportFrequency.DEFAULT,
    val qosMode: HidQosMode = HidQosMode.DEFAULT,
    val lastQosNote: String = "",
    val lifecycle: HidLifecycleDiagnostics = HidLifecycleDiagnostics(),
    val reportsAccepted: Long = 0L,
    val reportsFailed: Long = 0L,
    val perfSnapshot: BluetoothHidPerfSnapshot = BluetoothHidPerfSnapshot(),
    val stageCDSnapshot: StageCDSnapshot = StageCDSnapshot(),
    val scrollSnapshot: ScrollDiagnosticsSnapshot = ScrollDiagnosticsSnapshot(),
    val speedBreakdown: SpeedBreakdownSnapshot = SpeedBreakdownSnapshot(),
    val lastCleanupNote: String = ""
) {
    fun toCopyableSummary(
        deviceSummary: String,
        stageAB: StageABSnapshot? = null,
        wifiStageCD: StageCDSnapshot? = null,
        scrollOverride: ScrollDiagnosticsSnapshot? = null,
        speedOverride: SpeedBreakdownSnapshot? = null,
        constantSpeedLine: String = ""
    ): String = buildString {
        appendLine("=== AndroidRemote Bluetooth HID Diagnostics (D.3.4.9) ===")
        appendLine("Device: $deviceSummary")
        appendLine("1. API: [${apiSupport.status}] ${apiSupport.detail}")
        appendLine("2. Adapter: [${adapterAvailable.status}] ${adapterAvailable.detail}")
        appendLine("3. BT Enabled: [${bluetoothEnabled.status}] ${bluetoothEnabled.detail}")
        appendLine("4. Permissions: [${runtimePermissions.status}] ${runtimePermissions.detail}")
        appendLine("5. HID Proxy: [${hidProfileProxy.status}] ${hidProfileProxy.detail} (retries=$proxyRetryCount)")
        appendLine("6. HID Registration: [${hidAppRegistration.status}] ${hidAppRegistration.detail}")
        appendLine("7. Bonding: [${hostBonding.status}] ${hostBonding.detail}")
        appendLine("8. Authorization: [${hostAuthorization.status}] ${hostAuthorization.detail}")
        appendLine("9. Connection: [${hidConnection.status}] ${hidConnection.detail}")
        appendLine("10. Reports: [${reportSubmission.status}] ${reportSubmission.detail}")
        appendLine("Authorized host: ${authorizedHostName ?: "-"} (${maskAddress(authorizedHostAddress)})")
        val modeDesc = if (schedulingMode == HidSchedulingMode.DIRECT_EVENT_DRIVEN) {
            "DIRECT_EVENT_DRIVEN (sin pacing fijo)"
        } else {
            "HYBRID (${targetFrequency.hz} Hz)"
        }
        val qosDesc = if (qosMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY) {
            "EXPERIMENTAL_LOW_LATENCY (outQos Best-Effort 7.5ms)"
        } else {
            "SYSTEM_DEFAULT (null)"
        }
        appendLine("Protocol: $protocolMode | Mode: $modeDesc | QoS: $qosDesc | Session: ${String.format(java.util.Locale.US, "%.1fs", stageCDSnapshot.sessionDurationSec)}")
        appendLine(lifecycle.formatSpanishCompact())
        if (lastQosNote.isNotBlank()) {
            appendLine("QoS Note: $lastQosNote")
        }
        appendLine("Total Accepted=$reportsAccepted (Move=${stageCDSnapshot.moveReportsAccepted}, NonMove=${stageCDSnapshot.nonMoveReportsAccepted}) | Failed=$reportsFailed")
        if (stageAB != null) {
            appendLine(stageAB.formatCompact())
        }
        appendLine(stageCDSnapshot.formatCompact("BT_HID"))
        if (wifiStageCD != null && wifiStageCD.moveReportsAccepted > 0L) {
            appendLine(wifiStageCD.formatCompact("WIFI_REF"))
        }
        val effectiveScroll = scrollOverride ?: scrollSnapshot
        if (effectiveScroll.touchGesturesDetected > 0L ||
            effectiveScroll.touchAccumulatedUnits > 0L ||
            effectiveScroll.arrowReportsSubmitted > 0L ||
            effectiveScroll.arrowReportsRejected > 0L
        ) {
            appendLine(effectiveScroll.formatCompact())
        }
        val effectiveSpeed = speedOverride ?: speedBreakdown
        if (effectiveSpeed.hasAnySamples) {
            if (effectiveSpeed.slow.sampleCount > 0L || effectiveSpeed.slow.hidReportsAccepted > 0L) {
                appendLine(effectiveSpeed.slow.formatCompact())
            }
            if (effectiveSpeed.medium.sampleCount > 0L || effectiveSpeed.medium.hidReportsAccepted > 0L) {
                appendLine(effectiveSpeed.medium.formatCompact())
            }
            if (effectiveSpeed.fast.sampleCount > 0L || effectiveSpeed.fast.hidReportsAccepted > 0L) {
                appendLine(effectiveSpeed.fast.formatCompact())
            }
        }
        if (constantSpeedLine.isNotBlank()) {
            appendLine(constantSpeedLine)
        }
        if (lastCleanupNote.isNotBlank()) {
            appendLine("Last cleanup: $lastCleanupNote")
        }
    }

    companion object {
        fun maskAddress(address: String?): String {
            if (address.isNullOrBlank()) return "-"
            return if (address.length >= 8) "**:**:**:" + address.takeLast(8) else address
        }
    }
}
