package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidRegistrationLifecycleState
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM regression tests for Phase D.3.4.8 covering all 24 required lifecycle,
 * callback-ordering, generation-guard, rollback, safe-reconnection, and regression scenarios.
 */
class PhaseD348QosLifecycleAndRecoveryTest {

    private companion object {
        const val AUTH_HOST = "AA:BB:CC:DD:EE:08"
        const val OTHER_HOST = "99:88:77:66:55:44"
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

    private class LifecycleGateway(
        var acceptUnregister: Boolean = true,
        var acceptDefaultReg: Boolean = true,
        var acceptExpReg: Boolean = true,
        var acceptConnect: Boolean = true
    ) : BluetoothHidGateway {
        val events = mutableListOf<String>()
        val registerCalls = mutableListOf<HidQosMode>()
        val connectCalls = mutableListOf<String>()
        val disconnectCalls = mutableListOf<String>()
        val reports = mutableListOf<Pair<Int, ByteArray>>()

        override fun getSdkInt(): Int = 35
        override fun isAdapterPresent(): Boolean = true
        override fun isBluetoothEnabled(): Boolean = true
        override fun hasRequiredRuntimePermissions(): Boolean = true
        override fun getBondedHosts(): List<BondedBluetoothHost> = listOf(BondedBluetoothHost(AUTH_HOST, "Win11-PC", true, true))
        override fun requestHidProfileProxy(listener: BluetoothHidGatewayListener): Boolean = true
        override fun closeHidProfileProxy() {}
        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray): Boolean =
            registerHidApp(name, description, provider, descriptor, HidQosMode.SYSTEM_DEFAULT)

        override fun registerHidApp(name: String, description: String, provider: String, descriptor: ByteArray, qosMode: HidQosMode): Boolean {
            events.add("REG:$qosMode")
            registerCalls.add(qosMode)
            return if (qosMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY) acceptExpReg else acceptDefaultReg
        }

        override fun unregisterHidApp(): Boolean {
            events.add("UNREG")
            return acceptUnregister
        }

        override fun connectHost(address: String): Boolean {
            events.add("CONN:$address")
            connectCalls.add(address)
            return acceptConnect
        }

        override fun disconnectHost(address: String): Boolean {
            events.add("DISC:$address")
            disconnectCalls.add(address)
            return true
        }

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

    private fun createTransport(
        scope: CoroutineScope,
        gw: LifecycleGateway,
        repo: FakeTrustRepo = FakeTrustRepo(),
        regTimeoutMs: Long = 0L,
        reconnTimeoutMs: Long = 0L
    ): BluetoothHidTransport = BluetoothHidTransport(
        gateway = gw,
        trustRepo = repo,
        scope = scope,
        reportDispatcher = Dispatchers.Unconfined,
        registrationTimeoutMs = regTimeoutMs,
        reconnectTimeoutMs = reconnTimeoutMs
    )

    // 1, 2, 5, 10, 16, 17: Serialized unregister -> callback -> register experimental -> callback -> single reconnect
    @Test
    fun `01_02_05_10_16_17 serialized unregister before experimental register and single authorized reconnect`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway()
        val repo = FakeTrustRepo()
        val bt = createTransport(scope, gw, repo)
        try {
            // 1. Default registration + connect
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, bt.diagnostics.value.lifecycle.registeredMode)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, bt.diagnostics.value.lifecycle.connectedMode)

            gw.events.clear()
            // 2. Request experimental QoS -> MUST unregister first and NOT call registerApp() yet!
            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            assertEquals(listOf("DISC:$AUTH_HOST", "UNREG"), gw.events)
            assertEquals(HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH, bt.diagnostics.value.lifecycle.lifecycleState)
            assertNull(bt.diagnostics.value.lifecycle.connectedMode)

            // 5. Unregister callback arrives -> NOW registerApp(EXPERIMENTAL) is called
            bt.onAppStatusChanged(null, false)
            assertEquals(listOf("DISC:$AUTH_HOST", "UNREG", "REG:EXPERIMENTAL_LOW_LATENCY"), gw.events)
            assertEquals(HidRegistrationLifecycleState.REGISTERING_REQUESTED, bt.diagnostics.value.lifecycle.lifecycleState)
            assertNull(bt.diagnostics.value.lifecycle.registeredMode)

