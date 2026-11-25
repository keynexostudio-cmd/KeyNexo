package com.androidremote.domain.input

import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.PointerMovementConfig
import kotlin.math.hypot

/**
 * Pure-Kotlin deterministic state machine for AndroidRemote's dual trackpad persistent-drag
 * activation modes (Phase D.2.6.4):
 * - Mode A (DOUBLE_TAP_HOLD): original validated deferred-click window (150–600 ms, default 380 ms)
 *   + 260 ms second-touch hold for persistent drag.
 * - Mode B (SINGLE_TOUCH_HOLD): immediate single-tap click (0 ms intentional delay on ACTION_UP),
 *   immediate native double-click, and stationary single-touch hold (250–1500 ms, default 380 ms)
 *   for persistent drag, with safe intermediate-duration tap classification and post-click
 *   Windows double-click collision protection.
 */
class TrackpadTapGestureController {

    sealed interface DownPlan {
        data class StartDoubleTapPending(
            val generation: Long,
            val holdActivationDelayMs: Long
        ) : DownPlan

        data class StartSingleTouchHold(
            val generation: Long,
            val holdActivationDelayMs: Long
        ) : DownPlan

        data class FlushPendingSingleClick(
            val nextHoldPlan: StartSingleTouchHold? = null
        ) : DownPlan

        data object None : DownPlan
    }

    sealed interface UpAction {
        data object None : UpAction
        data object ImmediateSingleClick : UpAction
        data object ImmediateDoubleClick : UpAction
        data class ScheduleDeferredSingleClick(
            val generation: Long,
            val delayMs: Long
        ) : UpAction
    }

    var generation: Long = 0L
        private set

    var lastNormalTapUpMs: Long = 0L
        private set

    var lastNormalTapX: Float = 0f
        private set

    var lastNormalTapY: Float = 0f
        private set

    var hasLastNormalTap: Boolean = false
        private set

    var hasPendingDeferredClick: Boolean = false
        private set

    // Tracks last immediate single click in Mode B to guard against unintended Windows WM_LBUTTONDBLCLK
    // when a user performs a click and immediately starts a stationary hold at the exact same spot.
    var lastImmediateClickUpMs: Long = 0L
        private set

    var lastImmediateClickX: Float = 0f
        private set

    var lastImmediateClickY: Float = 0f
        private set

    fun onNormalTouchDown(
        downTimeMs: Long,
        downX: Float,
        downY: Float,
        canDetectNormalTap: Boolean,
        mode: PersistentDragActivationMode,
        doubleTapProtectionIntervalMs: Long,
        singleTouchHoldActivationMs: Long,
        doubleTapMaxDistancePx: Float
    ): Pair<Boolean, DownPlan> {
        if (!canDetectNormalTap) {
            return false to DownPlan.None
        }

        if (mode == PersistentDragActivationMode.SINGLE_TOUCH_HOLD) {
            val hadStaleDeferred = hasPendingDeferredClick
            if (hadStaleDeferred) {
                hasPendingDeferredClick = false
                clearLastTap()
            }
            generation++
            val baseHoldMs = clampSingleTouchHoldMs(singleTouchHoldActivationMs)
            // Post-click double-click collision guard:
            // If an immediate click just completed at the same spot within Windows' default 500 ms
            // double-click window, ensure the hold-drag BTN|L|D fires at least 520 ms after that click
            // so Windows does not misclassify the drag DOWN as WM_LBUTTONDBLCLK.
            val effectiveHoldMs = computeSafeSingleTouchHoldDelayMs(
                downTimeMs = downTimeMs,
                downX = downX,
                downY = downY,
                configuredHoldMs = baseHoldMs,
                doubleTapMaxDistancePx = doubleTapMaxDistancePx
            )
            val holdPlan = DownPlan.StartSingleTouchHold(
                generation = generation,
                holdActivationDelayMs = effectiveHoldMs
            )
            return if (hadStaleDeferred) {
                false to DownPlan.FlushPendingSingleClick(nextHoldPlan = holdPlan)
            } else {
                false to holdPlan
            }
        }

        // Mode A: DOUBLE_TAP_HOLD
        val clampedWindow = clampDoubleTapProtectionMs(doubleTapProtectionIntervalMs)
        val isSecondTouchForDragPending = hasLastNormalTap &&
            lastNormalTapUpMs > 0L &&
            (downTimeMs - lastNormalTapUpMs) in 1L..clampedWindow &&
            hypot(downX - lastNormalTapX, downY - lastNormalTapY) <= doubleTapMaxDistancePx

        if (isSecondTouchForDragPending) {
            generation++
            hasPendingDeferredClick = false
            return true to DownPlan.StartDoubleTapPending(
                generation = generation,
                holdActivationDelayMs = DOUBLE_TAP_SECOND_HOLD_ACTIVATION_MS
            )
        }

        if (hasPendingDeferredClick) {
            generation++
            hasPendingDeferredClick = false
            clearLastTap()
            return false to DownPlan.FlushPendingSingleClick(nextHoldPlan = null)
        }

        return false to DownPlan.None
    }

