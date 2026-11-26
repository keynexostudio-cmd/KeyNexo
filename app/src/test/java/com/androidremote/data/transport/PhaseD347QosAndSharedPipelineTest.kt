package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.input.PointerMovementProcessor
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.PointerInertiaConfig
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM tests for Phase D.3.4.7:
 * - Default and experimental Bluetooth HID QoS registration
 * - Sync and async registration rejection with single-shot automatic rollback (zero retry loops)
 * - Trusted-host preservation, mouse report ordering, movement conservation, held buttons
 * - Manual + inertia movement convergence on the shared Bluetooth HID pipeline
 * - HID ±127 splitting, wheel integrity, scroll arrows, touch-scroll, direction reversal
 * - Disconnect/reconnect, Wi-Fi regression isolation, settings persistence, diagnostic reset
 *
 * NOTE: Deterministic simulated-gateway JVM tests; physical Bluetooth comparison still required.
 */
class PhaseD347QosAndSharedPipelineTest {

    private companion object {
        const val TEST_HOST = "AA:BB:CC:DD:EE:07"
    }

    private class FakeTrustRepo(
        private var qos: HidQosMode = HidQosMode.DEFAULT
    ) : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile(TEST_HOST, "Test-PC")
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

    private class QosRecordingGateway(
        var acceptDefaultQos: Boolean = true,
        var acceptExperimentalQos: Boolean = true
    ) : BluetoothHidGateway {
        val registerCalls = mutableListOf<HidQosMode>()
        var unregisterCount = 0
        val reports = mutableListOf<Pair<Int, ByteArray>>()

        override fun getSdkInt(): Int = 35
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(BondedBluetoothHost(TEST_HOST, "Test-PC", true, true))
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean =
            registerHidApp(name, description, provider, descriptor, HidQosMode.SYSTEM_DEFAULT)

        override fun registerHidApp(
            name: String,
            description: String,
            provider: String,
            descriptor: ByteArray,
            qosMode: HidQosMode
        ): Boolean {
            registerCalls.add(qosMode)
            return when (qosMode) {
                HidQosMode.SYSTEM_DEFAULT -> acceptDefaultQos
                HidQosMode.EXPERIMENTAL_LOW_LATENCY -> acceptExperimentalQos
            }
        }

        override fun unregisterHidApp(): Boolean {
            unregisterCount++
            return true
        }
        override fun connectHost(address: String): Boolean = true
        override fun disconnectHost(address: String): Boolean = true
        override fun sendInputReport(address: String, reportId: Int, payload: ByteArray): Boolean {
            reports.add(reportId to payload.copyOf())
            return true
        }
        override fun replyGetReport(address: String, type: Byte, id: Byte, data: ByteArray): Boolean = true
        override fun reportProtocolError(address: String, errorCode: Byte): Boolean = true
    }

