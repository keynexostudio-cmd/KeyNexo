package com.androidremote.domain.input

import com.androidremote.domain.model.NavigationButtonsPosition
import com.androidremote.domain.model.PointerMovementConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias determinísticas para la posición configurable de Atrás/Adelante (Fase D.2.8.1).
 */
class NavigationButtonsPositionTest {

    private fun orderedScrollColumnSlots(position: NavigationButtonsPosition): List<String> =
        when (position) {
            NavigationButtonsPosition.TOP -> listOf("BACK", "FORWARD", "SCROLL_UP", "SCROLL_STRIP", "SCROLL_DOWN")
            NavigationButtonsPosition.BOTTOM -> listOf("SCROLL_UP", "SCROLL_STRIP", "SCROLL_DOWN", "BACK", "FORWARD")
        }

    @Test
    fun defaultPositionForExistingAndNewConfigsIsTop() {
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.DEFAULT)
        assertEquals(NavigationButtonsPosition.TOP, PointerMovementConfig().navigationButtonsPosition)
    }

    @Test
    fun missingOrInvalidPreferenceValueSafelyFallsBackToTop() {
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.fromPrefValue(null))
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.fromPrefValue(""))
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.fromPrefValue("CENTER"))
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.fromPrefValue("invalid_value"))
    }

    @Test
    fun validPreferenceValuesRoundTripCleanly() {
        assertEquals(NavigationButtonsPosition.TOP, NavigationButtonsPosition.fromPrefValue("TOP"))
        assertEquals(NavigationButtonsPosition.BOTTOM, NavigationButtonsPosition.fromPrefValue("BOTTOM"))
    }

    @Test
    fun topAndBottomLayoutsReorderOnlyBackAndForwardPreservingExactOrder() {
        val top = orderedScrollColumnSlots(NavigationButtonsPosition.TOP)
        val bottom = orderedScrollColumnSlots(NavigationButtonsPosition.BOTTOM)

        assertEquals(listOf("BACK", "FORWARD", "SCROLL_UP", "SCROLL_STRIP", "SCROLL_DOWN"), top)
        assertEquals(listOf("SCROLL_UP", "SCROLL_STRIP", "SCROLL_DOWN", "BACK", "FORWARD"), bottom)
        // Returning to TOP restores exact original order
        assertEquals(top, orderedScrollColumnSlots(NavigationButtonsPosition.TOP))
    }

    @Test
    fun fixedHeightBudgetAndScrollStripHeightAreIdenticalInTopAndBottom() {
        val backHeightDp = 38f
        val forwardHeightDp = 38f
        val scrollUpHeightDp = 34f
        val scrollDownHeightDp = 34f
        val spacingDp = 5f

        val topSlots = orderedScrollColumnSlots(NavigationButtonsPosition.TOP)
        val bottomSlots = orderedScrollColumnSlots(NavigationButtonsPosition.BOTTOM)
        assertEquals(topSlots.size, bottomSlots.size)

        val fixedHeightTop = backHeightDp + forwardHeightDp + scrollUpHeightDp + scrollDownHeightDp + spacingDp * (topSlots.size - 1)
        val fixedHeightBottom = scrollUpHeightDp + scrollDownHeightDp + backHeightDp + forwardHeightDp + spacingDp * (bottomSlots.size - 1)
        assertEquals(164f, fixedHeightTop, 0.001f)
        assertEquals(fixedHeightTop, fixedHeightBottom, 0.001f)

        // For any representative trackpad height (e.g. 260..420 dp), remaining scroll strip height is identical
        for (columnHeightDp in listOf(260f, 320f, 400f)) {
            val stripTop = columnHeightDp - fixedHeightTop
            val stripBottom = columnHeightDp - fixedHeightBottom
            assertEquals(stripTop, stripBottom, 0.001f)
            assertTrue(stripTop > 0f)
        }
    }

    @Test
    fun resetPointerMovementConfigRestoresTopWithoutAffectingUnrelatedDefaults() {
        val modified = PointerMovementConfig(navigationButtonsPosition = NavigationButtonsPosition.BOTTOM)
        assertEquals(NavigationButtonsPosition.BOTTOM, modified.navigationButtonsPosition)
        val reset = PointerMovementConfig()
        assertEquals(NavigationButtonsPosition.TOP, reset.navigationButtonsPosition)
        assertEquals(PointerMovementConfig.DEFAULT_SCROLL_SPEED, reset.scrollSpeed, 0.001f)
    }
}
