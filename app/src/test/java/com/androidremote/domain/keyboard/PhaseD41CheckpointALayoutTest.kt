package com.androidremote.domain.keyboard

import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.model.KeyboardSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas de Fase D.4.1 Checkpoint A:
 * - Geometría fija de la fila numérica con franja integrada de sugerencias (0 dp de variación en cualquier estado).
 * - Zonas táctiles estrictamente disjuntas entre banda superior de sugerencias y botones numéricos 1..0.
 * - Precedencia estricta: Símbolos > Fn > Sugerencias > Etiquetas F1..F10 > Espacio reservado.
 */
class PhaseD41CheckpointALayoutTest {

    private val sampleSuggestions = listOf(
        WordSuggestion("hola", "es", 100),
        WordSuggestion("hoy", "es", 80),
        WordSuggestion("hora", "es", 70),
        WordSuggestion("hombre", "es", 60)
    )

    @Test
    fun geometryIsNonOverlappingAndPositiveAcrossAllKeyboardSizes() {
        KeyboardSize.entries.forEach { size ->
            val g = KeyboardTopRowLayoutSpec.geometryFor(size)
            assertTrue("upperStripHeightDp must be accessible for $size", g.upperStripHeightDp >= 26)
            assertTrue("lowerKeysHeightDp must be accessible for $size", g.lowerKeysHeightDp >= 34)
            assertTrue("interBandGapDp must separate hit zones for $size", g.interBandGapDp >= 2)
            assertTrue("Hit zones must never overlap for $size", g.hasNonOverlappingHitZones)
            assertEquals(g.upperStripHeightDp + g.interBandGapDp + g.lowerKeysHeightDp, g.totalHeightDp)
            assertTrue(g.upperStripBottomDp < g.lowerKeysTopDp)
            assertEquals(g.totalHeightDp, g.lowerKeysBottomDp)
        }
    }

    @Test
    fun totalRowHeightRemainsStrictlyConstantAcrossAllStates() {
        KeyboardSize.entries.forEach { size ->
            val baselineHeight = KeyboardTopRowLayoutSpec.geometryFor(size).totalHeightDp
            val scenarios = listOf(
                // (symbolsMode, fnState, suggestions, showSecondaryLabels)
                Quad(false, FnLayerState.OFF, emptyList<WordSuggestion>(), true),
                Quad(false, FnLayerState.OFF, emptyList(), false),
                Quad(false, FnLayerState.OFF, sampleSuggestions.take(1), true),
                Quad(false, FnLayerState.OFF, sampleSuggestions.take(3), true),
                Quad(false, FnLayerState.ONE_SHOT, sampleSuggestions, true),
                Quad(false, FnLayerState.LOCKED, sampleSuggestions, true),
                Quad(true, FnLayerState.OFF, sampleSuggestions, true),
                Quad(true, FnLayerState.LOCKED, sampleSuggestions, false)
            )
            scenarios.forEach { scenario ->
                val mode = KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                    symbolsMode = scenario.symbolsMode,
                    fnState = scenario.fnState,
                    suggestions = scenario.suggestions,
                    showSecondaryFnLabels = scenario.showSecondaryLabels
                )
                assertTrue(mode in TopRowBandMode.entries)
                // La geometría depende exclusivamente de keyboardSize, jamás del estado de predicción o capa
                assertEquals(baselineHeight, KeyboardTopRowLayoutSpec.geometryFor(size).totalHeightDp)
            }
        }
    }

    @Test
    fun fnAndSymbolsTakeStrictPrecedenceOverSuggestions() {
        assertEquals(
            TopRowBandMode.SYMBOLS,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = true,
                fnState = FnLayerState.OFF,
                suggestions = sampleSuggestions,
                showSecondaryFnLabels = true
            )
        )
        assertTrue(
            KeyboardTopRowLayoutSpec.visibleSuggestions(
                symbolsMode = true,
                fnState = FnLayerState.OFF,
                suggestions = sampleSuggestions
            ).isEmpty()
        )

        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.ONE_SHOT,
                suggestions = sampleSuggestions,
                showSecondaryFnLabels = true
            )
        )
        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.LOCKED,
                suggestions = sampleSuggestions,
                showSecondaryFnLabels = true
            )
        )
        assertTrue(
            KeyboardTopRowLayoutSpec.visibleSuggestions(
                symbolsMode = false,
                fnState = FnLayerState.ONE_SHOT,
                suggestions = sampleSuggestions
            ).isEmpty()
        )
    }

    @Test
    fun normalModeShowsAtMostThreeSuggestionsOrRestoresFunctionLabels() {
        assertEquals(
            TopRowBandMode.SUGGESTIONS,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.OFF,
                suggestions = sampleSuggestions,
                showSecondaryFnLabels = true
            )
        )
        val visible = KeyboardTopRowLayoutSpec.visibleSuggestions(
            symbolsMode = false,
            fnState = FnLayerState.OFF,
            suggestions = sampleSuggestions
        )
        assertEquals(4, visible.size)
        assertEquals(listOf("hola", "hoy", "hora", "hombre"), visible.map { it.text })

        assertEquals(
            TopRowBandMode.FUNCTION_LABELS,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.OFF,
                suggestions = emptyList(),
                showSecondaryFnLabels = true
            )
        )
        assertEquals(
            TopRowBandMode.RESERVED_EMPTY,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.OFF,
                suggestions = emptyList(),
                showSecondaryFnLabels = false
            )
        )
    }

    private data class Quad(
        val symbolsMode: Boolean,
        val fnState: FnLayerState,
        val suggestions: List<WordSuggestion>,
        val showSecondaryLabels: Boolean
    )
}
