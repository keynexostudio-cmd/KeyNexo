package com.androidremote.domain.keyboard

import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.model.KeyboardModifierMask

/**
 * Coordinates the exact ViewModel <-> ContextTracker <-> Transport suggestion lifecycle
 * (Phase D.4.1.1).
 *
 * Guarantees:
 * - Strict ordering: compute plan -> dispatch transport -> refresh next suggestions -> publish state.
 * - Conservative transport contract: [sendBackspaces] and [sendText] are fire-and-forget on the
 *   current transport interfaces (no remote delivery ACK); local context is only updated while
 *   connected and synchronized, never claiming guaranteed remote insertion.
 * - Privacy-safe diagnostics: records state transitions and counts without ever logging typed text.
 */
class KeyboardPredictionCoordinator(
    private val tracker: RemoteTypingContextTracker = RemoteTypingContextTracker(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var config: KeyboardPredictionConfig = KeyboardPredictionConfig()
    private var suggestions: List<WordSuggestion> = emptyList()
    private var lastDiagnostic: SuggestionLifecycleDiagnostic? = null
    private var stateGeneration: Long = 0L
    private var isApplyingSuggestion: Boolean = false
    private var lastAcceptedSuggestionKey: String? = null
    private var lastAcceptedSuggestionAtMs: Long = Long.MIN_VALUE

    val currentConfig: KeyboardPredictionConfig get() = config
    val currentSuggestions: List<WordSuggestion> get() = suggestions
    val currentDiagnostic: SuggestionLifecycleDiagnostic? get() = lastDiagnostic
    val isContextSynchronized: Boolean get() = tracker.isContextSynchronized
    val currentContextState: PredictionContextState get() = tracker.predictionContextState(config)

    fun updateConfig(newConfig: KeyboardPredictionConfig): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        config = newConfig
        stateGeneration++
        if (!newConfig.enabled) {
            suggestions = emptyList()
            recordDiagnostic(
                selectedKind = null,
                previousState = prevState,
                candidatesBefore = beforeCount,
                clearReason = "predictions_disabled"
            )
            return suggestions
        }
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    fun onTouchObserved(sample: KeyTouchSample) {
        tracker.onTouchObserved(sample)
    }

    fun updateAdaptiveTouchState(
        adaptiveConfig: AdaptiveTouchConfig,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ): List<WordSuggestion> {
        tracker.updateAdaptiveTouchState(adaptiveConfig, offsetX, offsetY)
        return refreshSuggestions()
    }

    fun snapshotCurrentWordTouches(): List<KeyTouchSample?> = tracker.snapshotCurrentWordTouches()

    fun currentWordSnapshot(): String = tracker.currentWord

    fun updateShiftMode(mode: KeyboardShiftMode): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        stateGeneration++
        tracker.updateShiftMode(mode)
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    fun onTextCommitted(text: String): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        stateGeneration++
        tracker.onTextCommitted(text)
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    /**
     * Unified text-input handler supporting conservative smart-punctuation rewriting after an
     * AndroidRemote auto-inserted space (e.g. "Hola " + "," -> 1 BACKSPACE + ", " = "Hola, ";
     * "Hola " + "." -> 1 BACKSPACE + "." = "Hola."). Never deletes manually entered spaces.
     */
    fun onTextInput(
        text: String,
        isConnected: Boolean,
        sendBackspace: () -> Unit,
        sendUnicodeText: (String) -> Unit
    ): List<WordSuggestion> {
        if (text.isEmpty() || !isConnected) return suggestions
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        stateGeneration++

        val smartPlan = tracker.computeSmartPunctuationPlan(text)
        if (smartPlan != null) {
            repeat(smartPlan.backspacesToSend) { sendBackspace() }
            sendUnicodeText(smartPlan.textToInsert)
            val endsWithAutoSpace = smartPlan.textToInsert.endsWith(' ')
            tracker.onTextCommitted(smartPlan.textToInsert, markTrailingSpaceAsAuto = endsWithAutoSpace)
        } else {
            sendUnicodeText(text)
            tracker.onTextCommitted(text, markTrailingSpaceAsAuto = false)
        }
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    fun onVirtualKeySent(keyCode: String, modifierMask: Int): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        stateGeneration++
        tracker.onVirtualKeySent(keyCode, modifierMask)
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    /**
     * Applies [suggestion] through the caller-supplied transport lambdas and immediately computes
     * the follow-up contextual suggestions without any intermediate clear or false invalidation.
     */
    fun onSelectSuggestion(
        suggestion: WordSuggestion,
        isConnected: Boolean,
        sendBackspace: () -> Unit,
        sendUnicodeText: (String) -> Unit
    ): SuggestionApplyPlan? {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        if (!isConnected) {
            suggestions = emptyList()
            recordDiagnostic(
                selectedKind = suggestion.kind,
                previousState = prevState,
                candidatesBefore = beforeCount,
                clearReason = "disconnected"
            )
            return null
        }

        // Phase D.4.4.1 Checkpoint A: guard against overlapping or accidental duplicate dispatch
        // within the same tap gesture (prevents duplicate Space/word emission).
        val nowMs = clockMs()
        val dedupKey = "${suggestion.text}|${suggestion.kind}|${suggestion.replacesCurrentWord}"
        if (isApplyingSuggestion || (dedupKey == lastAcceptedSuggestionKey && (nowMs - lastAcceptedSuggestionAtMs) in 0L..DUPLICATE_ACCEPT_WINDOW_MS)) {
            return null
        }

        isApplyingSuggestion = true
        try {
            val expectedGen = ++stateGeneration
            val plan = tracker.computeApplyPlan(suggestion, appendTrailingSpace = true)
            if (plan == null) {
                suggestions = emptyList()
                recordDiagnostic(
                    selectedKind = suggestion.kind,
                    previousState = prevState,
                    candidatesBefore = beforeCount,
                    clearReason = "plan_unavailable"
                )
                return null
            }

            lastAcceptedSuggestionKey = dedupKey
            lastAcceptedSuggestionAtMs = nowMs

            repeat(plan.backspacesToSend) {
                sendBackspace()
            }
            if (plan.textToInsert.isNotEmpty()) {
                sendUnicodeText(plan.textToInsert)
            }

            // Guard against any re-entrant callback that may have advanced stateGeneration
            if (stateGeneration == expectedGen) {
                refreshInternal(
                    selectedKind = suggestion.kind,
                    previousState = prevState,
                    candidatesBefore = beforeCount
                )
            }
            return plan
        } finally {
            isApplyingSuggestion = false
        }
    }

    fun invalidateContext(reason: String = "external_invalidation"): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        stateGeneration++
        tracker.invalidateContext(reason)
        suggestions = emptyList()
        recordDiagnostic(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount,
            clearReason = reason
        )
        return suggestions
    }

    fun refreshSuggestions(): List<WordSuggestion> {
        val prevState = tracker.predictionContextState(config)
        val beforeCount = suggestions.size
        return refreshInternal(
            selectedKind = null,
            previousState = prevState,
            candidatesBefore = beforeCount
        )
    }

    private fun refreshInternal(
        selectedKind: SuggestionKind?,
        previousState: PredictionContextState,
        candidatesBefore: Int
    ): List<WordSuggestion> {
        val next = tracker.currentSuggestions(config, maxSuggestions = KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS)
        suggestions = next
        val clearReason = when {
            next.isNotEmpty() -> null
            !config.enabled -> "predictions_disabled"
            !tracker.isContextSynchronized -> tracker.invalidationReason ?: "context_invalidated"
            else -> "no_candidates"
        }
        recordDiagnostic(
            selectedKind = selectedKind,
            previousState = previousState,
            candidatesBefore = candidatesBefore,
            clearReason = clearReason
        )
        return next
    }

    private fun recordDiagnostic(
        selectedKind: SuggestionKind?,
        previousState: PredictionContextState,
        candidatesBefore: Int,
        clearReason: String?
    ) {
        val resultingState = tracker.predictionContextState(config)
        val activeMode = KeyboardTopRowLayoutSpec.resolveUpperBandMode(
            symbolsMode = false,
            fnState = FnLayerState.OFF,
            suggestions = suggestions,
            showSecondaryFnLabels = true
        )
        lastDiagnostic = SuggestionLifecycleDiagnostic(
            selectedKind = selectedKind,
            previousState = previousState,
            resultingState = resultingState,
            recentWordCount = tracker.lastCommittedWords.size,
            isSynchronized = tracker.isContextSynchronized,
            candidatesBefore = candidatesBefore,
            candidatesAfter = suggestions.size,
            activeStripMode = activeMode,
            clearReason = clearReason
        )
    }

    companion object {
        private const val DUPLICATE_ACCEPT_WINDOW_MS = 120L
    }
}
