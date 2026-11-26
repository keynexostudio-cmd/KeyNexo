package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.2 Checkpoint E:
 * - Ranking sensible a proximidad táctil normalizada (centro vs borde izquierdo/derecho, independiente del tamaño).
 * - Ignora teclas no alfabéticas (dígitos/modificadores) y nunca altera la letra enviada a Windows.
 * - Deshacer seguro y transitorio de corrección ortográfica sin borrados especulativos.
 */
class PhaseD42CheckpointETouchAndUndoTest {

    @Test
    fun touchProximityResolvesBoundaryNeighborsAndIgnoresCenterAndNonLetters() {
        // Center tap -> no neighbor hint
        assertNull(TouchProximityScorer.resolveHorizontalNeighbor('i', 0.50f))
        // Right edge of 'i' -> 'o'
        assertEquals('o', TouchProximityScorer.resolveHorizontalNeighbor('i', 0.85f))
        // Left edge of 'i' -> 'u'
        assertEquals('u', TouchProximityScorer.resolveHorizontalNeighbor('i', 0.12f))
        // Spanish 'ñ' left edge -> 'l'
        assertEquals('l', TouchProximityScorer.resolveHorizontalNeighbor('ñ', 0.10f))
        // Non-letter keys ignored
        assertNull(TouchProximityScorer.resolveHorizontalNeighbor('5', 0.90f))
        assertNull(TouchProximityScorer.resolveHorizontalNeighbor(' ', 0.10f))
    }

    @Test
    fun boundaryTouchHintBoostsIntendedNeighborCorrectionWithoutAlteringTypedChar() {
        val engine = OfflineBilingualPredictionEngine()
        val cfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)

        // User typed "cama" vs "cima": boundary tap on 'a' (index 1) near 'i'? Better: "cimo" with 'i' near 'o'
        val hintO = listOf(TouchCharHint(charIndex = 1, neighborChar = 'o'))
        val bonusComo = TouchProximityScorer.computeCandidateBonus("como", hintO)
        val bonusCima = TouchProximityScorer.computeCandidateBonus("cima", hintO)
        assertTrue("Expected higher touch bonus for 'como' ($bonusComo) than 'cima' ($bonusCima)", bonusComo > bonusCima)

        val suggestions = engine.suggestForWord("cimo", cfg, maxSuggestions = 3, touchHints = hintO)
        assertTrue(suggestions.isNotEmpty())
        assertEquals("cómo", suggestions.first().text)
    }

    @Test
    fun safeTransientCorrectionUndoRestoresOriginalWordOnlyWhileSynchronized() {
        val engine = OfflineBilingualPredictionEngine()
        val cfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)
        val tracker = RemoteTypingContextTracker(engine)

        tracker.onTextCommitted("hloa")
        val hola = tracker.currentSuggestions(cfg).first { it.text == "hola" }
        val apply = tracker.computeApplyPlan(hola)!!
        assertEquals(3, apply.backspacesToSend)
        assertEquals("ola ", apply.textToInsert)

        // Undo immediately while synchronized: deletes "hola " (5 chars) and restores "hloa"
        val undoPlan = tracker.computeCorrectionUndoPlan()
        assertNotNull(undoPlan)
        assertEquals(5, undoPlan!!.backspacesToSend)
        assertEquals("hloa", undoPlan.textToInsert)
        assertEquals("hloa", tracker.currentWord)

        // Calling undo a second time returns null (single-shot)
        assertNull(tracker.computeCorrectionUndoPlan())

        // After context invalidation, undo is strictly blocked
        tracker.computeApplyPlan(hola)
        tracker.invalidateContext("mouse_click")
        assertNull(tracker.computeCorrectionUndoPlan())
    }
}
