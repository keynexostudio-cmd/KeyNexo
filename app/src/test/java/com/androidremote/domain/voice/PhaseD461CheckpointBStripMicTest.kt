package com.androidremote.domain.voice

import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.keyboard.KeyboardTopRowLayoutSpec
import com.androidremote.domain.keyboard.SuggestionKind
import com.androidremote.domain.keyboard.TopRowBandMode
import com.androidremote.domain.keyboard.WordSuggestion
import com.androidremote.domain.model.KeyboardSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD461CheckpointBStripMicTest {

    @Test
    fun `top row geometry height remains strictly invariant across all keyboard sizes with mic anchored in strip`() {
        for (size in KeyboardSize.entries) {
            val geom = KeyboardTopRowLayoutSpec.geometryFor(size)
            assertEquals(
                geom.upperStripHeightDp + geom.interBandGapDp + geom.lowerKeysHeightDp,
                geom.totalHeightDp
            )
            assertTrue("Upper strip must stay >= 22dp for accessible suggestions + mic", geom.upperStripHeightDp >= 22)
        }
    }

    @Test
    fun `all three suggestion slots remain preserved beside the inline microphone button`() {
        val sampleSuggestions = listOf(
            WordSuggestion(text = "hola", languageCode = "es", kind = SuggestionKind.COMPLETION, score = 100),
            WordSuggestion(text = "hoy", languageCode = "es", kind = SuggestionKind.COMPLETION, score = 90),
            WordSuggestion(text = "hora", languageCode = "es", kind = SuggestionKind.COMPLETION, score = 80),
            WordSuggestion(text = "hotel", languageCode = "es", kind = SuggestionKind.COMPLETION, score = 70)
        )
        val visible = KeyboardTopRowLayoutSpec.visibleSuggestions(
            symbolsMode = false,
            fnState = FnLayerState.OFF,
            suggestions = sampleSuggestions
        )
        assertEquals(KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS, visible.size)
        assertEquals(
            TopRowBandMode.SUGGESTIONS,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.OFF,
                suggestions = sampleSuggestions,
                showSecondaryFnLabels = true
            )
        )
    }
}
