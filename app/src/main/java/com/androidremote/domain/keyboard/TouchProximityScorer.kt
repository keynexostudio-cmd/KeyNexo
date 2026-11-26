package com.androidremote.domain.keyboard

/**
 * Transient, privacy-safe touch-boundary hint for a single character position within the current word
 * (Phase D.4.2 Checkpoint E). Never persisted and never logged.
 */
data class TouchCharHint(
    val charIndex: Int,
    val neighborChar: Char
)

/**
 * Normalized, size-independent QWERTY touch-proximity resolver for Spanish/English letter keys.
 *
 * Design guarantees:
 * - Operates on normalized horizontal coordinate `xNormalized` in `0f..1f`, making it invariant to
 *   keyboard size (NORMAL / LARGE / EXTRA_LARGE) and screen orientation.
 * - Ignores non-letter keys (Ctrl, Alt, Win, Fn, digits, symbols).
 * - Never alters the character transmitted to Windows; only provides a ranking hint for spelling
 *   correction when a tap lands near the left or right boundary of a letter key.
 */
object TouchProximityScorer {
    private const val LEFT_EDGE_THRESHOLD = 0.28f
    private const val RIGHT_EDGE_THRESHOLD = 0.72f

    private val ROWS: List<String> = listOf(
        "qwertyuiop",
        "asdfghjklñ",
        "zxcvbnm"
    )

    /**
     * Resolves an optional horizontal neighbor letter when a tap lands near the left or right edge
     * of a letter key. Returns null for center taps (`0.28f..0.72f`) or non-letter keys.
     */
    fun resolveHorizontalNeighbor(tappedChar: Char, xNormalized: Float): Char? {
        if (!tappedChar.isLetter() || !xNormalized.isFinite()) return null
        val lower = tappedChar.lowercaseChar()
        for (row in ROWS) {
            val idx = row.indexOf(lower)
            if (idx >= 0) {
                return when {
                    xNormalized < LEFT_EDGE_THRESHOLD && idx > 0 -> row[idx - 1]
                    xNormalized > RIGHT_EDGE_THRESHOLD && idx < row.lastIndex -> row[idx + 1]
                    else -> null
                }
            }
        }
        return null
    }

    /**
     * Computes a bounded ranking bonus when [candidateFolded] matches one or more boundary-tap hints
     * at the corresponding character positions.
     */
    fun computeCandidateBonus(candidateFolded: String, hints: List<TouchCharHint>): Int {
        if (hints.isEmpty() || candidateFolded.isEmpty()) return 0
        var bonus = 0
        for (hint in hints) {
            if (hint.charIndex in candidateFolded.indices) {
                val foldedNeighbor = OfflineBilingualPredictionEngine.foldForMatch(hint.neighborChar.toString())
                if (foldedNeighbor.length == 1 && candidateFolded[hint.charIndex] == foldedNeighbor[0]) {
                    bonus += 135
                }
            }
        }
        return bonus.coerceAtMost(270)
    }
}
