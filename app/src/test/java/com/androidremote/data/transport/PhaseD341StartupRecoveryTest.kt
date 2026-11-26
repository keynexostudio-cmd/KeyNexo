package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidCapabilityStatus
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import com.androidremote.ui.ConnectionViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase D.3.4.1 JVM Regression Tests for Safe Startup & Recovery.
 * NOTE: These are deterministic JVM / simulated-gateway tests; they do NOT replace
 * physical Android device startup verification on Xiaomi Poco F5 / HyperOS.
 */
class PhaseD341StartupRecoveryTest {

    private class FakeWifiTransport : RemoteTransport {
        val state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val connectionState: StateFlow<ConnectionState> = state
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        val events = mutableListOf<String>()

        override fun connect(
            host: String, port: Int, autoReconnect: Boolean,
            expectedReceiverId: String?, maxInitialAttempts: Int,
            connectTimeoutMs: Int, pinnedServerSpkiSha256: String?
        ) {
            state.value = ConnectionState.Connected(channel = ConnectionChannel.WIFI, target = "$host:$port")
        }

        override fun disconnect(isUserInitiated: Boolean) { state.value = ConnectionState.Disconnected }
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) { events.add("WIFI_MOVE:$dx,$dy") }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) { events.add("WIFI_BTN:${button.code}:${action.code}") }
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) { events.add("WIFI_SCROLL:$wheelDelta") }
        override fun sendProductivityAction(action: ProductivityAction) { events.add("WIFI_ACT:${action.code}") }
        override fun sendUnicodeText(text: String) { events.add("WIFI_TXT:$text") }
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) { events.add("WIFI_KEY:$keyCode") }
    }

    private class InMemoryBtTrustRepo : BluetoothHostTrustRepository {
        var profile: SavedBluetoothProfile? = SavedBluetoothProfile("11:22:33:44:55:66", "IdeaPad-Win11", HidKeyboardLayout.ES_LATAM)
        var layout: HidKeyboardLayout = HidKeyboardLayout.ES_LATAM
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            this.layout = layout
            profile = SavedBluetoothProfile(address.uppercase(), displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = layout
        override fun setKeyboardLayout(layout: HidKeyboardLayout) { this.layout = layout }
    }

    private class ConfigurableBtGateway(
        var btEnabled: Boolean = true,
        var permissionsGranted: Boolean = true,
        var proxyAccepted: Boolean = true,
        var registerAccepted: Boolean = true
    ) : BluetoothHidGateway {
        val sentReports = mutableListOf<Triple<String, Int, ByteArray>>()
        override fun getSdkInt(): Int = 34
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = btEnabled
        override fun hasRequiredRuntimePermissions(): Boolean = permissionsGranted
        override fun getBondedHosts(): List<BondedBluetoothHost> = if (btEnabled && permissionsGranted) {
            listOf(BondedBluetoothHost("11:22:33:44:55:66", "IdeaPad-Win11", isBonded = true))
        } else emptyList()
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = proxyAccepted
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = registerAccepted
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = btEnabled && permissionsGranted
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            sentReports.add(Triple(address, reportId, payload.copyOf()))
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    @Test
    fun persistedChannelDefaultsToWifiForExistingAndInvalidPreferences() {
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel(null))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel(""))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("INVALID_GARBAGE"))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("USB_ROOT_HID"))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("WIFI"))
        assertEquals(ConnectionChannel.BLUETOOTH, ConnectionViewModel.parsePersistedChannel("BLUETOOTH"))
        assertEquals(ConnectionChannel.BLUETOOTH, ConnectionViewModel.parsePersistedChannel("  bluetooth "))
    }

    @Test
    fun startupWithWifiSelectedStaysOnWifiCleanly() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val wifi = FakeWifiTransport()
            val bt = BluetoothHidTransport(ConfigurableBtGateway(), InMemoryBtTrustRepo(), scope)
            val router = ActiveTransportRouter(wifi, bt, scope, initialChannel = ConnectionChannel.WIFI)

            assertEquals(ConnectionChannel.WIFI, router.activeChannel.value)
            assertTrue(router.connectionState.value is ConnectionState.Disconnected)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startupWithBluetoothSelectedWithoutPermissionsDoesNotCrashOrLeakToWifi() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val wifi = FakeWifiTransport()
            val gw = ConfigurableBtGateway(btEnabled = true, permissionsGranted = false)
            val repo = InMemoryBtTrustRepo()
            val bt = BluetoothHidTransport(gw, repo, scope, proxyTimeoutMs = 50L, maxProxyRetries = 1)
            val router = ActiveTransportRouter(wifi, bt, scope, initialChannel = ConnectionChannel.BLUETOOTH)

            // Preferred transport is BLUETOOTH, readiness is false -> safe startup!
            assertEquals(ConnectionChannel.BLUETOOTH, router.activeChannel.value)
            assertFalse(bt.isReadyForStartupAutoConnect())

            bt.refreshDiagnostics()
            assertEquals(HidCapabilityStatus.FAILED, bt.diagnostics.value.runtimePermissions.status)
            // Saved Bluetooth profile is preserved (not erased on failure)
            assertEquals("11:22:33:44:55:66", repo.getAuthorizedProfile()?.address)

            // Attempting input while not connected MUST NOT silently transmit over Wi-Fi
            router.sendPointerDelta(10, 10)
            router.sendVirtualKey("ENTER", 0)
            assertTrue(wifi.events.isEmpty())
            assertTrue(gw.sentReports.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun startupWithBluetoothDisabledAndFailedRegistrationAllowsCleanRecoveryToWifi() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val wifi = FakeWifiTransport()
            val gw = ConfigurableBtGateway(btEnabled = false, permissionsGranted = true, registerAccepted = false)
            val repo = InMemoryBtTrustRepo()
            val bt = BluetoothHidTransport(gw, repo, scope, proxyTimeoutMs = 50L, maxProxyRetries = 1)
            val router = ActiveTransportRouter(wifi, bt, scope, initialChannel = ConnectionChannel.BLUETOOTH)

            assertFalse(bt.isReadyForStartupAutoConnect())
            bt.refreshDiagnostics()
            assertEquals(HidCapabilityStatus.WARNING, bt.diagnostics.value.bluetoothEnabled.status)

            // Simulate failed HID registration
            bt.onProfileProxyConnected()
            assertEquals(HidCapabilityStatus.FAILED, bt.diagnostics.value.hidAppRegistration.status)
            assertFalse(bt.diagnostics.value.isAppRegistered)

            // User recovers manually to Wi-Fi through Settings
            val genBefore = router.ownershipGeneration.value
            assertTrue(router.switchChannelSafely(ConnectionChannel.WIFI))
            assertEquals(ConnectionChannel.WIFI, router.activeChannel.value)
            assertTrue(router.ownershipGeneration.value > genBefore)

            // Independent Bluetooth profile is still preserved
            assertEquals("11:22:33:44:55:66", repo.getAuthorizedProfile()?.address)

            // Wi-Fi works normally after recovery
            wifi.connect("192.168.1.50", 45678)
            router.sendPointerDelta(5, 5)
            assertEquals(listOf("WIFI_MOVE:5,5"), wifi.events)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun repeatedStartupAfterBluetoothFailureNeverEntersCrashLoop() {
        repeat(3) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val wifi = FakeWifiTransport()
                val gw = ConfigurableBtGateway(btEnabled = true, permissionsGranted = false, proxyAccepted = false)
                val bt = BluetoothHidTransport(gw, InMemoryBtTrustRepo(), scope, proxyTimeoutMs = 50L, maxProxyRetries = 1)
                val router = ActiveTransportRouter(wifi, bt, scope, initialChannel = ConnectionChannel.BLUETOOTH)

                assertFalse(bt.isReadyForStartupAutoConnect())
                bt.initializeProfileWithRetries()
                assertEquals(ConnectionChannel.BLUETOOTH, router.activeChannel.value)
                assertTrue(router.connectionState.value is ConnectionState.Disconnected)
            } finally {
                scope.cancel()
            }
        }
    }
}
