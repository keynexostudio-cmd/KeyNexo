package com.androidremote.domain.hid

import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD512CheckpointCBluetoothHidModifierTest {

    @Test
    fun `ctrl held across repeated mouse clicks persists in keyboard report and releases cleanly`() {
        val state = HidInputStateManager()
        state.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")

        val ctrlHid = HidKeyboardLayoutMapper.toHidModifierMask(KeyboardModifierMask.CTRL)
        assertEquals(HidDescriptor.MOD_LEFT_CTRL, ctrlHid)

        val downPkts = state.setHeldKeyboardModifiers(ctrlHid)
        assertEquals(1, downPkts.size)
        assertEquals(HidDescriptor.REPORT_ID_KEYBOARD, downPkts[0].reportId)
        assertEquals(HidDescriptor.MOD_LEFT_CTRL.toByte(), downPkts[0].payload[0])
        assertEquals(0.toByte(), downPkts[0].payload[2])

        // Two consecutive mouse clicks must NOT clear held Ctrl
        val click1 = state.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.CLICK)
        val click2 = state.enqueueMouseButtonAction(MouseButton.LEFT, MouseButtonAction.CLICK)
        assertTrue(click1.all { it.reportId == HidDescriptor.REPORT_ID_MOUSE })
        assertTrue(click2.all { it.reportId == HidDescriptor.REPORT_ID_MOUSE })
        assertEquals(HidDescriptor.MOD_LEFT_CTRL, state.currentHeldKeyboardModifierMask())

        // Release Ctrl -> single neutral keyboard report; second release is a no-op
        val upPkts = state.setHeldKeyboardModifiers(0)
        assertEquals(1, upPkts.size)
        assertEquals(HidDescriptor.REPORT_ID_KEYBOARD, upPkts[0].reportId)
        assertEquals(0.toByte(), upPkts[0].payload[0])
        assertTrue(state.setHeldKeyboardModifiers(0).isEmpty())
    }

    @Test
    fun `shift and ctrl plus shift map to exact USB HID bits and survive key release while held`() {
        val state = HidInputStateManager()
        state.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")

        val ctrlShiftHid = HidKeyboardLayoutMapper.toHidModifierMask(
            KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT
        )
        assertEquals(HidDescriptor.MOD_LEFT_CTRL or HidDescriptor.MOD_LEFT_SHIFT, ctrlShiftHid)

        state.setHeldKeyboardModifiers(ctrlShiftHid)

        // Send Right Arrow while Ctrl+Shift is held -> press has Ctrl+Shift+Right, key-up keeps Ctrl+Shift held!
        val arrowStrokes = HidKeyboardLayoutMapper.mapVirtualKey("RIGHT", KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT)
        val pkts = state.enqueueKeyStrokes(arrowStrokes)
        assertEquals(2, pkts.size)
        assertEquals(ctrlShiftHid.toByte(), pkts[0].payload[0])
        assertEquals(0x4F.toByte(), pkts[0].payload[2]) // HID Right Arrow usage
        assertEquals(ctrlShiftHid.toByte(), pkts[1].payload[0]) // Held modifiers preserved!
        assertEquals(0.toByte(), pkts[1].payload[2])

        // Release Shift only -> Ctrl remains held
        val releaseShift = state.setHeldKeyboardModifiers(HidDescriptor.MOD_LEFT_CTRL)
        assertEquals(1, releaseShift.size)
        assertEquals(HidDescriptor.MOD_LEFT_CTRL.toByte(), releaseShift[0].payload[0])
        assertEquals(HidDescriptor.MOD_LEFT_CTRL, state.currentHeldKeyboardModifierMask())
    }

    @Test
    fun `ctrl A C V X shortcuts map to exact HID usages and disconnect emits neutral keyboard cleanup`() {
        val expected = mapOf(
            "A" to 0x04,
            "C" to 0x06,
            "V" to 0x19,
            "X" to 0x1B
        )
        for ((key, usage) in expected) {
            val strokes = HidKeyboardLayoutMapper.mapVirtualKey(key, KeyboardModifierMask.CTRL)
            assertEquals(1, strokes.size)
            assertEquals(HidDescriptor.MOD_LEFT_CTRL, strokes[0].modifierMask)
            assertEquals(usage, strokes[0].usageId)
        }

        // Disconnect while Ctrl is held must emit neutral keyboard report and reset state to 0
        val state = HidInputStateManager()
        state.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")
        state.setHeldKeyboardModifiers(HidDescriptor.MOD_LEFT_CTRL)
        val (_, cleanup) = state.prepareControlledCleanupAndInvalidate()
        assertTrue(cleanup.any { it.reportId == HidDescriptor.REPORT_ID_KEYBOARD && it.payload[0] == 0.toByte() })
        assertEquals(0, state.currentHeldKeyboardModifierMask())
    }
}
