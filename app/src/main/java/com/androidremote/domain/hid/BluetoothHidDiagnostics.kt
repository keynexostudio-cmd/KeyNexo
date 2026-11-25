package com.androidremote.domain.hid

enum class HidCapabilityStatus {
    UNKNOWN,
    IN_PROGRESS,
    OK,
    WARNING,
    FAILED,
    UNAVAILABLE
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
    val reportsAccepted: Long = 0L,
    val reportsFailed: Long = 0L,
    val lastCleanupNote: String = ""
) {
    fun toCopyableSummary(deviceSummary: String): String = buildString {
        appendLine("=== AndroidRemote Bluetooth HID Diagnostics ===")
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
        appendLine("Protocol: $protocolMode | Accepted=$reportsAccepted | Failed=$reportsFailed")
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
