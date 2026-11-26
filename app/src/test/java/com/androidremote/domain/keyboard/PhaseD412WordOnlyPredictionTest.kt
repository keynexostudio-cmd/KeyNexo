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
 * Suite dedicada de Fase D.4.1.2 — Predicción Continua Exclusivamente de Palabras Individuales:
 * - Ninguna sugerencia mostrada o insertada puede contener múltiples palabras o frases.
 * - Validación estricta en motor, rastreador, coordinador y capa de layout.
 * - Composición continua palabra por palabra (3+ selecciones seguidas en español e inglés).
 * - Expansión focalizada del vocabulario español ("señorita", "señor", "señora", "holgado", "holandés").
 * - Corrección ortográfica multi-candidato ("cimo", "hloa", "grasias", "nesesito").
 * - No regresión de geometría fija, Fn, dígitos 1..0, Wi-Fi, Bluetooth HID y Print Screen.
 */
class PhaseD412WordOnlyPredictionTest {

    private val engine = OfflineBilingualPredictionEngine()
    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun allEngineOutputsAcrossModesAreStrictlySingleWords() {
        val prefixes = listOf("h", "hol", "sen", "señ", "cimo", "hloa", "grasias", "nesesito", "xq", "porfa", "hel", "th")
        val prevWords = listOf(
            listOf("hola"),
            listOf("hola", "cómo"),
            listOf("buenos"),
            listOf("buenos", "días"),
            listOf("gracias"),
            listOf("gracias", "por"),
            listOf("espero"),
            listOf("espero", "que"),
            listOf("hello"),
            listOf("hello", "how"),
            listOf("thank", "you")
        )
        val terminals = listOf("como estas?", "que tal?", "todo bien.", "how are you?")

        for (lang in PredictionLanguage.entries) {
            val cfg = esFirst.copy(language = lang)
            for (p in prefixes) {
                val res = engine.suggestForWord(p, cfg, maxSuggestions = 5)
                assertTrue("All word suggestions for '$p' ($lang) must be single words: $res", res.all { SingleWordValidator.isSingleWord(it.text) })
            }
            for (prev in prevWords) {
                val res = engine.suggestNext(prev, cfg, maxSuggestions = 5)
                assertTrue("All next-word suggestions for '$prev' ($lang) must be single words: $res", res.all { SingleWordValidator.isSingleWord(it.text) })
            }
            for (t in terminals) {
                val res = engine.suggestAfterTerminalPhrase(t, cfg, maxSuggestions = 5)
                assertTrue("All post-terminal starters for '$t' ($lang) must be single words: $res", res.all { SingleWordValidator.isSingleWord(it.text) })
            }
        }
    }

    @Test
    fun trackerAndLayoutSpecRejectAnyHiddenMultiwordSuggestion() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("Hola ")

        val forbiddenPhrase = WordSuggestion(
            text = "¿cómo estás?",
            languageCode = "es",
            score = 999,
            replacesCurrentWord = false,
            kind = SuggestionKind.PHRASE
        )
        assertNull("Tracker must reject multiword insertion plans", tracker.computeApplyPlan(forbiddenPhrase))

        val visible = KeyboardTopRowLayoutSpec.visibleSuggestions(
            symbolsMode = false,
            fnState = FnLayerState.OFF,
            suggestions = listOf(
                forbiddenPhrase,
                WordSuggestion("cómo", "es", 950, replacesCurrentWord = false, kind = SuggestionKind.NEXT_WORD),
                WordSuggestion("buenos días", "es", 940, replacesCurrentWord = false, kind = SuggestionKind.PHRASE)
            )
        )
        assertEquals(listOf("cómo"), visible.map { it.text })
    }

    @Test
    fun spanishVocabularyExpansionSupportsSenoritaAndHolCompletions() {
        val fromSen = engine.suggestForWord("sen", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'señorita' in top suggestions for 'sen', got $fromSen", fromSen.contains("señorita"))

        val fromSenTilde = engine.suggestForWord("señ", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'señorita' in top suggestions for 'señ', got $fromSenTilde", fromSenTilde.contains("señorita"))
        assertTrue(fromSenTilde.contains("señor"))
        assertTrue(fromSenTilde.contains("señora"))

        val titleSen = engine.suggestForWord("Señ", esFirst, maxSuggestions = 3).map { it.text }
        assertTrue("Casing must preserve Title Case for 'Señorita'", titleSen.contains("Señorita"))

        val fromHol = engine.suggestForWord("hol", esFirst, maxSuggestions = 3).map { it.text }
        assertEquals(listOf("hola", "holgado", "holandés"), fromHol)
    }

    @Test
    fun englishWordOnlyContinuousChainWorksAcrossThreeConsecutiveSelections() {
        val enOnly = esFirst.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(enOnly)
        val out = StringBuilder()

        out.append("hel")
        val s1 = coordinator.onTextCommitted("hel")
        val hello = s1.first { it.text == "hello" }
        coordinator.onSelectSuggestion(hello, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("hello ", out.toString())

        val how = coordinator.currentSuggestions.first { it.text == "how" }
        coordinator.onSelectSuggestion(how, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("hello how ", out.toString())

        val are = coordinator.currentSuggestions.first { it.text == "are" }
        coordinator.onSelectSuggestion(are, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("hello how are ", out.toString())

        val you = coordinator.currentSuggestions.first { it.text == "you" }
        coordinator.onSelectSuggestion(you, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("hello how are you ", out.toString())
    }

    @Test
    fun spellingCorrectionFollowedImmediatelyBySingleWordNextPredictions() {
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine))
        coordinator.updateConfig(esFirst)
        val out = StringBuilder()

        out.append("hloa")
        val corrections = coordinator.onTextCommitted("hloa")
        assertEquals(listOf("hola", "hoja", "ola"), corrections.map { it.text })

        coordinator.onSelectSuggestion(
            corrections.first(),
            isConnected = true,
            sendBackspace = { out.deleteCharAt(out.length - 1) },
            sendUnicodeText = { out.append(it) }
        )
        assertEquals("hola ", out.toString())
        val nextWords = coordinator.currentSuggestions
        assertTrue(nextWords.isNotEmpty())
        assertTrue(nextWords.all { SingleWordValidator.isSingleWord(it.text) })
        assertTrue(nextWords.any { it.text == "cómo" })
    }

    @Test
    fun fixedLayoutFnPriorityAndHidPrintScreenRemainUnchanged() {
        KeyboardSize.entries.forEach { size ->
            val g = KeyboardTopRowLayoutSpec.geometryFor(size)
            assertTrue(g.hasNonOverlappingHitZones)
        }
        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = false,
                fnState = FnLayerState.LOCKED,
                suggestions = listOf(WordSuggestion("hola", "es", 1000)),
                showSecondaryFnLabels = true
            )
        )
        val prtSc = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", KeyboardModifierMask.NONE)
        assertNotNull(prtSc.firstOrNull())
        assertEquals(0x46, prtSc.first().usageId)
        assertTrue(HidKeyboardLayoutMapper.mapUnicodeText("cómo", HidKeyboardLayout.ES_LATAM).isNotEmpty())
    }
}
