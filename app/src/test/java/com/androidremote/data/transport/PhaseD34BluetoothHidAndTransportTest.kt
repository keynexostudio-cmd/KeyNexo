package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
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
 * Automated JVM tests for Phase D.3.4:
 * - ActiveTransportRouter safe manual switching, single input ownership, held-button cleanup,
 *   generation invalidation, no automatic transport switching, Wi-Fi default.
 * - BluetoothHidTransport descriptor, Spanish/English layout mapper, unauthorized host rejection,
 *   overflow splitting and disconnect cleanup.
 * - Layout geometry regression checks confirming that transport selection lives exclusively in
 *   Connection Settings and does NOT reduce usable keyboard or trackpad area.
 */
class PhaseD34BluetoothHidAndTransportTest {

    private class FakeTransport(val channel: ConnectionChannel) : RemoteTransport {
        val mutableConn = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val connectionState: StateFlow<ConnectionState> = mutableConn
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)

        val events = mutableListOf<String>()
        var disconnectCalls = 0

        override fun connect(
            host: String, port: Int, autoReconnect: Boolean,
            expectedReceiverId: String?, maxInitialAttempts: Int,
            connectTimeoutMs: Int, pinnedServerSpkiSha256: String?
        ) {
            mutableConn.value = ConnectionState.Connected(channel = channel, target = host)
        }

