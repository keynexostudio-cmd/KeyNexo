package com.androidremote.data.transport

import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.keyboard.ModifierStateModel
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD5121PersistentModifiersTest {

    private class RecordingSessionTransport : RemoteTransport {
        val events = mutableListOf<String>()
        val state = MutableStateFlow<ConnectionState>(
            ConnectionState.Connected(ConnectionChannel.WIFI, "192.168.1.50:45678")
        )
        override val connectionState: StateFlow<ConnectionState> = state
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) = Unit
        override fun disconnect(isUserInitiated: Boolean) {
            events.add("DISCONNECT")
            state.value = ConnectionState.Disconnected
        }
        override fun sendPing() = Unit
        override fun sendPointerDelta(dx: Int, dy: Int) = Unit
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) { events.add("BTN:$button:$action") }
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) = Unit
        override fun sendProductivityAction(action: ProductivityAction) = Unit
        override fun sendUnicodeText(text: String) = Unit
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) { events.add("KEY:$keyCode:$modifierMask") }
        override fun setHeldModifiers(modifierMask: Int) { events.add("MOD:$modifierMask") }
    }

    @Test
    fun `router owns authoritative held modifier state across Activity recreation without duplicate MOD commands`() {
        val wifi = RecordingSessionTransport()
        val bt = RecordingSessionTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.WIFI)

        // User activates Ctrl + Shift
        val mask = KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT
        router.setHeldModifiers(mask)
        assertEquals(mask, router.heldModifierMask.value)
        assertEquals(listOf("MOD:5"), wifi.events)

        // Simulate Activity recreation / ON_PAUSE / ON_STOP / ON_RESUME restoring UI from router.heldModifierMask
        val restoredUiModel = ModifierStateModel()
        restoredUiModel.syncFromMask(router.heldModifierMask.value)
        router.setHeldModifiers(restoredUiModel.currentWireMask())

        // Zero duplicate MOD commands and zero unintended KEY_UP!
        assertEquals(mask, router.heldModifierMask.value)
        assertEquals(listOf("MOD:5"), wifi.events)

        // Continue selecting files with Ctrl+Shift+click
        router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.CLICK)
        assertEquals(listOf("MOD:5", "BTN:LEFT:CLICK"), wifi.events)
        assertEquals(mask, router.heldModifierMask.value)

        // Independent release of Shift keeps Ctrl active
        router.setHeldModifiers(KeyboardModifierMask.CTRL)
        assertEquals(KeyboardModifierMask.CTRL, router.heldModifierMask.value)
        assertEquals(listOf("MOD:5", "BTN:LEFT:CLICK", "MOD:1"), wifi.events)

        // Explicit release of Ctrl emits MOD:0 once
        router.setHeldModifiers(0)
        assertEquals(0, router.heldModifierMask.value)
        assertEquals(listOf("MOD:5", "BTN:LEFT:CLICK", "MOD:1", "MOD:0"), wifi.events)
    }

    @Test
    fun `alt and win modifiers persist across temporary app switching and release on manual disconnect`() {
        val usb = RecordingSessionTransport()
        val bt = RecordingSessionTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val router = ActiveTransportRouter(usb, bt, scope, ConnectionChannel.USB_WINDOWS_RECEIVER, usbTransport = usb)

        val altWin = KeyboardModifierMask.ALT or KeyboardModifierMask.WIN
        router.setHeldModifiers(altWin)
        assertEquals(altWin, router.heldModifierMask.value)

        // Manual disconnect MUST emit MOD:0 before closing transport and reset heldModifierMask to 0
        router.disconnect(isUserInitiated = true)
        assertEquals(0, router.heldModifierMask.value)
        assertEquals(listOf("MOD:10", "MOD:0", "DISCONNECT"), usb.events)
    }

    @Test
    fun `genuine session termination and transport switching always reset held modifiers safely`() {
        val wifi = RecordingSessionTransport()
        val bt = RecordingSessionTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.WIFI)

        router.setHeldModifiers(KeyboardModifierMask.SHIFT)
        assertEquals(KeyboardModifierMask.SHIFT, router.heldModifierMask.value)

        // Genuine remote session drop clears router.heldModifierMask so reconnection starts clean
        wifi.state.value = ConnectionState.Disconnected
        assertEquals(0, router.heldModifierMask.value)

        // Reconnect and hold Ctrl, then switch channel -> must emit MOD:0 before disconnecting Wi-Fi
        wifi.events.clear()
        wifi.state.value = ConnectionState.Connected(ConnectionChannel.WIFI, "192.168.1.50:45678")
        router.setHeldModifiers(KeyboardModifierMask.CTRL)
        assertTrue(router.switchChannelSafely(ConnectionChannel.BLUETOOTH))
        assertEquals(0, router.heldModifierMask.value)
        assertTrue(wifi.events.indexOf("MOD:0") in 0 until wifi.events.indexOf("DISCONNECT"))
    }

    @Test
    fun `bluetooth HID preserves Ctrl Shift Alt Win across mouse clicks without unexpected neutral reports`() {
        val hid = HidInputStateManager()
        hid.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")

        val allMods = HidKeyboardLayoutMapper.toHidModifierMask(
            KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT or KeyboardModifierMask.ALT or KeyboardModifierMask.WIN
        )
        assertEquals(
            HidDescriptor.MOD_LEFT_CTRL or HidDescriptor.MOD_LEFT_SHIFT or HidDescriptor.MOD_LEFT_ALT or HidDescriptor.MOD_LEFT_GUI,
            allMods
        )

        val setPkts = hid.setHeldKeyboardModifiers(allMods)
        assertEquals(1, setPkts.size)
        assertEquals(allMods.toByte(), setPkts[0].payload[0])

        // Redundant re-sync after ON_RESUME emits zero packets (no unexpected neutral report, no duplicate)
        assertTrue(hid.setHeldKeyboardModifiers(allMods).isEmpty())

        // Mouse clicks do not emit any keyboard neutral report
        val clickPkts = hid.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.CLICK)
        assertFalse(clickPkts.any { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD })
        assertEquals(allMods, hid.currentHeldKeyboardModifierMask())
    }
}
