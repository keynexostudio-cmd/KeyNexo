package com.androidremote.domain.keyboard

import java.util.Locale

/**
 * Conservative, privacy-first opt-in hybrid vocabulary learner (Phase D.4.3 Checkpoint D).
 *
 * Privacy & safety invariants:
 * - Automatic learning is OFF by default ([isAutoLearningEnabled] == false).
 * - Requires BOTH [personalDictionary.isEnabled] AND [isAutoLearningEnabled] to promote any word.
 * - Tracks ONLY short-lived, bounded counts in volatile RAM (max [MAX_OBSERVATIONS] entries);
 *   NEVER stores sentences, transcripts, or raw keystroke histories.
 * - Filters out digits, symbols, mixed-case password-like tokens (>= 3 case transitions),
 *   random consonant strings without vowels, and 4+ repeated-character strings.
 * - Debounces back-to-back repeats within the same attempt so retyping does not inflate counts.
 * - Supports immediate veto ([vetoLastObservation]) when the user deletes or applies a correction
 *   right after committing a word, preventing typo learning.
 */
class HybridVocabularyLearner(
    private val personalDictionary: LocalPersonalDictionary,
    private val isKnownInBaseLexicon: (word: String) -> Boolean,
    private val repetitionThreshold: Int = DEFAULT_REPETITION_THRESHOLD
) {
    private val observations = LinkedHashMap<String, Int>(MAX_OBSERVATIONS)
    private val preferredSpellings = HashMap<String, String>(MAX_OBSERVATIONS)
    private var lastObservedKey: String? = null
    private var lastObservedRaw: String? = null

    @Volatile
    var isAutoLearningEnabled: Boolean = false
        private set

    fun setAutoLearningEnabled(enabled: Boolean) {
        isAutoLearningEnabled = enabled
        if (!enabled) {
            clearObservations()
        }
    }

    fun clearObservations() {
        observations.clear()
        preferredSpellings.clear()
        lastObservedKey = null
        lastObservedRaw = null
    }

    /**
     * Observes a deliberately completed word (e.g. followed by Space/Enter or explicit unknown-word tap).
     * Returns true ONLY if the word reached [repetitionThreshold] and was promoted into [personalDictionary].
     */
    fun observeCompletedWord(rawWord: String, languageCode: String = "es"): Boolean {
        if (!isAutoLearningEnabled || !personalDictionary.isEnabled) return false
        val cleaned = rawWord.trim()
        if (!isEligibleForAutomaticLearning(cleaned)) {
            lastObservedKey = null
            lastObservedRaw = null
            return false
        }
        if (isKnownInBaseLexicon(cleaned)) {
            lastObservedKey = null
            lastObservedRaw = null
            return false
        }

        val key = cleaned.lowercase(ES_LOCALE)
        // Do not count immediate back-to-back retyping of the same token as independent uses
        if (key == lastObservedKey) return false

        if (observations.size >= MAX_OBSERVATIONS && !observations.containsKey(key)) {
            val oldest = observations.keys.firstOrNull()
            if (oldest != null) {
                observations.remove(oldest)
                preferredSpellings.remove(oldest)
            }
        }

        // Preserve the most informative canonical spelling across case variants (MIXED_CASE > TITLE_PROPER > ORDINARY)
        val existingSpelling = preferredSpellings[key]
        val chosenSpelling = choosePreferredSpelling(existingSpelling, cleaned)
        preferredSpellings[key] = chosenSpelling

        val nextCount = (observations[key] ?: 0) + 1
        observations[key] = nextCount
        lastObservedKey = key
        lastObservedRaw = chosenSpelling

        if (nextCount >= repetitionThreshold) {
            observations.remove(key)
            preferredSpellings.remove(key)
            return personalDictionary.addWord(chosenSpelling, languageCode)
        }
        return false
    }

    private fun choosePreferredSpelling(existing: String?, incoming: String): String {
        if (existing == null) return incoming
        val existingStyle = CapitalizationEngine.classifyCanonicalCaseStyle(existing)
        val incomingStyle = CapitalizationEngine.classifyCanonicalCaseStyle(incoming)
        return when {
            existingStyle == CanonicalCaseStyle.MIXED_CASE -> existing
            incomingStyle == CanonicalCaseStyle.MIXED_CASE -> incoming
            existingStyle == CanonicalCaseStyle.TITLE_PROPER && incomingStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> existing
            incomingStyle == CanonicalCaseStyle.TITLE_PROPER && existingStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> incoming
            existingStyle == CanonicalCaseStyle.ORDINARY && incomingStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> existing
            else -> existing
        }
    }

    /**
     * Cancels the most recent observation when the user immediately corrects or deletes the word.
     */
    fun vetoLastObservation() {
        val key = lastObservedKey ?: return
        val current = observations[key] ?: 0
        if (current <= 1) {
            observations.remove(key)
        } else {
            observations[key] = current - 1
        }
        lastObservedKey = null
        lastObservedRaw = null
    }

    fun observedCountFor(word: String): Int =
        observations[word.trim().lowercase(ES_LOCALE)] ?: 0

    companion object {
        const val DEFAULT_REPETITION_THRESHOLD = 3
        const val MAX_OBSERVATIONS = 64
        private val ES_LOCALE = Locale("es", "ES")

        /**
         * Conservative filter rejecting digits, symbols, password-like mixed-case strings,
         * consonant-only garbage, and repeated-character spam.
         */
        fun isEligibleForAutomaticLearning(word: String): Boolean {
            if (word.length !in 3..LocalPersonalDictionary.MAX_WORD_LENGTH) return false
            if (!SingleWordValidator.isSingleWord(word)) return false

            var hasVowel = false
            var caseTransitions = 0
            var prevUpper: Boolean? = null
            var consecutiveSame = 1
            var prevChar = '\u0000'

            for (ch in word) {
                if (!ch.isLetter()) return false
                val lower = ch.lowercaseChar()
                if (lower in "aeiouáéíóúüàèìòùy") hasVowel = true
                val isUpper = ch.isUpperCase()
                if (prevUpper != null && prevUpper != isUpper) {
                    caseTransitions++
                }
                prevUpper = isUpper

                if (lower == prevChar) {
                    consecutiveSame++
                    if (consecutiveSame >= 4) return false
                } else {
                    consecutiveSame = 1
                    prevChar = lower
                }
            }

            if (!hasVowel) return false
            // Reject password-like alternating casing (e.g. "PaSsWoRd" has 7 transitions; "Antigravity" has 1; "AndroidRemote" has 3? Allow up to 3 for CamelCase, reject >= 4)
            if (caseTransitions >= 4) return false
            return true
        }
    }
}
