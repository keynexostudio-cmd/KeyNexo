package com.androidremote.domain.keyboard

import com.androidremote.data.transport.ConnectionChannel

enum class SelectedWordUnavailableReason {
    BLUETOOTH_HID_UNIDIRECTIONAL,
    RECEIVER_CAPABILITY_UNSUPPORTED,
    PASSWORD_OR_PROTECTED_FIELD,
    EMPTY_SELECTION,
    MULTILINE_OR_TOO_LONG,
    NOT_SINGLE_WORD,
    STALE_SELECTION,
    DISCONNECTED
}

sealed class SelectedWordInspectionResult {
    data class Available(
        val word: String,
        val selectionToken: String
    ) : SelectedWordInspectionResult()

    data class Unavailable(
        val reason: SelectedWordUnavailableReason
    ) : SelectedWordInspectionResult()
}

data class SelectedWordReviewModel(
    val selectedWord: String,
    val selectionToken: String,
    val isKnownWord: Boolean,
    val educationalEntry: EducationalDictionaryEntry?,
    val suggestions: List<WordSuggestion>
)

data class ScopedReplacementPlan(
    val selectionToken: String,
    val originalWord: String,
    val replacementWord: String
)

/**
 * Fail-closed domain validator and review builder for user-initiated inspection of an existing
 * selected word in Windows (Phase D.4.3 Checkpoint F1).
 *
 * Security & safety invariants:
 * - Never inspects automatically; strictly user-initiated.
 * - Fails closed in receiver-free Bluetooth HID mode ([SelectedWordUnavailableReason.BLUETOOTH_HID_UNIDIRECTIONAL]).
 * - Rejects password/protected fields, multiline selections, oversized selections (> 32 chars),
 *   multiword selections, and stale selection tokens.
 * - Replacement plans NEVER append trailing spaces and NEVER alter surrounding punctuation.
 * - Never logs selected document text.
 */
class SelectedWordInspector(
    private val predictionEngine: OfflineBilingualPredictionEngine,
    private val educationalDictionary: EducationalDictionaryRepository
) {
    /**
     * Checks transport-level eligibility before issuing any inspection request.
     */
    fun checkTransportEligibility(
        isConnected: Boolean,
        channel: ConnectionChannel,
        receiverSupportsSelectionInspection: Boolean
    ): SelectedWordUnavailableReason? = when {
        !isConnected -> SelectedWordUnavailableReason.DISCONNECTED
        channel == ConnectionChannel.BLUETOOTH -> SelectedWordUnavailableReason.BLUETOOTH_HID_UNIDIRECTIONAL
        !receiverSupportsSelectionInspection -> SelectedWordUnavailableReason.RECEIVER_CAPABILITY_UNSUPPORTED
        else -> null
    }

    /**
     * Validates raw selection payload returned by an authorized Windows receiver.
     */
    fun validateReceivedSelection(
        rawText: String?,
        selectionToken: String?,
        isPasswordOrProtectedField: Boolean
    ): SelectedWordInspectionResult {
        if (isPasswordOrProtectedField) {
            return SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.PASSWORD_OR_PROTECTED_FIELD)
        }
        if (rawText.isNullOrBlank() || selectionToken.isNullOrBlank()) {
            return SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.EMPTY_SELECTION)
        }
        if (rawText.contains('\n') || rawText.contains('\r') || rawText.trim().length > MAX_SELECTED_WORD_LENGTH) {
            return SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.MULTILINE_OR_TOO_LONG)
        }
        val trimmed = rawText.trim()
        if (!SingleWordValidator.isSingleWord(trimmed)) {
            return SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.NOT_SINGLE_WORD)
        }
        return SelectedWordInspectionResult.Available(word = trimmed, selectionToken = selectionToken)
    }

    /**
     * Builds the read-only educational & correction review model for a validated selected word.
     * Opening this review NEVER modifies Windows text.
     */
    fun buildReview(
        available: SelectedWordInspectionResult.Available,
        config: KeyboardPredictionConfig
    ): SelectedWordReviewModel {
        val word = available.word
        val known = predictionEngine.isKnownWord(word, config.language)
        val edu = educationalDictionary.lookup(word, config.language)
        val rawSuggestions = predictionEngine.suggestForWord(word, config, maxSuggestions = 3)
            .filter { SingleWordValidator.isSingleWord(it.text) && !it.isUnknownTypedWord && it.text != word }
            .take(3)
        return SelectedWordReviewModel(
            selectedWord = word,
            selectionToken = available.selectionToken,
            isKnownWord = known,
            educationalEntry = edu,
            suggestions = rawSuggestions
        )
    }

    /**
     * Builds a scoped, single-word replacement plan ONLY when the active selection token still matches.
     * Never appends a trailing space and never modifies adjacent punctuation.
     */
    fun buildScopedReplacement(
        review: SelectedWordReviewModel,
        chosenSuggestion: WordSuggestion,
        currentActiveToken: String?
    ): ScopedReplacementPlan? {
        if (currentActiveToken == null || currentActiveToken != review.selectionToken) return null
        val replacement = chosenSuggestion.text.trim()
        if (!SingleWordValidator.isSingleWord(replacement)) return null
        if (replacement == review.selectedWord) return null
        return ScopedReplacementPlan(
            selectionToken = review.selectionToken,
            originalWord = review.selectedWord,
            replacementWord = replacement
        )
    }

    companion object {
        const val MAX_SELECTED_WORD_LENGTH = 32
    }
}
