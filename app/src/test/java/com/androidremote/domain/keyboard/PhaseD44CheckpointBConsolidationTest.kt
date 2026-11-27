package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de consolidación y no regresión — Fase D.4.4 Checkpoint B:
 * - Interacción conjunta de capitalización contextual, espaciado automático, puntuación inteligente,
 *   Backspace en vivo, signos españoles (¿ / ¡ / Ñ / Ü / tildes), inglés y guardado de desconocidas.
 */
class PhaseD44CheckpointBConsolidationTest {

    @Test
    fun endToEndSentenceWithAutoSpaceSmartPunctuationShiftBackspaceAndPersonalWord() {
        val personal = LocalPersonalDictionary(initialEnabled = true)
        assertTrue(personal.addWord("pingüino", "es"))
        assertTrue(personal.addWord("WhatsApp", "en"))

        val engine = OfflineBilingualPredictionEngine(personalizedProvider = personal)
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            nextWordEnabled = true,
            spellingCorrectionEnabled = true,
            phraseSuggestionsEnabled = false
        )
        coord.updateConfig(cfg)
        val win = StringBuilder()
        val bs: () -> Unit = { if (win.isNotEmpty()) win.deleteCharAt(win.length - 1) }
        val send: (String) -> Unit = { win.append(it) }

        // 1. Shift ONE_SHOT + 'p' -> Title Case 'Pingüino' preserving Ü
        coord.updateShiftMode(KeyboardShiftMode.ONE_SHOT)
        coord.onTextInput("P", true, bs, send)
        coord.updateShiftMode(KeyboardShiftMode.OFF)
        coord.onTextInput("ing", true, bs, send)
        val pinguino = coord.currentSuggestions.first { it.text == "Pingüino" }
        coord.onSelectSuggestion(pinguino, true, bs, send)
        assertEquals("Pingüino ", win.toString())

        // 2. Smart comma removes auto-space cleanly
        coord.onTextInput(",", true, bs, send)
        assertEquals("Pingüino, ", win.toString())

        // 3. Mixed-case brand mid-sentence preserves exact "WhatsApp"
        coord.onTextInput("whats", true, bs, send)
        val wa = coord.currentSuggestions.first { it.text == "WhatsApp" }
        coord.onSelectSuggestion(wa, true, bs, send)
        assertEquals("Pingüino, WhatsApp ", win.toString())

        // 4. Smart period removes auto-space cleanly
        coord.onTextInput(".", true, bs, send)
        assertEquals("Pingüino, WhatsApp.", win.toString())

        // 5. English-only mode preserves capitalization rules
        coord.updateConfig(cfg.copy(language = PredictionLanguage.ENGLISH_ONLY))
        coord.updateShiftMode(KeyboardShiftMode.LOCKED)
        coord.onTextInput(" ", true, bs, send)
        coord.onTextInput("HEL", true, bs, send)
        val helloUpper = coord.currentSuggestions.first { it.text == "HELLO" }
        coord.onSelectSuggestion(helloUpper, true, bs, send)
        assertEquals("Pingüino, WhatsApp. HELLO ", win.toString())

        // 6. Backspace immediately after accepted suggestion restores "HELLO" into buffer
        bs()
        coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("HELLO", tracker.currentWord)
        assertTrue(tracker.isContextSynchronized)
        assertFalse(win.toString().contains("  "))
    }
}
