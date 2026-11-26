package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.3 Checkpoint D:
 * - Aprendizaje híbrido opt-in desactivado por defecto.
 * - Promoción solo tras 3 ocurrencias calificadas distintas (con debounce de repetición inmediata).
 * - Veto inmediato tras corrección o borrado para jamás aprender errores tipográficos.
 * - Filtrado estricto de tokens tipo contraseña, números, símbolos y cadenas aleatorias.
 */
class PhaseD43CheckpointDHybridLearningTest {

    @Test
    fun hybridLearnerIsOffByDefaultAndPromotesOnlyAfterThresholdDistinctOccurrences() {
        val personal = LocalPersonalDictionary(initialEnabled = true)
        val learner = HybridVocabularyLearner(
            personalDictionary = personal,
            isKnownInBaseLexicon = { it.equals("hola", ignoreCase = true) },
            repetitionThreshold = 3
        )

        // Disabled by default: never learns
        assertFalse(learner.isAutoLearningEnabled)
        assertFalse(learner.observeCompletedWord("Antigravity"))
        assertTrue(personal.allWords().isEmpty())

        // Opt-in enabled
        learner.setAutoLearningEnabled(true)

        // 1st occurrence
        assertFalse(learner.observeCompletedWord("Antigravity"))
        assertEquals(1, learner.observedCountFor("Antigravity"))

        // Immediate back-to-back repeat does NOT double count
        assertFalse(learner.observeCompletedWord("Antigravity"))
        assertEquals(1, learner.observedCountFor("Antigravity"))

        // Intervening known word resets immediate-repeat guard
        assertFalse(learner.observeCompletedWord("hola"))
        assertFalse(learner.observeCompletedWord("Antigravity"))
        assertEquals(2, learner.observedCountFor("Antigravity"))

        assertFalse(learner.observeCompletedWord("hola"))
        // 3rd distinct occurrence promotes into personal dictionary!
        assertTrue(learner.observeCompletedWord("Antigravity"))
        assertTrue(personal.allWords().any { it.word == "Antigravity" })
    }

    @Test
    fun vetoPreventsLearningCorrectedTyposAndFiltersSensitiveOrGarbageTokens() {
        val personal = LocalPersonalDictionary(initialEnabled = true)
        val learner = HybridVocabularyLearner(
            personalDictionary = personal,
            isKnownInBaseLexicon = { false },
            repetitionThreshold = 3
        )
        learner.setAutoLearningEnabled(true)

        // Veto cancels observation
        learner.observeCompletedWord("grasias")
        assertEquals(1, learner.observedCountFor("grasias"))
        learner.vetoLastObservation()
        assertEquals(0, learner.observedCountFor("grasias"))

        // Sensitive / password-like / numeric / garbage tokens rejected
        assertFalse(HybridVocabularyLearner.isEligibleForAutomaticLearning("PaSsWoRd"))
        assertFalse(HybridVocabularyLearner.isEligibleForAutomaticLearning("clave123"))
        assertFalse(HybridVocabularyLearner.isEligibleForAutomaticLearning("zxqwpk"))
        assertFalse(HybridVocabularyLearner.isEligibleForAutomaticLearning("aaaa"))
        assertFalse(HybridVocabularyLearner.isEligibleForAutomaticLearning("dos palabras"))
        assertTrue(HybridVocabularyLearner.isEligibleForAutomaticLearning("Antigravity"))
        assertTrue(HybridVocabularyLearner.isEligibleForAutomaticLearning("AndroidRemote"))
    }
}
