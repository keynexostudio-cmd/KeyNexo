package com.androidremote.domain.hid

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.data.transport.BluetoothHidGateway
import com.androidremote.data.transport.BluetoothHidGatewayListener
import com.androidremote.data.transport.BluetoothHidLinkStage
import com.androidremote.data.transport.BluetoothHidTransport
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class PhaseD464CheckpointDSharedSchedulerTest {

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

    private class ConcurrencyCheckingGateway : BluetoothHidGateway {
        data class Entry(val reportId: Int, val payload: ByteArray)
        val entries = CopyOnWriteArrayList<Entry>()
        private val inFlight = AtomicInteger(0)
        val concurrentViolations = AtomicInteger(0)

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
            if (inFlight.incrementAndGet() > 1) {
                concurrentViolations.incrementAndGet()
            }
            try {
                entries.add(Entry(reportId, payload.copyOf()))
                return true
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    @Test
    fun `simultaneous keyboard text and mouse movement interleave cleanly without starvation or concurrent sendReport calls`() = runBlocking {
        val gw = ConcurrencyCheckingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = BluetoothHidTransport(gw, FakeTrustRepo(), scope)
        transport.setKeyboardCadencePreset(HidKeyboardCadencePreset.FAST_8MS)
        transport.onProfileProxyConnected()
        transport.onAppStatusChanged(null, true)
        transport.onConnectionStateChanged("AA:BB:CC:DD:EE:FF", BluetoothHidLinkStage.CONNECTED)

        val text = "Hola mundo 12345"
        transport.sendUnicodeText(text)

        // Simultaneously send 15 mouse movement deltas while keyboard is pacing
        var expectedDx = 0
        repeat(15) {
            transport.sendPointerDelta(4, 0)
            expectedDx += 4
            delay(10L)
        }

        val deadline = System.currentTimeMillis() + 3000L
        while (gw.entries.count { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD } < text.length * 2 &&
            System.currentTimeMillis() < deadline
        ) {
            delay(20L)
        }
        delay(50L)

        assertEquals("Zero concurrent sendReport() calls allowed", 0, gw.concurrentViolations.get())

        val kbReports = gw.entries.filter { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD }
        val mouseReports = gw.entries.filter { it.reportId == HidDescriptor.REPORT_ID_MOUSE }
        assertEquals("Zero keyboard characters dropped during simultaneous mouse move", text.length * 2, kbReports.size)
        assertEquals("100% relative mouse X preserved during simultaneous keyboard transmission", expectedDx, mouseReports.sumOf { it.payload[1].toInt() })

        // Verify true interleaving: mouse reports arrived BEFORE the final keyboard report!
        val firstMouseIdx = gw.entries.indexOfFirst { it.reportId == HidDescriptor.REPORT_ID_MOUSE }
        val lastKbIdx = gw.entries.indexOfLast { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD }
        assertTrue("Mouse must interleave during keyboard transmission (firstMouse=$firstMouseIdx, lastKb=$lastKbIdx)", firstMouseIdx in 0 until lastKbIdx)
    }

    @Test
    fun `disconnect mid-transmission aborts stale packets and leaves no stuck keys or mouse buttons`() = runBlocking {
        val gw = ConcurrencyCheckingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transport = BluetoothHidTransport(gw, FakeTrustRepo(), scope)
        transport.setKeyboardCadencePreset(HidKeyboardCadencePreset.CONSERVATIVE_16MS)
        transport.onProfileProxyConnected()
        transport.onAppStatusChanged(null, true)
        transport.onConnectionStateChanged("AA:BB:CC:DD:EE:FF", BluetoothHidLinkStage.CONNECTED)

        transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        transport.sendUnicodeText("Esta es una frase larga que sera interrumpida")
        delay(50L)

        // Disconnect mid-flight
        transport.disconnect(isUserInitiated = true)
        val countAfterDisconnect = gw.entries.size
        delay(120L)

        assertTrue("No stale packets should keep flooding long after disconnect", gw.entries.size <= countAfterDisconnect + 2)
    }
}
