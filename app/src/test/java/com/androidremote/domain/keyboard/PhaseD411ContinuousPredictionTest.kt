package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.KeyboardSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suite determinista de integración y regresión — Fase D.4.1.1 (actualizada a contrato solo-palabras D.4.1.2):
 * Ejercita el pipeline completo KeyboardPredictionCoordinator -> RemoteTypingContextTracker ->
 * OfflineBilingualPredictionEngine -> KeyboardTopRowLayoutSpec -> transporte (Wi-Fi / Bluetooth HID).
 */
class PhaseD411ContinuousPredictionTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    private class RecordingTransport {
        val output = StringBuilder()
        var backspacesSent = 0
        val events = mutableListOf<String>()

        fun sendBackspace() {
            backspacesSent++
            events.add("BS")
            if (output.isNotEmpty()) output.deleteCharAt(output.length - 1)
        }

        fun sendText(text: String) {
            events.add("TEXT:$text")
            output.append(text)
        }
    }

    @Test
    fun continuousThreeStepWordOnlySentenceCompositionFromSingleLetterH() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val transport = RecordingTransport()

        // 1. User types 'H' (Shift + H as virtual key, exact RemoteKeyboardPanel ONE_SHOT path)
        transport.sendText("H")
        val afterH = coordinator.onVirtualKeySent("H", KeyboardModifierMask.SHIFT)
        assertEquals(PredictionContextState.CURRENT_WORD_COMPLETION, coordinator.currentContextState)
        assertTrue(afterH.all { SingleWordValidator.isSingleWord(it.text) })
        val hola = afterH.firstOrNull { it.text == "Hola" }
        assertNotNull("Expected 'Hola' after typing 'H'", hola)

        // 2. Tap 'Hola' -> immediately shows 3 single-word next predictions
        val plan1 = coordinator.onSelectSuggestion(hola!!, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan1)
        assertEquals("Hola ", transport.output.toString())
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coordinator.currentContextState)
        val afterHola = coordinator.currentSuggestions
        assertEquals(KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS, afterHola.size)
        assertTrue(afterHola.all { SingleWordValidator.isSingleWord(it.text) })
        val como = afterHola.firstOrNull { it.text == "cómo" }
        assertNotNull("Expected 'cómo' immediately after selecting 'Hola'", como)

        val diag1 = coordinator.currentDiagnostic!!
        assertEquals(SuggestionKind.COMPLETION, diag1.selectedKind)
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, diag1.resultingState)
        assertTrue(diag1.isSynchronized)
        assertEquals(TopRowBandMode.SUGGESTIONS, diag1.activeStripMode)
        assertNull(diag1.clearReason)

        // 3. Tap 'cómo' -> immediately offers next single words ('estás', 'te', 'va')
        val plan2 = coordinator.onSelectSuggestion(como!!, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan2)
        assertEquals(0, plan2!!.backspacesToSend)
        assertEquals("Hola cómo ", transport.output.toString())
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coordinator.currentContextState)
        val afterComo = coordinator.currentSuggestions
        assertTrue(afterComo.all { SingleWordValidator.isSingleWord(it.text) })
        val estas = afterComo.first { it.text == "estás" }

        // 4. Tap third consecutive single word 'estás' -> still offers next single words!
        val plan3 = coordinator.onSelectSuggestion(estas, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan3)
        assertEquals(0, plan3!!.backspacesToSend)
        assertEquals("Hola cómo estás ", transport.output.toString())
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coordinator.currentContextState)
        assertTrue(coordinator.currentSuggestions.isNotEmpty())
        assertTrue(coordinator.currentSuggestions.all { SingleWordValidator.isSingleWord(it.text) })
    }

    @Test
    fun commaSpacingAndTerminalPunctuationWordStarterAreHandledCleanly() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val transport = RecordingTransport()

        // "Hola, " + "cómo" -> "Hola, cómo "
        transport.sendText("Hola, ")
        coordinator.onTextCommitted("Hola, ")
        val como = coordinator.currentSuggestions.first { it.text == "cómo" }
        coordinator.onSelectSuggestion(como, true, transport::sendBackspace, transport::sendText)
        assertEquals("Hola, cómo ", transport.output.toString())

        // After typing terminal '?' -> single-word capitalized starter ('Espero', 'Todo', 'Gracias')
        val coord2 = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coord2.updateConfig(esFirst)
        val tr2 = RecordingTransport()
        tr2.sendText("Hola cómo estás?")
        coord2.onTextCommitted("Hola cómo estás?")
        assertEquals(PredictionContextState.PHRASE_CONTINUATION, coord2.currentContextState)
        val starters = coord2.currentSuggestions
        assertTrue(starters.isNotEmpty())
        assertTrue(starters.all { SingleWordValidator.isSingleWord(it.text) && it.text[0].isUpperCase() })
        val espero = starters.first { it.text == "Espero" }
        coord2.onSelectSuggestion(espero, true, tr2::sendBackspace, tr2::sendText)
        assertEquals("Hola cómo estás? Espero ", tr2.output.toString())
    }

    @Test
    fun multipleSpellingCorrectionCandidatesForCimoHloaGrasiasNesesitoAndHi() {
        val cimo = engine.suggestForWord("cimo", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals(listOf("cómo", "como", "cima"), cimo)
        assertFalse("Must NOT rank distant 'ciudad' for 'cimo'", cimo.contains("ciudad"))

        val hloa = engine.suggestForWord("hloa", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals(listOf("hola", "hoja", "ola"), hloa)

        val grasias = engine.suggestForWord("grasias", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals("gracias", grasias.first())

        val nesesito = engine.suggestForWord("nesesito", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue(nesesito.contains("necesito"))
        assertTrue(nesesito.contains("necesita"))

        val hiEs = engine.suggestForWord("hi", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue(hiEs.contains("hola"))
        val hiEnOnly = engine.suggestForWord("hi", esFirst.copy(language = PredictionLanguage.ENGLISH_ONLY), maxSuggestions = 3).map { it.text }
        assertFalse(hiEnOnly.any { it.equals("hola", ignoreCase = true) })
    }

    @Test
    fun noDuplicateCandidatesAndEmptyWhenTrulyUnsupported() {
        val cimo = engine.suggestForWord("cimo", esFirst, maxSuggestions = 3)
        assertEquals(cimo.size, cimo.map { it.text.lowercase() }.distinct().size)

        val nonsense = engine.suggestForWord("zxqwpk", esFirst, maxSuggestions = 3)
        assertTrue(nonsense.isEmpty())

        val unsupportedNext = engine.suggestNext(listOf("zxqwpk"), esFirst, maxSuggestions = 3)
        assertTrue(unsupportedNext.isEmpty())
    }

    @Test
    fun genuineInvalidationClearsStateWithReasonAndBlocksUnsafeApply() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val transport = RecordingTransport()

        coordinator.onTextCommitted("Hola ")
        assertTrue(coordinator.currentSuggestions.isNotEmpty())

        coordinator.invalidateContext("mouse_tap")
        assertFalse(coordinator.isContextSynchronized)
        assertEquals(PredictionContextState.CONTEXT_INVALIDATED, coordinator.currentContextState)
        assertTrue(coordinator.currentSuggestions.isEmpty())
        assertEquals("mouse_tap", coordinator.currentDiagnostic?.clearReason)
        assertEquals(TopRowBandMode.FUNCTION_LABELS, coordinator.currentDiagnostic?.activeStripMode)

        val plan = coordinator.onSelectSuggestion(
            WordSuggestion("buenos", "es", 920, replacesCurrentWord = false, kind = SuggestionKind.NEXT_WORD),
            isConnected = true,
            sendBackspace = transport::sendBackspace,
            sendUnicodeText = transport::sendText
        )
        assertNull(plan)
        assertEquals(0, transport.backspacesSent)
        assertEquals("", transport.output.toString())
    }

    @Test
    fun spanishOnlyEnglishOnlyFnPriorityFixedGeometryAndTransportCompatibility() {
        val enOnly = esFirst.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val esOnly = esFirst.copy(language = PredictionLanguage.SPANISH_ONLY)
        assertTrue(engine.suggestNext(listOf("hello"), enOnly).any { it.text == "how" })
        assertTrue(engine.suggestNext(listOf("hello"), esOnly).isEmpty())
        assertTrue(engine.suggestNext(listOf("hola"), esOnly).any { it.text == "cómo" })
        assertTrue(engine.suggestNext(listOf("hola"), enOnly).isEmpty())

        val sample = engine.suggestNext(listOf("hola"), esFirst)
        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(false, FnLayerState.ONE_SHOT, sample, true)
        )
        KeyboardSize.entries.forEach { size ->
            val g = KeyboardTopRowLayoutSpec.geometryFor(size)
            assertTrue(g.hasNonOverlappingHitZones)
        }

        val hidWordStrokes = HidKeyboardLayoutMapper.mapUnicodeText("señorita", HidKeyboardLayout.ES_LATAM)
        assertTrue("Bluetooth HID must emit keystrokes for Spanish ñ word", hidWordStrokes.isNotEmpty())
        val prtScStrokes = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", KeyboardModifierMask.NONE)
        assertTrue("D.4.0 Print Screen HID mapping must remain intact", prtScStrokes.isNotEmpty())
        assertEquals(0x46, prtScStrokes.first().usageId)
    }
}
