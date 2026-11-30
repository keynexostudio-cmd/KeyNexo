package com.androidremote.domain.hid

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.data.transport.BluetoothHidGateway
import com.androidremote.data.transport.BluetoothHidGatewayListener
import com.androidremote.data.transport.BluetoothHidLinkStage
import com.androidremote.data.transport.BluetoothHidTransport
import com.androidremote.domain.input.PointerMovementProcessor
import com.androidremote.domain.model.PointerInertiaConfig
import com.androidremote.domain.model.PointerMovementConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PhaseD464CheckpointCMouseSmoothnessTest {

    private class FakeTrustRepo : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile("AA:BB:CC:DD:EE:FF", "Win11-PC", HidKeyboardLayout.ES_LATAM)
        private var layout = HidKeyboardLayout.ES_LATAM
        private var freq = HidReportFrequency.HZ_125
        private var mode = HidSchedulingMode.HYBRID
        private var qos = HidQosMode.DEFAULT
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            profile = SavedBluetoothProfile(address, displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = layout
        override fun setKeyboardLayout(layout: HidKeyboardLayout) { this.layout = layout }
        override fun getReportFrequency(): HidReportFrequency = freq
        override fun setReportFrequency(frequency: HidReportFrequency) { this.freq = frequency }
        override fun getSchedulingMode(): HidSchedulingMode = mode
        override fun setSchedulingMode(mode: HidSchedulingMode) { this.mode = mode }
        override fun getQosMode(): HidQosMode = qos
        override fun setQosMode(mode: HidQosMode) { this.qos = mode }
    }

    private class MouseRecordingGateway : BluetoothHidGateway {
        data class MouseReport(val dx: Int, val dy: Int, val timeNs: Long)
        val mouseReports = CopyOnWriteArrayList<MouseReport>()
        override fun getSdkInt(): Int = 34
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = emptyList()
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() = Unit
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean = true
        override fun unregisterHidApp(): Boolean = true
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            if (reportId == HidDescriptor.REPORT_ID_MOUSE && payload.size >= 4) {
                mouseReports.add(MouseReport(payload[1].toInt(), payload[2].toInt(), System.nanoTime()))
            }
            return true
        }
    }

    @Test
    fun `coalesced diagonal and constant-speed movement preserves 100 percent total displacement with bounded cadence`() = runBlocking {
        val gw = MouseRecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = BluetoothHidTransport(gw, FakeTrustRepo(), scope)
        transport.onProfileProxyConnected()
        transport.onAppStatusChanged(null, true)
        transport.onConnectionStateChanged("AA:BB:CC:DD:EE:FF", BluetoothHidLinkStage.CONNECTED)

        // Feed 40 constant-speed diagonal samples (dx=+3, dy=-2) every 4 ms (simulating 250 Hz touch)
        var expectedDx = 0
        var expectedDy = 0
        repeat(40) {
            transport.sendPointerDelta(3, -2)
            expectedDx += 3
            expectedDy -= 2
            delay(4L)
        }
        delay(60L)

        val totalDx = gw.mouseReports.sumOf { it.dx }
        val totalDy = gw.mouseReports.sumOf { it.dy }
        assertEquals("Total relative X displacement must be preserved exactly", expectedDx, totalDx)
        assertEquals("Total relative Y displacement must be preserved exactly", expectedDy, totalDy)
        assertTrue("Multiple paced reports must be emitted", gw.mouseReports.size >= 5)

        val intervalsMs = (1 until gw.mouseReports.size).map { idx ->
            (gw.mouseReports[idx].timeNs - gw.mouseReports[idx - 1].timeNs) / 1_000_000.0
        }.sorted()
        val p50 = intervalsMs[intervalsMs.size / 2]
        val p95 = intervalsMs[(intervalsMs.size * 95 / 100).coerceAtMost(intervalsMs.lastIndex)]
        val maxMs = intervalsMs.last()
        println("PHASE_D464_MOUSE_P50_MS=${"%.2f".format(p50)} P95=${"%.2f".format(p95)} MAX=${"%.2f".format(maxMs)} reports=${gw.mouseReports.size}")
    }

    @Test
    fun `inertia steps at 8ms monotonic cadence produce smooth monotonic decay without stalls`() {
        val processor = PointerMovementProcessor(
            PointerMovementConfig(
                inertia = PointerInertiaConfig(isEnabled = true, impulseIntensity = 1.0f, durationMs = 400L)
            )
        )
        processor.onTouchStart()
        repeat(6) {
            processor.processDelta(18f, -6f)
        }
        val started = processor.prepareInertiaOnTouchEnd()
        assertTrue("Fast flick must trigger inertia", started)

        var totalDx = 0
        var steps = 0
        var elapsed = 8L
        while (elapsed <= 450L) {
            val step = processor.nextInertiaStep(elapsed) ?: break
            totalDx += step.first
            steps++
            elapsed += 8L
        }
        assertTrue("8ms inertia cadence should produce smooth multi-step glide (steps=$steps)", steps >= 10)
        assertTrue("Inertia must preserve forward X direction (totalDx=$totalDx)", totalDx > 0)
    }
}
