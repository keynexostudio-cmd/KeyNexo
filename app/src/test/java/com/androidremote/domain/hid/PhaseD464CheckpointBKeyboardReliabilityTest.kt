package com.androidremote.domain.hid

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.data.transport.BluetoothHidGateway
import com.androidremote.data.transport.BluetoothHidGatewayListener
import com.androidremote.data.transport.BluetoothHidLinkStage
import com.androidremote.data.transport.BluetoothHidTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PhaseD464CheckpointBKeyboardReliabilityTest {

    private class FakeTrustRepo : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile("AA:BB:CC:DD:EE:FF", "Win11-PC", HidKeyboardLayout.ES_LATAM)
        private var layout = HidKeyboardLayout.ES_LATAM
        private var freq = HidReportFrequency.DEFAULT
        private var mode = HidSchedulingMode.DEFAULT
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

    private class RecordingGateway(
        private val failOnceAtCallIndex: Int = -1
    ) : BluetoothHidGateway {
        data class SentReport(val reportId: Int, val payload: ByteArray, val timeNs: Long)
        val reports = CopyOnWriteArrayList<SentReport>()
        private var callCount = 0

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
            val idx = ++callCount
            if (idx == failOnceAtCallIndex) return false
            reports.add(SentReport(reportId, payload.copyOf(), System.nanoTime()))
            return true
        }
    }

    @Test
    fun `paced Bluetooth HID keyboard worker preserves every press-release pair with measured inter-report spacing`() = runBlocking {
        val gateway = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = BluetoothHidTransport(
            gateway = gateway,
            trustRepo = FakeTrustRepo(),
            scope = scope
        )
        transport.setKeyboardCadencePreset(HidKeyboardCadencePreset.FAST_8MS)
        transport.onProfileProxyConnected()
        transport.onAppStatusChanged(null, true)
        transport.onConnectionStateChanged("AA:BB:CC:DD:EE:FF", BluetoothHidLinkStage.CONNECTED)

        val text = "Hola y y!"
        transport.sendUnicodeText(text)

        val deadline = System.currentTimeMillis() + 2500L
        while (gateway.reports.size < text.length * 2 && System.currentTimeMillis() < deadline) {
            delay(20L)
        }

        val kbReports = gateway.reports.filter { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD }
        assertEquals("Every character must emit exact press + release pair", text.length * 2, kbReports.size)
        for (i in kbReports.indices) {
            val isNeutral = kbReports[i].payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT)
            if (i % 2 == 0) assertFalse("Index $i must be PRESS", isNeutral)
            else assertTrue("Index $i must be RELEASE", isNeutral)
        }

        val metrics = transport.lastKeyboardMetrics.value
        assertEquals(text.length, metrics.charsSubmitted)
        assertEquals(text.length, metrics.pressReports)
        assertEquals(text.length, metrics.releaseReports)
        assertEquals(0, metrics.reportsFailed)
        assertTrue("Inter-report pacing must prevent zero-ms bursts (avg=${metrics.avgInterReportMs}ms)", metrics.avgInterReportMs >= 5.0)
        println("PHASE_D464_KB_PACED_AVG_MS=${"%.2f".format(metrics.avgInterReportMs)} totalMs=${metrics.totalDurationMs}")
    }

    @Test
    fun `transient sendReport failure is retried cleanly without losing key or leaving key stuck`() = runBlocking {
        val gateway = RecordingGateway(failOnceAtCallIndex = 2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = BluetoothHidTransport(
            gateway = gateway,
            trustRepo = FakeTrustRepo(),
            scope = scope
        )
        transport.setKeyboardCadencePreset(HidKeyboardCadencePreset.FAST_8MS)
        transport.onProfileProxyConnected()
        transport.onAppStatusChanged(null, true)
        transport.onConnectionStateChanged("AA:BB:CC:DD:EE:FF", BluetoothHidLinkStage.CONNECTED)

        transport.sendUnicodeText("ab")
        val deadline = System.currentTimeMillis() + 2500L
        while (gateway.reports.size < 4 && System.currentTimeMillis() < deadline) {
            delay(20L)
        }

        assertEquals(4, gateway.reports.size)
        assertTrue("Final report MUST be neutral release", gateway.reports.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
    }
}
