package com.androidremote.domain.keyboard

/**
 * Language priority modes for the offline bilingual prediction engine (Phase D.4.0 Checkpoint B).
 */
enum class PredictionLanguage(val prefValue: String) {
    SPANISH_FIRST("ES_EN"),
    ENGLISH_FIRST("EN_ES"),
    SPANISH_ONLY("ES"),
    ENGLISH_ONLY("EN");

    companion object {
        val DEFAULT: PredictionLanguage = SPANISH_FIRST

        fun fromPrefValue(raw: String?): PredictionLanguage =
            entries.firstOrNull { it.prefValue == raw } ?: DEFAULT
    }
}

data class KeyboardPredictionConfig(
    val enabled: Boolean = DEFAULT_ENABLED,
    val language: PredictionLanguage = PredictionLanguage.DEFAULT
) {
    companion object {
        const val DEFAULT_ENABLED = true
    }
}

data class WordSuggestion(
    val text: String,
    val languageCode: String,
    val score: Int,
    val replacesCurrentWord: Boolean = true
)

/**
 * Core deterministic word prediction interface.
 * Offline by design; never transmits typed text to external services.
 */
interface WordPredictionEngine {
    fun suggest(
        currentWord: String,
        language: PredictionLanguage = PredictionLanguage.SPANISH_FIRST,
        maxSuggestions: Int = 3
    ): List<WordSuggestion>
}

/** Future extension hook for offline spelling correction (not implemented in D.4.0). */
interface SpellingCorrectionProvider {
    fun suggestCorrections(word: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}

/** Future extension hook for user-approved local personal dictionary (not implemented in D.4.0). */
interface PersonalizedDictionaryProvider {
    fun lookupPrefix(prefix: String, maxResults: Int = 3): List<WordSuggestion>
}

/** Future extension hook for next-word prediction (not implemented in D.4.0). */
interface NextWordPredictor {
    fun predictNext(previousWord: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}
