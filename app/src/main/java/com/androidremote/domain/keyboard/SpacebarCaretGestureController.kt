package com.androidremote.domain.keyboard

import kotlin.math.abs

/**
 * Sensitivity presets for Gboard-style horizontal spacebar caret navigation (Phase D.4.6.2).
 * Default is [MEDIUM]: comfortable for one-handed use and limited finger mobility without
 * interfering with normal Space taps.
 */
enum class SpacebarCaretSensitivity(
    val prefValue: String,
    val stepDp: Float,
    val activationThresholdDp: Float
) {
    LOW("LOW", stepDp = 18f, activationThresholdDp = 16f),
    MEDIUM("MEDIUM", stepDp = 12f, activationThresholdDp = 12f),
    HIGH("HIGH", stepDp = 8f, activationThresholdDp = 10f);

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
 * text-caret navigation (Phase D.4.6.2 Checkpoint D).
 *
 * Guarantees:
 * - Short taps (below [SpacebarCaretSensitivity.activationThresholdDp]) emit exactly 1 Space.
 * - Crossing the horizontal threshold enters caret-navigation mode and suppresses Space.
 * - Accumulates fractional horizontal movement cleanly without losing small displacements.
 * - Caps steps per event to `±MAX_STEPS_PER_EVENT` to prevent uncontrolled bursts.
 * - Stops immediately on finger up or cancel with zero trailing Space and zero held keys.
 */
class SpacebarCaretGestureController {
    private var isNavigating: Boolean = false
    private var totalDragDp: Float = 0f
    private var residualDp: Float = 0f

    val navigating: Boolean get() = isNavigating

    fun onTouchDown() {
        isNavigating = false
        totalDragDp = 0f
        residualDp = 0f
    }

    fun onHorizontalDrag(deltaDp: Float, config: SpacebarCaretConfig): SpacebarCaretStepResult {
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
            // Carry over excess past threshold so first step feels responsive
            val sign = if (totalDragDp > 0f) 1f else -1f
            residualDp = totalDragDp - sign * threshold
        } else {
            // Clear opposite-sign residual on crisp direction reversal
            if ((deltaDp > 0f && residualDp < 0f) || (deltaDp < 0f && residualDp > 0f)) {
                residualDp = 0f
            }
            residualDp += deltaDp
        }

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
     * Completes or cancels the touch gesture.
     * Returns `true` ONLY when a normal Space tap should be emitted.
     */
    fun onTouchEnd(wasCancelled: Boolean): Boolean {
        val shouldEmitSpace = !wasCancelled && !isNavigating
        isNavigating = false
        totalDragDp = 0f
        residualDp = 0f
        return shouldEmitSpace
    }

    companion object {
        const val MAX_STEPS_PER_EVENT: Int = 4
    }
}
