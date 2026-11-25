package com.androidremote.domain.input

import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.PointerMovementConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadTapGestureControllerTest {

    @Test
    fun modeB_immediateSingleClick_zeroIntentionalDelay() {
        val c = TrackpadTapGestureController()
        val (isSecond, downPlan) = c.onNormalTouchDown(
            downTimeMs = 1000L, downX = 100f, downY = 100f,
            canDetectNormalTap = true,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L,
            singleTouchHoldActivationMs = 380L,
            doubleTapMaxDistancePx = 96f
        )
        assertFalse(isSecond)
        assertTrue(downPlan is TrackpadTapGestureController.DownPlan.StartSingleTouchHold)
        assertEquals(380L, (downPlan as TrackpadTapGestureController.DownPlan.StartSingleTouchHold).holdActivationDelayMs)

        val up = c.onNormalTouchUp(
            upTimeMs = 1075L, downX = 100f, downY = 100f,
            touchDurationMs = 75L, canDetectNormalTap = true,
            hadMultiplePointers = false, hasMovedBeyondNormalTapSlop = false,
            isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L,
            singleTouchHoldActivationMs = 380L
        )
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateSingleClick, up)
        assertFalse(c.hasPendingDeferredClick)
    }

    @Test
    fun modeB_twoConsecutiveTaps_dispatchTwoImmediateOrderedClicks() {
        val c = TrackpadTapGestureController()
        val up1 = c.onNormalTouchUp(
            upTimeMs = 2000L, downX = 100f, downY = 100f, touchDurationMs = 60L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L, singleTouchHoldActivationMs = 380L
        )
        val up2 = c.onNormalTouchUp(
            upTimeMs = 2160L, downX = 101f, downY = 101f, touchDurationMs = 60L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L, singleTouchHoldActivationMs = 380L
        )
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateSingleClick, up1)
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateSingleClick, up2)
    }

    @Test
    fun modeB_intermediateDurationTouchPolicy_gentleTapClicks_longCancelDoesNotClick() {
        val c = TrackpadTapGestureController()
        // 280 ms stationary touch when hold threshold is 600 ms -> gentle tap still clicks (no dead zone)
        val gentleTap = c.onNormalTouchUp(
            upTimeMs = 3280L, downX = 50f, downY = 50f, touchDurationMs = 280L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L, singleTouchHoldActivationMs = 600L
        )
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateSingleClick, gentleTap)

        // 480 ms stationary touch when hold threshold is 600 ms -> safe hold-cancellation (no accidental click)
        val canceledHold = c.onNormalTouchUp(
            upTimeMs = 4480L, downX = 50f, downY = 50f, touchDurationMs = 480L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L, singleTouchHoldActivationMs = 600L
        )
        assertEquals(TrackpadTapGestureController.UpAction.None, canceledHold)
    }

    @Test
    fun modeB_completedClickFollowedBySustainedTouch_guardsAgainstAccidentalWindowsDoubleClick() {
        val c = TrackpadTapGestureController()
        // Tap 1 completes at t=5000 ms
        val up1 = c.onNormalTouchUp(
            upTimeMs = 5000L, downX = 120f, downY = 120f, touchDurationMs = 60L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L, singleTouchHoldActivationMs = 250L
        )
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateSingleClick, up1)

        // Sustained touch starts 100 ms later at the exact same spot with configured hold=250 ms:
        // Effective hold delay is extended to 420 ms so BTN|L|D fires at t=5520 ms (>500 ms after Tap 1).
        val (_, downPlan) = c.onNormalTouchDown(
            downTimeMs = 5100L, downX = 122f, downY = 121f,
            canDetectNormalTap = true,
            mode = PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            doubleTapProtectionIntervalMs = 380L,
            singleTouchHoldActivationMs = 250L,
            doubleTapMaxDistancePx = 96f
        )
        val holdPlan = downPlan as TrackpadTapGestureController.DownPlan.StartSingleTouchHold
        assertEquals(420L, holdPlan.holdActivationDelayMs)
        assertTrue(5100L + holdPlan.holdActivationDelayMs - 5000L >= 520L)
    }

    @Test
    fun modeA_doubleTapAndHold_preservesOriginalDeferredWindowAnd260msSecondHold() {
        val c = TrackpadTapGestureController()
        val up1 = c.onNormalTouchUp(
            upTimeMs = 6000L, downX = 100f, downY = 100f, touchDurationMs = 60L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = false,
            mode = PersistentDragActivationMode.DOUBLE_TAP_HOLD,
            doubleTapProtectionIntervalMs = 300L, singleTouchHoldActivationMs = 380L
        ) as TrackpadTapGestureController.UpAction.ScheduleDeferredSingleClick
        assertEquals(300L, up1.delayMs)

        val (isSecond, down2) = c.onNormalTouchDown(
            downTimeMs = 6200L, downX = 105f, downY = 102f,
            canDetectNormalTap = true,
            mode = PersistentDragActivationMode.DOUBLE_TAP_HOLD,
            doubleTapProtectionIntervalMs = 300L,
            singleTouchHoldActivationMs = 380L,
            doubleTapMaxDistancePx = 96f
        )
        assertTrue(isSecond)
        val pending = down2 as TrackpadTapGestureController.DownPlan.StartDoubleTapPending
        assertEquals(260L, pending.holdActivationDelayMs)
        assertFalse(c.tryConsumeDeferredClick(up1.generation))

        // Quick lift on second touch -> ImmediateDoubleClick (2 BTN|L|C)
        val up2 = c.onNormalTouchUp(
            upTimeMs = 6260L, downX = 105f, downY = 102f, touchDurationMs = 60L,
            canDetectNormalTap = true, hadMultiplePointers = false,
            hasMovedBeyondNormalTapSlop = false, isSecondTouchForDragPending = true,
            mode = PersistentDragActivationMode.DOUBLE_TAP_HOLD,
            doubleTapProtectionIntervalMs = 300L, singleTouchHoldActivationMs = 380L
        )
        assertEquals(TrackpadTapGestureController.UpAction.ImmediateDoubleClick, up2)
    }

    @Test
    fun movementOrMultiTouchOrDisconnect_cancelPendingAndPreventStaleReplay() {
        val c = TrackpadTapGestureController()
        // Movement beyond slop -> None
        assertEquals(
            TrackpadTapGestureController.UpAction.None,
            c.onNormalTouchUp(
                7000L, 10f, 10f, 60L, true, false, true, false,
                PersistentDragActivationMode.SINGLE_TOUCH_HOLD, 380L, 380L
            )
        )
        // Multi-touch -> None
        assertEquals(
            TrackpadTapGestureController.UpAction.None,
            c.onNormalTouchUp(
                7100L, 10f, 10f, 60L, true, true, false, false,
                PersistentDragActivationMode.SINGLE_TOUCH_HOLD, 380L, 380L
            )
        )
        // Disconnect/invalidate during pending deferred click -> never replays
        val sched = c.onNormalTouchUp(
            7200L, 10f, 10f, 60L, true, false, false, false,
            PersistentDragActivationMode.DOUBLE_TAP_HOLD, 380L, 380L
        ) as TrackpadTapGestureController.UpAction.ScheduleDeferredSingleClick
        c.invalidatePending()
        assertFalse(c.tryConsumeDeferredClick(sched.generation))
        assertFalse(c.isGenerationActive(sched.generation))
    }

    @Test
    fun clampingAndBackwardCompatibleMigration_verified() {
        assertEquals(150L, TrackpadTapGestureController.clampDoubleTapProtectionMs(80L))
        assertEquals(600L, TrackpadTapGestureController.clampDoubleTapProtectionMs(900L))
        assertEquals(380L, TrackpadTapGestureController.clampDoubleTapProtectionMs(380L))

        assertEquals(250L, TrackpadTapGestureController.clampSingleTouchHoldMs(100L))
        assertEquals(1500L, TrackpadTapGestureController.clampSingleTouchHoldMs(2500L))
        assertEquals(380L, TrackpadTapGestureController.clampSingleTouchHoldMs(380L))

        // Existing installation preserves legacy DOUBLE_TAP_HOLD
        assertEquals(
            PersistentDragActivationMode.DOUBLE_TAP_HOLD,
            TrackpadTapGestureController.resolveActivationMode(
                hasExplicitPref = false, storedPrefValue = null, isExistingInstallation = true
            )
        )
        // New installation defaults to low-latency SINGLE_TOUCH_HOLD
        assertEquals(
            PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            TrackpadTapGestureController.resolveActivationMode(
                hasExplicitPref = false, storedPrefValue = null, isExistingInstallation = false
            )
        )
        // Explicit preference is always respected
        assertEquals(
            PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
            TrackpadTapGestureController.resolveActivationMode(
                hasExplicitPref = true, storedPrefValue = "SINGLE_TOUCH_HOLD", isExistingInstallation = true
            )
        )
        assertEquals(380L, PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS)
        assertEquals(380L, PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS)
    }
}
