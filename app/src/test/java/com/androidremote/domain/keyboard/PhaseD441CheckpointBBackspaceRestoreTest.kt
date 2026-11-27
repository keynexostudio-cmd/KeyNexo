package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.4.1 Checkpoint B:
 * - Restauración de palabra editable tras borrar tanto un espacio automático como un espacio manual.
 * - Escenario exacto: "señorita " -> Backspace -> "s" = "señoritas" con contexto actualizado en vivo.
 * - Protección conservadora al cruzar un límite desconocido.
 */
class PhaseD441CheckpointBBackspaceRestoreTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val cfg = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun autoSpaceBackspaceAndAppendLetterProducesSenoritas() {
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(cfg)
        val win = StringBuilder()
        val bs: () -> Unit = { if (win.isNotEmpty()) win.deleteCharAt(win.length - 1) }
        val send: (String) -> Unit = { win.append(it) }

        coord.onTextInput("senor", true, bs, send)
        val senorita = coord.currentSuggestions.first { it.text == "señorita" }
        coord.onSelectSuggestion(senorita, true, bs, send)
        assertEquals("señorita ", win.toString())
        assertTrue(tracker.isAutoSpaceActive)

        // Backspace deletes auto-space -> restores "señorita" into buffer
        bs()
        coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("señorita", tracker.currentWord)

        // Typing 's' continues the word -> "señoritas"
        coord.onTextInput("s", true, bs, send)
        assertEquals("señoritas", win.toString())
        assertEquals("señoritas", tracker.currentWord)
    }

    @Test
    fun manualSpaceBackspaceAndAppendLetterProducesSenoritasWithoutBreakingSmartPunctuation() {
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(cfg)
        val win = StringBuilder()
        val bs: () -> Unit = { if (win.isNotEmpty()) win.deleteCharAt(win.length - 1) }
        val send: (String) -> Unit = { win.append(it) }

        // Type "señorita" character by character + manual SPACE
        coord.onTextInput("señorita", true, bs, send)
        send(" ")
        coord.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)
        assertEquals("señorita ", win.toString())
        assertFalse("Manual space must NOT be marked as auto-space", tracker.isAutoSpaceActive)

        // Backspace deletes manual space -> restores "señorita" into editable buffer
        bs()
        coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("señorita", tracker.currentWord)
        assertTrue(tracker.isContextSynchronized)

        // Type 's' -> continues as "señoritas" (NOT a new word "s"!)
        coord.onTextInput("s", true, bs, send)
        assertEquals("señoritas", win.toString())
        assertEquals("señoritas", tracker.currentWord)
        assertFalse(win.toString().contains("  "))
    }

    @Test
    fun backspaceOnManualSpaceWithNoKnownWordInvalidatesConservatively() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.invalidateContext("mouse_click")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
    }
}
