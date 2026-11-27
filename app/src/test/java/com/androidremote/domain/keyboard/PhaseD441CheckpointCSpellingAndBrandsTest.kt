package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.4.1 Checkpoint C:
 * - Corrección ortográfica aproximada para nombres de apps/marcas y vocabulario del diccionario personal:
 *   "wahtsapp", "watsapp", "whatsap", "whatsapp" -> "WhatsApp"; "andriodremote" -> "AndroidRemote".
 * - Preservación de grafía mixta canónica y compatibilidad con modos de idioma y pruebas previas.
 */
class PhaseD441CheckpointCSpellingAndBrandsTest {

    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun misspelledBrandAndAppNamesAreCorrectedWithCanonicalMixedCase() {
        val engine = OfflineBilingualPredictionEngine()

        for (typo in listOf("wahtsapp", "watsapp", "whatsap", "whatsapp")) {
            val res = engine.suggestForWord(typo, esFirst, maxSuggestions = 3).map { it.text }
            assertTrue("Expected 'WhatsApp' for '$typo', got $res", res.contains("WhatsApp"))
        }

        val ar = engine.suggestForWord("andriodremote", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'AndroidRemote' for 'andriodremote', got $ar", ar.contains("AndroidRemote"))

        val yt = engine.suggestForWord("youtbe", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'YouTube' for 'youtbe', got $yt", yt.contains("YouTube"))

        val tg = engine.suggestForWord("telegrma", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'Telegram' for 'telegrma', got $tg", tg.contains("Telegram"))
    }

    @Test
    fun userSavedPersonalWordParticipatesInApproximateSpellingCorrection() {
        val personal = LocalPersonalDictionary(initialEnabled = true)
        assertTrue(personal.addWord("MiProyectoX", "es"))
        val engine = OfflineBilingualPredictionEngine(personalizedProvider = personal)

        // Transposition typo on user-saved mixed-case personal word
        val res = engine.suggestForWord("miporyectox", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected personal word 'MiProyectoX' in corrections, got $res", res.contains("MiProyectoX"))
        // No duplicates
        assertEquals(res.size, res.map { it.lowercase() }.distinct().size)
    }

    @Test
    fun existingSpanishCorrectionsRemainIntact() {
        val engine = OfflineBilingualPredictionEngine()
        assertEquals(listOf("cómo", "como", "cima"), engine.suggestForWord("cimo", esFirst, 3).map { it.text })
        assertEquals(listOf("hola", "hoja", "ola"), engine.suggestForWord("hloa", esFirst, 3).map { it.text })
        assertEquals("gracias", engine.suggestForWord("grasias", esFirst, 3).first().text)
        assertTrue(engine.suggestForWord("nesesito", esFirst, 3).any { it.text == "necesito" })
    }
}
