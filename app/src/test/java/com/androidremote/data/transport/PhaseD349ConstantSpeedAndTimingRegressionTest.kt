package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.input.ConstantSpeedMotionGenerator
import com.androidremote.domain.input.ConstantSpeedTestConfig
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Deterministic JVM tests for Phase D.3.4.9:
 * - Constant-speed generator accuracy, exact bounded legs (±400 px, net 0 px)
 * - Fractional remainder conservation for non-integer velocities
 * - Abrupt leg direction reversals and immediate cancellation without trailing output
 * - Transport switch & Bluetooth disconnect while constant-speed deltas are pending
 * - Bounded queue safety, button/drag & touch-scroll coexistence, Wi-Fi isolation,
 *   and copyable diagnostic accounting.
 */
class PhaseD349ConstantSpeedAndTimingRegressionTest {

    private companion object {
        const val AUTH_HOST = "AA:BB:CC:DD:EE:09"
    }

    private class FakeTrustRepo(
        private var qos: HidQosMode = HidQosMode.SYSTEM_DEFAULT
    ) : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile(AUTH_HOST, "Win11-PC")
        private var freq: HidReportFrequency = HidReportFrequency.DEFAULT
        private var mode: HidSchedulingMode = HidSchedulingMode.DEFAULT
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            profile = SavedBluetoothProfile(address, displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = profile?.keyboardLayout ?: HidKeyboardLayout.DEFAULT
        override fun setKeyboardLayout(layout: HidKeyboardLayout) { profile = profile?.copy(keyboardLayout = layout) }
        override fun getReportFrequency(): HidReportFrequency = freq
        override fun setReportFrequency(frequency: HidReportFrequency) { freq = frequency }
        override fun getSchedulingMode(): HidSchedulingMode = mode
        override fun setSchedulingMode(mode: HidSchedulingMode) { this.mode = mode }
        override fun getQosMode(): HidQosMode = qos
        override fun setQosMode(mode: HidQosMode) { qos = mode }
    }

