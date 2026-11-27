package com.androidremote.domain.voice

import java.util.Locale

/**
 * Pure-Kotlin coordinator that manages the committed insertion boundary for safe, incremental
 * finalized-segment voice insertion into Windows (Phase D.4.6.1 Checkpoint D).
 *
 * Guarantees:
 * - Never transmits unstable partial hypotheses.
 * - Prevents duplicate spaces between consecutive finalized segments or after manual typing.
 * - Avoids inserting a leading space before closing punctuation (`, . ; : ? !`) or newlines.
 * - Applies conservative sentence-boundary capitalization after `. ? ! \n`.
 * - Tracks local editing ownership strictly while synchronized; immediately invalidates ownership
 *   on external cursor movement, disconnect, transport change, or unrelated virtual keys.
 * - Never emits speculative Backspace sequences to reconcile changing partial hypotheses.
 */
class VoiceSegmentCommitCoordinator {

    private var lastCommittedChar: Char? = null
    private var lastCommittedTail: String = ""
    private var ownershipSynchronized: Boolean = false

    val isOwnershipSynchronized: Boolean get() = ownershipSynchronized
    val ownedLastWord: String
        get() = if (ownershipSynchronized) extractTrailingWord(lastCommittedTail) else ""

    /**
     * Prepares a genuinely finalized, already-normalized speech segment for safe transmission,
     * computing exact boundary spacing and sentence-start capitalization.
     */
    fun prepareSegmentForInsertion(normalizedSegment: String): String {
        val trimmed = normalizedSegment.trim()
        if (trimmed.isEmpty()) return ""

        val capitalized = if (shouldCapitalizeStart()) {
            capitalizeFirstLetter(trimmed)
        } else {
            trimmed
        }

        val firstChar = capitalized.first()
        val needsLeadingSpace = lastCommittedChar != null &&
            !lastCommittedChar!!.isWhitespace() &&
            firstChar !in CLOSING_OR_BREAK_CHARS &&
            lastCommittedChar !in OPENING_PUNCTUATION_CHARS

        return if (needsLeadingSpace) " $capitalized" else capitalized
    }

    /**
     * Records that [transmittedText] was actually dispatched to the active Windows transport.
     */
    fun onSegmentTransmitted(transmittedText: String) {
        if (transmittedText.isEmpty()) return
        lastCommittedChar = transmittedText.last()
        lastCommittedTail = (lastCommittedTail + transmittedText).takeLast(64)
        ownershipSynchronized = true
    }

    /**
     * Updates boundary state when the user manually types or accepts a keyboard suggestion
     * while dictation is paused, so resuming dictation appends cleanly without double spaces.
     */
    fun onManualKeyboardTextCommitted(text: String) {
        if (text.isEmpty()) return
        lastCommittedChar = text.last()
        lastCommittedTail = (lastCommittedTail + text).takeLast(64)
        ownershipSynchronized = true
    }

    /**
     * Updates boundary state on manual Backspace when ownership is still synchronized.
     */
    fun onManualBackspace() {
        if (!ownershipSynchronized || lastCommittedTail.isEmpty()) {
            onExternalInvalidation()
            return
        }
        lastCommittedTail = lastCommittedTail.dropLast(1)
        lastCommittedChar = lastCommittedTail.lastOrNull()
    }

    /**
     * Immediately invalidates local text ownership on external cursor movement, mouse clicks,
     * arrow navigation, productivity actions, disconnect, or transport switch.
     */
    fun onExternalInvalidation() {
        ownershipSynchronized = false
        lastCommittedChar = null
        lastCommittedTail = ""
    }

    private fun shouldCapitalizeStart(): Boolean {
        val tail = lastCommittedTail.trimEnd(' ')
        if (tail.isEmpty()) return false
        val last = tail.last()
        return last == '.' || last == '?' || last == '!' || last == '\n'
    }

    private fun capitalizeFirstLetter(input: String): String {
        val idx = input.indexOfFirst { it.isLetter() }
        if (idx < 0) return input
        val ch = input[idx]
        if (ch.isUpperCase()) return input
        return input.substring(0, idx) + ch.toString().uppercase(Locale("es", "CO")) + input.substring(idx + 1)
    }

    private fun extractTrailingWord(tail: String): String {
        val trimmed = tail.trimEnd()
        if (trimmed.isEmpty()) return ""
        val lastSep = trimmed.indexOfLast { it.isWhitespace() || it in WORD_BREAK_PUNCTUATION }
        return if (lastSep < 0) trimmed else trimmed.substring(lastSep + 1)
    }

    companion object {
        private val CLOSING_OR_BREAK_CHARS = setOf(',', '.', ';', ':', '?', '!', '\n', '\r')
        private val OPENING_PUNCTUATION_CHARS = setOf('¿', '¡', '(', '[', '{', '"', '\'')
        private val WORD_BREAK_PUNCTUATION = setOf(',', '.', ';', ':', '?', '!', '\n', '\r', '¿', '¡')
    }
}
