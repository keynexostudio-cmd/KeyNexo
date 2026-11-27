package com.androidremote.domain.keyboard

import java.util.Locale

/**
 * Privacy-first, bounded aggregate touch-offset model (Phase D.4.5 Checkpoint C).
 *
 * Guarantees:
 * - Stores ONLY two bounded scalar floats ([meanOffsetX], [meanOffsetY]) clamped strictly to
 *   `[-MAX_OFFSET, +MAX_OFFSET]` (`±0.12f` of key width/height) plus a bounded [sampleCount].
 * - Never stores words, sentences, per-key typed histories, or raw touch coordinate traces.
 * - Updates ONLY when the user explicitly confirms a single-character neighbor spelling correction
 *   and personalized learning is enabled.
 * - Fully resettable in one call via [reset].
 */
class AdaptiveTouchOffsetModel(
    initialSerialized: String = "",
    private val onPersist: (String) -> Unit = {}
) {
    private var _meanOffsetX: Float = 0f
    private var _meanOffsetY: Float = 0f
    private var _sampleCount: Int = 0

    val meanOffsetX: Float get() = _meanOffsetX
    val meanOffsetY: Float get() = _meanOffsetY
    val sampleCount: Int get() = _sampleCount

    init {
        deserialize(initialSerialized)
    }

    /**
     * Gently adapts the aggregate horizontal/vertical bias when the user explicitly confirms a
     * single-character spelling correction whose substituted letter is geometrically adjacent to
     * the tapped key in QWERTY.
     *
     * Returns `true` if a bounded update was applied, `false` otherwise.
     */
    fun recordConfirmedCorrection(
        typedWord: String,
        acceptedWord: String,
        wordTouches: List<KeyTouchSample?>
    ): Boolean {
        val cleanTyped = typedWord.trim()
        val cleanAccepted = acceptedWord.trim()
        if (cleanTyped.length < 2 || cleanTyped.length != cleanAccepted.length) return false

        var diffIndex = -1
        for (i in cleanTyped.indices) {
            if (cleanTyped[i].lowercaseChar() != cleanAccepted[i].lowercaseChar()) {
                if (diffIndex >= 0) return false // more than 1 character differs
                diffIndex = i
            }
        }
        if (diffIndex < 0) return false

        val typedChar = cleanTyped[diffIndex]
        val acceptedChar = cleanAccepted[diffIndex]
        if (!TouchProximityScorer.areGeometricallyAdjacent(typedChar, acceptedChar)) return false

        val sample = wordTouches.getOrNull(diffIndex) ?: return false
        if (sample.tappedChar.lowercaseChar() != typedChar.lowercaseChar()) return false
        if (!sample.xNormalized.isFinite() || !sample.yNormalized.isFinite()) return false

        // Positive offset shifts future samples toward the side where this confirmed miss landed
        val observedDeltaX = (sample.xNormalized - 0.5f).coerceIn(-0.5f, 0.5f)
        val observedDeltaY = (sample.yNormalized - 0.5f).coerceIn(-0.5f, 0.5f)

        _meanOffsetX = (_meanOffsetX + EMA_ALPHA * (observedDeltaX - _meanOffsetX))
            .coerceIn(-MAX_OFFSET, MAX_OFFSET)
        _meanOffsetY = (_meanOffsetY + EMA_ALPHA * (observedDeltaY - _meanOffsetY))
            .coerceIn(-MAX_OFFSET, MAX_OFFSET)
        _sampleCount = (_sampleCount + 1).coerceAtMost(MAX_SAMPLES)

        onPersist(serialize())
        return true
    }

    /**
     * Permanently resets all learned aggregate offsets back to zero.
     */
    fun reset() {
        _meanOffsetX = 0f
        _meanOffsetY = 0f
        _sampleCount = 0
        onPersist("")
    }

    /**
     * Compact, strictly numeric serialization (`offsetX|offsetY|sampleCount`).
     * Contains zero text, words, or key identifiers.
     */
    fun serialize(): String {
        if (_sampleCount == 0 && _meanOffsetX == 0f && _meanOffsetY == 0f) return ""
        return String.format(Locale.US, "%.5f|%.5f|%d", _meanOffsetX, _meanOffsetY, _sampleCount)
    }

    private fun deserialize(raw: String) {
        if (raw.isBlank()) return
        val parts = raw.trim().split('|')
        if (parts.size != 3) return
        val parsedX = parts[0].toFloatOrNull()
        val parsedY = parts[1].toFloatOrNull()
        val parsedCount = parts[2].toIntOrNull()
        if (parsedX == null || parsedY == null || parsedCount == null) return
        if (!parsedX.isFinite() || !parsedY.isFinite()) return
        _meanOffsetX = parsedX.coerceIn(-MAX_OFFSET, MAX_OFFSET)
        _meanOffsetY = parsedY.coerceIn(-MAX_OFFSET, MAX_OFFSET)
        _sampleCount = parsedCount.coerceIn(0, MAX_SAMPLES)
    }

    companion object {
        const val MAX_OFFSET: Float = 0.12f
        const val EMA_ALPHA: Float = 0.08f
        const val MAX_SAMPLES: Int = 500
    }
}
