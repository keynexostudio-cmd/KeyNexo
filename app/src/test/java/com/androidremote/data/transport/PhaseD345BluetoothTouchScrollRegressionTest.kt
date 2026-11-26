package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.hid.ScrollPipelineTelemetry
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhaseD345BluetoothTouchScrollRegressionTest {

    private companion object {
        const val TEST_HOST = "AA:BB:CC:DD:EE:05"
    }

    private class FakeTrustRepo(
        private var mode: HidSchedulingMode = HidSchedulingMode.DIRECT_EVENT_DRIVEN
    ) : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile(TEST_HOST, "Test-PC")
        private var freq: HidReportFrequency = HidReportFrequency.DEFAULT
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            profile = SavedBluetoothProfile(address, displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = profile?.keyboardLayout ?: HidKeyboardLayout.DEFAULT
        override fun setKeyboardLayout(layout: HidKeyboardLayout) {
            profile = profile?.copy(keyboardLayout = layout)
        }
        override fun getReportFrequency(): HidReportFrequency = freq
        override fun setReportFrequency(frequency: HidReportFrequency) { freq = frequency }
        override fun getSchedulingMode(): HidSchedulingMode = mode
        override fun setSchedulingMode(mode: HidSchedulingMode) { this.mode = mode }
    }

    private class RecordingHidGateway(var acceptReports: Boolean = true) : BluetoothHidGateway {
        val sentReports = mutableListOf<Pair<Int, ByteArray>>()
        override fun getSdkInt(): Int = 35
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(BondedBluetoothHost(TEST_HOST, "Test-PC", true, true))
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = true
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            if (!acceptReports) return false
            sentReports.add(reportId to payload.copyOf())
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true

        fun wheelNotches(): List<Int> = sentReports
            .filter { it.first == HidDescriptor.REPORT_ID_MOUSE && it.second[3].toInt() != 0 }
            .map { it.second[3].toInt() }
    }

    private class RecordingWifiTransport : RemoteTransport {
        override val connectionState: StateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.Connected(ConnectionChannel.WIFI, "Wi-Fi PC"))
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)

        val wifiScrollDeltas = mutableListOf<Int>()
        var discardedCount = 0

        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) {}
        override fun disconnect(isUserInitiated: Boolean) {}
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) {}
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {}
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {
            wifiScrollDeltas.add(wheelDelta)
        }
        override fun discardPendingScrollBatch() { discardedCount++ }
        override fun sendProductivityAction(action: ProductivityAction) {}
        override fun sendUnicodeText(text: String) {}
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) {}
    }

    /**
     * Deterministic mirror of ConnectionViewModel.onTrackpadVerticalScroll conversion math
     * (BASE_SCROLL_WHEEL_UNITS_PER_PX = 1.6f, MIN_SCROLL_WHEEL_STEP = 20, SCROLL_DEAD_ZONE_PX = 0.35f).
     */
    private class ScrollGestureFeeder(
        private val transport: RemoteTransport,
        var scrollSpeed: Float = PointerMovementConfig.DEFAULT_SCROLL_SPEED
    ) {
        private var residual = 0f
        fun feedRawDy(rawDy: Float) {
            if (abs(rawDy) < 0.35f) return
            val speed = scrollSpeed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)
            val units = -rawDy * 1.6f * speed
            if ((units > 0f && residual < 0f) || (units < 0f && residual > 0f)) {
                residual = 0f
            }
            residual += units
            val steps = (residual / 20f).toInt()
            if (steps != 0) {
                val delta = steps * 20
                residual -= delta
                transport.sendVerticalScroll(delta, isIntentionalTap = false, isTouchScroll = true)
            }
        }
    }

    private fun withConnectedBt(block: (CoroutineScope, RecordingHidGateway, BluetoothHidTransport) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingHidGateway()
        val bt = BluetoothHidTransport(
            gateway = gw,
            trustRepo = FakeTrustRepo(),
            scope = scope,
            reportDispatcher = Dispatchers.Unconfined
        )
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)
            block(scope, gw, bt)
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }

    // 1. Continuous upward touch-scroll
    @Test
    fun `01 continuous upward touch-scroll emits positive HID wheel notches`() = withConnectedBt { _, gw, bt ->
        val feeder = ScrollGestureFeeder(bt, scrollSpeed = 0.50f)
        repeat(20) { feeder.feedRawDy(-10f) } // 200 px up -> +160 units -> +4 HID notches

        val notches = gw.wheelNotches()
        assertEquals(4, notches.sum())
        assertTrue(notches.all { it > 0 })
    }

    // 2. Continuous downward touch-scroll
    @Test
    fun `02 continuous downward touch-scroll emits negative HID wheel notches`() = withConnectedBt { _, gw, bt ->
        val feeder = ScrollGestureFeeder(bt, scrollSpeed = 0.50f)
        repeat(20) { feeder.feedRawDy(10f) } // 200 px down -> -160 units -> -4 HID notches

        val notches = gw.wheelNotches()
        assertEquals(-4, notches.sum())
        assertTrue(notches.all { it < 0 })
    }

    // 3. Small repeated movements accumulating into wheel steps
    @Test
    fun `03 small repeated touch-scroll movements accumulate without loss`() = withConnectedBt { _, gw, bt ->
        bt.sendVerticalScroll(wheelDelta = -20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(0, gw.wheelNotches().size)
        assertEquals(-20, bt.inputState.snapshot().pendingTouchScrollUnits)

        bt.sendVerticalScroll(wheelDelta = -20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(-1), gw.wheelNotches())
        assertEquals(0, bt.inputState.snapshot().pendingTouchScrollUnits)
    }

    // 4. Short intentional gestures
    @Test
    fun `04 short intentional touch-scroll gesture emits visible HID wheel notch`() = withConnectedBt { _, gw, bt ->
        val feeder = ScrollGestureFeeder(bt, scrollSpeed = 0.50f)
        // 50 px gentle stroke (~18 dp) at default 50% scroll speed -> 40 units -> 1 notch
        repeat(10) { feeder.feedRawDy(5f) }
        assertEquals(-1, gw.wheelNotches().sum())
    }

    // 5. Slow scrolling
    @Test
    fun `05 slow scrolling at minimum speed still accumulates into wheel steps`() = withConnectedBt { _, gw, bt ->
        val feeder = ScrollGestureFeeder(bt, scrollSpeed = 0.10f)
        // 252 px at 0.10f -> 40.32 units (avoids IEEE-754 39.999996f float boundary) -> 1 notch
        repeat(252) { feeder.feedRawDy(1f) }
        assertEquals(-1, gw.wheelNotches().sum())
    }

    // 6. Fast scrolling
    @Test
    fun `06 fast scrolling produces proportional multi-notch wheel reports`() = withConnectedBt { _, gw, bt ->
        val feeder = ScrollGestureFeeder(bt, scrollSpeed = 1.50f)
        repeat(10) { feeder.feedRawDy(-25f) } // 250 px * 1.6 * 1.5 = 600 units -> 15 notches
        assertEquals(15, gw.wheelNotches().sum())
    }

    // 7. Direction reversal
    @Test
    fun `07 direction reversal clears opposite-sign touch-scroll remainder immediately`() = withConnectedBt { _, gw, bt ->
        bt.sendVerticalScroll(wheelDelta = 20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(20, bt.inputState.snapshot().pendingTouchScrollUnits)

        // Reverse immediately: old +20 must be cleared, not subtracted from -40
        bt.sendVerticalScroll(wheelDelta = -40, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(-1), gw.wheelNotches())
        assertEquals(0, bt.inputState.snapshot().pendingTouchScrollUnits)
    }

    // 8. Scroll followed by normal pointer movement
    @Test
    fun `08 scroll followed by pointer movement produces no phantom wheel events`() = withConnectedBt { _, gw, bt ->
        bt.sendVerticalScroll(wheelDelta = -60, isIntentionalTap = false, isTouchScroll = true) // -1 notch, -20 rem
        val wheelCountAfterScroll = gw.wheelNotches().size
        assertEquals(1, wheelCountAfterScroll)

        repeat(10) { bt.sendPointerDelta(5, -3) }

        // Pointer movement reports must have wheel == 0
        assertEquals(wheelCountAfterScroll, gw.wheelNotches().size)
        val moveReports = gw.sentReports.filter { it.second[1].toInt() != 0 || it.second[2].toInt() != 0 }
        assertTrue(moveReports.isNotEmpty())
        assertTrue(moveReports.all { it.second[3].toInt() == 0 })
    }

    // 9. Scroll while a mouse button is held
    @Test
    fun `09 touch-scroll while mouse button is held preserves button mask`() = withConnectedBt { _, gw, bt ->
        bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        bt.sendVerticalScroll(wheelDelta = -40, isIntentionalTap = false, isTouchScroll = true)

        val wheelReport = gw.sentReports.first { it.second[3].toInt() == -1 }
        assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, wheelReport.second[0].toInt() and 0xFF)
    }

    // 10. Scroll-arrow functionality preserved
    @Test
    fun `10 scroll arrows tap and repeat remain intact alongside touch-scroll`() = withConnectedBt { _, gw, bt ->
        // Arrow short tap (60 units, intentional tap -> guaranteed +1 notch)
        bt.sendVerticalScroll(wheelDelta = 60, isIntentionalTap = true, isTouchScroll = false)
        // Arrow repeat tick (120 units, non-touch -> 1 notch via 120 threshold)
        bt.sendVerticalScroll(wheelDelta = -120, isIntentionalTap = false, isTouchScroll = false)

        assertEquals(listOf(1, -1), gw.wheelNotches())
        val scrollDiag = bt.getScrollDiagnosticsSnapshot()
        assertEquals(2L, scrollDiag.arrowReportsSubmitted)
        assertEquals(0L, scrollDiag.touchReportsSubmitted)
    }

    // 11. Switching Wi-Fi to Bluetooth
    @Test
    fun `11 switching Wi-Fi to Bluetooth routes touch-scroll cleanly to Bluetooth`() = withConnectedBt { scope, gw, bt ->
        val wifi = RecordingWifiTransport()
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.WIFI)

        router.sendVerticalScroll(-20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(-20), wifi.wifiScrollDeltas)

        router.switchChannelSafely(ConnectionChannel.BLUETOOTH)
        assertTrue(wifi.discardedCount >= 1)

        router.sendVerticalScroll(-40, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(-1), gw.wheelNotches())
        assertEquals(listOf(-20), wifi.wifiScrollDeltas) // Wi-Fi untouched after switch
    }

    // 12. Switching Bluetooth to Wi-Fi
    @Test
    fun `12 switching Bluetooth to Wi-Fi discards pending BT touch-scroll and keeps Wi-Fi exact`() = withConnectedBt { scope, _, bt ->
        val wifi = RecordingWifiTransport()
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.BLUETOOTH)

        router.sendVerticalScroll(-20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(-20, bt.inputState.snapshot().pendingTouchScrollUnits)

        router.switchChannelSafely(ConnectionChannel.WIFI)
        assertEquals(0, bt.inputState.snapshot().pendingTouchScrollUnits)

        router.sendVerticalScroll(20, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(20), wifi.wifiScrollDeltas)
    }

    // 13. Disconnect and reconnect
    @Test
    fun `13 disconnect and reconnect clears residual and resumes touch-scroll cleanly`() = withConnectedBt { _, gw, bt ->
        bt.sendVerticalScroll(-20, isIntentionalTap = false, isTouchScroll = true)
        bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.DISCONNECTED)
        assertEquals(0, bt.inputState.snapshot().pendingTouchScrollUnits)

        // Ignored while disconnected
        bt.sendVerticalScroll(-80, isIntentionalTap = false, isTouchScroll = true)
        assertTrue(gw.wheelNotches().isEmpty())

        // Reconnect and verify clean resume
        bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)
        bt.sendVerticalScroll(-40, isIntentionalTap = false, isTouchScroll = true)
        assertEquals(listOf(-1), gw.wheelNotches())
    }

    // 14. No phantom wheel reports
    @Test
    fun `14 normal movement and zero deltas never generate phantom wheel reports`() = withConnectedBt { _, gw, bt ->
        bt.sendVerticalScroll(0, isIntentionalTap = false, isTouchScroll = true)
        repeat(15) { bt.sendPointerDelta(4, 2) }
        assertTrue(gw.wheelNotches().isEmpty())
    }

    // 15. No lost accumulated scroll from integer truncation
    @Test
    fun `15 fractional touch-scroll remainder is conserved across successive samples`() {
        val mgr = HidInputStateManager()
        mgr.onAuthorizedHostConnected(TEST_HOST)

        // Feed 7 x 20 = 140 units -> should yield 3 notches (120) + 20 remainder preserved
        var totalNotches = 0
        repeat(7) {
            mgr.accumulateTouchScrollDelta(20)
            val pkts = mgr.flushPendingMovementAndScroll()
            totalNotches += pkts.sumOf { it.payload[3].toInt() }
        }
        assertEquals(3, totalNotches)
        assertEquals(20, mgr.snapshot().pendingTouchScrollUnits)

        // One more 20 completes the 4th notch (160 total -> 4 notches, 0 remainder)
        mgr.accumulateTouchScrollDelta(20)
        totalNotches += mgr.flushPendingMovementAndScroll().sumOf { it.payload[3].toInt() }
        assertEquals(4, totalNotches)
        assertEquals(0, mgr.snapshot().pendingTouchScrollUnits)
    }

    // 16. Existing scroll speed settings respected
    @Test
    fun `16 higher scroll speed produces proportionally more HID wheel notches`() = withConnectedBt { scope, gwSlow, btSlow ->
        val slowFeeder = ScrollGestureFeeder(btSlow, scrollSpeed = 0.50f)

        val gwFast = RecordingHidGateway()
        val btFast = BluetoothHidTransport(
            gateway = gwFast,
            trustRepo = FakeTrustRepo(),
            scope = scope,
            reportDispatcher = Dispatchers.Unconfined
        )
        btFast.onProfileProxyConnected()
        btFast.onAppStatusChanged(null, true)
        btFast.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)
        val fastFeeder = ScrollGestureFeeder(btFast, scrollSpeed = 1.50f)

        repeat(20) {
            slowFeeder.feedRawDy(10f)
            fastFeeder.feedRawDy(10f)
        }

        val slowTotal = abs(gwSlow.wheelNotches().sum())
        val fastTotal = abs(gwFast.wheelNotches().sum())
        assertEquals(4, slowTotal)
        assertEquals(12, fastTotal)
        assertEquals(slowTotal * 3, fastTotal)
        btFast.disconnect()
    }

    // 17. HID signed 8-bit wheel bounds + ScrollPipelineTelemetry verification
    @Test
    fun `17 extreme touch-scroll splits within HID signed 8-bit bounds and updates telemetry`() = withConnectedBt { _, gw, bt ->
        // 200 notches * 40 = 8000 units -> must split into 127 + 73 = 200 (all valid signed 8-bit)
        bt.sendVerticalScroll(wheelDelta = 8000, isIntentionalTap = false, isTouchScroll = true)

        val notches = gw.wheelNotches()
        assertEquals(listOf(127, 73), notches)
        assertTrue(gw.sentReports.all { HidDescriptor.validateReport(it.first, it.second) })

        val diag = bt.getScrollDiagnosticsSnapshot()
        assertEquals(8000L, diag.touchAccumulatedUnits)
        assertEquals(200L, diag.touchWheelStepsGenerated)
        assertEquals(2L, diag.touchReportsSubmitted)
        assertEquals(0L, diag.touchReportsRejected)

        // Verify ScrollPipelineTelemetry gesture/rawPx counters
        val gestureTelemetry = ScrollPipelineTelemetry()
        gestureTelemetry.recordTouchGestureStart()
        gestureTelemetry.recordTouchRawSample(-25.5f)
        gestureTelemetry.recordTouchWheelReport(1, accepted = false)
        val snap = gestureTelemetry.snapshot()
        assertEquals(1L, snap.touchGesturesDetected)
        assertEquals(25.5, snap.touchRawDisplacementPx, 0.01)
        assertEquals(1L, snap.touchReportsRejected)
        assertTrue(snap.formatCompact().contains("ScrollDiag("))
    }
}
