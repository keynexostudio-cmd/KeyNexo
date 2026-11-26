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
 * Suite determinista de integración y regresión — Fase D.4.1.1:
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
        phraseSuggestionsEnabled = true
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
    fun continuousThreeStepSentenceCompositionFromSingleLetterH() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val transport = RecordingTransport()

        // 1. User types 'H' (Shift + H as virtual key, exact RemoteKeyboardPanel ONE_SHOT path)
        transport.sendText("H")
        val afterH = coordinator.onVirtualKeySent("H", KeyboardModifierMask.SHIFT)
        assertEquals(PredictionContextState.CURRENT_WORD_COMPLETION, coordinator.currentContextState)
        val hola = afterH.firstOrNull { it.text == "Hola" }
        assertNotNull("Expected 'Hola' after typing 'H'", hola)

        // 2. Tap 'Hola' -> immediately shows 3 relevant next-word/phrase suggestions
        val plan1 = coordinator.onSelectSuggestion(hola!!, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan1)
        assertEquals("Hola ", transport.output.toString())
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coordinator.currentContextState)
        val afterHola = coordinator.currentSuggestions
        assertEquals(3, afterHola.size)
        val comoEstas = afterHola.firstOrNull { it.text == "¿cómo estás?" }
        assertNotNull("Expected '¿cómo estás?' immediately after selecting 'Hola'", comoEstas)

        // Verify diagnostics: no false invalidation, active strip stays in SUGGESTIONS mode
        val diag1 = coordinator.currentDiagnostic!!
        assertEquals(SuggestionKind.COMPLETION, diag1.selectedKind)
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, diag1.resultingState)
        assertTrue(diag1.isSynchronized)
        assertEquals(TopRowBandMode.SUGGESTIONS, diag1.activeStripMode)
        assertNull(diag1.clearReason)

        // 3. Tap '¿cómo estás?' -> immediately transitions to PHRASE_CONTINUATION with next-sentence suggestions!
        val plan2 = coordinator.onSelectSuggestion(comoEstas!!, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan2)
        assertEquals(0, plan2!!.backspacesToSend)
        assertEquals("Hola ¿cómo estás?", transport.output.toString())
        assertEquals(PredictionContextState.PHRASE_CONTINUATION, coordinator.currentContextState)
        val afterPhrase = coordinator.currentSuggestions
        assertTrue("Expected follow-up sentence continuations after '¿cómo estás?'", afterPhrase.isNotEmpty())
        assertTrue(afterPhrase.any { it.text == "Espero que bien" })

        // 4. Tap third consecutive suggestion -> clean single leading space + sentence capitalization!
        val third = afterPhrase.first { it.text == "Espero que bien" }
        val plan3 = coordinator.onSelectSuggestion(third, true, transport::sendBackspace, transport::sendText)
        assertNotNull(plan3)
        assertEquals(0, plan3!!.backspacesToSend)
        assertEquals("Hola ¿cómo estás? Espero que bien ", transport.output.toString())
        assertEquals(PredictionContextState.NEXT_WORD_PREDICTION, coordinator.currentContextState)
        assertTrue("Fourth-step continuations should still be available after 'bien'", coordinator.currentSuggestions.isNotEmpty())
    }

    @Test
    fun commaSpacingAndOpeningPunctuationAreHandledCleanly() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val transport = RecordingTransport()

        // "Hola, " + "¿cómo estás?" -> "Hola, ¿cómo estás?"
        transport.sendText("Hola, ")
        coordinator.onTextCommitted("Hola, ")
        val phrase = coordinator.currentSuggestions.first { it.text == "¿cómo estás?" }
        coordinator.onSelectSuggestion(phrase, true, transport::sendBackspace, transport::sendText)
        assertEquals("Hola, ¿cómo estás?", transport.output.toString())

        // Manual opening '¿' avoids duplicate '¿'
        val tracker2 = RemoteTypingContextTracker(engine)
        tracker2.onTextCommitted("Hola ¿")
        val plan = tracker2.computeApplyPlan(
            WordSuggestion("¿cómo estás?", "es", 960, replacesCurrentWord = false, kind = SuggestionKind.PHRASE)
        )!!
        assertEquals(0, plan.backspacesToSend)
        assertEquals("cómo estás?", plan.textToInsert)
    }

    @Test
    fun multipleSpellingCorrectionCandidatesForCimoHloaGrasiasNesesitoAndHi() {
        // cimo -> cómo, como, cima (and NOT distant 'ciudad')
        val cimo = engine.suggestForWord("cimo", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals(listOf("cómo", "como", "cima"), cimo)
        assertFalse("Must NOT rank distant 'ciudad' for 'cimo'", cimo.contains("ciudad"))

        // hloa -> hola, hoja, ola
        val hloa = engine.suggestForWord("hloa", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals(listOf("hola", "hoja", "ola"), hloa)

        // grasias -> gracias (without fabricated filler)
        val grasias = engine.suggestForWord("grasias", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals("gracias", grasias.first())

        // nesesito -> necesito, necesita
        val nesesito = engine.suggestForWord("nesesito", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue(nesesito.contains("necesito"))
        assertTrue(nesesito.contains("necesita"))

        // hi -> includes hola in SPANISH_FIRST, does NOT force hola in ENGLISH_ONLY
        val hiEs = engine.suggestForWord("hi", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue(hiEs.contains("hola"))
        val hiEnOnly = engine.suggestForWord("hi", esFirst.copy(language = PredictionLanguage.ENGLISH_ONLY), maxSuggestions = 3).map { it.text }
        assertFalse(hiEnOnly.any { it.equals("hola", ignoreCase = true) })
    }

    @Test
    fun noDuplicateCandidatesAndEmptyWhenTrulyUnsupported() {
        val cimo = engine.suggestForWord("cimo", esFirst, maxSuggestions = 3)
        assertEquals(cimo.size, cimo.map { it.text.lowercase() }.distinct().size)

        // Completely unsupported nonsense sequence -> empty (no fabricated filler)
        val nonsense = engine.suggestForWord("zxqwpk", esFirst, maxSuggestions = 3)
        assertTrue(nonsense.isEmpty())

        // Unsupported next-word -> empty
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

        // Genuine mouse click invalidates context
        coordinator.invalidateContext("mouse_tap")
        assertFalse(coordinator.isContextSynchronized)
        assertEquals(PredictionContextState.CONTEXT_INVALIDATED, coordinator.currentContextState)
        assertTrue(coordinator.currentSuggestions.isEmpty())
        assertEquals("mouse_tap", coordinator.currentDiagnostic?.clearReason)
        assertEquals(TopRowBandMode.FUNCTION_LABELS, coordinator.currentDiagnostic?.activeStripMode)

        // Attempting to apply stale suggestion does nothing
        val plan = coordinator.onSelectSuggestion(
            WordSuggestion("buenos días", "es", 920, replacesCurrentWord = false, kind = SuggestionKind.PHRASE),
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
        // Spanish-only vs English-only next-word
        val enOnly = esFirst.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val esOnly = esFirst.copy(language = PredictionLanguage.SPANISH_ONLY)
        assertTrue(engine.suggestNext(listOf("hello"), enOnly).any { it.text == "how are you?" })
        assertTrue(engine.suggestNext(listOf("hello"), esOnly).isEmpty())
        assertTrue(engine.suggestNext(listOf("hola"), esOnly).any { it.text == "¿cómo estás?" })
        assertTrue(engine.suggestNext(listOf("hola"), enOnly).isEmpty())

        // Fn priority & fixed geometry & hitbox isolation
        val sample = engine.suggestNext(listOf("hola"), esFirst)
        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(false, FnLayerState.ONE_SHOT, sample, true)
        )
        KeyboardSize.entries.forEach { size ->
            val g = KeyboardTopRowLayoutSpec.geometryFor(size)
            assertTrue(g.hasNonOverlappingHitZones)
        }

        // Bluetooth HID Unicode text mapping for Spanish phrase & D.4.0 Print Screen regression
        val hidPhraseStrokes = HidKeyboardLayoutMapper.mapUnicodeText("¿cómo estás?", HidKeyboardLayout.ES_LATAM)
        assertTrue("Bluetooth HID must emit keystrokes for Spanish phrase", hidPhraseStrokes.isNotEmpty())
        val prtScStrokes = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", KeyboardModifierMask.NONE)
        assertTrue("D.4.0 Print Screen HID mapping must remain intact", prtScStrokes.isNotEmpty())
        assertEquals(0x46, prtScStrokes.first().usageId)
    }
}
