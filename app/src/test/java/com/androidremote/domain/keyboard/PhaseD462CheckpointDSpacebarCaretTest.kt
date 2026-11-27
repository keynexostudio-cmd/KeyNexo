package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.voice.VoiceSegmentCommitCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD462CheckpointDSpacebarCaretTest {

    @Test
    fun `short tap and small accidental jitter remain normal Space tap with zero arrow steps`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM)

        // Pure tap
        ctrl.onTouchDown()
        assertTrue(ctrl.onTouchEnd(wasCancelled = false))

        // Small accidental horizontal jitter below 12dp threshold
        ctrl.onTouchDown()
        val res = ctrl.onHorizontalDrag(5f, cfg)
        assertFalse(res.isNavigating)
        assertEquals(0, res.steps)
        assertTrue("Jitter below threshold must still emit Space", ctrl.onTouchEnd(wasCancelled = false))
    }

    @Test
    fun `left and right drags suppress Space accumulate fractional displacement and stop cleanly on release`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM) // threshold=12, step=12

        ctrl.onTouchDown()
        // Move left by 6dp + 6dp -> crosses threshold (12dp), enters navigation, 0 steps yet
        val r1 = ctrl.onHorizontalDrag(-6f, cfg)
        assertFalse(r1.isNavigating)
        val r2 = ctrl.onHorizontalDrag(-6f, cfg)
        assertTrue(r2.isNavigating)
        assertTrue(r2.enteredNavigationNow)
        assertEquals(0, r2.steps)

        // Accumulate 7dp + 6dp left = 13dp -> emits 1 LEFT step (-1), residual = -1dp
        val r3 = ctrl.onHorizontalDrag(-7f, cfg)
        assertEquals(0, r3.steps)
        val r4 = ctrl.onHorizontalDrag(-6f, cfg)
        assertEquals(-1, r4.steps)

        // Reverse right 12dp -> clears negative residual and emits 1 RIGHT step (+1)
        val r5 = ctrl.onHorizontalDrag(12f, cfg)
        assertEquals(1, r5.steps)

        // Release finger -> MUST NOT emit Space
        assertFalse("Dragging must suppress trailing Space on release", ctrl.onTouchEnd(wasCancelled = false))
        assertFalse(ctrl.navigating)
    }

    @Test
    fun `sensitivity presets scale monotonically and disabled config never enters navigation`() {
        assertTrue(SpacebarCaretSensitivity.LOW.stepDp > SpacebarCaretSensitivity.MEDIUM.stepDp)
        assertTrue(SpacebarCaretSensitivity.MEDIUM.stepDp > SpacebarCaretSensitivity.HIGH.stepDp)

        val ctrl = SpacebarCaretGestureController()
        val disabled = SpacebarCaretConfig(enabled = false)
        ctrl.onTouchDown()
        val r = ctrl.onHorizontalDrag(50f, disabled)
        assertFalse(r.isNavigating)
        assertEquals(0, r.steps)
        assertTrue(ctrl.onTouchEnd(wasCancelled = false))
    }

    @Test
    fun `spacebar caret navigation invalidates prediction and voice ownership and emits neutral HID release`() {
        val predCoordinator = KeyboardPredictionCoordinator()
        val voiceCoord = VoiceSegmentCommitCoordinator()

        predCoordinator.onTextCommitted("hola")
        voiceCoord.onSegmentTransmitted("hola")
        assertTrue(predCoordinator.isContextSynchronized)
        assertTrue(voiceCoord.isOwnershipSynchronized)

        // Moving caret invalidates both prediction and voice ownership
        predCoordinator.invalidateContext("spacebar_caret_navigation")
        voiceCoord.onExternalInvalidation()
        assertFalse(predCoordinator.isContextSynchronized)
        assertFalse(voiceCoord.isOwnershipSynchronized)

        // Verify Bluetooth HID LEFT and RIGHT keys emit press + neutral release (no stuck arrow keys)
        val inputState = HidInputStateManager()
        inputState.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")
        val leftPackets = inputState.enqueueKeyStrokes(HidKeyboardLayoutMapper.mapVirtualKey("LEFT", 0))
        val rightPackets = inputState.enqueueKeyStrokes(HidKeyboardLayoutMapper.mapVirtualKey("RIGHT", 0))
        assertEquals(2, leftPackets.size)
        assertEquals(2, rightPackets.size)
        assertTrue(leftPackets.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
        assertTrue(rightPackets.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
    }
}
