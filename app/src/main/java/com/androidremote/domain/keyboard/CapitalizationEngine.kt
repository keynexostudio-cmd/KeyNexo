package com.androidremote.domain.keyboard

import java.util.Locale

/**
 * Mirrors the keyboard's active Shift state for context-aware suggestion capitalization
 * without altering the keyboard's own Shift lifecycle (Phase D.4.4 Checkpoint A).
 */
enum class KeyboardShiftMode {
    OFF,
    ONE_SHOT,
    LOCKED
}

/**
 * Canonical capitalization class of a lexical entry:
 * - [ORDINARY]: adapts freely to context (lowercase mid-sentence, Title at sentence start / ONE_SHOT,
 *   UPPERCASE when LOCKED or typed in ALL CAPS).
 * - [TITLE_PROPER]: proper noun (e.g. "Antigravity", "Xiaomi") — preserves Title Case in normal context,
 *   adapts to UPPERCASE when explicitly requested.
 * - [ALL_CAPS_ACRONYM]: acronym (e.g. "NASA", "USB") — preserves ALL CAPS without normalizing to "Nasa".
 * - [MIXED_CASE]: brand or technical identifier (e.g. "WhatsApp", "AndroidRemote", "OpenAI") — preserves
 *   exact internal casing without normalizing to "Whatsapp", adapting to UPPERCASE only on explicit ALL CAPS.
 */
enum class CanonicalCaseStyle {
    ORDINARY,
    TITLE_PROPER,
    ALL_CAPS_ACRONYM,
    MIXED_CASE;

    companion object {
        fun fromStored(raw: String?, fallbackWord: String): CanonicalCaseStyle =
            entries.firstOrNull { it.name == raw } ?: CapitalizationEngine.classifyCanonicalCaseStyle(fallbackWord)
    }
}

/**
 * Pure, deterministic context-aware capitalization engine (Phase D.4.4 Checkpoint A).
 *
 * Guarantees:
 * - Preserves Spanish diacritics, Ñ and Ü using es-ES locale rules.
 * - Preserves brands/mixed-case ("WhatsApp", "AndroidRemote", "OpenAI") and acronyms ("NASA").
 * - Never infers a sentence start when remote context synchronization is uncertain.
 * - Ensures the displayed suggestion text is identical to the inserted word text.
 */
object CapitalizationEngine {
    private val ES_LOCALE = Locale("es", "ES")

    fun classifyCanonicalCaseStyle(word: String): CanonicalCaseStyle {
        val letters = word.filter { it.isLetter() }
        if (letters.isEmpty()) return CanonicalCaseStyle.ORDINARY
        if (letters.all { it.isLowerCase() }) return CanonicalCaseStyle.ORDINARY
        if (letters.length >= 2 && letters.all { it.isUpperCase() }) return CanonicalCaseStyle.ALL_CAPS_ACRONYM
        val hasInternalUpper = letters.drop(1).any { it.isUpperCase() }
        if (hasInternalUpper) return CanonicalCaseStyle.MIXED_CASE
        if (letters[0].isUpperCase()) return CanonicalCaseStyle.TITLE_PROPER
        return CanonicalCaseStyle.ORDINARY
    }

    /**
     * Formats [canonicalWord] according to its [caseStyle], currently typed [typedPrefix],
     * active [shiftMode], and safe [isSentenceStart] / [isContextSynchronized] flags.
     */
    fun formatForContext(
        canonicalWord: String,
        caseStyle: CanonicalCaseStyle,
        typedPrefix: String = "",
        shiftMode: KeyboardShiftMode = KeyboardShiftMode.OFF,
        isSentenceStart: Boolean = false,
        isContextSynchronized: Boolean = true
    ): String {
        if (canonicalWord.isEmpty()) return canonicalWord

        val typedLetters = typedPrefix.filter { it.isLetter() }
        val typedAllUpper = typedLetters.length >= 2 && typedLetters.all { it.isUpperCase() }
        val typedInitialUpper = typedLetters.isNotEmpty() && typedLetters[0].isUpperCase()

        // 1. Explicit ALL CAPS mode (Shift LOCKED or user typed >= 2 uppercase letters)
        if (shiftMode == KeyboardShiftMode.LOCKED || typedAllUpper) {
            return canonicalWord.uppercase(ES_LOCALE)
        }

        // 2. Named entities with special casing (brands / mixed-case / acronyms)
        if (caseStyle == CanonicalCaseStyle.MIXED_CASE || caseStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM) {
            return canonicalWord
        }

        // 3. Proper nouns preserve Title Case in normal & sentence-start contexts
        if (caseStyle == CanonicalCaseStyle.TITLE_PROPER) {
            return canonicalWord
        }

        // 4. Ordinary lexical word adapts to explicit Shift, typed initial uppercase, or verified sentence start
        val shouldCapitalizeInitial = shiftMode == KeyboardShiftMode.ONE_SHOT ||
            typedInitialUpper ||
            (isContextSynchronized && isSentenceStart && typedLetters.isEmpty())

        return if (shouldCapitalizeInitial) {
            canonicalWord.lowercase(ES_LOCALE).replaceFirstChar { it.titlecase(ES_LOCALE) }
        } else {
            canonicalWord.lowercase(ES_LOCALE)
        }
    }
}
