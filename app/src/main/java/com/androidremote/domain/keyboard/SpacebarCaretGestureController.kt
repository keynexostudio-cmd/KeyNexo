package com.androidremote.domain.keyboard

import kotlin.math.abs

/**
 * Sensitivity presets for Gboard-style horizontal spacebar caret navigation (Phases D.4.6.2 & D.4.6.3).
 * Controls both drag sensitivity and continuous edge-hold repeat speed curve.
 * Default is [MEDIUM]: comfortable for one-handed use and limited finger mobility.
 */
enum class SpacebarCaretSensitivity(
    val prefValue: String,
    val stepDp: Float,
    val activationThresholdDp: Float,
    val edgeZoneFraction: Float,
    val minStepsPerSec: Float,
    val maxStepsPerSec: Float
) {
    LOW(
        prefValue = "LOW",
        stepDp = 18f,
        activationThresholdDp = 16f,
        edgeZoneFraction = 0.28f,
        minStepsPerSec = 3.0f,
        maxStepsPerSec = 9.0f
    ),
    MEDIUM(
        prefValue = "MEDIUM",
        stepDp = 12f,
        activationThresholdDp = 12f,
        edgeZoneFraction = 0.30f,
        minStepsPerSec = 4.0f,
        maxStepsPerSec = 14.0f
    ),
    HIGH(
        prefValue = "HIGH",
        stepDp = 8f,
        activationThresholdDp = 10f,
        edgeZoneFraction = 0.32f,
        minStepsPerSec = 5.5f,
        maxStepsPerSec = 19.0f
    );

    companion object {
        val DEFAULT: SpacebarCaretSensitivity = MEDIUM

        fun fromPrefValue(raw: String?): SpacebarCaretSensitivity =
            entries.firstOrNull { it.prefValue == raw } ?: DEFAULT
    }
}

data class SpacebarCaretConfig(
    val enabled: Boolean = DEFAULT_ENABLED,
    val sensitivity: SpacebarCaretSensitivity = SpacebarCaretSensitivity.DEFAULT
) {
    companion object {
        const val DEFAULT_ENABLED: Boolean = true
    }
}

data class SpacebarCaretStepResult(
    val isNavigating: Boolean,
    val enteredNavigationNow: Boolean,
    /** Negative = LEFT steps, Positive = RIGHT steps, 0 = no step yet. */
    val steps: Int
)

/**
 * Pure-Kotlin deterministic gesture controller for Gboard-style horizontal spacebar
 * text-caret navigation with continuous edge-hold repeat (Phases D.4.6.2 & D.4.6.3).
 *
 * Guarantees:
 * - Short taps (below [SpacebarCaretSensitivity.activationThresholdDp]) emit exactly 1 Space.
 * - Never activates edge-hold from a stationary normal Space tap without deliberate drag first.
 * - Crossing the horizontal threshold enters caret-navigation mode and suppresses Space.
 * - Mode 1 (Drag): accumulates fractional horizontal movement cleanly (`±MAX_STEPS_PER_EVENT`).
 * - Mode 2 (Edge-Hold): when finger stays in left/right edge zone after entering navigation,
 *   accumulates elapsed-time fractional steps at a bounded progressive speed depending on
 *   distance toward the edge; stops immediately when moving back to center, reversing, or releasing.
 * - Never synthesizes Space or text at boundaries.
 */
class SpacebarCaretGestureController {
    private var isNavigating: Boolean = false
    private var totalDragDp: Float = 0f
    private var residualDp: Float = 0f

    // Edge-hold state (only active after deliberate drag enters navigation mode)
    private var currentXNormalized: Float = 0.5f
    private var lastEdgeDirection: Int = 0 // -1 = left, 0 = center, +1 = right
    private var edgeResidualSteps: Float = 0f
    @Volatile
    private var currentGeneration: Long = 0L

    val navigating: Boolean get() = isNavigating
    val activeEdgeDirection: Int get() = if (isNavigating) lastEdgeDirection else 0
    val gestureGeneration: Long get() = currentGeneration

    fun onTouchDown(initialXNormalized: Float = 0.5f) {
        currentGeneration++
        isNavigating = false
        totalDragDp = 0f
        residualDp = 0f
        currentXNormalized = if (initialXNormalized.isFinite()) initialXNormalized.coerceIn(0f, 1f) else 0.5f
        lastEdgeDirection = 0
        edgeResidualSteps = 0f
    }

    fun onHorizontalDrag(
        deltaDp: Float,
        config: SpacebarCaretConfig,
        xNormalized: Float = currentXNormalized
    ): SpacebarCaretStepResult {
        if (xNormalized.isFinite()) {
            currentXNormalized = xNormalized.coerceIn(0f, 1f)
        }
        if (!config.enabled || !deltaDp.isFinite() || deltaDp == 0f) {
            return SpacebarCaretStepResult(
                isNavigating = isNavigating,
                enteredNavigationNow = false,
                steps = 0
            )
        }

        var enteredNow = false
        if (!isNavigating) {
            totalDragDp += deltaDp
            val threshold = config.sensitivity.activationThresholdDp
            if (abs(totalDragDp) < threshold) {
                return SpacebarCaretStepResult(
                    isNavigating = false,
                    enteredNavigationNow = false,
                    steps = 0
                )
            }
            isNavigating = true
            enteredNow = true
            val sign = if (totalDragDp > 0f) 1f else -1f
            residualDp = totalDragDp - sign * threshold
        } else {
            if ((deltaDp > 0f && residualDp < 0f) || (deltaDp < 0f && residualDp > 0f)) {
                residualDp = 0f
            }
            residualDp += deltaDp
        }

        // Update edge direction immediately so reversing clears opposite-sign edge residual
        updateEdgeDirection(config.sensitivity)

        val stepDp = config.sensitivity.stepDp
        val rawSteps = (residualDp / stepDp).toInt()
        val boundedSteps = rawSteps.coerceIn(-MAX_STEPS_PER_EVENT, MAX_STEPS_PER_EVENT)
        if (boundedSteps != 0) {
            residualDp -= boundedSteps * stepDp
        }

        return SpacebarCaretStepResult(
            isNavigating = true,
            enteredNavigationNow = enteredNow,
            steps = boundedSteps
        )
    }

