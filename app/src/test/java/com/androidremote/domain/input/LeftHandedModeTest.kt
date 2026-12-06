package com.androidremote.domain.input

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.MouseHoldState
import com.androidremote.domain.model.PointerMovementConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias exhaustivas para el Modo zurdo (Fase D.5.5.0).
 */
class LeftHandedModeTest {

    @Test
    fun defaultConfigHasLeftHandedModeOff() {
        val config = PointerMovementConfig()
        assertFalse(config.leftHandedMode)
        assertFalse(PointerMovementConfig.DEFAULT_LEFT_HANDED_MODE)
    }

    @Test
    fun configPreservesPersistedLeftHandedModeValue() {
        val enabledConfig = PointerMovementConfig().copy(leftHandedMode = true)
        assertTrue(enabledConfig.leftHandedMode)

        val restoredOff = enabledConfig.copy(leftHandedMode = false)
        assertFalse(restoredOff.leftHandedMode)
    }

    @Test
    fun rightEdgeScrollActiveInNormalModeAndLeftAreaIsTrackpad() {
        assertEquals(ScrollStripSide.RIGHT, LeftHandedModePolicy.resolveScrollStripSide(false))
        val widthPx = 1000f
        val stripPx = 126f // 42.dp @ 3x density

        assertTrue(LeftHandedModePolicy.isPointInScrollStrip(950f, widthPx, stripPx, leftHandedMode = false))
        assertTrue(LeftHandedModePolicy.isPointInScrollStrip(874f, widthPx, stripPx, leftHandedMode = false))
        assertFalse(LeftHandedModePolicy.isPointInScrollStrip(50f, widthPx, stripPx, leftHandedMode = false))
        assertFalse(LeftHandedModePolicy.isPointInScrollStrip(500f, widthPx, stripPx, leftHandedMode = false))
    }

    @Test
    fun leftEdgeScrollActiveInLeftHandedModeAndRightAreaIsTrackpad() {
        assertEquals(ScrollStripSide.LEFT, LeftHandedModePolicy.resolveScrollStripSide(true))
        val widthPx = 1000f
        val stripPx = 126f // 42.dp @ 3x density

        assertTrue(LeftHandedModePolicy.isPointInScrollStrip(20f, widthPx, stripPx, leftHandedMode = true))
        assertTrue(LeftHandedModePolicy.isPointInScrollStrip(126f, widthPx, stripPx, leftHandedMode = true))
        assertFalse(LeftHandedModePolicy.isPointInScrollStrip(500f, widthPx, stripPx, leftHandedMode = true))
        assertFalse(LeftHandedModePolicy.isPointInScrollStrip(950f, widthPx, stripPx, leftHandedMode = true))
    }

