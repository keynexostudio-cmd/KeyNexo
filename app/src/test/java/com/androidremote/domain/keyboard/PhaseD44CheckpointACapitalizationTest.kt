package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.KeyboardSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suite determinista — Fase D.4.4 Checkpoint A & B:
 * - Identidad léxica canónica única para diccionario personal ("señorita" -> señorita / Señorita / SEÑORITA).
 * - Preservación de marcas mixtas ("WhatsApp", "AndroidRemote", "OpenAI"), acrónimos ("NASA") y nombres propios.
 * - Migración no destructiva desde formato D.4.2/D.4.3 (`word|lang|count`) con deduplicación y suma de conteos.
 * - Capitalización sensible al contexto: mitad de oración, inicio de oración, Shift ONE_SHOT, Caps Lock (LOCKED)
 *   e invalidación de contexto (nunca infiere inicio de oración si el contexto es incierto).
 * - Consistencia del aprendizaje híbrido ante variantes de mayúsculas/minúsculas.
 * - No regresión de espaciado automático, puntuación inteligente, Backspace vivo, geometría fija, Fn y Print Screen.
 */
class PhaseD44CheckpointACapitalizationTest {

    private val esFirst = KeyboardPredictionConfig(
        enabled = true,
        language = PredictionLanguage.SPANISH_FIRST,
        nextWordEnabled = true,
        spellingCorrectionEnabled = true,
        phraseSuggestionsEnabled = false
    )

    @Test
    fun singleCanonicalPersonalEntrySupportsLowerTitleAndUpperCaseWithoutDuplicates() {
        val dict = LocalPersonalDictionary(
            initialEnabled = true,
            isOrdinaryBaseWord = { it.equals("señorita", ignoreCase = true) }
        )
        assertTrue(dict.addWord("señorita", "es"))
        assertTrue(dict.addWord("Señorita", "es"))
        assertTrue(dict.addWord("SEÑORITA", "es"))

        // Must store ONE single canonical entry with combined count = 3
        assertEquals(1, dict.allWords().size)
        assertEquals("señorita", dict.allWords().first().word)
        assertEquals(3, dict.allWords().first().confirmedCount)
        assertEquals(CanonicalCaseStyle.ORDINARY, dict.allWords().first().caseStyle)

        val engine = OfflineBilingualPredictionEngine(personalizedProvider = dict)
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(esFirst)

        // 1. Mid-sentence lowercase
        coord.onTextCommitted("senor")
        assertTrue(coord.currentSuggestions.any { it.text == "señorita" })

        // 2. Shift ONE_SHOT -> Title Case ("Señorita")
        coord.updateShiftMode(KeyboardShiftMode.ONE_SHOT)
        assertTrue(coord.currentSuggestions.any { it.text == "Señorita" })

        // 3. Caps Lock (LOCKED) -> ALL CAPS ("SEÑORITA")
        coord.updateShiftMode(KeyboardShiftMode.LOCKED)
        assertTrue(coord.currentSuggestions.any { it.text == "SEÑORITA" })

        // 4. Display text equals inserted text (except single trailing space)
        val upperSugg = coord.currentSuggestions.first { it.text == "SEÑORITA" }
        val out = StringBuilder("senor")
        coord.onSelectSuggestion(upperSugg, true, { out.deleteCharAt(out.length - 1) }, { out.append(it) })
        assertEquals("SEÑORITA ", out.toString())
    }

    @Test
    fun preservesMixedCaseBrandsAndAcronymsWithoutBlindNormalization() {
        val dict = LocalPersonalDictionary(initialEnabled = true)
        assertTrue(dict.addWord("WhatsApp", "en"))
        assertTrue(dict.addWord("AndroidRemote", "en"))
        assertTrue(dict.addWord("OpenAI", "en"))
        assertTrue(dict.addWord("NASA", "en"))
        assertTrue(dict.addWord("Antigravity", "en"))

        val engine = OfflineBilingualPredictionEngine(personalizedProvider = dict)
        val cfg = esFirst.copy(language = PredictionLanguage.ENGLISH_FIRST)

        // Normal lowercase prefix preserves exact brand / acronym casing
        assertEquals("WhatsApp", engine.suggestForWord("whats", cfg).first().text)
        assertEquals("AndroidRemote", engine.suggestForWord("androidr", cfg).first().text)
        assertEquals("OpenAI", engine.suggestForWord("opena", cfg).first().text)
        assertEquals("NASA", engine.suggestForWord("nas", cfg).first().text)
        assertEquals("Antigravity", engine.suggestForWord("antig", cfg).first().text)

        // Explicit Caps Lock converts to UPPERCASE when requested
        val tracker = RemoteTypingContextTracker(engine)
        tracker.updateShiftMode(KeyboardShiftMode.LOCKED)
        tracker.onTextCommitted("whats")
        assertEquals("WHATSAPP", tracker.currentSuggestions(cfg).first().text)
    }