    fun isGenerationActive(expectedGeneration: Long): Boolean = expectedGeneration == generation

    fun onDragLockedActivated() {
        generation++
        hasPendingDeferredClick = false
        clearLastTap()
        lastImmediateClickUpMs = 0L
    }

    fun onNormalTouchUp(
        upTimeMs: Long,
        downX: Float,
        downY: Float,
        touchDurationMs: Long,
        canDetectNormalTap: Boolean,
        hadMultiplePointers: Boolean,
        hasMovedBeyondNormalTapSlop: Boolean,
        isSecondTouchForDragPending: Boolean,
        mode: PersistentDragActivationMode,
        doubleTapProtectionIntervalMs: Long,
        singleTouchHoldActivationMs: Long,
        maxNormalTapMs: Long = DEFAULT_MAX_NORMAL_TAP_MS
    ): UpAction {
        if (!canDetectNormalTap || hadMultiplePointers || hasMovedBeyondNormalTapSlop) {
            clearLastTap()
            return UpAction.None
        }

        if (mode == PersistentDragActivationMode.SINGLE_TOUCH_HOLD) {
            val holdThreshold = clampSingleTouchHoldMs(singleTouchHoldActivationMs)
            // Intermediate-duration classification policy (Phase D.2.6.4):
            // - 0..200 ms: standard quick tap -> ImmediateSingleClick (0 ms delay).
            // - 201..min(holdThreshold - 1, 350 ms): gentle tap lifted before hold triggers ->
            //   still classified as ImmediateSingleClick so no frustrating dead zone exists.
            // - > 350 ms up to holdThreshold - 1 (when user configures hold > 350 ms):
            //   safe hold-cancellation zone (no click, no drag).
            val effectiveTapMaxMs = minOf(holdThreshold - 1L, INTERMEDIATE_GENTLE_TAP_MAX_MS)
                .coerceAtLeast(maxNormalTapMs)
            if (touchDurationMs in 0L..effectiveTapMaxMs) {
                clearLastTap()
                hasPendingDeferredClick = false
                lastImmediateClickUpMs = upTimeMs
                lastImmediateClickX = downX
                lastImmediateClickY = downY
                return UpAction.ImmediateSingleClick
            }
            clearLastTap()
            return UpAction.None
        }

        // Mode A: DOUBLE_TAP_HOLD
        if (touchDurationMs > maxNormalTapMs) {
            clearLastTap()
            return UpAction.None
        }

        if (isSecondTouchForDragPending) {
            clearLastTap()
            hasPendingDeferredClick = false
            generation++
            return UpAction.ImmediateDoubleClick
        }

        val clampedDelay = clampDoubleTapProtectionMs(doubleTapProtectionIntervalMs)
        lastNormalTapUpMs = upTimeMs
        lastNormalTapX = downX
        lastNormalTapY = downY
        hasLastNormalTap = true
        generation++
        hasPendingDeferredClick = true
        return UpAction.ScheduleDeferredSingleClick(generation = generation, delayMs = clampedDelay)
    }

