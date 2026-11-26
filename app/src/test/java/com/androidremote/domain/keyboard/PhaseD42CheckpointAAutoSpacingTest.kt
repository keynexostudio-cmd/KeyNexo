package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.2 Checkpoint A:
 * - Espaciado automático tipo Gboard (exactamente un espacio tras aceptar cualquier sugerencia).
 * - Puntuación inteligente conservadora: elimina el espacio automático previo ante ',', '.', '?', '!', ';', ':',
 *   jamás borra un espacio escrito manualmente por el usuario.
 * - Capitalización tras puntuación terminal y preservación de signos de apertura españoles (¿ / ¡).
 */
class PhaseD42CheckpointAAutoSpacingTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    private class SimTransport {
        val text = StringBuilder()
        var backspaces = 0

        fun bs() {
            backspaces++
            if (text.isNotEmpty()) text.deleteCharAt(text.length - 1)
        }

        fun send(s: String) {
            text.append(s)
        }
    }

    @Test
    fun automaticSingleTrailingSpaceWorksAcrossThreeConsecutiveWordSelections() {
        val coord = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord.updateConfig(esFirst)
        val tr = SimTransport()

        coord.onTextInput("hol", true, tr::bs, tr::send)
        val hola = coord.currentSuggestions.first { it.text == "hola" }
        coord.onSelectSuggestion(hola, true, tr::bs, tr::send)
        assertEquals("hola ", tr.text.toString())

        val como = coord.currentSuggestions.first { it.text == "cómo" }
        coord.onSelectSuggestion(como, true, tr::bs, tr::send)
        assertEquals("hola cómo ", tr.text.toString())

        val estas = coord.currentSuggestions.first { it.text == "estás" }
        coord.onSelectSuggestion(estas, true, tr::bs, tr::send)
        assertEquals("hola cómo estás ", tr.text.toString())
        assertFalse("Must never contain double spaces", tr.text.toString().contains("  "))
    }

    @Test
    fun smartPunctuationRemovesAutoSpaceForCommaAndPeriodWithoutDeletingManualSpace() {
        val coord = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord.updateConfig(esFirst)
        val tr = SimTransport()

        // Accept "Hola" -> "Hola " (auto-space)
        coord.onTextInput("Hol", true, tr::bs, tr::send)
        coord.onSelectSuggestion(coord.currentSuggestions.first { it.text == "Hola" }, true, tr::bs, tr::send)
        assertEquals("Hola ", tr.text.toString())

        // Type ',' -> rewrites "Hola " to "Hola, " (not "Hola , ")
        coord.onTextInput(",", true, tr::bs, tr::send)
        assertEquals("Hola, ", tr.text.toString())

        // Continue with next-word predictions cleanly without double space
        val como = coord.currentSuggestions.first { it.text == "cómo" }
        coord.onSelectSuggestion(como, true, tr::bs, tr::send)
        val estas = coord.currentSuggestions.first { it.text == "estás" }
        coord.onSelectSuggestion(estas, true, tr::bs, tr::send)
        assertEquals("Hola, cómo estás ", tr.text.toString())

        // Type '?' -> rewrites "Hola, cómo estás " to "Hola, cómo estás?" (not "estás ?")
        coord.onTextInput("?", true, tr::bs, tr::send)
        assertEquals("Hola, cómo estás?", tr.text.toString())

        // Next capitalized sentence starter prepends a single leading space automatically
        val starter = coord.currentSuggestions.first { it.text == "Espero" }
        coord.onSelectSuggestion(starter, true, tr::bs, tr::send)
        assertEquals("Hola, cómo estás? Espero ", tr.text.toString())
    }

    @Test
    fun periodAfterAutoSpaceProducesCleanPeriodWithoutTrailingSpace() {
        val coord = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord.updateConfig(esFirst)
        val tr = SimTransport()

        coord.onTextInput("Hol", true, tr::bs, tr::send)
        coord.onSelectSuggestion(coord.currentSuggestions.first { it.text == "Hola" }, true, tr::bs, tr::send)
        coord.onTextInput(".", true, tr::bs, tr::send)
        assertEquals("Hola.", tr.text.toString())
    }

    @Test
    fun manualSpaceIsNeverDeletedSpeculativelyBySmartPunctuation() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola")
        tracker.onVirtualKeySent("SPACE", KeyboardModifierMask.NONE)

        assertFalse("Manual SPACE must NOT be owned as auto-space", tracker.isAutoSpaceActive)
        assertNull("Must NOT delete a manually typed space", tracker.computeSmartPunctuationPlan("."))
        assertNull("Must NOT delete a manually typed space", tracker.computeSmartPunctuationPlan(","))
    }

    @Test
    fun smartPunctuationIsDisabledWhenContextIsInvalidated() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hol")
        assertNotNull(tracker.computeApplyPlan(WordSuggestion("Hola", "es", 1000)))
        assertTrue(tracker.isAutoSpaceActive)

        tracker.invalidateContext("mouse_click")
        assertFalse(tracker.isAutoSpaceActive)
        assertNull(tracker.computeSmartPunctuationPlan("."))
    }
}
