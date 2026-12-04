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
 * Conservative rewrite plan when the user types attaching punctuation (',', '.', '?', '!', ';', ':')
 * immediately after an AndroidRemote auto-inserted trailing space (Phase D.4.2 Checkpoint A).
 * Never removes manually entered or externally modified spaces.
 */
data class SmartPunctuationPlan(
    val backspacesToSend: Int,
    val textToInsert: String
)

/**
 * Transient undo metadata preserved only while the last action was an accepted spelling correction
 * and the remote caret remains synchronized (Phases D.4.2 Checkpoints B / E).
 */
data class CorrectionUndoState(
    val originalTypedWord: String,
    val appliedSuggestion: String,
    val appendedTrailingSpace: Boolean
)

/**
 * Bounded, transport-agnostic local typing-context tracker for a remote keyboard
 * (Phases D.4.0 – D.4.2).
 *
 * Explicit state machine:
 * - [PredictionContextState.IDLE]
 * - [PredictionContextState.CURRENT_WORD_COMPLETION]
 * - [PredictionContextState.SPELLING_CORRECTION]
 * - [PredictionContextState.NEXT_WORD_PREDICTION]
 * - [PredictionContextState.PHRASE_CONTINUATION]
 * - [PredictionContextState.CONTEXT_INVALIDATED]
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
    private val currentWordTouches = ArrayList<KeyTouchSample?>(MAX_TRACKED_WORD_LENGTH)
    private var pendingTouchSample: KeyTouchSample? = null
    private var currentTouchLayoutGeneration: Long = 0L
    private var adaptiveTouchConfig: AdaptiveTouchConfig = AdaptiveTouchConfig()
    private var adaptiveOffsetX: Float = 0f
    private var adaptiveOffsetY: Float = 0f
    private val recentWords = ArrayDeque<String>(MAX_RECENT_WORDS + 1)
    private var synchronized: Boolean = true
    private var hasTrailingSpace: Boolean = false
    private var lastSpaceWasAutoInserted: Boolean = false
    private var hadTrailingSpaceBeforeCurrentWord: Boolean = false
    private var lastAcceptedWordForBackspace: String? = null
    private var transientCorrectionUndo: CorrectionUndoState? = null
    private var lastOpenedPunctuation: Char? = null
    private var awaitingSentenceStart: Boolean = false
    private var lastTerminalPhrase: String? = null
    private var shiftMode: KeyboardShiftMode = KeyboardShiftMode.OFF
    private var lastInvalidationReason: String? = null

    val currentWord: String get() = if (synchronized) buffer.toString() else ""
    val lastCommittedWords: List<String> get() = if (synchronized) recentWords.toList() else emptyList()
    val isContextSynchronized: Boolean get() = synchronized
    val isAutoSpaceActive: Boolean get() = synchronized && hasTrailingSpace && lastSpaceWasAutoInserted
    val pendingCorrectionUndo: CorrectionUndoState? get() = if (synchronized) transientCorrectionUndo else null
    val invalidationReason: String? get() = lastInvalidationReason

    fun updateShiftMode(mode: KeyboardShiftMode) {
        shiftMode = mode
    }

    fun onTouchObserved(sample: KeyTouchSample) {
        if (sample.layoutGeneration > currentTouchLayoutGeneration) {
            currentTouchLayoutGeneration = sample.layoutGeneration
            currentWordTouches.clear()
        }
        pendingTouchSample = sample
    }

    fun updateAdaptiveTouchState(
        config: AdaptiveTouchConfig,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ) {
        adaptiveTouchConfig = config
        adaptiveOffsetX = offsetX
        adaptiveOffsetY = offsetY
    }

    fun currentWordTouchCount(): Int = currentWordTouches.count { it != null }

    internal fun snapshotCurrentWordTouches(): List<KeyTouchSample?> = currentWordTouches.toList()

    fun predictionContextState(config: KeyboardPredictionConfig): PredictionContextState {
        if (!synchronized) return PredictionContextState.CONTEXT_INVALIDATED
        if (!config.enabled) return PredictionContextState.IDLE
        if (buffer.isNotEmpty()) {
            val top = engine.suggestForWord(buffer.toString(), config, maxSuggestions = 1).firstOrNull()
            return if (top?.kind == SuggestionKind.SPELLING_CORRECTION) {
                PredictionContextState.SPELLING_CORRECTION
            } else {
                PredictionContextState.CURRENT_WORD_COMPLETION
            }
        }
        if (awaitingSentenceStart && lastTerminalPhrase != null && config.nextWordEnabled) {
            val followUp = engine.suggestAfterTerminalPhrase(lastTerminalPhrase!!, config, maxSuggestions = 1)
            return if (followUp.isNotEmpty()) {
                PredictionContextState.PHRASE_CONTINUATION
            } else {
                PredictionContextState.IDLE
            }
        }
        if (recentWords.isNotEmpty() && config.nextWordEnabled) {
            return PredictionContextState.NEXT_WORD_PREDICTION
        }
        return PredictionContextState.IDLE
    }

    /**
     * Computes a conservative smart-punctuation rewrite plan when the user types attaching
     * punctuation (',', ';', ':', '.', '?', '!') immediately after an auto-inserted trailing space.
     *
     * - Returns null whenever the preceding space was typed manually, context is unsynchronized,
     *   or a word is currently being typed.
     * - For mid-sentence punctuation (',', ';', ':'): deletes the auto-space and inserts "$ch "
     *   so the next word flows without double spaces (e.g. "Hola " + "," -> "Hola, ").
     * - For terminal punctuation ('.', '?', '!'): deletes the auto-space and inserts "$ch"
     *   without a forced trailing space (e.g. "Hola " + "." -> "Hola."); if the user next selects
     *   a capitalized sentence-starter suggestion, a single leading space is prepended automatically.
     */
    fun computeSmartPunctuationPlan(text: String): SmartPunctuationPlan? {
        if (!synchronized || !hasTrailingSpace || !lastSpaceWasAutoInserted || buffer.isNotEmpty()) {
            return null
        }
        if (text.length != 1) return null
        val ch = text[0]
        return when (ch) {
            ',', ';', ':' -> SmartPunctuationPlan(backspacesToSend = 1, textToInsert = "$ch ")
            '.', '?', '!' -> SmartPunctuationPlan(backspacesToSend = 1, textToInsert = ch.toString())
            else -> null
        }
    }

    fun onTextCommitted(text: String, markTrailingSpaceAsAuto: Boolean = false) {
        if (text.isEmpty()) return
        for (ch in text) {
            when {
                isWordChar(ch) -> {
                    if (!synchronized) {
                        buffer.clear()
                        recentWords.clear()
                        synchronized = true
                        hasTrailingSpace = false
                        lastSpaceWasAutoInserted = false
                        hadTrailingSpaceBeforeCurrentWord = false
                        lastOpenedPunctuation = null
                        lastInvalidationReason = null
                    }
                    if (buffer.isEmpty()) {
                        hadTrailingSpaceBeforeCurrentWord = hasTrailingSpace
                    }
                    lastAcceptedWordForBackspace = null
                    transientCorrectionUndo = null
                    awaitingSentenceStart = false
                    lastTerminalPhrase = null
                    if (buffer.length < MAX_TRACKED_WORD_LENGTH) {
                        buffer.append(ch)
                        val sample = pendingTouchSample
                        pendingTouchSample = null
                        val matchedSample = if (sample != null &&
                            sample.tappedChar.equals(ch, ignoreCase = true) &&
                            sample.layoutGeneration == currentTouchLayoutGeneration
                        ) {
                            sample
                        } else {
                            null
                        }
                        currentWordTouches.add(matchedSample)
                        hasTrailingSpace = false
                        lastSpaceWasAutoInserted = false
                    } else {
                        invalidateContext("max_word_length_exceeded")
                        return
                    }
                }
                ch == ' ' -> {
                    val committedWord = if (buffer.isNotEmpty()) buffer.toString() else null
                    commitBufferToRecent()
                    hasTrailingSpace = true
                    lastSpaceWasAutoInserted = markTrailingSpaceAsAuto
                    hadTrailingSpaceBeforeCurrentWord = false
                    lastAcceptedWordForBackspace = committedWord
                    transientCorrectionUndo = null
                    lastOpenedPunctuation = null
                    synchronized = true
                    lastInvalidationReason = null
                }
                ch == '¿' || ch == '¡' -> {
                    commitBufferToRecent()
                    lastOpenedPunctuation = ch
                    hasTrailingSpace = false
                    lastSpaceWasAutoInserted = false
                    synchronized = true
                    lastInvalidationReason = null
                }
                isSentenceOrLineBoundary(ch) -> {
                    if (ch == '\n' || ch == '\r' || ch == '\t') {
                        buffer.clear()
                        recentWords.clear()
                        awaitingSentenceStart = false
                        lastTerminalPhrase = null
                    } else {
                        commitBufferToRecent()
                        val phraseSnapshot = if (recentWords.isNotEmpty()) {
                            recentWords.joinToString(" ") + ch
                        } else {
                            null
                        }
                        recentWords.clear()
                        awaitingSentenceStart = phraseSnapshot != null
                        lastTerminalPhrase = phraseSnapshot
                    }
                    hasTrailingSpace = false
                    lastSpaceWasAutoInserted = false
                    lastOpenedPunctuation = null
                    synchronized = true
                    lastInvalidationReason = null
                }
                else -> {
                    // Comma, colon, semicolon, quotes: keep preceding word context intact
                    commitBufferToRecent()
                    hasTrailingSpace = false
                    lastSpaceWasAutoInserted = false
                    lastOpenedPunctuation = null
                    awaitingSentenceStart = false
                    lastTerminalPhrase = null
                    synchronized = true
                    lastInvalidationReason = null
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
            invalidateContext("command_shortcut")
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
                pendingTouchSample = null
                if (synchronized && buffer.isNotEmpty()) {
                    buffer.deleteCharAt(buffer.length - 1)
                    if (currentWordTouches.size > buffer.length) {
                        currentWordTouches.removeAt(currentWordTouches.lastIndex)
                    }
                    lastAcceptedWordForBackspace = null
                    transientCorrectionUndo = null
                    if (buffer.isEmpty()) {
                        // Deleted last letter of current word: restore preceding space state if safe
                        hasTrailingSpace = hadTrailingSpaceBeforeCurrentWord
                        lastSpaceWasAutoInserted = false
                        hadTrailingSpaceBeforeCurrentWord = false
                    }
                } else if (synchronized && buffer.isEmpty() && hasTrailingSpace && lastAcceptedWordForBackspace != null) {
                    // Phase D.4.2 B + D.4.4.1 B: Backspace immediately after deleting a known trailing space
                    // (whether auto-inserted OR manually entered) restores the immediately preceding locally
                    // tracked word into buffer so the user can continue editing (e.g. "señorita " -> BS -> "s" = "señoritas").
                    val restored = lastAcceptedWordForBackspace!!
                    lastAcceptedWordForBackspace = null
                    transientCorrectionUndo = null
                    hasTrailingSpace = false
                    lastSpaceWasAutoInserted = false
                    if (recentWords.isNotEmpty() && recentWords.last() == restored) {
                        recentWords.removeLast()
                    }
                    hadTrailingSpaceBeforeCurrentWord = recentWords.isNotEmpty()
                    buffer.clear()
                    buffer.append(restored)
                } else {
                    // Deleting past tracked local buffer or unknown boundary: caret now sits in unknown Windows text
                    invalidateContext("backspace_past_local_buffer")
                }
            }
            "SPACE" -> {
                val committedWord = if (synchronized && buffer.isNotEmpty()) buffer.toString() else null
                if (synchronized) {
                    commitBufferToRecent()
                } else {
                    buffer.clear()
                    recentWords.clear()
                    awaitingSentenceStart = false
                    lastTerminalPhrase = null
                    synchronized = true
                    lastInvalidationReason = null
                }
                hasTrailingSpace = true
                lastSpaceWasAutoInserted = false
                hadTrailingSpaceBeforeCurrentWord = false
                lastAcceptedWordForBackspace = committedWord
                transientCorrectionUndo = null
                lastOpenedPunctuation = null
            }
            "ENTER", "RETURN", "TAB" -> {
                buffer.clear()
                recentWords.clear()
                hasTrailingSpace = false
                lastSpaceWasAutoInserted = false
                lastOpenedPunctuation = null
                awaitingSentenceStart = false
                lastTerminalPhrase = null
                synchronized = true
                lastInvalidationReason = null
            }
            else -> {
                // Navigation, Delete, Esc, F1..F12, PrintScreen, etc. may move caret or change focus
                invalidateContext("non_text_virtual_key")
            }
        }
    }

    /**
     * Call whenever mouse interaction, focus change, window switch, transport switch, or disconnect
     * makes the destination caret position uncertain.
     */
    fun invalidateContext(reason: String = "external_invalidation") {
        buffer.clear()
        currentWordTouches.clear()
        pendingTouchSample = null
        recentWords.clear()
        hasTrailingSpace = false
        lastSpaceWasAutoInserted = false
        hadTrailingSpaceBeforeCurrentWord = false
        lastAcceptedWordForBackspace = null
        transientCorrectionUndo = null
        lastOpenedPunctuation = null
        awaitingSentenceStart = false
        lastTerminalPhrase = null
        synchronized = false
        lastInvalidationReason = reason
    }

    fun currentSuggestions(config: KeyboardPredictionConfig, maxSuggestions: Int = 4): List<WordSuggestion> {
        if (!config.enabled || !synchronized || maxSuggestions <= 0) return emptyList()
        val raw = when {
            buffer.isNotEmpty() -> {
                if (adaptiveTouchConfig.enabled && engine is OfflineBilingualPredictionEngine && currentWordTouches.isNotEmpty()) {
                    val hints = ArrayList<TouchCharHint>(4)
                    for (i in currentWordTouches.indices) {
                        val s = currentWordTouches[i] ?: continue
                        hints.addAll(
                            TouchProximityScorer.resolveHintsForSample(
                                sample = s,
                                charIndex = i,
                                currentLayoutGeneration = currentTouchLayoutGeneration,
                                language = config.language,
                                strength = adaptiveTouchConfig.strength,
                                adaptiveOffsetX = adaptiveOffsetX,
                                adaptiveOffsetY = adaptiveOffsetY
                            )
                        )
                    }
                    engine.suggestForWord(
                        currentWord = buffer.toString(),
                        config = config,
                        maxSuggestions = maxSuggestions,
                        touchHints = hints,
                        touchStrength = adaptiveTouchConfig.strength
                    )
                } else {
                    engine.suggestForWord(buffer.toString(), config, maxSuggestions)
                }
            }
            awaitingSentenceStart && lastTerminalPhrase != null && config.nextWordEnabled ->
                engine.suggestAfterTerminalPhrase(lastTerminalPhrase!!, config, maxSuggestions)
            recentWords.isNotEmpty() && config.nextWordEnabled ->
                engine.suggestNext(recentWords.toList(), config, maxSuggestions)
            else -> emptyList()
        }
        // Phase D.4.1.2 + D.4.4: strict single-word invariant + context-aware capitalization at presentation stage
        val typedPrefix = buffer.toString()
        val seen = HashSet<String>(maxSuggestions * 2)
        return raw
            .filter { SingleWordValidator.isSingleWord(it.text) }
            .map { suggestion ->
                val effectiveCaseStyle = if (suggestion.isUnknownTypedWord) {
                    CapitalizationEngine.classifyCanonicalCaseStyle(suggestion.text)
                } else {
                    suggestion.caseStyle
                }
                val formatted = CapitalizationEngine.formatForContext(
                    canonicalWord = suggestion.text,
                    caseStyle = effectiveCaseStyle,
                    typedPrefix = typedPrefix,
                    shiftMode = shiftMode,
                    isSentenceStart = awaitingSentenceStart,
                    isContextSynchronized = synchronized
                )
                suggestion.copy(text = formatted, caseStyle = effectiveCaseStyle)
            }
            .filter { seen.add(it.text.lowercase(Locale("es", "ES"))) }
            .take(maxSuggestions)
    }

    /**
     * Computes a safe single-word replacement or insertion plan for [suggestion].
     *
     * - Rejects any multiword input ([SingleWordValidator.isSingleWord]) so no hidden multiword
     *   insertion can ever occur.
     * - For [WordSuggestion.replacesCurrentWord] == true (completion / spelling correction):
     *   requires synchronized non-empty [buffer]; computes minimal backspaces after the shared
     *   exact prefix and appends a single trailing space (unless ending with terminal punctuation).
     * - For [WordSuggestion.replacesCurrentWord] == false (next-word / sentence starter):
     *   ALWAYS uses 0 backspaces, avoids duplicate spaces and duplicate opening punctuation (¿/¡),
     *   preserves capitalization at sentence boundaries, and updates context so chained selections
     *   continue seamlessly when meaningful candidates exist.
     */
    fun computeApplyPlan(suggestion: WordSuggestion, appendTrailingSpace: Boolean = true): SuggestionApplyPlan? {
        if (!synchronized) return null
        val target = suggestion.text
        if (!SingleWordValidator.isSingleWord(target)) return null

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
            currentWordTouches.clear()
            pendingTouchSample = null
            lastOpenedPunctuation = null
            if (endsTerminal) {
                recentWords.clear()
                awaitingSentenceStart = true
                lastTerminalPhrase = target
                hasTrailingSpace = false
                lastSpaceWasAutoInserted = false
                lastAcceptedWordForBackspace = null
                transientCorrectionUndo = null
            } else {
                appendWordsToRecent(target)
                awaitingSentenceStart = false
                lastTerminalPhrase = null
                hasTrailingSpace = addSpace
                lastSpaceWasAutoInserted = addSpace
                lastAcceptedWordForBackspace = if (addSpace) target else null
                transientCorrectionUndo = if (suggestion.kind == SuggestionKind.SPELLING_CORRECTION) {
                    CorrectionUndoState(
                        originalTypedWord = typed,
                        appliedSuggestion = target,
                        appendedTrailingSpace = addSpace
                    )
                } else {
                    null
                }
            }
            synchronized = true
            lastInvalidationReason = null

            return SuggestionApplyPlan(
                backspacesToSend = backspaces,
                textToInsert = insertion,
                appliedWord = target,
                kind = suggestion.kind
            )
        } else {
            // Next-word, phrase, or post-terminal continuation: NEVER delete preceding words (0 backspaces)
            val effectiveTarget = if (lastOpenedPunctuation != null && target.startsWith(lastOpenedPunctuation!!)) {
                target.substring(1)
            } else {
                target
            }
            val needsLeadingSpace = !hasTrailingSpace &&
                lastOpenedPunctuation == null &&
                (recentWords.isNotEmpty() || awaitingSentenceStart)
            val addTrailingSpace = appendTrailingSpace && !endsTerminal
            val insertion = buildString {
                if (needsLeadingSpace) append(' ')
                append(effectiveTarget)
                if (addTrailingSpace) append(' ')
            }

            buffer.clear()
            currentWordTouches.clear()
            pendingTouchSample = null
            lastOpenedPunctuation = null
            if (endsTerminal) {
                recentWords.clear()
                awaitingSentenceStart = true
                lastTerminalPhrase = target
                hasTrailingSpace = false
                lastSpaceWasAutoInserted = false
                lastAcceptedWordForBackspace = null
                transientCorrectionUndo = null
            } else {
                appendWordsToRecent(target)
                awaitingSentenceStart = false
                lastTerminalPhrase = null
                hasTrailingSpace = addTrailingSpace
                lastSpaceWasAutoInserted = addTrailingSpace
                lastAcceptedWordForBackspace = if (addTrailingSpace) target else null
                transientCorrectionUndo = null
            }
            synchronized = true
            lastInvalidationReason = null

            return SuggestionApplyPlan(
                backspacesToSend = 0,
                textToInsert = insertion,
                appliedWord = target,
                kind = suggestion.kind
            )
        }
    }

    /**
     * Computes a conservative undo plan for the most recently accepted spelling correction.
     * Returns null whenever the context is unsynchronized or no transient correction undo is active.
     * Never performs speculative deletions in Windows.
     */
    fun computeCorrectionUndoPlan(): SuggestionApplyPlan? {
        if (!synchronized) return null
        val undo = transientCorrectionUndo ?: return null
        val backspaces = undo.appliedSuggestion.length + if (undo.appendedTrailingSpace) 1 else 0

        transientCorrectionUndo = null
        lastAcceptedWordForBackspace = null
        hasTrailingSpace = false
        lastSpaceWasAutoInserted = false
        if (recentWords.isNotEmpty() && recentWords.last() == undo.appliedSuggestion) {
            recentWords.removeLast()
        }
        buffer.clear()
        buffer.append(undo.originalTypedWord)

        return SuggestionApplyPlan(
            backspacesToSend = backspaces,
            textToInsert = undo.originalTypedWord,
            appliedWord = undo.originalTypedWord,
            kind = SuggestionKind.SPELLING_CORRECTION
        )
    }

    private fun commitBufferToRecent() {
        currentWordTouches.clear()
        pendingTouchSample = null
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
