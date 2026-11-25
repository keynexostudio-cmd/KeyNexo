package com.androidremote.domain.input

import com.androidremote.domain.model.FunctionKeysConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FunctionKeysControllerTest {

    @Test
    fun normalRowHasTenNumbersAndFnRowHasTwelveSequentialFunctions() {
        val ctrl = FunctionKeysController()
        assertEquals(FnLayerState.OFF, ctrl.fnState)
        assertEquals(10, ctrl.currentRowKeys().size)
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), ctrl.currentRowKeys())

        ctrl.onFnShortPress()
        assertEquals(FnLayerState.ONE_SHOT, ctrl.fnState)
        assertEquals(12, ctrl.currentRowKeys().size)
        assertEquals(
            listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"),
            ctrl.currentRowKeys()
        )
        assertTrue(ctrl.currentRowKeys().contains("F11"))
        assertTrue(ctrl.currentRowKeys().contains("F12"))
    }

    @Test
    fun directLongPressMapsAllTenDigitsAndLeavesLettersAndPunctuationUntouched() {
        val ctrl = FunctionKeysController()
        val expected = mapOf(
            "1" to "F1", "2" to "F2", "3" to "F3", "4" to "F4", "5" to "F5",
            "6" to "F6", "7" to "F7", "8" to "F8", "9" to "F9", "0" to "F10"
        )
        for ((digit, fn) in expected) {
            assertEquals("Digit $digit -> $fn", fn, ctrl.resolveDirectLongPressFunctionKey(digit))
        }
        // Q, W and punctuation are NEVER assigned F11/F12
        for (other in listOf("q", "w", "Q", "W", ",", ".", ";", ":")) {
            assertNull("Key '$other' must not map to a function key", ctrl.resolveDirectLongPressFunctionKey(other))
        }
    }

    @Test
    fun oneShotActivatesRestoresAfterOneFunctionKeyAndCancelsOnSecondFnOrLetter() {
        val ctrl = FunctionKeysController()
        assertEquals(FnLayerState.ONE_SHOT, ctrl.onFnShortPress())
        assertEquals(FnLayerState.OFF, ctrl.onFunctionKeyDispatched())
        assertEquals(10, ctrl.currentRowKeys().size)

        // Cancel ONE_SHOT by tapping FN again
        assertEquals(FnLayerState.ONE_SHOT, ctrl.onFnShortPress())
        assertEquals(FnLayerState.OFF, ctrl.onFnShortPress())

        // Cancel ONE_SHOT on unrelated character
        assertEquals(FnLayerState.ONE_SHOT, ctrl.onFnShortPress())
        assertEquals(FnLayerState.OFF, ctrl.onUnrelatedKeyTyped())
    }

    @Test
    fun lockedModePersistsAcrossMultipleFunctionKeysAndUnrelatedKeysUntilUnlocked() {
        val ctrl = FunctionKeysController()
        assertEquals(FnLayerState.LOCKED, ctrl.onFnLongPress())
        assertEquals(12, ctrl.currentRowKeys().size)

        repeat(4) {
            assertEquals(FnLayerState.LOCKED, ctrl.onFunctionKeyDispatched())
        }
        assertEquals(FnLayerState.LOCKED, ctrl.onUnrelatedKeyTyped())

        // Explicit short press unlocks and restores normal 10-key row
        assertEquals(FnLayerState.OFF, ctrl.onFnShortPress())
        assertEquals(10, ctrl.currentRowKeys().size)
    }

    @Test
    fun disablingAllowFnLockExitsLockedModeAndFallsBackToOneShot() {
        val ctrl = FunctionKeysController()
        assertEquals(FnLayerState.LOCKED, ctrl.onFnLongPress())

        ctrl.updateConfig(FunctionKeysConfig(allowFnLock = false))
        assertEquals(FnLayerState.OFF, ctrl.fnState)

        // Long press with allowFnLock=false must NOT enter LOCKED
        assertEquals(FnLayerState.ONE_SHOT, ctrl.onFnLongPress())
    }

    @Test
    fun modifiersDoNotConsumeOneShotOrLockedFnState() {
        val ctrl = FunctionKeysController()
        ctrl.onFnShortPress()
        assertEquals(FnLayerState.ONE_SHOT, ctrl.onModifierToggled())
        assertEquals(FnLayerState.ONE_SHOT, ctrl.fnState)

        ctrl.onFnLongPress()
        assertEquals(FnLayerState.LOCKED, ctrl.onModifierToggled())
        assertEquals(FnLayerState.LOCKED, ctrl.fnState)
    }

    @Test
    fun directLongPressDisabledOrFnRowActiveSuppressesSecondaryMapping() {
        val ctrl = FunctionKeysController(FunctionKeysConfig(longPressEnabled = false))
        assertNull(ctrl.resolveDirectLongPressFunctionKey("1"))
        assertNull(ctrl.resolveDirectLongPressFunctionKey("4"))

        // Even when longPressEnabled=true, FN row keys activate directly (no long-press secondary mapping)
        ctrl.updateConfig(FunctionKeysConfig(longPressEnabled = true))
        ctrl.onFnShortPress()
        assertNull(ctrl.resolveDirectLongPressFunctionKey("1"))
    }

    @Test
    fun lifecycleAndSessionResetClearsFnStateAndInvalidatesOngoingGestures() {
        val ctrl = FunctionKeysController()
        ctrl.onFnLongPress()
        val genBefore = ctrl.gestureGeneration
        assertTrue(ctrl.isGestureValid(genBefore))

        ctrl.onLifecycleOrSessionReset()
        assertEquals(FnLayerState.OFF, ctrl.fnState)
        assertFalse(ctrl.isGestureValid(genBefore))
        assertTrue(ctrl.gestureGeneration > genBefore)
    }

    @Test
    fun activationDurationValidationClampsAndSnapsTo50msSteps() {
        assertEquals(500L, FunctionKeysController.clampActivationDurationMs(100L))
        assertEquals(500L, FunctionKeysController.clampActivationDurationMs(500L))
        assertEquals(1000L, FunctionKeysController.clampActivationDurationMs(1000L))
        assertEquals(1050L, FunctionKeysController.clampActivationDurationMs(1040L))
        assertEquals(2500L, FunctionKeysController.clampActivationDurationMs(2500L))
        assertEquals(2500L, FunctionKeysController.clampActivationDurationMs(5000L))
    }

    @Test
    fun dynamicRowGeometryPreservesTotalWidthWithZeroOverlapAcrossRepresentativeScreens() {
        for (rowWidthDp in listOf(332f, 362f, 384f, 402f)) {
            val geom = FunctionKeysController.measureRowGeometry(rowWidthDp)
            val normalTotal = geom.normalKeyWidthDp * 10f + geom.normalSpacingDp * 9f
            val fnTotal = geom.fnKeyWidthDp * 12f + geom.fnSpacingDp * 11f
            assertEquals(rowWidthDp, normalTotal, 0.01f)
            assertEquals(rowWidthDp, fnTotal, 0.01f)
            assertTrue("FN key width must be positive", geom.fnKeyWidthDp > 25f)
            assertTrue("Normal key width must exceed FN key width", geom.normalKeyWidthDp > geom.fnKeyWidthDp)
        }
    }
}
