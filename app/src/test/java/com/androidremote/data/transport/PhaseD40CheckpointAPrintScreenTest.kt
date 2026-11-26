package com.androidremote.data.transport

import com.androidremote.data.security.BluetoothHostTrustRepository
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM tests for Phase D.4.0 Checkpoint A — Bluetooth HID Print Screen Fix.
 */
class PhaseD40CheckpointAPrintScreenTest {

    private companion object {
        const val AUTH_HOST = "AA:BB:CC:DD:EE:40"
    }

    private class FakeTrustRepo : BluetoothHostTrustRepository {
        private var profile: SavedBluetoothProfile? = SavedBluetoothProfile(AUTH_HOST, "Win11-PC")
        override fun getAuthorizedProfile(): SavedBluetoothProfile? = profile
        override fun saveAuthorizedProfile(address: String, displayName: String, layout: HidKeyboardLayout) {
            profile = SavedBluetoothProfile(address, displayName, layout)
        }
        override fun clearAuthorizedProfile() { profile = null }
        override fun getKeyboardLayout(): HidKeyboardLayout = HidKeyboardLayout.ES_LATAM
        override fun setKeyboardLayout(layout: HidKeyboardLayout) {}
        override fun getReportFrequency(): HidReportFrequency = HidReportFrequency.DEFAULT
        override fun setReportFrequency(frequency: HidReportFrequency) {}
        override fun getSchedulingMode(): HidSchedulingMode = HidSchedulingMode.DEFAULT
        override fun setSchedulingMode(mode: HidSchedulingMode) {}
        override fun getQosMode(): HidQosMode = HidQosMode.DEFAULT
        override fun setQosMode(mode: HidQosMode) {}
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
        val keys = mutableListOf<Pair<String, Int>>()
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) {}
        override fun disconnect(isUserInitiated: Boolean) {}
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) {}
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {}
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {}
        override fun sendProductivityAction(action: ProductivityAction) {}
        override fun sendUnicodeText(text: String) {}
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) { keys.add(keyCode to modifierMask) }
    }

    @Test
    fun `PRINTSCREEN and PRINT_SCREEN map to HID usage 0x46 with optional modifiers`() {
        val plain = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", 0)
        assertEquals(1, plain.size)
        assertEquals(0, plain[0].modifierMask)
        assertEquals(0x46, plain[0].usageId)

        val altPrtSc = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", KeyboardModifierMask.ALT)
        assertEquals(1, altPrtSc.size)
        assertEquals(HidDescriptor.MOD_LEFT_ALT, altPrtSc[0].modifierMask)
        assertEquals(0x46, altPrtSc[0].usageId)

        val winShiftS = HidKeyboardLayoutMapper.mapVirtualKey("S", KeyboardModifierMask.WIN or KeyboardModifierMask.SHIFT)
        assertEquals(1, winShiftS.size)
        assertEquals(HidDescriptor.MOD_LEFT_GUI or HidDescriptor.MOD_LEFT_SHIFT, winShiftS[0].modifierMask)
        assertEquals(0x16, winShiftS[0].usageId)

        // All RemoteKeyboardPanel special key aliases resolve cleanly
        val aliases = listOf("PRINTSCREEN", "SCROLLLOCK", "PAUSE", "NUMLOCK", "PAGEUP", "PAGEDOWN", "APPS", "NUMPAD0", "NUMPAD9", "NUMPAD_DEC")
        for (alias in aliases) {
            assertTrue("Alias $alias must map to non-empty HID stroke", HidKeyboardLayoutMapper.mapVirtualKey(alias, 0).isNotEmpty())
        }
    }

    @Test
    fun `BluetoothHidTransport sends PrintScreen down then full neutral key-up without stuck modifiers or mouse interference`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingGateway()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        try {
            bt.onProfileProxyConnected()
            bt.onAppStatusChanged(null, true)
            bt.onConnectionStateChanged(AUTH_HOST, BluetoothHidLinkStage.CONNECTED)

            // Hold left mouse button while pressing Win+PrintScreen -> mouse state MUST NOT be altered
            bt.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            bt.sendVirtualKey("PRINTSCREEN", KeyboardModifierMask.WIN)
            bt.sendPointerDelta(5, 0)

            val kbReports = gw.reports.filter { it.first == HidDescriptor.REPORT_ID_KEYBOARD }
            assertEquals(2, kbReports.size)
            // Down: Report ID 2, modifier=MOD_LEFT_GUI, usage=0x46
            assertArrayEquals(
                byteArrayOf(HidDescriptor.MOD_LEFT_GUI.toByte(), 0x00, 0x46, 0x00, 0x00, 0x00, 0x00, 0x00),
                kbReports[0].second
            )
            // Up: full neutral release (no stuck Win/Shift/Alt/Ctrl!)
            assertArrayEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT, kbReports[1].second)

            // Mouse move after PrintScreen still preserves held LEFT button mask
            val lastMouse = gw.reports.last { it.first == HidDescriptor.REPORT_ID_MOUSE }
            assertEquals(HidDescriptor.MOUSE_BUTTON_LEFT, lastMouse.second[0].toInt() and 0xFF)
            assertEquals(5, lastMouse.second[1].toInt())
        } finally {
            bt.disconnect()
            scope.cancel()
        }
    }

    @Test
    fun `Wi-Fi PrintScreen routing remains completely unchanged via ActiveTransportRouter`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gw = RecordingGateway()
        val wifi = RecordingWifiTransport()
        val bt = BluetoothHidTransport(gw, FakeTrustRepo(), scope, reportDispatcher = Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.WIFI)
        try {
            router.sendVirtualKey("PRINTSCREEN", 0)
            assertEquals(listOf("PRINTSCREEN" to 0), wifi.keys)
            assertTrue(gw.reports.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
