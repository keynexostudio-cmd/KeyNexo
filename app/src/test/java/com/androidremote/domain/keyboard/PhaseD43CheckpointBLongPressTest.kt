package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.3 Checkpoint B:
 * - Elegibilidad de palabra desconocida (p. ej. nombres propios / términos personalizados) para
 *   toque corto (aceptar tal cual + espacio automático) o toque largo (ofrecer guardar en diccionario personal).
 * - Rechazo de cadenas aleatorias sin vocales ("zxqwpk") y de palabras de idioma excluido ("wind" en ES_ONLY).
 */
class PhaseD43CheckpointBLongPressTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun unknownCustomWordIsSurfacedAsExplicitCandidateForTapOrLongPressSave() {
        val suggestions = engine.suggestForWord("Antigravity", esFirst, maxSuggestions = 3)
        val unknown = suggestions.firstOrNull { it.text == "Antigravity" }
        assertTrue("Expected unknown word 'Antigravity' as explicit candidate, got $suggestions", unknown != null)
        assertTrue(unknown!!.isUnknownTypedWord)

        // Short tap accepts the exact word + single auto-space without modifying spelling
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Antigravity")
        val plan = tracker.computeApplyPlan(unknown)!!
        assertEquals(0, plan.backspacesToSend)
        assertEquals(" ", plan.textToInsert)
        assertEquals("Antigravity", plan.appliedWord)

        // Once saved to personal dictionary, it is recognized as known (no longer flagged unknown)
        val personal = LocalPersonalDictionary(initialEnabled = true)
        assertTrue(personal.addWord("Antigravity", "es"))
        val engineWithPersonal = OfflineBilingualPredictionEngine(personalizedProvider = personal)
        assertTrue(engineWithPersonal.isKnownWord("Antigravity", PredictionLanguage.SPANISH_FIRST))
    }

    @Test
    fun knownWordIsNotFlaggedAsUnknownAndRandomGarbageIsRejected() {
        val hol = engine.suggestForWord("hol", esFirst, maxSuggestions = 3)
        assertTrue(hol.none { it.isUnknownTypedWord })

        val garbage = engine.suggestForWord("zxqwpk", esFirst, maxSuggestions = 3)
        assertTrue("Random consonant mash must NOT be surfaced", garbage.isEmpty())

        val excluded = engine.suggestForWord("wind", esFirst.copy(language = PredictionLanguage.SPANISH_ONLY), maxSuggestions = 3)
        assertTrue("Excluded English word must NOT be surfaced in SPANISH_ONLY", excluded.isEmpty())
    }
}