    private class FakeWifiTransport : RemoteTransport {
        override val connectionState: StateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.Connected(ConnectionChannel.WIFI, "Wi-Fi PC"))
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        val moves = mutableListOf<Pair<Int, Int>>()
        val scrolls = mutableListOf<Int>()
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) {}
        override fun disconnect(isUserInitiated: Boolean) {}
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) { moves.add(dx to dy) }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {}
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) { scrolls.add(wheelDelta) }
        override fun sendProductivityAction(action: ProductivityAction) {}
        override fun sendUnicodeText(text: String) {}
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) {}
    }

    // 1. Default Bluetooth HID registration uses SYSTEM_DEFAULT
    @Test
    fun `01 default registration uses SYSTEM_DEFAULT QoS`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway()
        val repo = FakeTrustRepo()
        val bt = BluetoothHidTransport(gw, repo, scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            assertEquals(HidQosMode.SYSTEM_DEFAULT, HidQosMode.DEFAULT)
            bt.onProfileProxyConnected()
            assertEquals(listOf(HidQosMode.SYSTEM_DEFAULT), gw.registerCalls)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, bt.getQosMode())
        } finally {
            scope.cancel()
        }
    }

    // 2 & 5. Experimental QoS opt-in re-registers cleanly and preserves trusted-host authorization
    @Test
    fun `02_05 experimental QoS re-registers cleanly and preserves trusted host`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway()
        val repo = FakeTrustRepo()
        val bt = BluetoothHidTransport(gw, repo, scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            // Deliver expected asynchronous unregister confirmation before registerApp() is invoked
            bt.onAppStatusChanged(null, false)

            assertEquals(1, gw.unregisterCount)
            assertEquals(listOf(HidQosMode.SYSTEM_DEFAULT, HidQosMode.EXPERIMENTAL_LOW_LATENCY), gw.registerCalls)
            assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, repo.getQosMode())
            assertNotNull(repo.getAuthorizedProfile())
            assertEquals(TEST_HOST, repo.getAuthorizedProfile()?.address)
        } finally {
            scope.cancel()
        }
    }

    // 3 & 4 (sync). Sync rejection rolls back once to SYSTEM_DEFAULT with zero retry loops
    @Test
    fun `03_04 sync experimental QoS rejection triggers single-shot fallback and never loops`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway(acceptDefaultQos = true, acceptExperimentalQos = false)
        val repo = FakeTrustRepo()
        val bt = BluetoothHidTransport(gw, repo, scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            gw.registerCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            // Deliver expected unregister confirmation -> triggers registerApp(EXPERIMENTAL) which returns false -> fallback
            bt.onAppStatusChanged(null, false)

            assertEquals(listOf(HidQosMode.EXPERIMENTAL_LOW_LATENCY, HidQosMode.SYSTEM_DEFAULT), gw.registerCalls)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, bt.getQosMode())
            assertEquals(HidQosMode.SYSTEM_DEFAULT, repo.getQosMode())
            assertTrue(bt.diagnostics.value.lastQosNote.contains("revertido", ignoreCase = true))
        } finally {
            scope.cancel()
        }
    }

    // 3 & 4 (async). Async callback rejection rolls back once and never loops even if fallback also rejects
    @Test
    fun `03_04 async experimental QoS callback rejection rolls back once with no loop`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway(acceptDefaultQos = true, acceptExperimentalQos = true)
        val repo = FakeTrustRepo()
        val bt = BluetoothHidTransport(gw, repo, scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            gw.registerCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            // 1. Expected unregister confirmation -> triggers registerApp(EXPERIMENTAL)
            bt.onAppStatusChanged(null, false)
            // 2. Simulate stack asynchronously rejecting experimental QoS registration -> triggers fallback
            bt.onAppStatusChanged(null, false)

            assertEquals(listOf(HidQosMode.EXPERIMENTAL_LOW_LATENCY, HidQosMode.SYSTEM_DEFAULT), gw.registerCalls)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, bt.getQosMode())
            assertEquals(HidQosMode.SYSTEM_DEFAULT, repo.getQosMode())

            // Even if fallback callback also fails, MUST NOT re-register again (zero loop)
            bt.onAppStatusChanged(null, false)
            assertEquals(2, gw.registerCalls.size)
            assertFalse(bt.diagnostics.value.isAppRegistered)
        } finally {
            scope.cancel()
        }
    }

    // 6, 7, 8, 9, 10: Shared pipeline convergence (manual + inertia), ordering, conservation, held buttons, splitting
    @Test
    fun `06_07_08_09_10 manual and inertia movement converge on shared HID pipeline with conservation and ordering`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)

            // Hold left button, send manual movement + inertia-generated steps + large split, release button
            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)

            val processor = PointerMovementProcessor(
                PointerMovementConfig(
                    sensitivity = 1.0f,
                    accelerationFactor = 0f,
                    smoothingFactor = 0f,
                    inertia = PointerInertiaConfig(isEnabled = true, impulseIntensity = 1.0f, durationMs = 500L, decelerationRate = 0.25f)
                )
            )
            processor.onTouchStart()
            var expectedDx = 0
            repeat(5) {
                val manual = processor.processDelta(12f, 0f)
                if (manual != null) {
                    expectedDx += manual.first
                    bt.sendPointerDelta(manual.first, manual.second)
                }
            }
            // Generate inertia steps through the exact same sendPointerDelta() path
            assertTrue(processor.prepareInertiaOnTouchEnd())
            val inertiaStep = processor.nextInertiaStep(16L)
            assertNotNull(inertiaStep)
            expectedDx += inertiaStep!!.first
            bt.sendPointerDelta(inertiaStep.first, inertiaStep.second)

            // Large movement triggering ±127 split
            expectedDx += 260
            bt.sendPointerDelta(260, 0)

            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

            // Verify strict ordering, conservation, held button mask on every move, and valid HID packets
            assertEquals(expectedDx, gw.reports.sumOf { it.second[1].toInt() })
            assertTrue(bt.getStageCDSnapshot().movementConserved)
            assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, gw.reports.first().second[0].toInt() and 0xFF)
            assertEquals(0, gw.reports.last().second[0].toInt() and 0xFF)
            val middleMoves = gw.reports.subList(1, gw.reports.lastIndex)
            assertTrue(middleMoves.all { (it.second[0].toInt() and 0xFF) == HidDescriptor.MOUSE_BUTTON_LEFT })
            assertTrue(gw.reports.all { HidDescriptor.validateReport(it.first, it.second) })
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }

    // 11, 12, 13, 14, 15, 16, 17, 18: Wheel integrity, arrows, touch-scroll, reversal, reconnect, Wi-Fi, persistence, reset
    @Test
    fun `11_18 wheel arrows touch-scroll reversal reconnect wifi isolation persistence and reset`() {
        // 17. Persistence parsing
        assertEquals(HidQosMode.SYSTEM_DEFAULT, HidQosMode.fromPrefValue(null))
        assertEquals(HidQosMode.SYSTEM_DEFAULT, HidQosMode.fromPrefValue("INVALID"))
        assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, HidQosMode.fromPrefValue("EXPERIMENTAL_LOW_LATENCY"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = QosRecordingGateway()
        val wifi = FakeWifiTransport()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.BLUETOOTH)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)

            // Touch-scroll + direction reversal + scroll arrow
            router.sendVerticalScroll(-20, isIntentionalTap = false, isTouchScroll = true)
            router.sendVerticalScroll(40, isIntentionalTap = false, isTouchScroll = true) // reversal clears -20 -> +1 notch
            router.sendVerticalScroll(-60, isIntentionalTap = true, isTouchScroll = false) // arrow tap -> -1 notch

            val wheelReports = gw.reports.filter { it.second[3].toInt() != 0 }
            assertEquals(listOf(1, -1), wheelReports.map { it.second[3].toInt() })
            assertTrue(wheelReports.all { HidDescriptor.validateReport(it.first, it.second) })

            // Disconnect + reconnect
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.DISCONNECTED)
            bt.onConnectionStateChanged(TEST_HOST, BluetoothHidLinkStage.CONNECTED)
            bt.sendPointerDelta(5, 0)
            assertEquals(5, bt.getStageCDSnapshot().submittedSumDx)

            // Diagnostic reset
            bt.startNewMeasurementSession()
            assertEquals(0L, bt.getStageCDSnapshot().moveReportsAccepted)
            assertEquals(0L, bt.getScrollDiagnosticsSnapshot().touchReportsSubmitted)

            // Wi-Fi regression isolation
            router.switchChannelSafely(ConnectionChannel.WIFI)
            router.sendPointerDelta(7, -3)
            router.sendVerticalScroll(-20, isIntentionalTap = false, isTouchScroll = true)
            assertEquals(listOf(7 to -3), wifi.moves)
            assertEquals(listOf(-20), wifi.scrolls)
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }
}
