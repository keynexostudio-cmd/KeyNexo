package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.2 Checkpoint B:
 * - Actualización en vivo de predicciones tras cada pulsación de Backspace sin requerir otra letra.
 * - Secuencia "señorits" -> BS -> "señorit" -> BS -> "señori" -> BS -> "señor".
 * - Restauración de predicciones de siguiente palabra cuando se borra la última letra de la palabra actual.
 * - Backspace inmediato tras aceptar una sugerencia: elimina el espacio automático y restaura la palabra
 *   en el búfer para edición en vivo, sin borrar ni corromper palabras anteriores.
 * - Seguridad ante borrado más allá del búfer local o tras espacio manual.
 */
class PhaseD42CheckpointBLiveBackspaceTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun repeatedBackspaceImmediatelyRecalculatesSuggestionsAfterEveryCharacterDeleted() {
        val coord = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord.updateConfig(esFirst)

        coord.onTextCommitted("señorits")

        // Delete 's' -> "señorit" -> immediately suggests "señorita", "señoritas"
        val after1 = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertTrue(after1.any { it.text == "señorita" })
        assertTrue(after1.any { it.text == "señoritas" })

        // Delete 't' -> "señori" -> immediately recalculates
        val after2 = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertTrue(after2.any { it.text == "señorita" })

        // Delete 'i' -> "señor" -> offers señora / señorita / señores
        val after3 = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertTrue(after3.any { it.text == "señora" })
        assertTrue(after3.any { it.text == "señorita" })
    }

    @Test
    fun deletingLastLetterOfCurrentWordRestoresNextWordPredictionsWithoutDoubleSpace() {
        val coord = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord.updateConfig(esFirst)
        val out = StringBuilder()

        // Accept "Hola" -> "Hola "
        coord.onTextInput("Hol", true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        coord.onSelectSuggestion(
            coord.currentSuggestions.first { it.text == "Hola" },
            isConnected = true,
            sendBackspace = { out.deleteCharAt(out.length - 1) },
            sendUnicodeText = { out.append(it) }
        )
        assertEquals("Hola ", out.toString())

        // Type 'x' then delete it with Backspace -> Windows is back to "Hola "
        coord.onTextInput("x", true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        out.deleteCharAt(out.length - 1)
        val restored = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertTrue("Context should stay synchronized", coord.isContextSynchronized)
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coord.currentContextState)
        assertTrue("Next-word predictions for 'Hola' must be restored", restored.any { it.text == "cómo" })

        // Selecting 'cómo' must NOT insert a double space
        coord.onSelectSuggestion(
            restored.first { it.text == "cómo" },
            isConnected = true,
            sendBackspace = { out.deleteCharAt(out.length - 1) },
            sendUnicodeText = { out.append(it) }
        )
        assertEquals("Hola cómo ", out.toString())
    }

    @Test
    fun backspaceImmediatelyAfterAcceptedSuggestionRemovesAutoSpaceAndRestoresWordForLiveEditing() {
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(esFirst)
        val out = StringBuilder()

        // Type "sen" -> accept "señorita" -> Windows has "señorita "
        coord.onTextInput("sen", true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        val senorita = coord.currentSuggestions.first { it.text == "señorita" }
        coord.onSelectSuggestion(senorita, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("señorita ", out.toString())
        assertTrue(tracker.isAutoSpaceActive)

        // 1st Backspace removes trailing auto-space in Windows -> "señorita" restored to buffer
        out.deleteCharAt(out.length - 1)
        val afterBs1 = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("señorita", tracker.currentWord)
        assertTrue(tracker.isContextSynchronized)
        assertTrue(afterBs1.any { it.text == "señoritas" })

        // 2nd Backspace deletes 'a' -> "señorit" -> live suggestions recalculate immediately
        out.deleteCharAt(out.length - 1)
        val afterBs2 = coord.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("señorit", tracker.currentWord)
        assertTrue(afterBs2.any { it.text == "señorita" })
    }

    @Test
    fun backspaceAfterManualSpaceRestoresKnownWordAndInvalidatesPastUnknownBoundary() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)
        assertFalse(tracker.isAutoSpaceActive)

        // D.4.4.1 Checkpoint B: deleting a known manual space restores "Hola" for word continuation
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertTrue(tracker.isContextSynchronized)
        assertEquals("Hola", tracker.currentWord)

        // Deleting past the restored word (4 chars + 1 extra) still conservatively invalidates context
        repeat(5) { tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE) }
        assertFalse("Backspace past unknown boundary must conservatively invalidate context", tracker.isContextSynchronized)
    }

    @Test
    fun acceptedSpellingCorrectionRecordsTransientUndoMetadataAndClearsOnInvalidation() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hloa")
        val hola = tracker.currentSuggestions(esFirst).first { it.text == "hola" }
        assertEquals(SuggestionKind.SPELLING_CORRECTION, hola.kind)

        tracker.computeApplyPlan(hola)
        val undo = tracker.pendingCorrectionUndo
        assertNotNull(undo)
        assertEquals("hloa", undo!!.originalTypedWord)
        assertEquals("hola", undo.appliedSuggestion)
        assertTrue(undo.appendedTrailingSpace)

        tracker.invalidateContext("mouse_click")
        assertNull(tracker.pendingCorrectionUndo)
    }
}
