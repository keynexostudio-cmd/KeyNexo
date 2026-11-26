package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.2 Checkpoint D:
 * - Diccionario personal local opt-in (desactivado por defecto).
 * - Adición manual explícita, priorización en el motor, eliminación individual y borrado total.
 * - Rechazo estricto de frases multipalabra y cero aprendizaje silencioso.
 * - Persistencia local determinista (serialización/deserialización).
 */
class PhaseD42CheckpointDPersonalDictionaryTest {

    @Test
    fun personalDictionaryIsDisabledByDefaultAndNeverLearnsSilently() {
        val dict = LocalPersonalDictionary()
        assertFalse("Personal dictionary must default to OFF", dict.isEnabled)
        dict.recordConfirmedSelectionIfSaved("AndroidRemote")
        assertTrue(dict.allWords().isEmpty())
        assertTrue(dict.lookupPrefix("And", 3).isEmpty())
    }

    @Test
    fun explicitSingleWordAdditionPrioritizesCandidateAndRejectsMultiwordStrings() {
        var persistedPayload = ""
        val dict = LocalPersonalDictionary(
            initialEnabled = true,
            onPersist = { persistedPayload = it }
        )

        // Multiword strings are strictly rejected
        assertFalse(dict.addWord("buenos días"))
        assertFalse(dict.addWord("   "))
        assertFalse(dict.addWord("a"))

        // Explicit single-word addition works and persists
        assertTrue(dict.addWord("Antigravity", "es"))
        assertTrue(persistedPayload.contains("Antigravity"))

        val engine = OfflineBilingualPredictionEngine(personalizedProvider = dict)
        val cfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)
        val suggestions = engine.suggestForWord("antig", cfg, maxSuggestions = 3)
        assertEquals("antigravity", suggestions.first().text.lowercase())

        // Reload from persisted string preserves saved word
        val reloaded = LocalPersonalDictionary(initialEnabled = true, initialSerialized = persistedPayload)
        assertEquals(1, reloaded.allWords().size)
        assertEquals("Antigravity", reloaded.allWords().first().word)

        // Remove individual word & clear all
        assertTrue(reloaded.removeWord("Antigravity"))
        assertTrue(reloaded.allWords().isEmpty())

        assertTrue(reloaded.addWord("Poco", "es"))
        assertTrue(reloaded.addWord("AndroidRemote", "en"))
        assertEquals(2, reloaded.allWords().size)
        reloaded.clearAll()
        assertTrue(reloaded.allWords().isEmpty())
    }
}