    @Test
    fun nonDestructiveMigrationDeduplicatesLegacyD42D43EntriesAndPreservesCounts() {
        // Legacy 3-column format from D.4.2 / D.4.3 with duplicate case variants
        val legacyData = listOf(
            "señorita|es|2",
            "Señorita|es|3",
            "WhatsApp|en|4",
            "NASA|en|2"
        ).joinToString("\n")

        val migrated = LocalPersonalDictionary(
            initialEnabled = true,
            initialSerialized = legacyData,
            isOrdinaryBaseWord = { it.equals("señorita", ignoreCase = true) }
        )

        assertEquals(3, migrated.allWords().size)
        val senEntry = migrated.allWords().first { it.word.equals("señorita", ignoreCase = true) }
        assertEquals("señorita", senEntry.word)
        assertEquals(5, senEntry.confirmedCount)
        assertEquals(CanonicalCaseStyle.ORDINARY, senEntry.caseStyle)

        val waEntry = migrated.allWords().first { it.word == "WhatsApp" }
        assertEquals(CanonicalCaseStyle.MIXED_CASE, waEntry.caseStyle)

        val nasaEntry = migrated.allWords().first { it.word == "NASA" }
        assertEquals(CanonicalCaseStyle.ALL_CAPS_ACRONYM, nasaEntry.caseStyle)
    }

    @Test
    fun sentenceBoundaryCapitalizesWhileCommaAndUncertainInvalidationDoNot() {
        val engine = OfflineBilingualPredictionEngine()
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker)
        coord.updateConfig(esFirst)

        // After comma: mid-sentence -> lowercase
        coord.onTextCommitted("Hola, ")
        assertTrue(coord.currentSuggestions.all { it.text[0].isLowerCase() })

        // After terminal '?' -> sentence start -> capitalized starter
        coord.onTextCommitted("cómo estás?")
        assertTrue(coord.currentSuggestions.isNotEmpty())
        assertTrue(coord.currentSuggestions.all { it.text[0].isUpperCase() })

        // After context invalidation -> NEVER infers sentence start
        assertEquals(
            "señorita",
            CapitalizationEngine.formatForContext(
                canonicalWord = "señorita",
                caseStyle = CanonicalCaseStyle.ORDINARY,
                typedPrefix = "",
                shiftMode = KeyboardShiftMode.OFF,
                isSentenceStart = true,
                isContextSynchronized = false
            )
        )
    }

    @Test
    fun hybridLearnerConsolidatesCaseVariantsIntoOneLexicalIdentity() {
        val dict = LocalPersonalDictionary(initialEnabled = true)
        val learner = HybridVocabularyLearner(
            personalDictionary = dict,
            isKnownInBaseLexicon = { it.equals("hola", ignoreCase = true) },
            repetitionThreshold = 3
        )
        learner.setAutoLearningEnabled(true)

        assertFalse(learner.observeCompletedWord("WhatsApp", "en"))
        learner.observeCompletedWord("hola", "es")
        assertFalse(learner.observeCompletedWord("whatsapp", "en"))
        learner.observeCompletedWord("hola", "es")
        // 3rd distinct occurrence across case variants promotes ONE entry preserving "WhatsApp"!
        assertTrue(learner.observeCompletedWord("WHATSAPP", "en"))
        assertEquals(1, dict.allWords().size)
        assertEquals("WhatsApp", dict.allWords().first().word)
        assertEquals(CanonicalCaseStyle.MIXED_CASE, dict.allWords().first().caseStyle)
    }

    @Test
    fun d43EducationalFixedGeometryFnHidAndPrintScreenRemainIntact() {
        KeyboardSize.entries.forEach { size ->
            assertTrue(KeyboardTopRowLayoutSpec.geometryFor(size).hasNonOverlappingHitZones)
        }
        assertEquals(
            TopRowBandMode.FN_LAYER,
            KeyboardTopRowLayoutSpec.resolveUpperBandMode(false, FnLayerState.ONE_SHOT, listOf(WordSuggestion("Hola", "es", 1000)), true)
        )
        val edu = EducationalDictionaryRepository()
        assertNotNull(edu.lookup("cómo"))
        assertTrue(HidKeyboardLayoutMapper.mapUnicodeText("SEÑORITA", HidKeyboardLayout.ES_LATAM).isNotEmpty())
        val prtSc = HidKeyboardLayoutMapper.mapVirtualKey("PRINTSCREEN", KeyboardModifierMask.NONE)
        assertEquals(0x46, prtSc.first().usageId)
    }
}
