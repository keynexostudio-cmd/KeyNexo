package com.androidremote.domain.keyboard

import kotlin.math.abs

/**
 * Strength presets for passive touch-proximity ranking (Phase D.4.5 Checkpoint C).
 * Default is [LOW] for conservative, predictable behavior.
 */
enum class TouchCorrectionStrength(
    val prefValue: String,
    val horizontalEdgeThreshold: Float,
    val verticalEdgeThreshold: Float,
    val baseBonus: Int,
    val maxTotalBonus: Int
) {
    LOW("LOW", horizontalEdgeThreshold = 0.25f, verticalEdgeThreshold = 0.18f, baseBonus = 110, maxTotalBonus = 220),
    MEDIUM("MEDIUM", horizontalEdgeThreshold = 0.30f, verticalEdgeThreshold = 0.22f, baseBonus = 165, maxTotalBonus = 310),
    HIGH("HIGH", horizontalEdgeThreshold = 0.35f, verticalEdgeThreshold = 0.26f, baseBonus = 220, maxTotalBonus = 400);

    companion object {
        val DEFAULT: TouchCorrectionStrength = LOW

        fun fromPrefValue(raw: String?): TouchCorrectionStrength =
            entries.firstOrNull { it.prefValue == raw } ?: DEFAULT
    }
}

/**
 * Configuration for optional adaptive touch intelligence (Phase D.4.5).
 * Never silently replaces typed characters; only influences suggestion ranking.
 */
data class AdaptiveTouchConfig(
    val enabled: Boolean = DEFAULT_ENABLED,
    val strength: TouchCorrectionStrength = TouchCorrectionStrength.DEFAULT,
    val personalizedLearningEnabled: Boolean = DEFAULT_PERSONALIZED_LEARNING_ENABLED
) {
    companion object {
        const val DEFAULT_ENABLED = true
        const val DEFAULT_PERSONALIZED_LEARNING_ENABLED = false
    }
}

/**
 * Passive, normalized touch sample captured on an alphabetic key's ACTION_DOWN.
 * Stored only transiently for the current word; never persisted or logged.
 */
data class KeyTouchSample(
    val tappedChar: Char,
    val xNormalized: Float,
    val yNormalized: Float,
    val keyWidthPx: Float = 0f,
    val keyHeightPx: Float = 0f,
    val layoutGeneration: Long = 0L
)

/**
 * Transient, privacy-safe touch-boundary hint for a single character position within the current word.
 */
data class TouchCharHint(
    val charIndex: Int,
    val neighborChar: Char,
    val confidence: Float = 1.0f
)

/**
 * Normalized, size- and density-independent QWERTY touch-proximity resolver supporting Spanish
 * (with Ñ) and English layouts (Phases D.4.2 E & D.4.5 A/B).
 *
 * Guarantees:
 * - Uses normalized local coordinates (`0f..1f`), invariant to key widths, keyboard size presets,
 *   and screen density.
 * - Rejects stale samples whose [KeyTouchSample.layoutGeneration] does not match [currentLayoutGeneration].
 * - Ignores non-letter keys (Ctrl, Alt, Win, Fn, digits, symbols).
 * - Never alters the character sent to Windows; only produces bounded ranking hints.
 */
object TouchProximityScorer {
    private const val LEFT_EDGE_THRESHOLD = 0.28f
    private const val RIGHT_EDGE_THRESHOLD = 0.72f

    private val SPANISH_ROWS: List<String> = listOf(
        "qwertyuiop",
        "asdfghjklñ",
        "zxcvbnm"
    )

    private val ENGLISH_ROWS: List<String> = listOf(
        "qwertyuiop",
        "asdfghjkl",
        "zxcvbnm"
    )

    // Horizontal row stagger offsets in key-width units (row 2 is indented relative to rows 0 & 1)
    private val ROW_X_OFFSET = floatArrayOf(0.0f, 0.0f, 1.5f)

    // Precomputed 2D QWERTY coordinates (col, row) for fast O(1) keyboard-aware typo distance (Phase D.5.3.9)
    private val QWERTY_COORDS: Map<Char, Pair<Float, Float>> = buildMap {
        SPANISH_ROWS.forEachIndexed { rowIdx, row ->
            val offset = ROW_X_OFFSET[rowIdx]
            row.forEachIndexed { colIdx, ch ->
                put(ch, (colIdx.toFloat() + offset) to rowIdx.toFloat())
            }
        }
    }

