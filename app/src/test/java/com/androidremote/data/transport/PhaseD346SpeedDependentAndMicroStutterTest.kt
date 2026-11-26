package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.MotionSpeedCategory
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.hid.SpeedBucketedTelemetry
import com.androidremote.domain.input.MovementSuppressionReason
import com.androidremote.domain.input.PointerMovementProcessor
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.PointerMovementConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Deterministic JVM synthetic and regression tests for Phase D.3.4.6:
 * Speed-dependent Android telemetry, acceleration behavior, HID ±127 splitting,
 * residual conservation, report ordering, button-held & scroll coexistence,
 * Direct & Hybrid scheduling preservation, and diagnostics reset.
 *
 * NOTE: These are deterministic synthetic JVM tests, not real-device measurements.
 */
class PhaseD346SpeedDependentAndMicroStutterTest {

    private companion object {
        const val TEST_HOST = "AA:BB:CC:DD:EE:06"
    }

    private class FakeTrustRepo(
        private var mode: HidSchedulingMode = HidSchedulingMode.DIRECT_EVENT_DRIVEN,
        private var freq: HidReportFrequency = HidReportFrequency.HZ_120
    ) : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile(TEST_HOST, "Test-PC")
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
    }

    private class RecordingGateway : BluetoothHidGateway {
        val reports = mutableListOf<Pair<Int, ByteArray>>()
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
            reports.add(reportId to payload.copyOf())
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    private fun withConnectedBt(
        mode: HidSchedulingMode = HidSchedulingMode.DIRECT_EVENT_DRIVEN,
        clockNs: () -> Long = { System.nanoTime() },
        block: (RecordingGateway, BluetoothHidTransport) -> Unit
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingGateway()
        val bt = BluetoothHidTransport(
            gateway = gw,
            trustRepo = FakeTrustRepo(mode = mode),
            scope = scope,
            reportDispatcher = Dispatchers.Unconfined,
            clockNs = clockNs
        )
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)
            block(gw, bt)
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }

    // 1, 2, 3, 16: Slow, Medium, Fast speed category classification and acceleration scaling
    @Test
    fun `01_02_03_16 speed categories classify slow medium fast accurately and track accel gain`() {
        assertEquals(MotionSpeedCategory.SLOW, MotionSpeedCategory.classify(0.15f))
        assertEquals(MotionSpeedCategory.MEDIUM, MotionSpeedCategory.classify(0.75f))
        assertEquals(MotionSpeedCategory.FAST, MotionSpeedCategory.classify(2.40f))

        var fakeNowNs = 1_000_000_000L
        val telemetry = SpeedBucketedTelemetry(clockNs = { fakeNowNs })

        // Slow: 0.20 px/ms, accel=1.02, out=1
        repeat(10) {
            fakeNowNs += 8_400_000L
            val cat = telemetry.recordStageAB(1.6f, 0.20f, 1.02f, 1, 0, isDeadZone = false, isSubpixelSuppressed = false)
            assertEquals(MotionSpeedCategory.SLOW, cat)
        }
        // Medium: 0.80 px/ms, accel=1.09, out=6
        repeat(10) {
            fakeNowNs += 8_400_000L
            val cat = telemetry.recordStageAB(6.7f, 0.80f, 1.09f, 6, 0, isDeadZone = false, isSubpixelSuppressed = false)
            assertEquals(MotionSpeedCategory.MEDIUM, cat)
        }
        // Fast: 2.50 px/ms, accel=1.28, out=23
        repeat(10) {
            fakeNowNs += 8_400_000L
            val cat = telemetry.recordStageAB(21.0f, 2.50f, 1.28f, 23, 0, isDeadZone = false, isSubpixelSuppressed = false)
            assertEquals(MotionSpeedCategory.FAST, cat)
        }

        val snap = telemetry.snapshot()
        assertEquals(10L, snap.slow.sampleCount)
        assertEquals(10L, snap.medium.sampleCount)
        assertEquals(10L, snap.fast.sampleCount)
        assertTrue(snap.fast.avgAccelGain > snap.medium.avgAccelGain)
        assertTrue(snap.medium.avgAccelGain > snap.slow.avgAccelGain)
        assertTrue(snap.fast.outMag.p95 > snap.medium.outMag.p95)
        assertTrue(snap.medium.outMag.p95 > snap.slow.outMag.p95)
    }

    // 4 & 5: Constant speed with uniform vs irregular event timing
    @Test
    fun `04_05 constant speed uniform vs irregular timing reflected in btIntervalMs`() {
        var nowNs = 1_000_000_000L
        val uniform = SpeedBucketedTelemetry(clockNs = { nowNs })
        repeat(20) {
            nowNs += 8_000_000L
            uniform.recordHidSubmission(
                MotionSpeedCategory.MEDIUM, nowNs, nowNs + 1_000_000L, nowNs - 200_000L, 1, 5, 0, false, true
            )
        }

        val irregular = SpeedBucketedTelemetry(clockNs = { nowNs })
        repeat(20) { i ->
            val dtMs = if (i % 2 == 0) 2L else 28L
            nowNs += dtMs * 1_000_000L
            irregular.recordHidSubmission(
                MotionSpeedCategory.MEDIUM, nowNs, nowNs + 1_000_000L, nowNs - 200_000L, 1, 5, 0, false, true
            )
        }

        val uSnap = uniform.snapshot().medium
        val iSnap = irregular.snapshot().medium
        assertTrue(uSnap.btIntervalMs.p95 <= 8.5)
        assertTrue(iSnap.btIntervalMs.p95 >= 27.0)
        assertEquals(5.0, uSnap.hidMag.p50, 0.01)
        assertEquals(5.0, iSnap.hidMag.p50, 0.01)
    }

    // 6 & 7: Large movements and HID ±127 splitting tracked accurately
    @Test
    fun `06_07 large movement splits within signed 8-bit HID bounds and increments split counter`() = withConnectedBt { gw, bt ->
        bt.recordInputSpeedCategory(MotionSpeedCategory.FAST)
        bt.sendPointerDelta(300, -140)

        val sumDx = gw.reports.sumOf { it.second[1].toInt() }
        val sumDy = gw.reports.sumOf { it.second[2].toInt() }
        assertEquals(300, sumDx)
        assertEquals(-140, sumDy)
        assertTrue(gw.reports.size >= 3)
        assertTrue(gw.reports.all { HidDescriptor.validateReport(it.first, it.second) })
        assertTrue(bt.getSpeedBreakdownSnapshot().fast.hidSplitCount >= 1L)
    }

    // 8: Fractional residual conservation & suppression reason separation
    @Test
    fun `08 fractional residual conserved and dead-zone vs subpixel suppression distinguished`() {
        val processor = PointerMovementProcessor(
            PointerMovementConfig(sensitivity = 0.50f, accelerationFactor = 0f, smoothingFactor = 0f, deadZonePx = 0.12f)
        )
        processor.onTouchStart()

        var dzCount = 0
        var subCount = 0
        var outSumX = 0

        // 1 dead-zone tremor
        processor.processDeltaWithMetrics(0.05f, 0.02f) { _, _, _, _, _, supp ->
            if (supp == MovementSuppressionReason.DEAD_ZONE) dzCount++
        }
        // 20 sub-pixel moves of 0.50 px * 0.50 sensitivity = 0.25 px each -> exact 5 px total
        repeat(20) {
            val out = processor.processDeltaWithMetrics(0.50f, 0f) { _, _, _, _, _, supp ->
                if (supp == MovementSuppressionReason.SUBPIXEL_REMAINDER) subCount++
            }
            if (out != null) outSumX += out.first
        }

        assertEquals(1, dzCount)
        assertEquals(15, subCount)
        assertEquals(5, outSumX)
    }

    // 9: Movement reversal preserves exact net displacement
    @Test
    fun `09 movement reversal conserves net displacement without phantom drift`() = withConnectedBt { gw, bt ->
        bt.sendPointerDelta(15, 10)
        bt.sendPointerDelta(-15, -10)

        assertEquals(0, gw.reports.sumOf { it.second[1].toInt() })
        assertEquals(0, gw.reports.sumOf { it.second[2].toInt() })
        assertTrue(bt.getStageCDSnapshot().movementConserved)
    }

    // 10 & 11: Report ordering and button-held movement
    @Test
    fun `10_11 button down then movement then button up preserves strict ordering and button mask`() = withConnectedBt { gw, bt ->
        bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        bt.sendPointerDelta(10, 5)
        bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

        assertEquals(3, gw.reports.size)
        assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, gw.reports[0].second[0].toInt() and 0xFF)
        assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, gw.reports[1].second[0].toInt() and 0xFF)
        assertEquals(10, gw.reports[1].second[1].toInt())
        assertEquals(0, gw.reports[2].second[0].toInt() and 0xFF)
    }

    // 12: Bluetooth scroll alongside movement
    @Test
    fun `12 touch-scroll alongside pointer movement preserves both without interference`() = withConnectedBt { gw, bt ->
        bt.sendPointerDelta(8, 0)
        bt.sendVerticalScroll(-40, isIntentionalTap = false, isTouchScroll = true)
        bt.sendPointerDelta(8, 0)

        assertEquals(16, gw.reports.sumOf { it.second[1].toInt() })
        assertEquals(-1, gw.reports.sumOf { it.second[3].toInt() })
    }

    // 13 & 14: Direct event-driven default & Hybrid scheduling preservation
    @Test
    fun `13_14 direct mode is default and switching to hybrid and back works safely`() = withConnectedBt { gw, bt ->
        assertEquals(HidSchedulingMode.DIRECT_EVENT_DRIVEN, HidSchedulingMode.DEFAULT)
        assertEquals(HidSchedulingMode.DIRECT_EVENT_DRIVEN, bt.getSchedulingMode())

        bt.sendPointerDelta(6, 0)
        bt.setSchedulingMode(HidSchedulingMode.HYBRID)
        assertEquals(HidSchedulingMode.HYBRID, bt.getSchedulingMode())

        bt.setSchedulingMode(HidSchedulingMode.DIRECT_EVENT_DRIVEN)
        bt.sendPointerDelta(6, 0)
        assertEquals(12, gw.reports.sumOf { it.second[1].toInt() })
    }

    // 15 & 17: Diagnostics reset and Android telemetry conservation
    @Test
    fun `15_17 diagnostics reset clears speed buckets and stage CD conserves movement`() = withConnectedBt { _, bt ->
        bt.recordInputSpeedCategory(MotionSpeedCategory.FAST)
        bt.sendPointerDelta(40, -20)

        assertTrue(bt.getStageCDSnapshot().movementConserved)
        assertEquals(1L, bt.getSpeedBreakdownSnapshot().fast.hidReportsAccepted)

        bt.startNewMeasurementSession()
        val after = bt.getSpeedBreakdownSnapshot()
        assertEquals(0L, after.slow.hidReportsAccepted)
        assertEquals(0L, after.medium.hidReportsAccepted)
        assertEquals(0L, after.fast.hidReportsAccepted)
        assertEquals(0L, bt.getStageCDSnapshot().moveReportsAccepted)
    }
}