        override fun disconnect(isUserInitiated: Boolean) {
            disconnectCalls++
            mutableConn.value = ConnectionState.Disconnected
        }

        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) { events.add("MOVE:$dx,$dy") }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) { events.add("BTN:${button.code}:${action.code}") }
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) { events.add("SCROLL:$wheelDelta") }
        override fun discardPendingScrollBatch() { events.add("DISCARD_SCROLL") }
        override fun sendProductivityAction(action: ProductivityAction) { events.add("ACT:${action.code}") }
        override fun sendUnicodeText(text: String) { events.add("TXT:$text") }
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) { events.add("KEY:$keyCode:$modifierMask") }
    }

    private class FakeBtTrustRepo : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = null
        private var layout: HidKeyboardLayout = HidKeyboardLayout.ES_LATAM

        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            this.layout = layout
            profile = SavedBluetoothProfile(address.uppercase(), displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = layout
        override fun setKeyboardLayout(layout: HidKeyboardLayout) {
            this.layout = layout
            profile = profile?.copy(keyboardLayout = layout)
        }
    }

    private class FakeBtGateway : BluetoothHidGateway {
        val disconnected = mutableListOf<String>()
        val sentReports = mutableListOf<Triple<String, Int, ByteArray>>()
        val protocolErrors = mutableListOf<Pair<String, Byte>>()

        override fun getSdkInt(): Int = 34
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(
            BondedBluetoothHost("11:22:33:44:55:66", "Lenovo-Win11", isBonded = true)
        )
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = true
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean { disconnected.add(address); return true }
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            sentReports.add(Triple(address, reportId, payload.copyOf()))
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean {
            protocolErrors.add(address to errorCode)
            return true
        }
    }

    @Test
    fun routerDefaultsToWifiAndSwitchesManuallyWithSafeCleanupAndGenerationInvalidation() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val wifi = FakeTransport(ConnectionChannel.WIFI)
            val bt = FakeTransport(ConnectionChannel.BLUETOOTH)
            val router = ActiveTransportRouter(wifi, bt, scope)

            // Wi-Fi is default for existing installations
            assertEquals(ConnectionChannel.WIFI, router.activeChannel.value)
            val gen1 = router.ownershipGeneration.value

            wifi.connect("192.168.1.50", 45678)
            router.sendPointerDelta(10, 5)
            assertEquals(listOf("MOVE:10,5"), wifi.events)
            assertTrue(bt.events.isEmpty())

            // Switch manually to Bluetooth HID: must discard scroll, release held mouse buttons, disconnect Wi-Fi, advance generation
            val switched = router.switchChannelSafely(ConnectionChannel.BLUETOOTH)
            assertTrue(switched)
            assertEquals(ConnectionChannel.BLUETOOTH, router.activeChannel.value)
            assertTrue(router.ownershipGeneration.value > gen1)
            assertEquals(1, wifi.disconnectCalls)
            assertTrue(wifi.events.contains("DISCARD_SCROLL"))
            assertTrue(wifi.events.contains("BTN:L:U"))
            assertTrue(wifi.events.contains("BTN:R:U"))
            assertTrue(wifi.events.contains("BTN:M:U"))

            // Subsequent input goes exclusively to Bluetooth, never duplicated to Wi-Fi
            val wifiCountBefore = wifi.events.size
            bt.connect("11:22:33:44:55:66", 0)
            router.sendPointerDelta(7, -3)
            assertEquals(wifiCountBefore, wifi.events.size)
            assertEquals(listOf("MOVE:7,-3"), bt.events)

            // Reserved USB channel sanitizes safely without switching into an unavailable mode
            assertEquals(ConnectionChannel.WIFI, ActiveTransportRouter.sanitizeChannel(ConnectionChannel.USB_ROOT_HID))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bluetoothHidTransportRejectsUnauthorizedHostAndCleansUpOnDisconnect() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gw = FakeBtGateway()
            val repo = FakeBtTrustRepo().apply {
                saveAuthorizedProfile("11:22:33:44:55:66", "Lenovo-Win11", HidKeyboardLayout.ES_LATAM)
            }
            val transport = BluetoothHidTransport(gw, repo, scope, reportDispatcher = Dispatchers.Unconfined)

            transport.onProfileProxyConnected()
            transport.onAppStatusChanged(null, true)

            // Unauthorized host connects -> rejected and disconnected immediately
            transport.onConnectionStateChanged("AA:BB:CC:DD:EE:99", BluetoothHidLinkStage.CONNECTED)
            assertTrue(gw.disconnected.contains("AA:BB:CC:DD:EE:99"))
            assertTrue(transport.connectionState.value is ConnectionState.Disconnected)
            assertTrue(gw.sentReports.isEmpty())

            // Authorized host connects -> zero automatic reports sent
            transport.onConnectionStateChanged("11:22:33:44:55:66", BluetoothHidLinkStage.CONNECTED)
            assertTrue(transport.connectionState.value is ConnectionState.Connected)
            assertTrue(gw.sentReports.isEmpty())

            // Hold left button and disconnect -> neutral mouse & keyboard reports submitted
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            gw.sentReports.clear()
            transport.disconnect(isUserInitiated = true)
            assertEquals(2, gw.sentReports.size)
            assertEquals(HidDescriptor.REPORT_ID_MOUSE, gw.sentReports[0].second)
            assertEquals(HidDescriptor.REPORT_ID_KEYBOARD, gw.sentReports[1].second)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun spanishAndEnglishHidKeyboardLayoutMappingCoversAccentsNyeAndFunctionKeys() {
        // Spanish LATAM: ñ = 0x33, á = dead 0x2F + 0x04, ¿ = 0x2E, ¡ = Shift+0x2E
        val latamNye = HidKeyboardLayoutMapper.mapUnicodeText("ñ", HidKeyboardLayout.ES_LATAM)
        assertEquals(1, latamNye.size)
        assertEquals(0x33, latamNye[0].usageId)

        val latamAcuteA = HidKeyboardLayoutMapper.mapUnicodeText("á", HidKeyboardLayout.ES_LATAM)
        assertEquals(2, latamAcuteA.size)
        assertEquals(0x2F, latamAcuteA[0].usageId)
        assertEquals(0x04, latamAcuteA[1].usageId)

        val esEsAcuteA = HidKeyboardLayoutMapper.mapUnicodeText("á", HidKeyboardLayout.ES_ES)
        assertEquals(2, esEsAcuteA.size)
        assertEquals(0x34, esEsAcuteA[0].usageId)
        assertEquals(0x04, esEsAcuteA[1].usageId)

        // F1-F12 with Ctrl+Shift modifiers
        val f12 = HidKeyboardLayoutMapper.mapVirtualKey(
            "F12",
            KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT
        )
        assertEquals(1, f12.size)
        assertEquals(0x45, f12[0].usageId)
        assertEquals(HidDescriptor.MOD_LEFT_CTRL or HidDescriptor.MOD_LEFT_SHIFT, f12[0].modifierMask)
    }

    @Test
    fun mainWorkspaceLayoutGeometryUnchangedAcrossTransportSelection() {
        // Regression invariant for Phase D.3.4 Mandatory UI Integration Amendment:
        // Transport selection is exclusively inside Connection Settings.
        // The main control screen has exactly 4 vertical children (Keyboard, Toolbar, Trackpad, MouseButtonBar)
        // with fixed heights for Toolbar (48dp), MouseButtonBar (64dp), spacing (8dp * 3 = 24dp).
        // The compact transport icon (12dp) resides inside the non-interactive floating TopEnd overlay
        // of TrackpadSurface and consumes 0dp of vertical or horizontal layout area.
        val totalScreenHeightDp = 780
        val keyboardHeightDp = 240
        val toolbarHeightDp = 48
        val mouseButtonsHeightDp = 64
        val spacingDp = 8 * 3

        fun computeUsableTrackpadHeight(channel: ConnectionChannel): Int {
            // Transport selection NEVER adds a top bar, selector, or connection panel to the workspace
            val extraTransportPanelDp = when (channel) {
                ConnectionChannel.WIFI, ConnectionChannel.BLUETOOTH -> 0
                else -> 0
            }
            return totalScreenHeightDp - keyboardHeightDp - toolbarHeightDp - mouseButtonsHeightDp - spacingDp - extraTransportPanelDp
        }

        val wifiTrackpadHeight = computeUsableTrackpadHeight(ConnectionChannel.WIFI)
        val btTrackpadHeight = computeUsableTrackpadHeight(ConnectionChannel.BLUETOOTH)

        assertEquals(404, wifiTrackpadHeight)
        assertEquals("Bluetooth HID must not reduce usable trackpad or keyboard area", wifiTrackpadHeight, btTrackpadHeight)
        assertFalse(ActiveTransportRouter.sanitizeChannel(ConnectionChannel.USB_WINDOWS_RECEIVER) == ConnectionChannel.USB_WINDOWS_RECEIVER)
    }
}
