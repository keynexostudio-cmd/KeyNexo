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
        speedOverride: SpeedBreakdownSnapshot? = null
    ): String = buildString {
        appendLine("=== AndroidRemote Bluetooth HID Diagnostics (D.3.4.6) ===")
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
        appendLine("Protocol: $protocolMode | Mode: $modeDesc | Session: ${String.format(java.util.Locale.US, "%.1fs", stageCDSnapshot.sessionDurationSec)}")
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
