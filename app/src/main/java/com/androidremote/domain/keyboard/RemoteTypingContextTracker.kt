package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import java.util.Locale

/**
 * Safe replacement / insertion plan computed from the locally tracked context and selected suggestion.
 *
 * Safety invariants:
 * - For completions/corrections ([WordSuggestion.replacesCurrentWord] == true): uses minimal
 *   backspaces (only after the shared exact prefix) so already-typed valid characters are preserved
 *   and unknown Windows text is NEVER deleted.
 * - For next-word/phrase insertions ([WordSuggestion.replacesCurrentWord] == false): ALWAYS sends
 *   0 backspaces and avoids duplicate spaces or duplicate opening punctuation (¿ / ¡).
 */
data class SuggestionApplyPlan(
    val backspacesToSend: Int,
    val textToInsert: String,
    val appliedWord: String,
    val kind: SuggestionKind = SuggestionKind.COMPLETION
)

/**
 * Bounded, transport-agnostic local typing-context tracker for a remote keyboard (Phases D.4.0 / D.4.1).
 *
 * Safety invariants:
 * - Tracks ONLY characters and bounded recent words entered through AndroidRemote since the last
 *   invalidation or sentence boundary.
 * - Immediately invalidates context on mouse clicks/drags, app switches, Ctrl/Alt/Win shortcuts,
 *   arrow/navigation keys, transport switches, disconnects, or deleting past the tracked word.
 * - Never proposes replacing or deleting text when local synchronization is uncertain.
 */
