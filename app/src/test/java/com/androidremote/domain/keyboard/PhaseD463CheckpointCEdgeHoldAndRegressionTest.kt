package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.VoiceDictationStateMachine
import com.androidremote.domain.voice.VoiceRecognitionCapability
import com.androidremote.domain.voice.VoiceSegmentCommitCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhaseD463CheckpointCEdgeHoldAndRegressionTest {

    @Test
    fun `stationary tap near edge without deliberate drag never triggers edge-hold and emits one Space`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM)

        ctrl.onTouchDown(initialXNormalized = 0.05f)
        // Hold stationary for 500 ms without dragging past threshold
        repeat(20) {
            assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.05f))
        }
        assertFalse(ctrl.navigating)
        assertTrue("Stationary tap must emit exactly one Space", ctrl.onTouchEnd(wasCancelled = false))
    }

    @Test
    fun `deliberate drag to left and right edges produces continuous bounded steps and stops at center or release`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM)

        ctrl.onTouchDown(initialXNormalized = 0.50f)
        val enter = ctrl.onHorizontalDrag(deltaDp = -14f, config = cfg, xNormalized = 0.05f)
        assertTrue(enter.isNavigating)

        // Hold stationary at left extreme (x=0.05) for 500 ms (20 ticks x 25 ms) -> repeated LEFT steps
        var leftSteps = 0
        repeat(20) {
            val s = ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.05f)
            assertTrue("Left edge hold must only emit <= 0 steps", s <= 0)
            leftSteps += s
        }
        assertTrue("Left edge hold over 500 ms should emit multiple LEFT steps (got $leftSteps)", leftSteps <= -4)

        // Move back to center (x=0.50) -> continuous repetition MUST stop immediately
        ctrl.onHorizontalDrag(deltaDp = 2f, config = cfg, xNormalized = 0.50f)
        repeat(10) {
            assertEquals("Center position must emit 0 edge steps", 0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.50f))
        }

        // Move to right extreme (x=0.95) -> repeated RIGHT steps with no left backlog
        ctrl.onHorizontalDrag(deltaDp = 2f, config = cfg, xNormalized = 0.95f)
        var rightSteps = 0
        repeat(20) {
            val s = ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.95f)
            assertTrue("Right edge hold must only emit >= 0 steps", s >= 0)
            rightSteps += s
        }
        assertTrue("Right edge hold over 500 ms should emit multiple RIGHT steps (got $rightSteps)", rightSteps >= 4)

        // Release finger -> stops immediately, no trailing Space, subsequent ticks emit 0
        assertFalse("Must never emit Space after navigation", ctrl.onTouchEnd(wasCancelled = false))
        assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.95f))
    }

    @Test
    fun `edge speed scales progressively with edge proximity and sensitivity presets while staying bounded`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM)
        ctrl.onTouchDown(0.50f)
        ctrl.onHorizontalDrag(-15f, cfg, xNormalized = 0.25f)

        val centerSpeed = ctrl.computeEdgeSpeedStepsPerSec(0.50f, SpacebarCaretSensitivity.MEDIUM)
        val shallowLeft = abs(ctrl.computeEdgeSpeedStepsPerSec(0.24f, SpacebarCaretSensitivity.MEDIUM))
        val deepLeft = abs(ctrl.computeEdgeSpeedStepsPerSec(0.02f, SpacebarCaretSensitivity.MEDIUM))

        assertEquals(0f, centerSpeed, 1e-5f)
        assertTrue("Deep edge ($deepLeft) must be faster than shallow edge ($shallowLeft)", deepLeft > shallowLeft)
        assertTrue("Shallow edge ($shallowLeft) must be > 0", shallowLeft > 0f)
        assertTrue("Speed must stay bounded <= MAX_SAFE_STEPS_PER_SEC", deepLeft <= SpacebarCaretGestureController.MAX_SAFE_STEPS_PER_SEC)

        // Sensitivity presets scale max speed monotonically
        val lowMax = abs(ctrl.computeEdgeSpeedStepsPerSec(0.0f, SpacebarCaretSensitivity.LOW))
        val medMax = abs(ctrl.computeEdgeSpeedStepsPerSec(0.0f, SpacebarCaretSensitivity.MEDIUM))
        val highMax = abs(ctrl.computeEdgeSpeedStepsPerSec(0.0f, SpacebarCaretSensitivity.HIGH))
        assertTrue(lowMax < medMax && medMax < highMax)
    }

    @Test
    fun `gesture cancellation and disconnect immediately stop edge-hold with zero Space and neutral HID reports`() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.HIGH)
        ctrl.onTouchDown(0.50f)
        ctrl.onHorizontalDrag(15f, cfg, xNormalized = 0.98f)
        assertTrue(ctrl.navigating)

        // Cancelled gesture -> no Space, no further ticks
        assertFalse(ctrl.onTouchEnd(wasCancelled = true))
        assertFalse(ctrl.navigating)
        assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.98f))

        // Verify Bluetooth HID arrow key release remains strictly neutral
        val inputState = HidInputStateManager()
        inputState.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")
        val packets = inputState.enqueueKeyStrokes(HidKeyboardLayoutMapper.mapVirtualKey("RIGHT", 0))
        assertEquals(2, packets.size)
        assertTrue(packets.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
    }

    @Test
    fun `regression check preserves D45 touch proximity and D462 short-word voice integrity`() {
        // D.4.5 touch proximity
        val kb = KeyboardPredictionCoordinator()
        kb.onTouchObserved(KeyTouchSample('h', 0.50f, 0.50f, layoutGeneration = 1L))
        kb.onTextCommitted("h")
        kb.onTouchObserved(KeyTouchSample('o', 0.50f, 0.50f, layoutGeneration = 1L))
        kb.onTextCommitted("o")
        kb.onTouchObserved(KeyTouchSample('l', 0.50f, 0.50f, layoutGeneration = 1L))
        kb.onTextCommitted("l")
        kb.onTouchObserved(KeyTouchSample('s', 0.08f, 0.50f, layoutGeneration = 1L))
        val suggestions = kb.onTextCommitted("s")
        assertTrue(suggestions.any { it.text.equals("hola", ignoreCase = true) })

        // D.4.6.2 voice short-word integrity
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            initialLanguageMode = DictationLanguageMode.SPANISH
        )
        val sid = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = true)
        val coord = VoiceSegmentCommitCoordinator()
        val out = StringBuilder()
        for (seg in listOf("Pan", "y", "leche.")) {
            val fin = sm.onSegmentFinalized(sid, seg)!!
            val p = coord.prepareSegmentForInsertion(fin)
            coord.onSegmentTransmitted(p)
            out.append(p)
        }
        assertEquals("Pan y leche.", out.toString())
    }
}
