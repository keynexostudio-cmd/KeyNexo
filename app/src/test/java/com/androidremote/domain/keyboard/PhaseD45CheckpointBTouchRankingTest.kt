package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.5 Checkpoint B:
 * - Historial táctil acotado por palabra alineado con buffer y Backspace.
 * - Ranking mejorado por proximidad (p. ej. "hols" tocando 's' cerca del borde con 'a' -> prioriza "hola")
 *   SIN reemplazar jamás el carácter enviado a Windows ("hols").
 * - Limpieza garantizada al confirmar espacio, aceptar sugerencia o invalidar contexto.
 */
class PhaseD45CheckpointBTouchRankingTest {

    private val cfg = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun holsNearASBoundaryPrioritizesHolaWithoutAutoReplacingTypedTextInWindows() {
        val engine = OfflineBilingualPredictionEngine()
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(cfg)
        coord.updateAdaptiveTouchState(AdaptiveTouchConfig(enabled = true, strength = TouchCorrectionStrength.MEDIUM))

        val win = StringBuilder()
        val bs: () -> Unit = { if (win.isNotEmpty()) win.deleteCharAt(win.length - 1) }
        val send: (String) -> Unit = { win.append(it) }

        // Type 'h', 'o', 'l' centered, then 's' near left edge (A/S boundary -> neighbor 'a')
        coord.onTouchObserved(KeyTouchSample('h', 0.50f, 0.50f, layoutGeneration = 1L))
        coord.onTextInput("h", true, bs, send)
        coord.onTouchObserved(KeyTouchSample('o', 0.50f, 0.50f, layoutGeneration = 1L))
        coord.onTextInput("o", true, bs, send)
        coord.onTouchObserved(KeyTouchSample('l', 0.50f, 0.50f, layoutGeneration = 1L))
        coord.onTextInput("l", true, bs, send)
        coord.onTouchObserved(KeyTouchSample('s', 0.08f, 0.50f, layoutGeneration = 1L))
        coord.onTextInput("s", true, bs, send)

        // Windows MUST still have exact typed text "hols" (no silent per-character replacement!)
        assertEquals("hols", win.toString())
        assertEquals(4, tracker.currentWordTouchCount())

        // Suggestions MUST prioritize "hola" cleanly as a single word
        val suggestions = coord.currentSuggestions
        assertTrue(suggestions.isNotEmpty())
        assertEquals("hola", suggestions.first().text)
        assertTrue(suggestions.all { SingleWordValidator.isSingleWord(it.text) })

        // Explicit tap replaces only 's' -> "hola " and clears word-level touch history
        coord.onSelectSuggestion(suggestions.first(), true, bs, send)
        assertEquals("hola ", win.toString())
        assertEquals(0, tracker.currentWordTouchCount())
    }

    @Test
    fun backspaceRemovesCorrespondingTouchObservationAndInvalidationClearsAll() {
        val engine = OfflineBilingualPredictionEngine()
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(cfg)

        coord.onTouchObserved(KeyTouchSample('h', 0.50f, 0.50f, layoutGeneration = 1L))
        coord.onTextCommitted("h")
        coord.onTouchObserved(KeyTouchSample('o', 0.50f, 0.50f, layoutGeneration = 1L))
        coord.onTextCommitted("o")
        assertEquals(2, tracker.currentWordTouchCount())

        // Backspace removes the 'o' touch sample cleanly
        coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals(1, tracker.currentWordTouchCount())

        // Invalidation clears all transient touch samples
        coord.invalidateContext("disconnect")
        assertEquals(0, tracker.currentWordTouchCount())
    }
}