    /**
     * Returns Euclidean distance in key-width units between two letters on the active Spanish QWERTY layout.
     * Same key = 0f; horizontally/vertically adjacent <= 1.15f; diagonally adjacent <= 1.55f.
     */
    fun keyDistance(a: Char, b: Char): Float {
        val ca = a.lowercaseChar()
        val cb = b.lowercaseChar()
        if (ca == cb) return 0f
        val pa = QWERTY_COORDS[ca] ?: return 99f
        val pb = QWERTY_COORDS[cb] ?: return 99f
        val dx = pa.first - pb.first
        val dy = pa.second - pb.second
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /**
     * Backward-compatible horizontal neighbor resolver used by D.4.2 tests.
     */
    fun resolveHorizontalNeighbor(tappedChar: Char, xNormalized: Float): Char? {
        if (!tappedChar.isLetter() || !xNormalized.isFinite()) return null
        val lower = tappedChar.lowercaseChar()
        for (row in SPANISH_ROWS) {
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
     * Resolves geometrically plausible adjacent neighbor hints for a captured [KeyTouchSample]
     * in the active layout, applying optional bounded adaptive bias ([adaptiveOffsetX], [adaptiveOffsetY])
     * and rejecting stale [layoutGeneration] samples.
     */
    fun resolveHintsForSample(
        sample: KeyTouchSample,
        charIndex: Int,
        currentLayoutGeneration: Long = sample.layoutGeneration,
        language: PredictionLanguage = PredictionLanguage.SPANISH_FIRST,
        strength: TouchCorrectionStrength = TouchCorrectionStrength.LOW,
        adaptiveOffsetX: Float = 0f,
        adaptiveOffsetY: Float = 0f
    ): List<TouchCharHint> {
        if (sample.layoutGeneration != currentLayoutGeneration) return emptyList()
        if (!sample.tappedChar.isLetter()) return emptyList()
        if (!sample.xNormalized.isFinite() || !sample.yNormalized.isFinite()) return emptyList()

        val rows = if (language == PredictionLanguage.ENGLISH_ONLY) ENGLISH_ROWS else SPANISH_ROWS
        val lower = sample.tappedChar.lowercaseChar()
        var rowIdx = -1
        var colIdx = -1
        for (r in rows.indices) {
            val c = rows[r].indexOf(lower)
            if (c >= 0) {
                rowIdx = r
                colIdx = c
                break
            }
        }
        if (rowIdx < 0) return emptyList()

        val adjX = (sample.xNormalized - adaptiveOffsetX).coerceIn(0f, 1f)
        val adjY = (sample.yNormalized - adaptiveOffsetY).coerceIn(0f, 1f)
        val hThresh = strength.horizontalEdgeThreshold
        val vThresh = strength.verticalEdgeThreshold
        val hints = ArrayList<TouchCharHint>(2)

        // Horizontal neighbor (same row)
        if (adjX < hThresh && colIdx > 0) {
            val conf = ((hThresh - adjX) / hThresh).coerceIn(0.25f, 1.0f)
            hints.add(TouchCharHint(charIndex = charIndex, neighborChar = rows[rowIdx][colIdx - 1], confidence = conf))
        } else if (adjX > (1f - hThresh) && colIdx < rows[rowIdx].lastIndex) {
            val conf = ((adjX - (1f - hThresh)) / hThresh).coerceIn(0.25f, 1.0f)
            hints.add(TouchCharHint(charIndex = charIndex, neighborChar = rows[rowIdx][colIdx + 1], confidence = conf))
        }

        // Vertical neighbor (adjacent row respecting stagger)
        val keyCenterX = ROW_X_OFFSET[rowIdx] + colIdx + adjX
        if (adjY < vThresh && rowIdx > 0) {
            val targetRow = rows[rowIdx - 1]
            val targetCol = (keyCenterX - ROW_X_OFFSET[rowIdx - 1]).toInt()
            if (targetCol in targetRow.indices) {
                val conf = ((vThresh - adjY) / vThresh).coerceIn(0.20f, 0.85f)
                hints.add(TouchCharHint(charIndex = charIndex, neighborChar = targetRow[targetCol], confidence = conf))
            }
        } else if (adjY > (1f - vThresh) && rowIdx < rows.lastIndex) {
            val targetRow = rows[rowIdx + 1]
            val targetCol = (keyCenterX - ROW_X_OFFSET[rowIdx + 1]).toInt()
            if (targetCol in targetRow.indices) {
                val conf = ((adjY - (1f - vThresh)) / vThresh).coerceIn(0.20f, 0.85f)
                hints.add(TouchCharHint(charIndex = charIndex, neighborChar = targetRow[targetCol], confidence = conf))
            }
        }

        return hints
    }

    /**
     * Computes a bounded ranking bonus when [candidateFolded] matches one or more boundary-tap hints
     * at the corresponding character positions.
     */
    fun computeCandidateBonus(
        candidateFolded: String,
        hints: List<TouchCharHint>,
        strength: TouchCorrectionStrength = TouchCorrectionStrength.MEDIUM
    ): Int {
        if (hints.isEmpty() || candidateFolded.isEmpty()) return 0
        var bonus = 0
        for (hint in hints) {
            if (hint.charIndex in candidateFolded.indices) {
                val foldedNeighbor = OfflineBilingualPredictionEngine.foldForMatch(hint.neighborChar.toString())
                if (foldedNeighbor.length == 1 && candidateFolded[hint.charIndex] == foldedNeighbor[0]) {
                    bonus += (strength.baseBonus * hint.confidence).toInt().coerceAtLeast(35)
                }
            }
        }
        return bonus.coerceAtMost(strength.maxTotalBonus)
    }

    /**
     * Returns true iff [a] and [b] are geometrically adjacent keys on the Spanish/English QWERTY grid.
     */
    fun areGeometricallyAdjacent(a: Char, b: Char): Boolean {
        val la = a.lowercaseChar()
        val lb = b.lowercaseChar()
        if (la == lb) return false
        var ra = -1; var ca = -1; var rb = -1; var cb = -1
        for (r in SPANISH_ROWS.indices) {
            val ia = SPANISH_ROWS[r].indexOf(la)
            if (ia >= 0) { ra = r; ca = ia }
            val ib = SPANISH_ROWS[r].indexOf(lb)
            if (ib >= 0) { rb = r; cb = ib }
        }
        if (ra < 0 || rb < 0) return false
        if (abs(ra - rb) > 1) return false
        val xa = ROW_X_OFFSET[ra] + ca
        val xb = ROW_X_OFFSET[rb] + cb
        return abs(xa - xb) <= 1.5f
    }
}