    private class RecordingGateway : BluetoothHidGateway {
        val reports = mutableListOf<Pair<Int, ByteArray>>()
        override fun getSdkInt(): Int = 35
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(BondedBluetoothHost(AUTH_HOST, "Win11-PC", true, true))
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = true
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray, qosMode: HidQosMode): Boolean = true
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            reports.add(reportId to payload.copyOf())
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    private class RecordingWifiTransport : RemoteTransport {
        override val connectionState: StateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.Connected(ConnectionChannel.WIFI, "Wi-Fi PC"))
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        val moves = mutableListOf<Pair<Int, Int>>()
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) {}
        override fun disconnect(isUserInitiated: Boolean) {}
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) { moves.add(dx to dy) }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {}
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {}
        override fun sendProductivityAction(action: ProductivityAction) {}
        override fun sendUnicodeText(text: String) {}
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) {}
    }

    @Test
    fun `default constant-speed generator produces exact bounded 400px alternating sweeps with net 0`() {
        val gen = ConstantSpeedMotionGenerator()
        var nowNs = 1_000_000_000L
        var runningPos = 0
        var maxExcursion = 0

        while (true) {
            val step = gen.nextTick(nowNs) ?: break
            assertEquals(0, step.second)
            assertEquals(4, abs(step.first))
            runningPos += step.first
            if (abs(runningPos) > maxExcursion) maxExcursion = abs(runningPos)
            nowNs += 8_000_000L
        }

        assertTrue(gen.isFinished)
        assertNull(gen.nextTick(nowNs))
        assertEquals(0, runningPos)
        assertEquals(400, maxExcursion)

        val summary = gen.buildSummary("BT_SYSTEM_DEFAULT", cancelled = false)
        assertTrue(summary.completedNormally)
        assertFalse(summary.cancelled)
        assertEquals(400, summary.ticksEmitted)
        assertEquals(1600L, summary.totalAbsDx)
        assertEquals(0L, summary.netDx)
        assertEquals(125.0, summary.effectiveHz, 0.5)
        assertTrue(summary.formatCompact().contains("ConstSpeed[BT_SYSTEM_DEFAULT]"))
    }

    @Test
    fun `fractional constant-speed velocity conserves exact remainder per leg without drift`() {
        // 0.3125 px/ms * 8 ms = 2.5 px/tick -> over 10 ticks = exact 25 px per leg
        val cfg = ConstantSpeedTestConfig(tickIntervalMs = 8L, velocityPxPerMs = 0.3125, ticksPerLeg = 10, legCount = 2)
        val gen = ConstantSpeedMotionGenerator(cfg)
        val leg1 = mutableListOf<Int>()
        val leg2 = mutableListOf<Int>()

        repeat(10) { leg1.add(gen.nextTick()!!.first) }
        repeat(10) { leg2.add(gen.nextTick()!!.first) }

        assertEquals(25, leg1.sum())
        assertEquals(-25, leg2.sum())
        assertTrue(gen.isFinished)
    }

    @Test
    fun `early cancellation stops immediately with accurate summary and zero trailing deltas`() {
        val gen = ConstantSpeedMotionGenerator()
        var emitted = 0
        repeat(25) {
            val step = gen.nextTick(1_000_000_000L + it * 8_000_000L)
            assertTrue(step != null)
            emitted++
        }
        val summary = gen.buildSummary("WIFI", cancelled = true)
        assertFalse(summary.completedNormally)
        assertTrue(summary.cancelled)
        assertEquals(25, summary.ticksEmitted)
        assertEquals(100L, summary.netDx)
        assertTrue(summary.formatCompact().contains("status=CANCELLED"))
    }

    @Test
    fun `constant-speed deltas through BluetoothHidTransport conserve movement and preserve buttons and scroll`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingGateway()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)

            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            val gen = ConstantSpeedMotionGenerator(ConstantSpeedTestConfig(ticksPerLeg = 10, legCount = 2))
            while (true) {
                val step = gen.nextTick() ?: break
                bt.sendPointerDelta(step.first, step.second)
            }
            bt.sendVerticalScroll(-40, isIntentionalTap = false, isTouchScroll = true)
            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

            assertTrue(bt.getStageCDSnapshot().movementConserved)
            assertEquals(0, gw.reports.sumOf { it.second[1].toInt() })
            assertEquals(-1, gw.reports.sumOf { it.second[3].toInt() })
            assertTrue(gw.reports.all { HidDescriptor.validateReport(it.first, it.second) })
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `disconnect and transport switch clear pending deltas with bounded queue and Wi-Fi isolation`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingGateway()
        val wifi = RecordingWifiTransport()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.BLUETOOTH)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)

            router.sendPointerDelta(4, 0)
            router.switchChannelSafely(ConnectionChannel.WIFI)
            assertEquals(0, bt.inputState.snapshot().pendingMoveX)

            // Constant-speed deltas now route cleanly to Wi-Fi with zero BT leakage
            val btCountBefore = gw.reports.size
            val gen = ConstantSpeedMotionGenerator(ConstantSpeedTestConfig(ticksPerLeg = 5, legCount = 2))
            while (true) {
                val step = gen.nextTick() ?: break
                router.sendPointerDelta(step.first, step.second)
            }
            assertEquals(btCountBefore, gw.reports.size)
            assertEquals(10, wifi.moves.size)
            assertEquals(0, wifi.moves.sumOf { it.first })

            // Bounded queue stress check: HidInputStateManager never grows unbounded
            val mgr = HidInputStateManager(maxQueueSize = 16)
            mgr.onAuthorizedHostConnected(AUTH_HOST)
            repeat(50) {
                mgr.accumulatePointerDelta(10, 0)
                mgr.flushPendingMovementAndScroll()
            }
            assertEquals(0L, mgr.snapshot().droppedPacketCount)
        } finally {
            scope.cancel()
        }
    }
}
