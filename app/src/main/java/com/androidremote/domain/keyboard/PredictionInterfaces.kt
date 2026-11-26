package com.androidremote.domain.keyboard

/**
 * Language priority modes for the offline bilingual prediction engine (Phases D.4.0 / D.4.1).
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

/**
 * Distinguishes the semantic role of each suggestion so UI and apply logic behave safely.
 */
enum class SuggestionKind {
    COMPLETION,
    SPELLING_CORRECTION,
    NEXT_WORD,
    PHRASE
}

/**
 * Explicit local typing-context state tracked by [RemoteTypingContextTracker] (Phase D.4.1).
 */
enum class PredictionContextState {
    IDLE,
    WORD_COMPLETION,
    SPELLING_CORRECTION,
    NEXT_WORD_PREDICTION
}

data class KeyboardPredictionConfig(
    val enabled: Boolean = DEFAULT_ENABLED,
    val language: PredictionLanguage = PredictionLanguage.DEFAULT,
    val nextWordEnabled: Boolean = DEFAULT_NEXT_WORD_ENABLED,
    val spellingCorrectionEnabled: Boolean = DEFAULT_SPELLING_CORRECTION_ENABLED,
    val phraseSuggestionsEnabled: Boolean = DEFAULT_PHRASE_SUGGESTIONS_ENABLED
) {
    companion object {
        const val DEFAULT_ENABLED = true
        const val DEFAULT_NEXT_WORD_ENABLED = true
        const val DEFAULT_SPELLING_CORRECTION_ENABLED = true
        const val DEFAULT_PHRASE_SUGGESTIONS_ENABLED = true
    }
}

data class WordSuggestion(
    val text: String,
    val languageCode: String,
    val score: Int,
    val replacesCurrentWord: Boolean = true,
    val kind: SuggestionKind = SuggestionKind.COMPLETION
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

    /**
     * Config-aware suggestion lookup supporting prefix completion and optional spelling correction.
     */
    fun suggestForWord(
        currentWord: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int = 3
    ): List<WordSuggestion> = suggest(currentWord, config.language, maxSuggestions)

    /**
     * Config-aware contextual next-word and short-phrase prediction using locally committed words.
     */
    fun suggestNext(
        recentWords: List<String>,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int = 3
    ): List<WordSuggestion> = emptyList()
}

/** Offline spelling correction provider (implemented in Phase D.4.1). */
interface SpellingCorrectionProvider {
    fun suggestCorrections(word: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}

/** Future extension hook for user-approved local personal dictionary. */
interface PersonalizedDictionaryProvider {
    fun lookupPrefix(prefix: String, maxResults: Int = 3): List<WordSuggestion>
}

/** Offline contextual next-word and short-phrase predictor (implemented in Phase D.4.1). */
interface NextWordPredictor {
    fun predictNext(previousWord: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}
