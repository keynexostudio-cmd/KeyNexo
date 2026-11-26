package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas de Fase D.4.1 Checkpoint B (actualizadas a contrato solo-palabras de D.4.1.2):
 * - Predicción contextual de siguiente palabra tras aceptar sugerencia o Espacio.
 * - Inserción segura de palabras individuales sin espacios duplicados ni borrado indebido.
 * - Corrección ortográfica offline acotada (Damerau-Levenshtein + proximidad + tildes/ñ) sin autoreemplazo.
 * - Prioridad bilingüe (Español primero, Inglés primero, Solo español, Solo inglés) y conmutadores de configuración.
 * - Invalidación segura del contexto remoto ante clics, atajos, flechas y borrado más allá del búfer local.
 */
class PhaseD41CheckpointBKeyboardIntelligenceTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val spanishFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun nextWordSuggestionsAppearImmediatelyAfterAcceptingWord() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hol")
        val wordSuggestions = tracker.currentSuggestions(spanishFirst)
        val hola = wordSuggestions.firstOrNull { it.text == "hola" }
        assertNotNull("Expected 'hola' completion for 'hol'", hola)
        assertEquals(SuggestionKind.COMPLETION, hola!!.kind)

        val applyHola = tracker.computeApplyPlan(hola)!!
        assertEquals(0, applyHola.backspacesToSend)
        assertEquals("a ", applyHola.textToInsert)

        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, tracker.predictionContextState(spanishFirst))
        val nextSuggestions = tracker.currentSuggestions(spanishFirst)
        assertTrue("Expected contextual next-word suggestions after 'hola'", nextSuggestions.isNotEmpty())
        assertTrue(nextSuggestions.all { SingleWordValidator.isSingleWord(it.text) })
        assertTrue(nextSuggestions.any { it.text == "cómo" && it.kind == SuggestionKind.NEXT_WORD })
        assertTrue(nextSuggestions.any { it.text == "estás" && it.kind == SuggestionKind.NEXT_WORD })
        assertTrue(nextSuggestions.all { !it.replacesCurrentWord })
    }

    @Test
    fun nextWordSuggestionsAppearAfterSpaceWithoutDuplicateSpacesOnApply() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)

        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, tracker.predictionContextState(spanishFirst))
        val nextSuggestions = tracker.currentSuggestions(spanishFirst)
        val nextWord = nextSuggestions.first { it.text == "cómo" }

        val plan = tracker.computeApplyPlan(nextWord)!!
        assertEquals("Next-word insertion must NEVER backspace", 0, plan.backspacesToSend)
        assertEquals("Must not duplicate space after SPACE", "cómo ", plan.textToInsert)
        assertEquals(SuggestionKind.NEXT_WORD, plan.kind)
    }

    @Test
    fun manualOpeningQuestionMarkIsPreservedWithoutDuplicateSpaces() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ¿")

        val nextWord = WordSuggestion(
            text = "cómo",
            languageCode = "es",
            score = 960,
            replacesCurrentWord = false,
            kind = SuggestionKind.NEXT_WORD
        )
        val plan = tracker.computeApplyPlan(nextWord)!!
        assertEquals(0, plan.backspacesToSend)
        assertEquals("cómo ", plan.textToInsert)
    }

    @Test
    fun chainedTrigramNextWordPredictionWorksForBuenosDias() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("buenos")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)

        val afterBuenos = tracker.currentSuggestions(spanishFirst)
        val dias = afterBuenos.firstOrNull { it.text == "días" }
        assertNotNull("Expected 'días' after 'buenos '", dias)
        assertEquals(SuggestionKind.NEXT_WORD, dias!!.kind)

        val planDias = tracker.computeApplyPlan(dias)!!
        assertEquals(0, planDias.backspacesToSend)
        assertEquals("días ", planDias.textToInsert)

        // Now recentWords = ["buenos", "días"] -> single-word trigram predictions appear
        val afterBuenosDias = tracker.currentSuggestions(spanishFirst)
        assertTrue(afterBuenosDias.all { SingleWordValidator.isSingleWord(it.text) })
        assertTrue(afterBuenosDias.any { it.text == "cómo" })
    }

    @Test
    fun spellingCorrectionHandlesTranspositionSubstitutionMissingCharsAndAccents() {
        val cases = listOf(
            "hloa" to "hola",
            "grasias" to "gracias",
            "espanol" to "español",
            "tambn" to "también",
            "estaz" to "estás"
        )
        for ((typed, expected) in cases) {
            val suggestions = engine.suggestForWord(typed, spanishFirst, maxSuggestions = 3)
            assertTrue(
                "Expected '$expected' for '$typed', got ${suggestions.map { it.text }}",
                suggestions.any { it.text == expected }
            )
            assertTrue(suggestions.all { SingleWordValidator.isSingleWord(it.text) })
            assertFalse(suggestions.any { it.text == typed })
        }
    }

    @Test
    fun spellingCorrectionPreservesTitleAndUpperCaseAndUsesMinimalBackspaces() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hloa")
        val suggestion = tracker.currentSuggestions(spanishFirst).first { it.text == "Hola" }
        assertEquals(SuggestionKind.SPELLING_CORRECTION, suggestion.kind)

        val plan = tracker.computeApplyPlan(suggestion)!!
        assertEquals(3, plan.backspacesToSend)
        assertEquals("ola ", plan.textToInsert)

        val upper = engine.suggestForWord("GRASIAS", spanishFirst, maxSuggestions = 3)
        assertTrue(upper.any { it.text == "GRACIAS" })
    }

    @Test
    fun hiSuggestsHolaInSpanishFirstWithoutForcingItInEnglishOnly() {
        val esFirst = engine.suggestForWord("hi", spanishFirst, maxSuggestions = 3)
        assertTrue(
            "In SPANISH_FIRST, 'hi' should offer 'hola' cleanly, got ${esFirst.map { it.text }}",
            esFirst.any { it.text == "hola" }
        )

        val enOnlyConfig = spanishFirst.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val enOnly = engine.suggestForWord("hi", enOnlyConfig, maxSuggestions = 3)
        assertFalse(
            "In ENGLISH_ONLY, 'hi' must NOT force 'hola'",
            enOnly.any { it.text.equals("hola", ignoreCase = true) }
        )
    }

    @Test
    fun englishPriorityNextWordAndSpellingCorrectionWorkOffline() {
        val enFirst = spanishFirst.copy(language = PredictionLanguage.ENGLISH_FIRST)
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hello")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)

        val next = tracker.currentSuggestions(enFirst)
        assertTrue(next.all { SingleWordValidator.isSingleWord(it.text) })
        assertTrue(next.any { it.text == "how" && it.kind == SuggestionKind.NEXT_WORD })
        assertTrue(next.any { it.text == "there" && it.kind == SuggestionKind.NEXT_WORD })

        val teh = engine.suggestForWord("teh", enFirst)
        assertTrue(teh.any { it.text == "the" && it.kind == SuggestionKind.SPELLING_CORRECTION })
    }

    @Test
    fun configTogglesCleanlyControlNextWordAndSpellingCorrection() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")

        val noNextWord = spanishFirst.copy(nextWordEnabled = false)
        assertTrue(tracker.currentSuggestions(noNextWord).isEmpty())

        val singleNextOnly = tracker.currentSuggestions(spanishFirst)
        assertTrue(singleNextOnly.all { it.kind == SuggestionKind.NEXT_WORD && SingleWordValidator.isSingleWord(it.text) })

        val noSpelling = spanishFirst.copy(spellingCorrectionEnabled = false)
        assertTrue(engine.suggestForWord("hloa", noSpelling).isEmpty())
    }

    @Test
    fun contextInvalidationPreventsUnsafeBackspacesAndStaleNextWordSuggestions() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")
        assertTrue(tracker.currentSuggestions(spanishFirst).isNotEmpty())

        tracker.invalidateContext()
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(spanishFirst).isEmpty())
        assertNull(
            tracker.computeApplyPlan(
                WordSuggestion("buenos", "es", 900, replacesCurrentWord = false, kind = SuggestionKind.NEXT_WORD)
            )
        )

        tracker.onTextCommitted("gracias ")
        assertTrue(tracker.currentSuggestions(spanishFirst).isNotEmpty())
        tracker.onVirtualKeySent("C", KeyboardModifierMask.CTRL)
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(spanishFirst).isEmpty())

        tracker.onTextCommitted("hola")
        tracker.onVirtualKeySent("LEFT", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
        assertNull(tracker.computeApplyPlan(WordSuggestion("hola", "es", 1000)))

        tracker.onTextCommitted("ho")
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("h", tracker.currentWord)
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("", tracker.currentWord)
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
    }

    @Test
    fun boundedDamerauLevenshteinComputesExactSmallEditDistances() {
        assertEquals(0, OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("hola", "hola", 2))
        assertEquals(1, OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("hloa", "hola", 2))
        assertEquals(1, OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("grasias", "gracias", 2))
        assertEquals(1, OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("estaz", "estas", 2))
        assertEquals(2, OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("tambn", "tambien", 2))
        assertTrue(OfflineBilingualPredictionEngine.boundedDamerauLevenshtein("hola", "computadora", 2) > 2)
    }
}