class RemoteTypingContextTracker(
    private val engine: WordPredictionEngine = OfflineBilingualPredictionEngine()
) {
    private val buffer = StringBuilder(MAX_TRACKED_WORD_LENGTH)
    private val recentWords = ArrayDeque<String>(MAX_RECENT_WORDS + 1)
    private var synchronized: Boolean = true
    private var hasTrailingSpace: Boolean = false
    private var lastOpenedPunctuation: Char? = null

    val currentWord: String get() = if (synchronized) buffer.toString() else ""
    val lastCommittedWords: List<String> get() = if (synchronized) recentWords.toList() else emptyList()
    val isContextSynchronized: Boolean get() = synchronized

    fun predictionContextState(config: KeyboardPredictionConfig): PredictionContextState {
        if (!config.enabled || !synchronized) return PredictionContextState.IDLE
        if (buffer.isNotEmpty()) {
            val top = engine.suggestForWord(buffer.toString(), config, maxSuggestions = 1).firstOrNull()
            return if (top?.kind == SuggestionKind.SPELLING_CORRECTION) {
                PredictionContextState.SPELLING_CORRECTION
            } else {
                PredictionContextState.WORD_COMPLETION
            }
        }
        if (recentWords.isNotEmpty() && config.nextWordEnabled) {
            return PredictionContextState.NEXT_WORD_PREDICTION
        }
        return PredictionContextState.IDLE
    }

    fun onTextCommitted(text: String) {
        if (text.isEmpty()) return
        for (ch in text) {
            when {
                isWordChar(ch) -> {
                    if (!synchronized) {
                        buffer.clear()
                        recentWords.clear()
                        synchronized = true
                        hasTrailingSpace = false
                        lastOpenedPunctuation = null
                    }
                    if (buffer.length < MAX_TRACKED_WORD_LENGTH) {
                        buffer.append(ch)
                        hasTrailingSpace = false
                    } else {
                        invalidateContext()
                        return
                    }
                }
                ch == ' ' -> {
                    commitBufferToRecent()
                    hasTrailingSpace = true
                    lastOpenedPunctuation = null
                    synchronized = true
                }
                ch == '¿' || ch == '¡' -> {
                    commitBufferToRecent()
                    lastOpenedPunctuation = ch
                    hasTrailingSpace = false
                    synchronized = true
                }
                isSentenceOrLineBoundary(ch) -> {
                    buffer.clear()
                    recentWords.clear()
                    hasTrailingSpace = false
                    lastOpenedPunctuation = null
                    synchronized = true
                }
                else -> {
                    // Comma, colon, quotes, etc.: commit current word without ending sentence
                    commitBufferToRecent()
                    hasTrailingSpace = false
                    lastOpenedPunctuation = null
                    synchronized = true
                }
            }
        }
    }

    fun onVirtualKeySent(keyCode: String, modifierMask: Int) {
        val normalized = keyCode.trim().uppercase(Locale.ROOT)
        val hasCommandModifier = (modifierMask and (
            KeyboardModifierMask.CTRL or KeyboardModifierMask.ALT or KeyboardModifierMask.WIN
            )) != 0

        if (hasCommandModifier) {
            invalidateContext()
            return
        }

        // Handle Shift + single ASCII letter (sent as virtual key in ONE_SHOT mode)
        if (normalized.length == 1 && normalized[0] in 'A'..'Z') {
            val ch = if ((modifierMask and KeyboardModifierMask.SHIFT) != 0) {
                normalized[0]
            } else {
                normalized[0].lowercaseChar()
            }
            onTextCommitted(ch.toString())
            return
        }

        when (normalized) {
            "BACKSPACE" -> {
                if (synchronized && buffer.isNotEmpty()) {
                    buffer.deleteCharAt(buffer.length - 1)
                } else {
                    // Deleting past tracked local buffer: caret now sits in unknown Windows text
                    invalidateContext()
                }
            }
            "SPACE" -> {
                if (synchronized) {
                    commitBufferToRecent()
                } else {
                    buffer.clear()
                    recentWords.clear()
                    synchronized = true
                }
                hasTrailingSpace = true
                lastOpenedPunctuation = null
            }
            "ENTER", "RETURN", "TAB" -> {
                buffer.clear()
                recentWords.clear()
                hasTrailingSpace = false
                lastOpenedPunctuation = null
                synchronized = true
            }
            else -> {
                // Navigation, Delete, Esc, F1..F12, PrintScreen, etc. may move caret or change focus
                invalidateContext()
            }
        }
    }

    /**
     * Call whenever mouse interaction, focus change, window switch, transport switch, or disconnect
     * makes the destination caret position uncertain.
     */
    fun invalidateContext() {
        buffer.clear()
        recentWords.clear()
        hasTrailingSpace = false
        lastOpenedPunctuation = null
        synchronized = false
    }

    fun currentSuggestions(config: KeyboardPredictionConfig, maxSuggestions: Int = 3): List<WordSuggestion> {
        if (!config.enabled || !synchronized) return emptyList()
        return if (buffer.isNotEmpty()) {
            engine.suggestForWord(buffer.toString(), config, maxSuggestions)
        } else if (recentWords.isNotEmpty() && config.nextWordEnabled) {
            engine.suggestNext(recentWords.toList(), config, maxSuggestions)
        } else {
            emptyList()
        }
    }

    /**
     * Computes a safe replacement or insertion plan for [suggestion].
     *
     * - For [WordSuggestion.replacesCurrentWord] == true (completion / spelling correction):
     *   requires synchronized non-empty [buffer]; computes minimal backspaces after the shared
     *   exact prefix and appends a single trailing space (unless ending with terminal punctuation).
     * - For [WordSuggestion.replacesCurrentWord] == false (next-word / phrase):
     *   ALWAYS uses 0 backspaces, avoids duplicate spaces and duplicate opening punctuation (¿/¡),
     *   and updates bounded recent-word context for follow-up predictions.
     */
    fun computeApplyPlan(suggestion: WordSuggestion, appendTrailingSpace: Boolean = true): SuggestionApplyPlan? {
        if (!synchronized) return null
        val target = suggestion.text
        if (target.isEmpty()) return null

        val endsTerminal = endsWithTerminalPunctuation(target)

        if (suggestion.replacesCurrentWord) {
            if (buffer.isEmpty()) return null
            val typed = buffer.toString()

            var commonPrefix = 0
            val limit = minOf(typed.length, target.length)
            while (commonPrefix < limit && typed[commonPrefix] == target[commonPrefix]) {
                commonPrefix++
            }

            val backspaces = typed.length - commonPrefix
            val suffix = target.substring(commonPrefix)
            val addSpace = appendTrailingSpace && !endsTerminal
            val insertion = if (addSpace) "$suffix " else suffix

            buffer.clear()
            lastOpenedPunctuation = null
            if (endsTerminal) {
                recentWords.clear()
                hasTrailingSpace = false
            } else {
                appendWordsToRecent(target)
                hasTrailingSpace = addSpace
            }
            synchronized = true

            return SuggestionApplyPlan(
                backspacesToSend = backspaces,
                textToInsert = insertion,
                appliedWord = target,
                kind = suggestion.kind
            )
        } else {
            // Next-word or phrase insertion: NEVER delete preceding words (0 backspaces)
            val effectiveTarget = if (lastOpenedPunctuation != null && target.startsWith(lastOpenedPunctuation!!)) {
                target.substring(1)
            } else {
                target
            }
            val needsLeadingSpace = !hasTrailingSpace &&
                lastOpenedPunctuation == null &&
                recentWords.isNotEmpty()
            val addTrailingSpace = appendTrailingSpace && !endsTerminal
            val insertion = buildString {
                if (needsLeadingSpace) append(' ')
                append(effectiveTarget)
                if (addTrailingSpace) append(' ')
            }

            buffer.clear()
            lastOpenedPunctuation = null
            if (endsTerminal) {
                recentWords.clear()
                hasTrailingSpace = false
            } else {
                appendWordsToRecent(target)
                hasTrailingSpace = addTrailingSpace
            }
            synchronized = true

            return SuggestionApplyPlan(
                backspacesToSend = 0,
                textToInsert = insertion,
                appliedWord = target,
                kind = suggestion.kind
            )
        }
    }

    private fun commitBufferToRecent() {
        if (buffer.isNotEmpty()) {
            pushRecentWord(buffer.toString())
            buffer.clear()
        }
    }

    private fun appendWordsToRecent(phrase: String) {
        val tokens = phrase.split(' ')
        for (token in tokens) {
            val cleaned = token.filter { it.isLetter() }
            if (cleaned.isNotEmpty()) {
                pushRecentWord(cleaned)
            }
        }
    }

    private fun pushRecentWord(word: String) {
        if (word.isEmpty()) return
        if (recentWords.size >= MAX_RECENT_WORDS) {
            recentWords.removeFirst()
        }
        recentWords.addLast(word)
    }

    companion object {
        const val MAX_TRACKED_WORD_LENGTH = 48
        const val MAX_RECENT_WORDS = 3

        private fun isWordChar(ch: Char): Boolean = ch.isLetter()

        private fun isSentenceOrLineBoundary(ch: Char): Boolean =
            ch == '.' || ch == '?' || ch == '!' || ch == '\n' || ch == '\r' || ch == '\t'

        private fun endsWithTerminalPunctuation(text: String): Boolean {
            val last = text.lastOrNull() ?: return false
            return last == '.' || last == '?' || last == '!'
        }
    }
}
