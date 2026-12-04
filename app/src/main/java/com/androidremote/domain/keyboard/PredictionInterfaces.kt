package com.androidremote.domain.keyboard

/**
 * Language priority modes for the offline bilingual prediction engine (Phases D.4.0 – D.4.1.2).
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
 * Distinguishes the semantic role of each single-word suggestion so UI and apply logic behave safely.
 */
enum class SuggestionKind {
    COMPLETION,
    SPELLING_CORRECTION,
    NEXT_WORD,
    /** Retained for enum compatibility; Phase D.4.1.2 enforces single-word-only user-facing output. */
    PHRASE
}

/**
 * Explicit local typing-context state machine tracked by [RemoteTypingContextTracker] (Phases D.4.1.1 / D.4.1.2).
 */
enum class PredictionContextState {
    IDLE,
    CURRENT_WORD_COMPLETION,
    SPELLING_CORRECTION,
    NEXT_WORD_PREDICTION,
    PHRASE_CONTINUATION,
    CONTEXT_INVALIDATED
}

/**
 * Strict single-word validator enforced across the entire prediction pipeline (Phase D.4.1.2).
 * Guarantees that no multiword expression or phrase can ever be displayed or inserted.
 */
object SingleWordValidator {
    fun isSingleWord(text: String): Boolean {
        if (text.isBlank()) return false
        var hasLetter = false
        for (ch in text) {
            if (ch.isWhitespace()) return false
            if (ch.isLetter()) hasLetter = true
        }
        return hasLetter
    }
}

/**
 * Privacy-safe diagnostic snapshot of a suggestion lifecycle transition (Phase D.4.1.1).
 * Never stores or logs actual typed characters, words, phrases, or passwords.
 */
data class SuggestionLifecycleDiagnostic(
    val selectedKind: SuggestionKind?,
    val previousState: PredictionContextState,
    val resultingState: PredictionContextState,
    val recentWordCount: Int,
    val isSynchronized: Boolean,
    val candidatesBefore: Int,
    val candidatesAfter: Int,
    val activeStripMode: TopRowBandMode,
    val clearReason: String?
)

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
        const val DEFAULT_PHRASE_SUGGESTIONS_ENABLED = false
    }
}

data class WordSuggestion(
    val text: String,
    val languageCode: String,
    val score: Int,
    val replacesCurrentWord: Boolean = true,
    val kind: SuggestionKind = SuggestionKind.COMPLETION,
    val isUnknownTypedWord: Boolean = false,
    val caseStyle: CanonicalCaseStyle = CanonicalCaseStyle.ORDINARY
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
     * Config-aware contextual next-word prediction using locally committed words (single words only).
     */
    fun suggestNext(
        recentWords: List<String>,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int = 3
    ): List<WordSuggestion> = emptyList()

    /**
     * Config-aware single-word sentence-starter suggestions after terminal punctuation ('.', '?', '!').
     */
    fun suggestAfterTerminalPhrase(
        lastPhrase: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int = 3
    ): List<WordSuggestion> = emptyList()
}

/** Offline spelling correction provider (implemented in Phases D.4.1 – D.4.1.2). */
interface SpellingCorrectionProvider {
    fun suggestCorrections(word: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}

/** Local user-authorized personal dictionary provider (Phases D.4.2 – D.4.4.1). */
interface PersonalizedDictionaryProvider {
    fun lookupPrefix(prefix: String, maxResults: Int = 3): List<WordSuggestion>

    fun lookupApproximate(foldedWord: String, maxDist: Int, maxResults: Int = 3): List<WordSuggestion> = emptyList()
}

/** Offline contextual next-word predictor (single words only). */
interface NextWordPredictor {
    fun predictNext(previousWord: String, language: PredictionLanguage, maxResults: Int = 3): List<WordSuggestion>
}
