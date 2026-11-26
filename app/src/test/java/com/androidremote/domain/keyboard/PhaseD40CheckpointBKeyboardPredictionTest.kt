package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.model.KeyboardModifierMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM tests for Phase D.4.0 Checkpoint B — Intelligent Keyboard Foundation:
 * - Offline bilingual prefix prediction (Spanish first + English)
 * - Accented Spanish word matching & casing preservation (lower, Title, UPPER)
 * - Safe local typing-context tracking, Backspace handling, and context invalidation
 * - Minimal-backspace replacement plans without duplicating letters/spaces or deleting unknown text
 * - Bluetooth HID Unicode mapping compatibility for accented suggestions
 * - Settings persistence parsing and disabled-mode safety
 */
class PhaseD40CheckpointBKeyboardPredictionTest {

    private val engine = OfflineBilingualPredictionEngine()

    @Test
    fun `Spanish first prediction suggests accented Spanish words up to 3 items`() {
        val suggestions = engine.suggest("tamb", PredictionLanguage.SPANISH_FIRST, maxSuggestions = 3)
        assertTrue(suggestions.isNotEmpty())
        assertTrue(suggestions.size <= 3)
        assertEquals("también", suggestions.first().text)

        val spanishN = engine.suggest("espan", PredictionLanguage.SPANISH_FIRST, maxSuggestions = 3)
        assertEquals("español", spanishN.first().text)

        val config = engine.suggest("confi", PredictionLanguage.SPANISH_FIRST, maxSuggestions = 3)
        assertTrue(config.any { it.text == "configuración" })
    }

    @Test
    fun `bilingual language priority switches between Spanish and English cleanly`() {
        val esFirst = engine.suggest("comp", PredictionLanguage.SPANISH_FIRST, maxSuggestions = 3)
        assertEquals("es", esFirst.first().languageCode)

        val enFirst = engine.suggest("comp", PredictionLanguage.ENGLISH_FIRST, maxSuggestions = 3)
        assertEquals("en", enFirst.first().languageCode)
        assertEquals("computer", enFirst.first().text)

        val esOnly = engine.suggest("wind", PredictionLanguage.SPANISH_ONLY, maxSuggestions = 3)
        assertTrue(esOnly.isEmpty())

        val enOnly = engine.suggest("wind", PredictionLanguage.ENGLISH_ONLY, maxSuggestions = 3)
        assertTrue(enOnly.any { it.text == "windows" })
    }

    @Test
    fun `casing preservation supports lowercase Title Case and ALL CAPS`() {
        assertEquals("hola", engine.suggest("hol", PredictionLanguage.SPANISH_FIRST).first().text)
        assertEquals("Hola", engine.suggest("Hol", PredictionLanguage.SPANISH_FIRST).first().text)
        assertEquals("HOLA", engine.suggest("HOL", PredictionLanguage.SPANISH_FIRST).first().text)
        assertEquals("También", engine.suggest("Tamb", PredictionLanguage.SPANISH_FIRST).first().text)
    }

    @Test
    fun `minimal-backspace apply plan completes prefix without duplicating letters or spaces`() {
        val tracker = RemoteTypingContextTracker(engine)
        val cfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)

        // Type "tamb" -> suggestion "también" -> 0 backspaces, inserts "ién "
        tracker.onTextCommitted("tamb")
        val sug1 = tracker.currentSuggestions(cfg).first { it.text == "también" }
        val plan1 = tracker.computeApplyPlan(sug1)!!
        assertEquals(0, plan1.backspacesToSend)
        assertEquals("ién ", plan1.textToInsert)
        assertEquals("", tracker.currentWord)

        // Type "esta" -> suggestion "está" -> 1 backspace ('a'), inserts "á "
        tracker.onTextCommitted("esta")
        val sug2 = tracker.currentSuggestions(cfg).first { it.text == "está" }
        val plan2 = tracker.computeApplyPlan(sug2)!!
        assertEquals(1, plan2.backspacesToSend)
        assertEquals("á ", plan2.textToInsert)

        // Verify Bluetooth HID mapper can encode accented Spanish insertion cleanly
        val hidStrokes = HidKeyboardLayoutMapper.mapUnicodeText(plan1.textToInsert, HidKeyboardLayout.ES_LATAM)
        assertTrue(hidStrokes.isNotEmpty())
    }

    @Test
    fun `Backspace updates local word and invalidates context if deleting past tracked buffer`() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hol")
        assertEquals("hol", tracker.currentWord)

        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("ho", tracker.currentWord)
        assertTrue(tracker.isContextSynchronized)

        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertEquals("", tracker.currentWord)

        // One more Backspace deletes unknown Windows text -> MUST invalidate context!
        tracker.onVirtualKeySent("BACKSPACE", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
        assertNull(tracker.computeApplyPlan(WordSuggestion("hola", "es", 100)))
    }

    @Test
    fun `shortcuts navigation mouse clicks and backgrounding invalidate context safely`() {
        val tracker = RemoteTypingContextTracker(engine)
        val cfg = KeyboardPredictionConfig(enabled = true)

        // Shift + H (ONE_SHOT virtual key) + "ol" -> tracks "Hol"
        tracker.onVirtualKeySent("H", KeyboardModifierMask.SHIFT)
        tracker.onTextCommitted("ol")
        assertEquals("Hol", tracker.currentWord)
        assertEquals("Hola", tracker.currentSuggestions(cfg).first().text)

        // Ctrl+C shortcut -> MUST invalidate
        tracker.onVirtualKeySent("C", KeyboardModifierMask.CTRL)
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(cfg).isEmpty())
        assertNull(tracker.computeApplyPlan(WordSuggestion("Hola", "es", 100)))

        // Fresh typing after click/shortcut safely resumes tracking a new word
        tracker.onTextCommitted("grac")
        assertTrue(tracker.isContextSynchronized)
        assertEquals("gracias", tracker.currentSuggestions(cfg).first().text)

        // Arrow key or explicit mouse click invalidation -> MUST invalidate
        tracker.onVirtualKeySent("LEFT", KeyboardModifierMask.NONE)
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(cfg).isEmpty())

        tracker.onTextCommitted("buen")
        tracker.invalidateContext()
        assertFalse(tracker.isContextSynchronized)
        assertTrue(tracker.currentSuggestions(cfg).isEmpty())
    }

    @Test
    fun `disabled prediction config returns empty list and language prefs parse safely`() {
        val tracker = RemoteTypingContextTracker(engine)
        tracker.onTextCommitted("hol")
        assertTrue(tracker.currentSuggestions(KeyboardPredictionConfig(enabled = false)).isEmpty())

        assertEquals(PredictionLanguage.SPANISH_FIRST, PredictionLanguage.fromPrefValue(null))
        assertEquals(PredictionLanguage.SPANISH_FIRST, PredictionLanguage.fromPrefValue("UNKNOWN"))
        assertEquals(PredictionLanguage.ENGLISH_FIRST, PredictionLanguage.fromPrefValue("EN_ES"))
        assertEquals(PredictionLanguage.SPANISH_ONLY, PredictionLanguage.fromPrefValue("ES"))
        assertEquals(PredictionLanguage.ENGLISH_ONLY, PredictionLanguage.fromPrefValue("EN"))
    }
}
