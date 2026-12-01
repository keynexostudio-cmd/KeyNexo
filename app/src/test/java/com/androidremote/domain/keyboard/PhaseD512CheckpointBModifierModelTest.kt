package com.androidremote.domain.keyboard

import com.androidremote.data.transport.ActiveTransportRouter
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.PingState
import com.androidremote.data.transport.RemoteInputStatus
import com.androidremote.data.transport.RemoteTransport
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

class PhaseD512CheckpointBModifierModelTest {

    @Test
    fun `ctrl toggle emits exact down then persists across clicks then emits single up`() {
        val model = ModifierStateModel()
        assertEquals(0, model.currentWireMask())

        val down = model.toggleLatched(KeyboardModifierMask.CTRL)
        assertTrue(down.changed)
        assertEquals(KeyboardModifierMask.CTRL, down.newWireMask)
        assertEquals(KeyboardModifierMask.CTRL, down.pressedBits)
        assertEquals(0, down.releasedBits)
        assertEquals(ModifierKeyState.LATCHED, model.stateOf(KeyboardModifierMask.CTRL))

        // Redundant sync with same mask produces no duplicate transition
        val noop = model.syncFromMask(KeyboardModifierMask.CTRL)
        assertFalse(noop.changed)
        assertEquals(0, noop.pressedBits)
        assertEquals(0, noop.releasedBits)

        val up = model.toggleLatched(KeyboardModifierMask.CTRL)
        assertTrue(up.changed)
        assertEquals(0, up.newWireMask)
        assertEquals(0, up.pressedBits)
        assertEquals(KeyboardModifierMask.CTRL, up.releasedBits)
        assertEquals(ModifierKeyState.RELEASED, model.stateOf(KeyboardModifierMask.CTRL))
    }

    @Test
    fun `ctrl plus shift simultaneous modifiers release independently without clearing each other`() {
        val model = ModifierStateModel()
        val t1 = model.toggleLatched(KeyboardModifierMask.CTRL)
        assertEquals(KeyboardModifierMask.CTRL, t1.newWireMask)

        val t2 = model.toggleLatched(KeyboardModifierMask.SHIFT)
        assertEquals(KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT, t2.newWireMask)
        assertEquals(KeyboardModifierMask.SHIFT, t2.pressedBits)
        assertEquals(0, t2.releasedBits)

        // Release Shift only -> Ctrl remains held
        val t3 = model.toggleLatched(KeyboardModifierMask.SHIFT)
        assertEquals(KeyboardModifierMask.CTRL, t3.newWireMask)
        assertEquals(KeyboardModifierMask.SHIFT, t3.releasedBits)
        assertEquals(ModifierKeyState.LATCHED, model.stateOf(KeyboardModifierMask.CTRL))
        assertEquals(ModifierKeyState.RELEASED, model.stateOf(KeyboardModifierMask.SHIFT))

        // Release Ctrl -> all released
        val t4 = model.toggleLatched(KeyboardModifierMask.CTRL)
        assertEquals(0, t4.newWireMask)
        assertEquals(KeyboardModifierMask.CTRL, t4.releasedBits)
    }

    @Test
    fun `disconnect reset clears all held modifiers in one transition and prevents duplicate release`() {
        val model = ModifierStateModel()
        model.syncFromMask(KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT)

        val reset1 = model.resetOnDisconnect()
        assertTrue(reset1.changed)
        assertEquals(0, reset1.newWireMask)
        assertEquals(KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT, reset1.releasedBits)

        val reset2 = model.resetOnDisconnect()
        assertFalse(reset2.changed)
        assertEquals(0, reset2.releasedBits)
    }

    private class RecordingTransport : RemoteTransport {
        val events = mutableListOf<String>()
        val state = MutableStateFlow<ConnectionState>(
            ConnectionState.Connected(ConnectionChannel.WIFI, "127.0.0.1:45678")
        )
        override val connectionState: StateFlow<ConnectionState> = state
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) = Unit
        override fun disconnect(isUserInitiated: Boolean) { events.add("DISCONNECT") }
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
    fun `ActiveTransportRouter preserves modifier across mouse clicks and releases held modifiers on channel switch`() {
        val wifi = RecordingTransport()
        val bt = RecordingTransport()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val router = ActiveTransportRouter(wifi, bt, scope, ConnectionChannel.WIFI)

        // Ctrl-down -> click -> click -> mouse button lock -> Ctrl-up
        router.setHeldModifiers(KeyboardModifierMask.CTRL)
        router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.CLICK)
        router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.CLICK)
        router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)
        router.setHeldModifiers(0)

        assertEquals(
            listOf(
                "MOD:1",
                "BTN:LEFT:CLICK",
                "BTN:LEFT:CLICK",
                "BTN:LEFT:DOWN",
                "BTN:LEFT:UP",
                "MOD:0"
            ),
            wifi.events
        )

        // Hold Shift then switch channel -> router must emit MOD:0 before disconnecting outgoing transport
        wifi.events.clear()
        router.setHeldModifiers(KeyboardModifierMask.SHIFT)
        assertTrue(router.switchChannelSafely(ConnectionChannel.BLUETOOTH))
        assertTrue(wifi.events.contains("MOD:0"))
        assertTrue(wifi.events.indexOf("MOD:0") < wifi.events.indexOf("DISCONNECT"))
    }
}
