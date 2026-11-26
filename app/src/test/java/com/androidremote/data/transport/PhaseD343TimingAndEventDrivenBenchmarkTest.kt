package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.hid.TouchAndProcessorTelemetry
import com.androidremote.domain.hid.TransportSubmissionTelemetry
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase D.3.4.3 Behavioral Tests & Controlled Synthetic Movement Benchmark.
 * NOTE: Uses deterministic fake clocks and simulated gateways — results are explicitly
 * labeled as JVM simulation and do NOT substitute for physical Poco F5 + Windows 11 validation.
 */
class PhaseD343TimingAndEventDrivenBenchmarkTest {

    private class FakeBtTrustRepo(
        var mode: HidSchedulingMode = HidSchedulingMode.HYBRID,
        var freq: HidReportFrequency = HidReportFrequency.HZ_120
    ) : BluetoothHostTrustRepository {
        var profile: SavedBluetoothProfile? = SavedBluetoothProfile("11:22:33:44:55:66", "DESKTOP-D12CDC7")
        var layout: HidKeyboardLayout = HidKeyboardLayout.ES_LATAM
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            profile = SavedBluetoothProfile(address.uppercase(), displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = layout
        override fun setKeyboardLayout(layout: HidKeyboardLayout) { this.layout = layout }
        override fun getReportFrequency(): HidReportFrequency = freq
        override fun setReportFrequency(frequency: HidReportFrequency) { this.freq = frequency }
        override fun getSchedulingMode(): HidSchedulingMode = mode
        override fun setSchedulingMode(mode: HidSchedulingMode) { this.mode = mode }
    }

    private class SimulatedGateway(
        private val onSubmitAdvanceClockNs: () -> Unit = {}
    ) : BluetoothHidGateway {
        val sentReports = mutableListOf<Triple<String, Int, ByteArray>>()
        var sendReturns: Boolean = true
        override fun getSdkInt(): Int = 35
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(
            BondedBluetoothHost("11:22:33:44:55:66", "DESKTOP-D12CDC7", isBonded = true)
        )
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = true
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            onSubmitAdvanceClockNs()
            sentReports.add(Triple(address, reportId, payload.copyOf()))
            return sendReturns
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    @Test
    fun activeMotionAndIdlePausesAreStrictlySeparatedAndPendingStallsDetected() {
        var nowNs = 1_000_000_000L
        val telemetry = TransportSubmissionTelemetry(clockNs = { nowNs })

        // 5 active continuous moves spaced 10 ms apart (submit = 3 ms, pending age = 1 ms)
        for (i in 0 until 5) {
            val firstPending = nowNs - 1_000_000L
            telemetry.recordInputEnqueued(4, -2)
            telemetry.recordMoveSubmission(
                submitStartNs = nowNs,
                submitEndNs = nowNs + 3_000_000L,
                firstPendingEventNs = firstPending,
                mergedSamples = 1,
                dx = 4,
                dy = -2,
                accepted = true
            )
            nowNs += 10_000_000L
        }

        // Natural 220 ms finger pause (NOT a scheduler stall because pending age is only 1 ms!)
        nowNs += 220_000_000L
        telemetry.recordInputEnqueued(3, 1)
        telemetry.recordMoveSubmission(
            submitStartNs = nowNs,
            submitEndNs = nowNs + 3_000_000L,
            firstPendingEventNs = nowNs - 1_000_000L,
            mergedSamples = 1,
            dx = 3,
            dy = 1,
            accepted = true
        )

        // Genuine 35 ms stall while movement WAS pending -> must increment pendingMovementStalls!
        nowNs += 40_000_000L
        telemetry.recordInputEnqueued(5, 0)
        telemetry.recordMoveSubmission(
            submitStartNs = nowNs,
            submitEndNs = nowNs + 3_000_000L,
            firstPendingEventNs = nowNs - 35_000_000L,
            mergedSamples = 2,
            dx = 5,
            dy = 0,
            accepted = true
        )

        val snap = telemetry.snapshot()
        // 4 active 10ms intervals + 1 active 40ms interval = 5 active intervals; 220ms pause counted as idle!
        assertEquals(5L, snap.activeMoveIntervalsMs.sampleCount)
        assertEquals(1L, snap.idlePauseCount)
        assertEquals(1L, snap.pendingMovementStalls)
        assertTrue(snap.activeMoveIntervalsMs.max <= 60.0)
        assertTrue(snap.movementConserved)
        assertEquals(7L, snap.moveReportsAccepted)
    }

    @Test
    fun stageABTouchAndProcessorTelemetrySeparatesGesturesAndMeasuresSuppression() {
        var nowNs = 2_000_000_000L
        val ab = TouchAndProcessorTelemetry(clockNs = { nowNs })
        ab.onGestureStart()
        ab.recordTouchSample(procDurationNs = 50_000L, outDx = 3, outDy = -1)
        nowNs += 8_333_333L
        ab.recordTouchSample(procDurationNs = 60_000L, outDx = null, outDy = null) // suppressed by dead zone / rounding
        nowNs += 8_333_333L
        ab.recordTouchSample(procDurationNs = 55_000L, outDx = 2, outDy = 4)

        val snap = ab.snapshot()
        assertEquals(1L, snap.gestureCount)
        assertEquals(3L, snap.rawSamples)
        assertEquals(1L, snap.suppressedSamples)
        assertEquals(5L, snap.processedSumDx)
        assertEquals(3L, snap.processedSumDy)
        assertTrue(snap.effectiveTouchHz in 115.0..125.0)
    }

    @Test
    fun controlledSyntheticBenchmarkConservesMovementAcrossDirectAndHybridModes() {
        val sampleRatesHz = listOf(60, 90, 120, 125)
        for (mode in listOf(HidSchedulingMode.HYBRID, HidSchedulingMode.DIRECT_EVENT_DRIVEN)) {
            for (rateHz in sampleRatesHz) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                try {
                    var clockNs = 10_000_000_000L
                    val stepNs = (1_000_000_000L / rateHz)
                    // Simulate realistic 3.0 ms Binder IPC submission duration (matching Poco F5 diagnostic)
                    val gw = SimulatedGateway(onSubmitAdvanceClockNs = { clockNs += 3_000_000L })
                    val repo = FakeBtTrustRepo(mode = mode, freq = HidReportFrequency.fromHz(rateHz))
                    val transport = BluetoothHidTransport(
                        gateway = gw,
                        trustRepo = repo,
                        scope = scope,
                        reportDispatcher = Dispatchers.Unconfined,
                        clockNs = { clockNs }
                    )
                    transport.onProfileProxyConnected()
                    transport.onAppStatusChanged(null, true)
                    transport.onConnectionStateChanged("11:22:33:44:55:66", BluetoothHidLinkStage.CONNECTED)

                    // 40 synthetic samples including slow precision, fast motion, and direction reversals
                    var expectedDx = 0
                    var expectedDy = 0
                    for (i in 0 until 40) {
                        val dx = when {
                            i < 10 -> 1           // slow precision
                            i < 25 -> 18          // fast continuous
                            else -> -12           // direction reversal
                        }
                        val dy = if (i % 2 == 0) 2 else -1
                        expectedDx += dx
                        expectedDy += dy
                        transport.sendPointerDelta(dx, dy)
                        clockNs += stepNs
                    }

                    val snap = transport.getStageCDSnapshot()
                    assertTrue("Movement must be 100% conserved ($mode @ ${rateHz}Hz)", snap.movementConserved)
                    assertEquals(expectedDx.toLong(), snap.submittedSumDx)
                    assertEquals(expectedDy.toLong(), snap.submittedSumDy)
                    assertTrue(snap.moveReportsAccepted > 0L)
                } finally {
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun sessionResetClearsMetricsWithoutDisconnectingAndModeSwitchPreservesHeldButtons() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var clockNs = 5_000_000_000L
            val gw = SimulatedGateway()
            val repo = FakeBtTrustRepo(mode = HidSchedulingMode.HYBRID)
            val transport = BluetoothHidTransport(
                gateway = gw,
                trustRepo = repo,
                scope = scope,
                reportDispatcher = Dispatchers.Unconfined,
                clockNs = { clockNs }
            )
            transport.onProfileProxyConnected()
            transport.onAppStatusChanged(null, true)
            transport.onConnectionStateChanged("11:22:33:44:55:66", BluetoothHidLinkStage.CONNECTED)

            // Hold left mouse button, send movement, then switch scheduling mode -> held button must remain intact!
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            transport.sendPointerDelta(6, 4)
            clockNs += 10_000_000L
            assertEquals(1L, transport.getStageCDSnapshot().moveReportsAccepted)

            // Reset session without disconnecting
            transport.startNewMeasurementSession()
            assertTrue(transport.connectionState.value is ConnectionState.Connected)
            assertEquals(0L, transport.getStageCDSnapshot().moveReportsAccepted)

            // Switch to DIRECT_EVENT_DRIVEN and persist
            transport.setSchedulingMode(HidSchedulingMode.DIRECT_EVENT_DRIVEN)
            assertEquals(HidSchedulingMode.DIRECT_EVENT_DRIVEN, repo.getSchedulingMode())
            assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, transport.inputState.snapshot().mouseButtonMask)

            // Subsequent movement preserves held button mask
            gw.sentReports.clear()
            transport.sendPointerDelta(3, -2)
            assertEquals(1, gw.sentReports.size)
            assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT.toByte(), gw.sentReports[0].third[0])
        } finally {
            scope.cancel()
        }
    }
}
