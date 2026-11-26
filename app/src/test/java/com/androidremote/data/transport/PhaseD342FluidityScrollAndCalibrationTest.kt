package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BluetoothHidPerfTracker
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidCapabilityStatus
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.input.PointerMovementProcessor
import com.androidremote.domain.model.IndependentTransportCalibrationManager
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.PointerInertiaConfig
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.domain.model.TransportPointerCalibration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral JVM tests for Phase D.3.4.2:
 * - Short-tap Up/Down scroll arrow fix (sub-120 WHEEL_DELTA never truncated to 0, release never drops tap)
 * - Sustained arrow scroll, scroll strip fractional accumulation, direction change residual clearing
 * - Held mouse button mask preserved during movement and scroll; button UP never evicted on queue saturation
 * - Signed movement splitting & conservation, fractional low-speed precision, high-speed displacement
 * - Hybrid event-driven scheduler & aggregate timing telemetry
 * - Independent Wi-Fi and Bluetooth calibration, safe first-run migration, scoped reset
 * - Improved registerApp() conflict diagnostic message
 *
 * NOTE: These are deterministic JVM / simulated-adapter tests; they do not substitute for
 * physical fluidity validation on Xiaomi Poco F5 + Windows 11.
 */
class PhaseD342FluidityScrollAndCalibrationTest {

    private class FakeBtTrustRepo : BluetoothHostTrustRepository {
        var profile: SavedBluetoothProfile? = SavedBluetoothProfile("11:22:33:44:55:66", "Lenovo-Win11")
        var layout: HidKeyboardLayout = HidKeyboardLayout.ES_LATAM
        var freq: HidReportFrequency = HidReportFrequency.HZ_120
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            this.layout = layout
            profile = SavedBluetoothProfile(address.uppercase(), displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = layout
        override fun setKeyboardLayout(layout: HidKeyboardLayout) { this.layout = layout }
        override fun getReportFrequency(): HidReportFrequency = freq
        override fun setReportFrequency(frequency: HidReportFrequency) { this.freq = frequency }
    }

    private class FakeBtGateway(var registerReturns: Boolean = true) : BluetoothHidGateway {
        val sentReports = mutableListOf<Triple<String, Int, ByteArray>>()
        override fun getSdkInt(): Int = 34
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(
            BondedBluetoothHost("11:22:33:44:55:66", "Lenovo-Win11", isBonded = true)
        )
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = registerReturns
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            sentReports.add(Triple(address, reportId, payload.copyOf()))
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    @Test
    fun shortTapUpAndDownScrollArrowsEmitAtLeastOneNotchEvenBelow120UnitsAndSurviveRelease() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gw = FakeBtGateway()
            val transport = BluetoothHidTransport(
                gateway = gw,
                trustRepo = FakeBtTrustRepo(),
                scope = scope,
                reportDispatcher = Dispatchers.Unconfined
            )
            transport.onProfileProxyConnected()
            transport.onAppStatusChanged(null, true)
            transport.onConnectionStateChanged("11:22:33:44:55:66", BluetoothHidLinkStage.CONNECTED)

            // Even at low scrollSpeed (e.g. 60 WHEEL_DELTA < 120), short tap UP must emit +1 HID notch!
            transport.sendVerticalScroll(wheelDelta = 60, isIntentionalTap = true)
            // Immediate arrow release calls discardPendingScrollBatch() — must NOT cancel already-emitted tap!
            transport.discardPendingScrollBatch()

            assertEquals(1, gw.sentReports.size)
            assertEquals(HidDescriptor.REPORT_ID_MOUSE, gw.sentReports[0].second)
            assertEquals(1.toByte(), gw.sentReports[0].third[3])