    /**
     * Computes progressive signed repeat speed (steps/second) strictly from finger position
     * inside the Space key:
     * - Center zone -> `0f`
     * - Left edge zone -> negative speed (`-minStepsPerSec .. -maxStepsPerSec`)
     * - Right edge zone -> positive speed (`+minStepsPerSec .. +maxStepsPerSec`)
     */
    fun computeEdgeSpeedStepsPerSec(
        xNormalized: Float = currentXNormalized,
        sensitivity: SpacebarCaretSensitivity
    ): Float {
        if (!isNavigating || !xNormalized.isFinite()) return 0f
        val x = xNormalized.coerceIn(0f, 1f)
        val zone = sensitivity.edgeZoneFraction.coerceIn(0.10f, 0.45f)
        val (dir, depth) = when {
            x <= zone -> -1 to ((zone - x) / zone).coerceIn(0f, 1f)
            x >= 1f - zone -> +1 to ((x - (1f - zone)) / zone).coerceIn(0f, 1f)
            else -> return 0f
        }
        // Smooth progressive ramp: gentle near entry, faster near extreme edge, strictly bounded
        val shaped = 0.35f * depth + 0.65f * depth * depth
        val mag = (sensitivity.minStepsPerSec + (sensitivity.maxStepsPerSec - sensitivity.minStepsPerSec) * shaped)
            .coerceAtMost(MAX_SAFE_STEPS_PER_SEC)
        return dir * mag
    }

    /**
     * Advances continuous edge-hold navigation by [elapsedMs] using elapsed-time fractional
     * accumulation. Returns bounded signed steps (`-MAX_EDGE_STEPS_PER_TICK .. +MAX_EDGE_STEPS_PER_TICK`).
     * Never emits steps if not in navigation mode, if disabled, or if finger is in the center zone.
     */
    fun onEdgeHoldTick(
        elapsedMs: Long,
        config: SpacebarCaretConfig,
        xNormalized: Float = currentXNormalized,
        expectedGeneration: Long = currentGeneration
    ): Int {
        if (expectedGeneration != currentGeneration || !config.enabled || !isNavigating || elapsedMs <= 0L) {
            edgeResidualSteps = 0f
            return 0
        }
        if (xNormalized.isFinite()) {
            currentXNormalized = xNormalized.coerceIn(0f, 1f)
        }
        updateEdgeDirection(config.sensitivity)
        if (lastEdgeDirection == 0) {
            edgeResidualSteps = 0f
            return 0
        }

        val speed = computeEdgeSpeedStepsPerSec(currentXNormalized, config.sensitivity)
        if (speed == 0f) {
            edgeResidualSteps = 0f
            return 0
        }

        val clampedDtSec = elapsedMs.coerceIn(1L, MAX_TICK_ELAPSED_MS) / 1000f
        edgeResidualSteps += speed * clampedDtSec
        val wholeSteps = edgeResidualSteps.toInt().coerceIn(-MAX_EDGE_STEPS_PER_TICK, MAX_EDGE_STEPS_PER_TICK)
        if (wholeSteps != 0) {
            edgeResidualSteps -= wholeSteps
        }
        return wholeSteps
    }

    /**
     * Completes or cancels the touch gesture.
     * Returns `true` ONLY when a normal Space tap should be emitted.
     */
    fun onTouchEnd(wasCancelled: Boolean): Boolean {
        currentGeneration++
        val shouldEmitSpace = !wasCancelled && !isNavigating
        isNavigating = false
        totalDragDp = 0f
        residualDp = 0f
        lastEdgeDirection = 0
        edgeResidualSteps = 0f
        return shouldEmitSpace
    }

    private fun updateEdgeDirection(sensitivity: SpacebarCaretSensitivity) {
        val zone = sensitivity.edgeZoneFraction.coerceIn(0.10f, 0.45f)
        val newDir = when {
            currentXNormalized <= zone -> -1
            currentXNormalized >= 1f - zone -> +1
            else -> 0
        }
        if (newDir != lastEdgeDirection) {
            lastEdgeDirection = newDir
            edgeResidualSteps = 0f
        }
    }

    companion object {
        const val MAX_STEPS_PER_EVENT: Int = 4
        const val MAX_EDGE_STEPS_PER_TICK: Int = 2
        const val MAX_SAFE_STEPS_PER_SEC: Float = 20f
        const val MAX_TICK_ELAPSED_MS: Long = 120L
        const val EDGE_TICK_INTERVAL_MS: Long = 25L
    }
}