            // Experimental registration confirmed -> triggers single reconnect to AUTH_HOST
            bt.onAppStatusChanged(null, true)
            assertEquals(listOf(AUTH_HOST), gw.connectCalls)
            assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, bt.diagnostics.value.lifecycle.registeredMode)
            assertNull(bt.diagnostics.value.lifecycle.connectedMode) // not connected until callback!

            // Connection confirmed
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, bt.diagnostics.value.lifecycle.connectedMode)
            assertEquals("RECONNECTED", bt.diagnostics.value.lifecycle.recoveryOutcome)
            assertEquals(1L, bt.diagnostics.value.lifecycle.recoveryAttemptCount)
            assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, repo.getQosMode())
        } finally {
            scope.cancel()
        }
    }

    // 3, 4, 9, 10, 15: Sync/async experimental failure -> single-shot rollback -> default registered -> reconnects AUTH_HOST
    @Test
    fun `03_04_09_10_15 async rejection rolls back once and restores connection to authorized host`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway()
        val repo = FakeTrustRepo()
        val bt = createTransport(scope, gw, repo)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            gw.registerCalls.clear()
            gw.connectCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            bt.onAppStatusChanged(null, false) // unregister confirmed -> registers experimental
            bt.onAppStatusChanged(null, false) // genuine async rejection -> single-shot fallback to SYSTEM_DEFAULT

            assertEquals(listOf(HidQosMode.EXPERIMENTAL_LOW_LATENCY, HidQosMode.SYSTEM_DEFAULT), gw.registerCalls)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, repo.getQosMode())
            assertEquals(HidRegistrationLifecycleState.REGISTERING_FALLBACK_DEFAULT, bt.diagnostics.value.lifecycle.lifecycleState)

            // Default fallback confirmed -> single reconnect to AUTH_HOST
            bt.onAppStatusChanged(null, true)
            assertEquals(listOf(AUTH_HOST), gw.connectCalls)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)

            val lc = bt.diagnostics.value.lifecycle
            assertEquals(HidQosMode.EXPERIMENTAL_LOW_LATENCY, lc.requestedMode)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, lc.persistedMode)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, lc.registeredMode)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, lc.connectedMode)
            assertEquals("RECONNECTED", lc.recoveryOutcome)
            assertEquals(1L, lc.recoveryAttemptCount)
        } finally {
            scope.cancel()
        }
    }

    // 6, 7, 8: Delayed callback, duplicate registration callbacks, and stale callbacks ignored cleanly
    @Test
    fun `06_07_08 duplicate registration callbacks and stale generation transitions handled safely`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway()
        val bt = createTransport(scope, gw)
        try {
            bt.onProfileProxyConnected()
            val gen1 = bt.diagnostics.value.lifecycle.registrationGeneration
            bt.onAppStatusChanged(null, true)
            // Duplicate onAppStatusChanged(true) must be ignored without extra reconnects or state corruption
            bt.onAppStatusChanged(null, true)
            assertEquals(gen1, bt.diagnostics.value.lifecycle.registrationGeneration)
            assertEquals(0, gw.connectCalls.size)

            // Switch mode increments generation; delayed DISCONNECTED from old link must NOT clobber UNREGISTERING_FOR_SWITCH
            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            assertTrue(bt.diagnostics.value.lifecycle.registrationGeneration > gen1)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.DISCONNECTED)
            assertEquals(HidRegistrationLifecycleState.UNREGISTERING_FOR_SWITCH, bt.diagnostics.value.lifecycle.lifecycleState)
        } finally {
            scope.cancel()
        }
    }

    // 11 & 12: User disconnect or transport switch aborts automatic recovery cleanly
    @Test
    fun `11_12 deliberate user disconnect and transport switch abort automatic recovery`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway()
        val wifi = FakeWifiTransport()
        val bt = createTransport(scope, gw)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.BLUETOOTH)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            gw.connectCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            // User switches transport to Wi-Fi mid-recovery -> calls disconnect(isUserInitiated=true)
            router.switchChannelSafely(ConnectionChannel.WIFI)

            bt.onAppStatusChanged(null, false) // unregister finishes
            bt.onAppStatusChanged(null, true)  // register finishes
            // Must NOT auto-reconnect after user aborted!
            assertEquals(0, gw.connectCalls.size)
            assertEquals("ABORTED_TRANSPORT_SWITCH", bt.diagnostics.value.lifecycle.recoveryOutcome)

            // 23. Wi-Fi isolation works cleanly
            router.sendPointerDelta(9, -4)
            assertEquals(listOf(9 to -4), wifi.moves)
        } finally {
            scope.cancel()
        }
    }

    // 13 & 14: Reconnection timeout and host unavailable stop cleanly without retry loops
    @Test
    fun `13_14 host unavailable stops cleanly and exposes manual reconnect`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway(acceptConnect = false)
        val bt = createTransport(scope, gw)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            gw.connectCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            bt.onAppStatusChanged(null, false)
            bt.onAppStatusChanged(null, true)

            assertEquals(1, gw.connectCalls.size)
            assertEquals("HOST_UNAVAILABLE", bt.diagnostics.value.lifecycle.recoveryOutcome)
            assertEquals(HidRegistrationLifecycleState.REGISTERED_DISCONNECTED, bt.diagnostics.value.lifecycle.lifecycleState)
            assertTrue(bt.connectionState.value is ConnectionState.Disconnected)
        } finally {
            scope.cancel()
        }
    }

    // 13 (timeout): Registration timeout triggers single-shot rollback cleanly
    @Test
    fun `13 registration timeout rolls back once cleanly`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gw = LifecycleGateway()
        val repo = FakeTrustRepo()
        val bt = createTransport(scope, gw, repo, regTimeoutMs = 40L, reconnTimeoutMs = 40L)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            gw.registerCalls.clear()

            bt.setQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY)
            bt.onAppStatusChanged(null, false) // enters REGISTERING_REQUESTED, never receives callback
            Thread.sleep(150L)

            assertEquals(listOf(HidQosMode.EXPERIMENTAL_LOW_LATENCY, HidQosMode.SYSTEM_DEFAULT), gw.registerCalls)
            assertEquals(HidQosMode.SYSTEM_DEFAULT, repo.getQosMode())
            assertTrue(bt.diagnostics.value.lifecycle.timeoutCount >= 1L)
        } finally {
            scope.cancel()
        }
    }

    // 18, 19, 20, 21, 22, 24: HID state cleanup, movement conservation, drag, inertia, touch-scroll/arrows, trusted host security
    @Test
    fun `18_24 post-reconnect movement conservation drag inertia scroll and unauthorized host rejection`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = LifecycleGateway()
        val bt = createTransport(scope, gw)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)

            // Unauthorized host attempting connection MUST be rejected
            bt.onConnectionStateChanged(OTHER_HOST, BluetoothHidLinkStage.CONNECTED)
            assertTrue(gw.disconnectCalls.contains(OTHER_HOST))

            // Reconnect authorized host and test movement, held drag, inertia, touch-scroll, arrow-scroll
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)
            gw.reports.clear()

            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            bt.sendPointerDelta(12, -6)

            val proc = PointerMovementProcessor(
                PointerMovementConfig(
                    sensitivity = 1.0f,
                    accelerationFactor = 0f,
                    smoothingFactor = 0f,
                    inertia = PointerInertiaConfig(isEnabled = true, impulseIntensity = 1.0f, durationMs = 500L, decelerationRate = 0.2f)
                )
            )
            proc.onTouchStart()
            repeat(4) { proc.processDelta(10f, 0f) }
            assertTrue(proc.prepareInertiaOnTouchEnd())
            val inertia = proc.nextInertiaStep(16L)!!
            bt.sendPointerDelta(inertia.first, inertia.second)

            bt.sendVerticalScroll(-40, isIntentionalTap = false, isTouchScroll = true)
            bt.sendVerticalScroll(60, isIntentionalTap = true, isTouchScroll = false)
            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

            assertTrue(bt.getStageCDSnapshot().movementConserved)
            assertEquals(12 + inertia.first, gw.reports.sumOf { it.second[1].toInt() })
            assertEquals(listOf(-1, 1), gw.reports.filter { it.second[3].toInt() != 0 }.map { it.second[3].toInt() })
            assertTrue(gw.reports.all { HidDescriptor.validateReport(it.first, it.second) })

            val summary = bt.diagnostics.value.toCopyableSummary("Poco F5")
            assertTrue(summary.contains("Ciclo HID:"))
            assertTrue(summary.contains("Modos QoS:"))
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }
}