            // Short tap DOWN with -60 must emit -1 HID notch!
            transport.sendVerticalScroll(wheelDelta = -60, isIntentionalTap = true)
            transport.discardPendingScrollBatch()
            assertEquals(2, gw.sentReports.size)
            assertEquals((-1).toByte(), gw.sentReports[1].third[3])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun scrollStripFractionalAccumulationAndDirectionChangeClearsOppositeResidual() {
        val mgr = HidInputStateManager()
        mgr.onAuthorizedHostConnected("11:22:33:44:55:66")

        // Slow finger movement: 40 + 40 + 40 = 120 -> emits exactly +1 notch
        mgr.accumulateWheelDelta(40)
        assertTrue(mgr.flushPendingMovementAndScroll().isEmpty())
        mgr.accumulateWheelDelta(40)
        assertTrue(mgr.flushPendingMovementAndScroll().isEmpty())
        mgr.accumulateWheelDelta(40)
        val upPackets = mgr.flushPendingMovementAndScroll()
        assertEquals(1, upPackets.size)
        assertEquals(1.toByte(), upPackets[0].payload[3])

        // Accumulate +100 upward residual, then reverse direction downward (-120)
        // Residual +100 must clear immediately so downward scroll is not delayed!
        mgr.accumulateWheelDelta(100)
        mgr.accumulateWheelDelta(-120)
        val downPackets = mgr.flushPendingMovementAndScroll()
        assertEquals(1, downPackets.size)
        assertEquals((-1).toByte(), downPackets[0].payload[3])

        // Cancellation clears un-emitted residual cleanly
        mgr.accumulateWheelDelta(80)
        mgr.discardPendingScrollBatch()
        assertEquals(0, mgr.snapshot().pendingScrollUnits)
    }

    @Test
    fun heldMouseButtonMaskIsPreservedDuringMovementAndScrollingAndButtonUpIsNeverEvicted() {
        val mgr = HidInputStateManager(maxQueueSize = 4)
        mgr.onAuthorizedHostConnected("11:22:33:44:55:66")

        // Lock LEFT button
        val downPkts = mgr.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.DOWN)
        assertEquals(1, downPkts.size)
        assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT.toByte(), downPkts[0].payload[0])

        // Move while held -> button mask preserved and signed overflow split conserves exact total
        mgr.accumulatePointerDelta(300, -150)
        val movePkts = mgr.flushPendingMovementAndScroll()
        assertEquals(3, movePkts.size)
        var sumX = 0
        var sumY = 0
        for (p in movePkts) {
            assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT.toByte(), p.payload[0])
            sumX += p.payload[1].toInt()
            sumY += p.payload[2].toInt()
        }
        assertEquals(300, sumX)
        assertEquals(-150, sumY)

