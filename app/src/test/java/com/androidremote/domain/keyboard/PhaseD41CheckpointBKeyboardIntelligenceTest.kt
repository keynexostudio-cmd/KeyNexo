package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas de Fase D.4.1 Checkpoint B:
 * - Predicción contextual de siguiente palabra y frases cortas tras aceptar sugerencia o Espacio.
 * - Inserción segura de frases y puntuación española (¿ / ¡ / ? / !) sin espacios duplicados ni borrado indebido.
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
        phraseSuggestionsEnabled = true
    )

    @Test
    fun nextWordAndPhraseSuggestionsAppearImmediatelyAfterAcceptingWord() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hol")
        val wordSuggestions = tracker.currentSuggestions(spanishFirst)
        val hola = wordSuggestions.firstOrNull { it.text == "hola" }
        assertNotNull("Expected 'hola' completion for 'hol'", hola)
        assertEquals(SuggestionKind.COMPLETION, hola!!.kind)

        val applyHola = tracker.computeApplyPlan(hola)!!
        assertEquals(0, applyHola.backspacesToSend)
        assertEquals("a ", applyHola.textToInsert)

        // Immediately transitions to NEXT_WORD_PREDICTION
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, tracker.predictionContextState(spanishFirst))
        val nextSuggestions = tracker.currentSuggestions(spanishFirst)
        assertTrue("Expected contextual next-word/phrase suggestions after 'hola'", nextSuggestions.isNotEmpty())
        assertTrue(nextSuggestions.any { it.text == "¿cómo estás?" && it.kind == SuggestionKind.PHRASE })
        assertTrue(nextSuggestions.any { it.text == "buenos días" && it.kind == SuggestionKind.PHRASE })
        assertTrue(nextSuggestions.all { !it.replacesCurrentWord })
    }

    @Test
    fun nextWordSuggestionsAppearAfterSpaceWithoutDuplicateSpacesOnApply() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)

        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, tracker.predictionContextState(spanishFirst))
        val nextSuggestions = tracker.currentSuggestions(spanishFirst)
        val phrase = nextSuggestions.first { it.text == "¿cómo estás?" }

        val plan = tracker.computeApplyPlan(phrase)!!
        assertEquals("Next-word/phrase insertion must NEVER backspace", 0, plan.backspacesToSend)
        assertEquals("Must not duplicate space after SPACE and must not add space after terminal '?'", "¿cómo estás?", plan.textToInsert)
        assertEquals(SuggestionKind.PHRASE, plan.kind)
    }

    @Test
    fun phraseInsertionAvoidsDuplicateOpeningQuestionMarkInSpanish() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")
        tracker.onTextCommitted("¿")

        val phrase = WordSuggestion(
            text = "¿cómo estás?",
            languageCode = "es",
            score = 960,
            replacesCurrentWord = false,
            kind = SuggestionKind.PHRASE
        )
        val plan = tracker.computeApplyPlan(phrase)!!
        assertEquals(0, plan.backspacesToSend)
        assertEquals("cómo estás?", plan.textToInsert)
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

        // Now recentWords = ["buenos", "días"] -> trigram predictions appear
        val afterBuenosDias = tracker.currentSuggestions(spanishFirst)
        assertTrue(afterBuenosDias.any { it.text == "¿cómo estás?" })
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
            // Must never return the exact typo as a suggestion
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
        // Shared prefix is "H" -> backspaces = 3 ("loa"), insert = "ola "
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
        assertTrue(next.any { it.text == "how are you?" && it.kind == SuggestionKind.PHRASE })
        assertTrue(next.any { it.text == "there" && it.kind == SuggestionKind.NEXT_WORD })

        val teh = engine.suggestForWord("teh", enFirst)
        assertTrue(teh.any { it.text == "the" && it.kind == SuggestionKind.SPELLING_CORRECTION })
    }

    @Test
    fun configTogglesCleanlyControlNextWordPhrasesAndSpellingCorrection() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")

        val noNextWord = spanishFirst.copy(nextWordEnabled = false)
        assertTrue(tracker.currentSuggestions(noNextWord).isEmpty())

        val noPhrases = spanishFirst.copy(phraseSuggestionsEnabled = false)
        val singleNextOnly = tracker.currentSuggestions(noPhrases)
        assertTrue(singleNextOnly.all { it.kind == SuggestionKind.NEXT_WORD && !it.text.contains(' ') })

        val noSpelling = spanishFirst.copy(spellingCorrectionEnabled = false)
        assertTrue(engine.suggestForWord("hloa", noSpelling).isEmpty())
    }

    @Test
    fun contextInvalidationPreventsUnsafeBackspacesAndStaleNextWordSuggestions() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")
        assertTrue(tracker.currentSuggestions(spanishFirst).isNotEmpty())

        // Simulate mouse click / focus change / disconnect
        tracker.invalidateContext()
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(spanishFirst).isEmpty())
        assertNull(
            tracker.computeApplyPlan(
                WordSuggestion("buenos días", "es", 900, replacesCurrentWord = false, kind = SuggestionKind.PHRASE)
            )
        )

        // Ctrl+C shortcut invalidates context
        tracker.onTextCommitted("gracias ")
        assertTrue(tracker.currentSuggestions(spanishFirst).isNotEmpty())
        tracker.onVirtualKeySent("C", KeyboardModifierMask.CTRL)
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(spanishFirst).isEmpty())

        // Navigation key LEFT invalidates context
        tracker.onTextCommitted("hola")
        tracker.onVirtualKeySent("LEFT", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
        assertNull(tracker.computeApplyPlan(WordSuggestion("hola", "es", 1000)))

        // Backspace past local buffer invalidates context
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
