package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask
import java.util.Locale

/**
 * Safe replacement plan computed from the locally tracked word and the selected suggestion.
 * Uses minimal backspaces (only after the shared exact prefix) so valid already-typed characters
 * are preserved and unknown Windows text is NEVER deleted.
 */
data class SuggestionApplyPlan(
    val backspacesToSend: Int,
    val textToInsert: String,
    val appliedWord: String
)

/**
 * Bounded, transport-agnostic local typing-context tracker for a remote keyboard (Phase D.4.0).
 *
 * Safety invariants:
 * - Tracks ONLY characters entered through AndroidRemote since the last word boundary or reset.
 * - Immediately invalidates context on mouse clicks/drags, app switches, Ctrl/Alt/Win shortcuts,
 *   arrow/navigation keys, transport switches, disconnects, or deleting past the tracked word.
 * - Never proposes replacing or deleting text when local synchronization is uncertain.
 */
class RemoteTypingContextTracker(
    private val engine: WordPredictionEngine = OfflineBilingualPredictionEngine()
) {
    private val buffer = StringBuilder(MAX_TRACKED_WORD_LENGTH)
    private var synchronized: Boolean = true

    val currentWord: String get() = if (synchronized) buffer.toString() else ""
    val isContextSynchronized: Boolean get() = synchronized

    fun onTextCommitted(text: String) {
        if (text.isEmpty()) return
        for (ch in text) {
            if (isWordChar(ch)) {
                if (!synchronized) {
                    buffer.clear()
                    synchronized = true
                }
                if (buffer.length < MAX_TRACKED_WORD_LENGTH) {
                    buffer.append(ch)
                } else {
                    // Exceeds safe bounded word length: invalidate to avoid partial replacement
                    invalidateContext()
                    return
                }
            } else {
                // Space, newline, tab, or punctuation ends the current word cleanly
                buffer.clear()
                synchronized = true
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
            "SPACE", "ENTER", "RETURN", "TAB" -> {
                buffer.clear()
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
        synchronized = false
    }

    fun currentSuggestions(config: KeyboardPredictionConfig, maxSuggestions: Int = 3): List<WordSuggestion> {
        if (!config.enabled || !synchronized || buffer.isEmpty()) return emptyList()
        return engine.suggest(buffer.toString(), config.language, maxSuggestions)
    }

    /**
     * Computes a safe replacement plan for [suggestion] using minimal backspaces + remaining text
     * plus a trailing space. Returns null if context is not synchronized or empty.
     */
    fun computeApplyPlan(suggestion: WordSuggestion, appendTrailingSpace: Boolean = true): SuggestionApplyPlan? {
        if (!synchronized || buffer.isEmpty()) return null
        val typed = buffer.toString()
        val target = suggestion.text
        if (target.isEmpty()) return null

        var commonPrefix = 0
        val limit = minOf(typed.length, target.length)
        while (commonPrefix < limit && typed[commonPrefix] == target[commonPrefix]) {
            commonPrefix++
        }

        val backspaces = typed.length - commonPrefix
        val suffix = target.substring(commonPrefix)
        val insertion = if (appendTrailingSpace) "$suffix " else suffix

        // Clear tracked word immediately since the word + trailing space are now committed
        buffer.clear()
        synchronized = true

        return SuggestionApplyPlan(
            backspacesToSend = backspaces,
            textToInsert = insertion,
            appliedWord = target
        )
    }

    companion object {
        const val MAX_TRACKED_WORD_LENGTH = 48

        private fun isWordChar(ch: Char): Boolean = ch.isLetter()
    }
}