    fun tryConsumeDeferredClick(expectedGeneration: Long): Boolean {
        if (!hasPendingDeferredClick || expectedGeneration != generation) {
            return false
        }
        hasPendingDeferredClick = false
        clearLastTap()
        return true
    }

    fun invalidatePending() {
        generation++
        hasPendingDeferredClick = false
        clearLastTap()
        lastImmediateClickUpMs = 0L
    }

    private fun computeSafeSingleTouchHoldDelayMs(
        downTimeMs: Long,
        downX: Float,
        downY: Float,
        configuredHoldMs: Long,
        doubleTapMaxDistancePx: Float
    ): Long {
        if (lastImmediateClickUpMs <= 0L) return configuredHoldMs
        val sinceLastClick = downTimeMs - lastImmediateClickUpMs
        if (sinceLastClick !in 0L..WINDOWS_DEFAULT_DOUBLE_CLICK_GUARD_MS) return configuredHoldMs
        val nearPriorClick = hypot(downX - lastImmediateClickX, downY - lastImmediateClickY) <= doubleTapMaxDistancePx
        if (!nearPriorClick) return configuredHoldMs
        val minHoldToAvoidDblClk = (WINDOWS_DEFAULT_DOUBLE_CLICK_GUARD_MS - sinceLastClick).coerceAtLeast(0L)
        return maxOf(configuredHoldMs, minHoldToAvoidDblClk)
    }

    private fun clearLastTap() {
        lastNormalTapUpMs = 0L
        lastNormalTapX = 0f
        lastNormalTapY = 0f
        hasLastNormalTap = false
    }

    companion object {
        const val DEFAULT_MAX_NORMAL_TAP_MS = 200L
        const val INTERMEDIATE_GENTLE_TAP_MAX_MS = 350L
        const val DOUBLE_TAP_SECOND_HOLD_ACTIVATION_MS = 260L
        const val WINDOWS_DEFAULT_DOUBLE_CLICK_GUARD_MS = 520L

        fun clampDoubleTapProtectionMs(rawMs: Long): Long {
            val clamped = rawMs.toFloat()
                .coerceIn(PointerMovementConfig.DOUBLE_TAP_PROTECTION_INTERVAL_MS_RANGE)
                .toLong()
            val step = PointerMovementConfig.DOUBLE_TAP_PROTECTION_INTERVAL_STEP_MS
            return ((clamped + step / 2L) / step) * step
        }

        fun clampSingleTouchHoldMs(rawMs: Long): Long {
            val clamped = rawMs.toFloat()
                .coerceIn(PointerMovementConfig.SINGLE_TOUCH_HOLD_ACTIVATION_MS_RANGE)
                .toLong()
            val step = PointerMovementConfig.SINGLE_TOUCH_HOLD_ACTIVATION_STEP_MS
            return ((clamped + step / 2L) / step) * step
        }

        /**
         * Backward-compatible migration:
         * - Explicit preference stored -> honor it.
         * - Existing installation updating -> preserve original DOUBLE_TAP_HOLD.
         * - New installation -> default to low-latency SINGLE_TOUCH_HOLD.
         */
        fun resolveActivationMode(
            hasExplicitPref: Boolean,
            storedPrefValue: String?,
            isExistingInstallation: Boolean
        ): PersistentDragActivationMode = when {
            hasExplicitPref -> PersistentDragActivationMode.fromPrefValue(storedPrefValue)
            isExistingInstallation -> PointerMovementConfig.LEGACY_DRAG_ACTIVATION_MODE
            else -> PointerMovementConfig.DEFAULT_DRAG_ACTIVATION_MODE
        }
    }
}