        // Scroll while held -> button mask still preserved!
        val scrollPkts = mgr.enqueueIntentionalScrollTap(120)
        assertEquals(1, scrollPkts.size)
        assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT.toByte(), scrollPkts[0].payload[0])
        assertEquals(1.toByte(), scrollPkts[0].payload[3])

        // Saturate queue with huge movement right before button UP -> UP MUST NEVER be evicted!
        mgr.accumulatePointerDelta(1000, 0)
        val upSequence = mgr.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.UP)
        assertTrue(upSequence.isNotEmpty())
        val lastPkt = upSequence.last()
        assertEquals(0.toByte(), lastPkt.payload[0])
        assertTrue(lastPkt.isCriticalTransition)
    }

    @Test
    fun lowSpeedFractionalPrecisionAndHybridEventDrivenDispatch() {
        // Low-speed fractional precision in PointerMovementProcessor
        val proc = PointerMovementProcessor(PointerMovementConfig(sensitivity = 0.50f, accelerationFactor = 0f, smoothingFactor = 0f))
        proc.onTouchStart()
        assertEquals(null, proc.processDelta(1f, 0f))
        assertEquals(1 to 0, proc.processDelta(1f, 0f))

        // Hybrid event-driven dispatch sends immediately when >= minIntervalNs elapsed (zero artificial 16ms wait)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var fakeTimeNs = 1_000_000_000L
            val gw = FakeBtGateway()
            val transport = BluetoothHidTransport(
                gateway = gw,
                trustRepo = FakeBtTrustRepo(),
                scope = scope,
                reportDispatcher = Dispatchers.Unconfined,
                clockNs = { fakeTimeNs }
            )
            transport.onProfileProxyConnected()
            transport.onAppStatusChanged(null, true)
            transport.onConnectionStateChanged("11:22:33:44:55:66", BluetoothHidLinkStage.CONNECTED)

            transport.sendPointerDelta(5, -3)
            assertEquals(1, gw.sentReports.size)
            assertEquals(5.toByte(), gw.sentReports[0].third[1])
            assertEquals((-3).toByte(), gw.sentReports[0].third[2])

            // Advance monotonic clock by 8.34 ms (120 Hz) -> immediate second dispatch
            fakeTimeNs += 8_340_000L
            transport.sendPointerDelta(4, 2)
            assertEquals(2, gw.sentReports.size)
            assertTrue(transport.diagnostics.value.perfSnapshot.sampleCount >= 1L)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun independentWifiAndBluetoothCalibrationMigrationAndScopedReset() {
        val existingWifi = TransportPointerCalibration(
            sensitivity = 1.45f,
            accelerationFactor = 0.40f,
            smoothingFactor = 0.20f,
            scrollSpeed = 0.75f,
            inertia = PointerInertiaConfig(isEnabled = true, impulseIntensity = 1.3f, durationMs = 900L, decelerationRate = 0.30f)
        )

        // First-run migration: initialBluetooth == null -> copies Wi-Fi calibration so BT displacement does not change unexpectedly
        val mgr = IndependentTransportCalibrationManager(initialWifi = existingWifi, initialBluetooth = null)
        assertEquals(existingWifi, mgr.wifiCalibration)
        assertEquals(existingWifi, mgr.bluetoothCalibration)

        // Modifying Bluetooth calibration MUST NOT modify Wi-Fi
        val customBt = existingWifi.copy(sensitivity = 0.90f, scrollSpeed = 1.10f)
        mgr.updateCalibration(ConnectionChannel.BLUETOOTH, customBt)
        assertEquals(1.45f, mgr.wifiCalibration.sensitivity, 0.001f)
        assertEquals(0.75f, mgr.wifiCalibration.scrollSpeed, 0.001f)
        assertEquals(0.90f, mgr.bluetoothCalibration.sensitivity, 0.001f)
        assertEquals(1.10f, mgr.bluetoothCalibration.scrollSpeed, 0.001f)

        // Scoped reset of Bluetooth MUST NOT reset Wi-Fi!
        mgr.resetCalibrationFor(ConnectionChannel.BLUETOOTH)
        assertEquals(PointerMovementConfig.DEFAULT_SENSITIVITY, mgr.bluetoothCalibration.sensitivity, 0.001f)
        assertEquals(1.45f, mgr.wifiCalibration.sensitivity, 0.001f)
        assertEquals(0.75f, mgr.wifiCalibration.scrollSpeed, 0.001f)
    }

    @Test
    fun registerAppFailureExplainsPossibleOtherHidAppConflict() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gw = FakeBtGateway(registerReturns = false)
            val transport = BluetoothHidTransport(gw, FakeBtTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
            transport.onProfileProxyConnected()

            assertEquals(HidCapabilityStatus.FAILED, transport.diagnostics.value.hidAppRegistration.status)
            assertTrue(transport.diagnostics.value.hidAppRegistration.detail.contains("otra app Bluetooth HID"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun perfTrackerComputesDeterministicPercentilesWithoutLoggingSensitiveData() {
        val tracker = BluetoothHidPerfTracker(windowSize = 16)
        var t = 1_000_000_000L
        val intervalsMs = listOf(8.0, 8.5, 8.2, 9.0, 12.0, 8.3)
        tracker.recordMovementReportTiming(t, 200_000L, 1)
        for (ms in intervalsMs) {
            t += (ms * 1_000_000.0).toLong()
            tracker.recordMovementReportTiming(t, 300_000L, 1)
        }
        val snap = tracker.snapshot()
        assertEquals(6L, snap.sampleCount)
        assertTrue(snap.avgIntervalMs in 8.5..9.5)
        assertTrue(snap.maxIntervalMs >= 11.9)
        assertTrue(snap.p95IntervalMs >= snap.medianIntervalMs)
    }
}