    @Test
    fun visualMouseButtonMappingInNormalMode() {
        assertEquals(MouseButton.LEFT, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.LEFT, false))
        assertEquals(MouseButton.MIDDLE, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.MIDDLE, false))
        assertEquals(MouseButton.RIGHT, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.RIGHT, false))
    }

    @Test
    fun visualMouseButtonMappingInLeftHandedMode() {
        assertEquals(MouseButton.RIGHT, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.LEFT, true))
        assertEquals(MouseButton.MIDDLE, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.MIDDLE, true))
        assertEquals(MouseButton.LEFT, LeftHandedModePolicy.mapVisualMouseButton(MouseButton.RIGHT, true))
    }

    @Test
    fun persistentButtonLocksTrackCorrectVisualAndLogicalButtons() {
        // En modo zurdo: mantener pulsado el botón visual DERECHO bloquea el botón lógico LEFT
        val logicalForVisualRight = LeftHandedModePolicy.mapVisualMouseButton(MouseButton.RIGHT, leftHandedMode = true)
        assertEquals(MouseButton.LEFT, logicalForVisualRight)

        val leftLockedHoldState = MouseHoldState(isLeftButtonLocked = true)
        assertTrue(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.RIGHT, leftLockedHoldState, leftHandedMode = true))
        assertFalse(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.LEFT, leftLockedHoldState, leftHandedMode = true))
        assertFalse(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.MIDDLE, leftLockedHoldState, leftHandedMode = true))

        // En modo zurdo: mantener pulsado el botón visual IZQUIERDO bloquea el botón lógico RIGHT
        val rightLockedHoldState = MouseHoldState(isRightButtonLocked = true)
        assertTrue(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.LEFT, rightLockedHoldState, leftHandedMode = true))
        assertFalse(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.RIGHT, rightLockedHoldState, leftHandedMode = true))

        // El botón CENTRAL permanece intacto en ambos modos
        val middleLockedHoldState = MouseHoldState(isMiddleButtonHeld = true)
        assertTrue(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.MIDDLE, middleLockedHoldState, leftHandedMode = false))
        assertTrue(LeftHandedModePolicy.isVisualMouseButtonLocked(MouseButton.MIDDLE, middleLockedHoldState, leftHandedMode = true))
    }

    @Test
    fun togglingLeftHandedModeWhileButtonHeldEmitsExactUpAndPreventsStuckState() {
        val emitted = mutableListOf<Pair<MouseButton, MouseButtonAction>>()
        val heldState = MouseHoldState(isLeftButtonLocked = true)

        val reconciled = LeftHandedModePolicy.reconcileModeToggle(heldState) { button, action ->
            emitted.add(button to action)
        }

        assertEquals(listOf(MouseButton.LEFT to MouseButtonAction.UP), emitted)
        assertEquals(MouseHoldState(), reconciled)
    }

    @Test
    fun togglingLeftHandedModeWithRightOrMiddleHeldReleasesExactHeldButton() {
        val rightEvents = mutableListOf<Pair<MouseButton, MouseButtonAction>>()
        val afterRight = LeftHandedModePolicy.reconcileModeToggle(MouseHoldState(isRightButtonLocked = true)) { b, a ->
            rightEvents.add(b to a)
        }
        assertEquals(listOf(MouseButton.RIGHT to MouseButtonAction.UP), rightEvents)
        assertEquals(MouseHoldState(), afterRight)

        val middleEvents = mutableListOf<Pair<MouseButton, MouseButtonAction>>()
        val afterMiddle = LeftHandedModePolicy.reconcileModeToggle(MouseHoldState(isMiddleButtonHeld = true)) { b, a ->
            middleEvents.add(b to a)
        }
        assertEquals(listOf(MouseButton.MIDDLE to MouseButtonAction.UP), middleEvents)
        assertEquals(MouseHoldState(), afterMiddle)

        // Sin botones retenidos: 0 eventos emitidos (nunca emite UP huérfanos)
        val idleEvents = mutableListOf<Pair<MouseButton, MouseButtonAction>>()
        val afterIdle = LeftHandedModePolicy.reconcileModeToggle(MouseHoldState()) { b, a ->
            idleEvents.add(b to a)
        }
        assertTrue(idleEvents.isEmpty())
        assertEquals(MouseHoldState(), afterIdle)
    }

    @Test
    fun trackpadPointerMovementAxesAndSensitivityAreUnaffectedByLeftHandedMode() {
        val normalProcessor = PointerMovementProcessor(PointerMovementConfig(leftHandedMode = false))
        val leftHandedProcessor = PointerMovementProcessor(PointerMovementConfig(leftHandedMode = true))

        normalProcessor.onTouchStart()
        leftHandedProcessor.onTouchStart()

        val normalMove = normalProcessor.processDelta(18.5f, -12.25f)
        val leftHandedMove = leftHandedProcessor.processDelta(18.5f, -12.25f)

        assertEquals(normalMove, leftHandedMove)
        assertTrue((leftHandedMove?.first ?: 0) > 0)
        assertTrue((leftHandedMove?.second ?: 0) < 0)
    }
}
