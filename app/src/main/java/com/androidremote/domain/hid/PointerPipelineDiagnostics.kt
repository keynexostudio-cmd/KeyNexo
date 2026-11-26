package com.androidremote.domain.hid

import java.util.Locale
import kotlin.math.abs

/**
 * Bounded ring buffer for aggregate percentile calculation (p50, p95, p99, avg, max).
 * Stores ONLY anonymous numeric durations — never coordinates, text or credentials.
 */
class BoundedMetricWindow(private val capacity: Int = 512) {
    private val values = DoubleArray(capacity)
    private var cursor = 0
    private var count = 0
    private var totalRecorded = 0L
    private var maxObserved = 0.0

    fun record(value: Double) {
        if (value.isNaN() || value.isInfinite() || value < 0.0) return
        values[cursor] = value
        cursor = (cursor + 1) % capacity
        if (count < capacity) count++
        totalRecorded++
        if (value > maxObserved) maxObserved = value
    }

    fun reset() {
        cursor = 0
        count = 0
        totalRecorded = 0L
        maxObserved = 0.0
    }

    fun snapshot(): MetricStatsSnapshot {
        if (count == 0) return MetricStatsSnapshot()
        val sorted = DoubleArray(count)
        for (i in 0 until count) sorted[i] = values[i]
        sorted.sort()
        val avg = sorted.sum() / count.toDouble()
        fun pct(p: Double): Double = sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)]
        return MetricStatsSnapshot(
            sampleCount = totalRecorded,
            windowCount = count,
            avg = avg,
            p50 = pct(0.50),
            p95 = pct(0.95),
            p99 = pct(0.99),
            max = maxObserved
        )
    }
}

data class MetricStatsSnapshot(
    val sampleCount: Long = 0L,
    val windowCount: Int = 0,
    val avg: Double = 0.0,
    val p50: Double = 0.0,
    val p95: Double = 0.0,
    val p99: Double = 0.0,
    val max: Double = 0.0
)

data class StageABSnapshot(
    val sessionDurationSec: Double = 0.0,
    val touchActiveIntervalsMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val touchIdleGaps: Long = 0L,
    val gestureCount: Long = 0L,
    val rawSamples: Long = 0L,
    val suppressedSamples: Long = 0L,
    val processingDurationMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val processedSumDx: Long = 0L,
    val processedSumDy: Long = 0L
) {
    val effectiveTouchHz: Double
        get() = if (touchActiveIntervalsMs.avg > 0.0) 1000.0 / touchActiveIntervalsMs.avg else 0.0

    fun formatCompact(): String = if (rawSamples == 0L) {
        "Stage A/B: sin muestras táctiles"
    } else {
        String.format(
            Locale.US,
            "Touch(active n=%d %.1fHz p50=%.1fms p95=%.1fms p99=%.1fms idle=%d gest=%d) | Proc(p50=%.2fms p95=%.2fms supp=%d/%d)",
            touchActiveIntervalsMs.sampleCount,
            effectiveTouchHz,
            touchActiveIntervalsMs.p50,
            touchActiveIntervalsMs.p95,
            touchActiveIntervalsMs.p99,
            touchIdleGaps,
            gestureCount,
            processingDurationMs.p50,
            processingDurationMs.p95,
            suppressedSamples,
            rawSamples
        )
    }
}

data class StageCDSnapshot(
    val sessionDurationSec: Double = 0.0,
    val activeMoveIntervalsMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val idlePauseCount: Long = 0L,
    val pendingAgeMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val submitDurationMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val pendingMovementStalls: Long = 0L,
    val mergedSamplesPerReportAvg: Double = 0.0,
    val maxMergedSamplesPerReport: Int = 0,
    val maxAccumulatedMagnitude: Int = 0,
    val inputSumDx: Long = 0L,
    val inputSumDy: Long = 0L,
    val submittedSumDx: Long = 0L,
    val submittedSumDy: Long = 0L,
    val moveReportsAccepted: Long = 0L,
    val moveReportsFailed: Long = 0L,
    val nonMoveReportsAccepted: Long = 0L
) {
    val effectiveActiveHz: Double
        get() = if (activeMoveIntervalsMs.avg > 0.0) 1000.0 / activeMoveIntervalsMs.avg else 0.0

    val movementConserved: Boolean
        get() = inputSumDx == submittedSumDx && inputSumDy == submittedSumDy

    fun formatCompact(transportLabel: String): String = if (moveReportsAccepted == 0L && moveReportsFailed == 0L) {
        "$transportLabel Stage C/D: sin reportes de movimiento"
    } else {
        String.format(
            Locale.US,
            "%s(active=%.1fHz n=%d p50=%.1fms p95=%.1fms p99=%.1fms max=%.1fms | idle=%d stalls=%d | age p50=%.1fms p95=%.1fms | submit p50=%.2fms p95=%.2fms | mergeAvg=%.2f max=%d | moveOK=%d nonMoveOK=%d fail=%d | cons=%s)",
            transportLabel,
            effectiveActiveHz,
            activeMoveIntervalsMs.sampleCount,
            activeMoveIntervalsMs.p50,
            activeMoveIntervalsMs.p95,
            activeMoveIntervalsMs.p99,
            activeMoveIntervalsMs.max,
            idlePauseCount,
            pendingMovementStalls,
            pendingAgeMs.p50,
            pendingAgeMs.p95,
            submitDurationMs.p50,
            submitDurationMs.p95,
            mergedSamplesPerReportAvg,
            maxMergedSamplesPerReport,
            moveReportsAccepted,
            nonMoveReportsAccepted,
            moveReportsFailed,
            if (movementConserved) "OK" else "DIFF(${submittedSumDx - inputSumDx},${submittedSumDy - inputSumDy})"
        )
    }
}

/**
 * Thread-safe Stage A (Touch) and Stage B (Pointer Processing) aggregate tracker.
 */
class TouchAndProcessorTelemetry(
    private val clockNs: () -> Long = { System.nanoTime() }
) {
    private val lock = Any()
    private var sessionStartNs = clockNs()
    private var lastTouchNs = 0L
    private val touchIntervalsMs = BoundedMetricWindow()
    private val procDurationsMs = BoundedMetricWindow()
    private var idleGaps = 0L
    private var gestureCount = 0L
    private var rawSamples = 0L
    private var suppressedSamples = 0L
    private var processedSumDx = 0L
    private var processedSumDy = 0L

    fun onGestureStart() = synchronized(lock) {
        gestureCount++
        lastTouchNs = 0L
    }

    fun recordTouchSample(procDurationNs: Long, outDx: Int?, outDy: Int?) = synchronized(lock) {
        val nowNs = clockNs()
        if (lastTouchNs > 0L) {
            val deltaMs = (nowNs - lastTouchNs) / 1_000_000.0
            if (deltaMs <= ACTIVE_MOTION_GAP_MS) {
                touchIntervalsMs.record(deltaMs)
            } else {
                idleGaps++
            }
        }
        lastTouchNs = nowNs
        rawSamples++
        procDurationsMs.record(procDurationNs / 1_000_000.0)
        if (outDx == null || outDy == null || (outDx == 0 && outDy == 0)) {
            suppressedSamples++
        } else {
            processedSumDx += outDx
            processedSumDy += outDy
        }
    }

    fun resetSession() = synchronized(lock) {
        sessionStartNs = clockNs()
        lastTouchNs = 0L
        touchIntervalsMs.reset()
        procDurationsMs.reset()
        idleGaps = 0L
        gestureCount = 0L
        rawSamples = 0L
        suppressedSamples = 0L
        processedSumDx = 0L
        processedSumDy = 0L
    }

    fun snapshot(): StageABSnapshot = synchronized(lock) {
        StageABSnapshot(
            sessionDurationSec = ((clockNs() - sessionStartNs).coerceAtLeast(0L)) / 1_000_000_000.0,
            touchActiveIntervalsMs = touchIntervalsMs.snapshot(),
            touchIdleGaps = idleGaps,
            gestureCount = gestureCount,
            rawSamples = rawSamples,
            suppressedSamples = suppressedSamples,
            processingDurationMs = procDurationsMs.snapshot(),
            processedSumDx = processedSumDx,
            processedSumDy = processedSumDy
        )
    }

    companion object {
        const val ACTIVE_MOTION_GAP_MS = 60.0
    }
}

/**
 * Thread-safe Stage C (Scheduling & Coalescing) and Stage D (Submission) aggregate tracker.
 * Strictly separates active continuous motion (<= 60 ms) from natural idle pauses (> 60 ms)
 * and measures pending-movement stalls (> 25 ms while valid movement is waiting).
 */
class TransportSubmissionTelemetry(
    private val clockNs: () -> Long = { System.nanoTime() }
) {
    private val lock = Any()
    private var sessionStartNs = clockNs()
    private var lastMoveSubmitStartNs = 0L

    private val activeMoveIntervalsMs = BoundedMetricWindow()
    private val pendingAgeMs = BoundedMetricWindow()
    private val submitDurationMs = BoundedMetricWindow()

    private var idlePauseCount = 0L
    private var pendingMovementStalls = 0L
    private var mergedSamplesTotal = 0L
    private var mergedBatchCount = 0L
    private var maxMergedSamples = 0
    private var maxAccumulatedMagnitude = 0

    private var inputSumDx = 0L
    private var inputSumDy = 0L
    private var submittedSumDx = 0L
    private var submittedSumDy = 0L

    private var moveReportsAccepted = 0L
    private var moveReportsFailed = 0L
    private var nonMoveReportsAccepted = 0L

    fun recordInputEnqueued(dx: Int, dy: Int) = synchronized(lock) {
        inputSumDx += dx
        inputSumDy += dy
    }

    fun recordMoveSubmission(
        submitStartNs: Long,
        submitEndNs: Long,
        firstPendingEventNs: Long,
        mergedSamples: Int,
        dx: Int,
        dy: Int,
        accepted: Boolean
    ) = synchronized(lock) {
        val execMs = ((submitEndNs - submitStartNs).coerceAtLeast(0L)) / 1_000_000.0
        submitDurationMs.record(execMs)

        if (firstPendingEventNs > 0L) {
            val ageMs = ((submitStartNs - firstPendingEventNs).coerceAtLeast(0L)) / 1_000_000.0
            pendingAgeMs.record(ageMs)
            if (ageMs > PENDING_STALL_THRESHOLD_MS) {
                pendingMovementStalls++
            }
        }

        if (lastMoveSubmitStartNs > 0L) {
            val startToStartMs = ((submitStartNs - lastMoveSubmitStartNs).coerceAtLeast(0L)) / 1_000_000.0
            if (startToStartMs <= ACTIVE_MOTION_GAP_MS) {
                activeMoveIntervalsMs.record(startToStartMs)
            } else {
                idlePauseCount++
            }
        }
        lastMoveSubmitStartNs = submitStartNs

        val merged = mergedSamples.coerceAtLeast(1)
        mergedSamplesTotal += merged
        mergedBatchCount++
        if (merged > maxMergedSamples) maxMergedSamples = merged

        val mag = maxOf(abs(dx), abs(dy))
        if (mag > maxAccumulatedMagnitude) maxAccumulatedMagnitude = mag

        if (accepted) {
            moveReportsAccepted++
            submittedSumDx += dx
            submittedSumDy += dy
        } else {
            moveReportsFailed++
        }
    }

    fun recordNonMoveSubmission(accepted: Boolean) = synchronized(lock) {
        if (accepted) nonMoveReportsAccepted++
    }

    fun resetSession() = synchronized(lock) {
        sessionStartNs = clockNs()
        lastMoveSubmitStartNs = 0L
        activeMoveIntervalsMs.reset()
        pendingAgeMs.reset()
        submitDurationMs.reset()
        idlePauseCount = 0L
        pendingMovementStalls = 0L
        mergedSamplesTotal = 0L
        mergedBatchCount = 0L
        maxMergedSamples = 0
        maxAccumulatedMagnitude = 0
        inputSumDx = 0L
        inputSumDy = 0L
        submittedSumDx = 0L
        submittedSumDy = 0L
        moveReportsAccepted = 0L
        moveReportsFailed = 0L
        nonMoveReportsAccepted = 0L
    }

    fun snapshot(): StageCDSnapshot = synchronized(lock) {
        StageCDSnapshot(
            sessionDurationSec = ((clockNs() - sessionStartNs).coerceAtLeast(0L)) / 1_000_000_000.0,
            activeMoveIntervalsMs = activeMoveIntervalsMs.snapshot(),
            idlePauseCount = idlePauseCount,
            pendingAgeMs = pendingAgeMs.snapshot(),
            submitDurationMs = submitDurationMs.snapshot(),
            pendingMovementStalls = pendingMovementStalls,
            mergedSamplesPerReportAvg = if (mergedBatchCount > 0L) mergedSamplesTotal.toDouble() / mergedBatchCount else 0.0,
            maxMergedSamplesPerReport = maxMergedSamples,
            maxAccumulatedMagnitude = maxAccumulatedMagnitude,
            inputSumDx = inputSumDx,
            inputSumDy = inputSumDy,
            submittedSumDx = submittedSumDx,
            submittedSumDy = submittedSumDy,
            moveReportsAccepted = moveReportsAccepted,
            moveReportsFailed = moveReportsFailed,
            nonMoveReportsAccepted = nonMoveReportsAccepted
        )
    }

    companion object {
        const val ACTIVE_MOTION_GAP_MS = 60.0
        const val PENDING_STALL_THRESHOLD_MS = 25.0
    }
}

/**
 * Lightweight, bounded aggregate diagnostic counters for vertical scroll (Phase D.3.4.5).
 * Stores ONLY anonymous aggregate counts — never coordinates, text, or credentials.
 * Distinguishes touch-scroll gestures, raw displacement, accumulated units, generated wheel steps,
 * submitted/rejected touch-scroll reports, and scroll-arrow wheel reports.
 */
data class ScrollDiagnosticsSnapshot(
    val touchGesturesDetected: Long = 0L,
    val touchRawDisplacementPx: Double = 0.0,
    val touchAccumulatedUnits: Long = 0L,
    val touchWheelStepsGenerated: Long = 0L,
    val touchReportsSubmitted: Long = 0L,
    val touchReportsRejected: Long = 0L,
    val arrowReportsSubmitted: Long = 0L,
    val arrowReportsRejected: Long = 0L
) {
    fun formatCompact(): String = String.format(
        Locale.US,
        "ScrollDiag(gest=%d rawPx=%.0f accUnits=%d steps=%d | touchOK=%d touchFail=%d | arrowOK=%d arrowFail=%d)",
        touchGesturesDetected,
        touchRawDisplacementPx,
        touchAccumulatedUnits,
        touchWheelStepsGenerated,
        touchReportsSubmitted,
        touchReportsRejected,
        arrowReportsSubmitted,
        arrowReportsRejected
    )
}

class ScrollPipelineTelemetry {
    private val lock = Any()
    private var touchGesturesDetected = 0L
    private var touchRawDisplacementPx = 0.0
    private var touchAccumulatedUnits = 0L
    private var touchWheelStepsGenerated = 0L
    private var touchReportsSubmitted = 0L
    private var touchReportsRejected = 0L
    private var arrowReportsSubmitted = 0L
    private var arrowReportsRejected = 0L

    fun recordTouchGestureStart() = synchronized(lock) {
        touchGesturesDetected++
    }

    fun recordTouchRawSample(rawDy: Float) = synchronized(lock) {
        if (!rawDy.isNaN() && !rawDy.isInfinite()) {
            touchRawDisplacementPx += abs(rawDy.toDouble())
        }
    }

    fun recordTouchScrollDelta(wheelDelta: Int) = synchronized(lock) {
        touchAccumulatedUnits += abs(wheelDelta.toLong())
    }

    fun recordTouchWheelReport(wheelSteps: Int, accepted: Boolean) = synchronized(lock) {
        touchWheelStepsGenerated += abs(wheelSteps.toLong())
        if (accepted) touchReportsSubmitted++ else touchReportsRejected++
    }

    fun recordArrowWheelReport(accepted: Boolean) = synchronized(lock) {
        if (accepted) arrowReportsSubmitted++ else arrowReportsRejected++
    }

    fun reset() = synchronized(lock) {
        touchGesturesDetected = 0L
        touchRawDisplacementPx = 0.0
        touchAccumulatedUnits = 0L
        touchWheelStepsGenerated = 0L
        touchReportsSubmitted = 0L
        touchReportsRejected = 0L
        arrowReportsSubmitted = 0L
        arrowReportsRejected = 0L
    }

    fun snapshot(): ScrollDiagnosticsSnapshot = synchronized(lock) {
        ScrollDiagnosticsSnapshot(
            touchGesturesDetected = touchGesturesDetected,
            touchRawDisplacementPx = touchRawDisplacementPx,
            touchAccumulatedUnits = touchAccumulatedUnits,
            touchWheelStepsGenerated = touchWheelStepsGenerated,
            touchReportsSubmitted = touchReportsSubmitted,
            touchReportsRejected = touchReportsRejected,
            arrowReportsSubmitted = arrowReportsSubmitted,
            arrowReportsRejected = arrowReportsRejected
        )
    }
}

/**
 * Documented speed categories derived directly from PointerMovementProcessor's EMA finger velocity
 * (`fingerSpeedPxPerMs = hypot(smoothedDx, smoothedDy) / dtMs`):
 * - SLOW:   < 0.35 px/ms (< 350 px/s) — gentle precision pointing, minimal acceleration gain.
 * - MEDIUM: 0.35 ..< 1.20 px/ms (350..1200 px/s) — normal continuous trackpad sweeps.
 * - FAST:   >= 1.20 px/ms (>= 1200 px/s) — rapid sweeps, larger per-report HID deltas / potential splits.
 *
 * Limitations: thresholds are in screen pixels/ms (device-DPI dependent) and reflect EMA-smoothed
 * velocity rather than raw unsmoothed instantaneous velocity.
 */
enum class MotionSpeedCategory(val label: String) {
    SLOW("SLOW"),
    MEDIUM("MED"),
    FAST("FAST");

    companion object {
        const val SLOW_UPPER_BOUND_PX_PER_MS = 0.35f
        const val MEDIUM_UPPER_BOUND_PX_PER_MS = 1.20f

        fun classify(fingerSpeedPxPerMs: Float): MotionSpeedCategory = when {
            fingerSpeedPxPerMs < SLOW_UPPER_BOUND_PX_PER_MS -> SLOW
            fingerSpeedPxPerMs < MEDIUM_UPPER_BOUND_PX_PER_MS -> MEDIUM
            else -> FAST
        }
    }
}

data class SpeedBucketSnapshot(
    val category: MotionSpeedCategory,
    val sampleCount: Long = 0L,
    val inputIntervalMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val avgRawMagPx: Double = 0.0,
    val avgVelocityPxPerMs: Double = 0.0,
    val velocityPxPerMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val avgAccelGain: Double = 1.0,
    val maxAccelGain: Double = 1.0,
    val outMag: MetricStatsSnapshot = MetricStatsSnapshot(),
    val suppressedDeadZone: Long = 0L,
    val suppressedSubpixel: Long = 0L,
    val hidReportsAccepted: Long = 0L,
    val hidReportsRejected: Long = 0L,
    val hidSplitCount: Long = 0L,
    val hidMag: MetricStatsSnapshot = MetricStatsSnapshot(),
    val btIntervalMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val pendingAgeMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val submitDurationMs: MetricStatsSnapshot = MetricStatsSnapshot(),
    val mergedSamplesAvg: Double = 0.0
) {
    val suppressedTotal: Long get() = suppressedDeadZone + suppressedSubpixel
    val suppressedRatio: Double get() = if (sampleCount > 0L) suppressedTotal.toDouble() / sampleCount else 0.0

    fun formatCompact(): String = String.format(
        Locale.US,
        "Speed[%s](n=%d inP50=%.1fms vel=%.2fpx/ms acc=%.2f(max=%.2f) outP95=%.1f supp=%d[dz=%d,sub=%d] | hidOK=%d fail=%d split=%d hidMagP95=%.1f(max=%.0f) btP50=%.1fms p95=%.1fms ageP95=%.1fms subP95=%.2fms mAvg=%.2f)",
        category.label,
        sampleCount,
        inputIntervalMs.p50,
        avgVelocityPxPerMs,
        avgAccelGain,
        maxAccelGain,
        outMag.p95,
        suppressedTotal,
        suppressedDeadZone,
        suppressedSubpixel,
        hidReportsAccepted,
        hidReportsRejected,
        hidSplitCount,
        hidMag.p95,
        hidMag.max,
        btIntervalMs.p50,
        btIntervalMs.p95,
        pendingAgeMs.p95,
        submitDurationMs.p95,
        mergedSamplesAvg
    )
}

data class SpeedBreakdownSnapshot(
    val slow: SpeedBucketSnapshot = SpeedBucketSnapshot(MotionSpeedCategory.SLOW),
    val medium: SpeedBucketSnapshot = SpeedBucketSnapshot(MotionSpeedCategory.MEDIUM),
    val fast: SpeedBucketSnapshot = SpeedBucketSnapshot(MotionSpeedCategory.FAST)
) {
    val hasAnySamples: Boolean
        get() = slow.sampleCount > 0L || medium.sampleCount > 0L || fast.sampleCount > 0L ||
            slow.hidReportsAccepted > 0L || medium.hidReportsAccepted > 0L || fast.hidReportsAccepted > 0L
}

/**
 * Bounded, zero-allocation hot-path telemetry aggregator split by SLOW / MEDIUM / FAST velocity.
 * Stores ONLY anonymous aggregate statistics — never coordinates, gesture paths, or keystrokes.
 */
class SpeedBucketedTelemetry(
    private val clockNs: () -> Long = { System.nanoTime() }
) {
    private val lock = Any()
    private val slowBucket = BucketAccumulator(MotionSpeedCategory.SLOW)
    private val mediumBucket = BucketAccumulator(MotionSpeedCategory.MEDIUM)
    private val fastBucket = BucketAccumulator(MotionSpeedCategory.FAST)
    private var lastInputNs = 0L
    private var lastBtSubmitNs = 0L

    private fun bucketFor(cat: MotionSpeedCategory): BucketAccumulator = when (cat) {
        MotionSpeedCategory.SLOW -> slowBucket
        MotionSpeedCategory.MEDIUM -> mediumBucket
        MotionSpeedCategory.FAST -> fastBucket
    }

    fun onGestureStart() = synchronized(lock) {
        lastInputNs = 0L
    }

    fun recordStageAB(
        rawMagPx: Float,
        fingerSpeedPxPerMs: Float,
        accelGain: Float,
        outDx: Int,
        outDy: Int,
        isDeadZone: Boolean,
        isSubpixelSuppressed: Boolean
    ): MotionSpeedCategory = synchronized(lock) {
        val nowNs = clockNs()
        val dtMs = if (lastInputNs > 0L) ((nowNs - lastInputNs).coerceAtLeast(0L)) / 1_000_000.0 else -1.0
        lastInputNs = nowNs

        val category = MotionSpeedCategory.classify(fingerSpeedPxPerMs)
        val b = bucketFor(category)
        b.sampleCount++
        if (dtMs in 0.01..TouchAndProcessorTelemetry.ACTIVE_MOTION_GAP_MS) {
            b.inputIntervalMs.record(dtMs)
        }
        b.sumRawMagPx += rawMagPx.toDouble()
        b.sumVelocity += fingerSpeedPxPerMs.toDouble()
        b.velocityWindow.record(fingerSpeedPxPerMs.toDouble())
        b.sumAccelGain += accelGain.toDouble()
        if (accelGain.toDouble() > b.maxAccelGain) b.maxAccelGain = accelGain.toDouble()

        if (isDeadZone) {
            b.suppressedDeadZone++
        } else if (isSubpixelSuppressed) {
            b.suppressedSubpixel++
        } else {
            val outMag = kotlin.math.hypot(outDx.toDouble(), outDy.toDouble())
            b.outMagWindow.record(outMag)
        }
        category
    }

    fun recordHidSubmission(
        category: MotionSpeedCategory,
        submitStartNs: Long,
        submitEndNs: Long,
        firstPendingNs: Long,
        mergedSamples: Int,
        dx: Int,
        dy: Int,
        wasSplitBatch: Boolean,
        accepted: Boolean
    ) = synchronized(lock) {
        val b = bucketFor(category)
        val submitMs = ((submitEndNs - submitStartNs).coerceAtLeast(0L)) / 1_000_000.0
        b.submitDurationMs.record(submitMs)
        if (firstPendingNs > 0L) {
            b.pendingAgeMs.record(((submitStartNs - firstPendingNs).coerceAtLeast(0L)) / 1_000_000.0)
        }
        if (lastBtSubmitNs > 0L) {
            val intervalMs = ((submitStartNs - lastBtSubmitNs).coerceAtLeast(0L)) / 1_000_000.0
            if (intervalMs <= TransportSubmissionTelemetry.ACTIVE_MOTION_GAP_MS) {
                b.btIntervalMs.record(intervalMs)
            }
        }
        lastBtSubmitNs = submitStartNs

        if (accepted) {
            b.hidReportsAccepted++
            val mag = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
            b.hidMagWindow.record(mag)
            if (wasSplitBatch) b.hidSplitCount++
            b.mergedSamplesSum += mergedSamples.coerceAtLeast(1)
            b.mergedBatchCount++
        } else {
            b.hidReportsRejected++
        }
    }

    fun reset() = synchronized(lock) {
        lastInputNs = 0L
        lastBtSubmitNs = 0L
        slowBucket.reset()
        mediumBucket.reset()
        fastBucket.reset()
    }

    fun snapshot(): SpeedBreakdownSnapshot = synchronized(lock) {
        SpeedBreakdownSnapshot(
            slow = slowBucket.snapshot(),
            medium = mediumBucket.snapshot(),
            fast = fastBucket.snapshot()
        )
    }

    private class BucketAccumulator(private val category: MotionSpeedCategory) {
        var sampleCount = 0L
        val inputIntervalMs = BoundedMetricWindow(128)
        var sumRawMagPx = 0.0
        var sumVelocity = 0.0
        val velocityWindow = BoundedMetricWindow(128)
        var sumAccelGain = 0.0
        var maxAccelGain = 1.0
        val outMagWindow = BoundedMetricWindow(128)
        var suppressedDeadZone = 0L
        var suppressedSubpixel = 0L

        var hidReportsAccepted = 0L
        var hidReportsRejected = 0L
        var hidSplitCount = 0L
        val hidMagWindow = BoundedMetricWindow(128)
        val btIntervalMs = BoundedMetricWindow(128)
        val pendingAgeMs = BoundedMetricWindow(128)
        val submitDurationMs = BoundedMetricWindow(128)
        var mergedSamplesSum = 0L
        var mergedBatchCount = 0L

        fun reset() {
            sampleCount = 0L
            inputIntervalMs.reset()
            sumRawMagPx = 0.0
            sumVelocity = 0.0
            velocityWindow.reset()
            sumAccelGain = 0.0
            maxAccelGain = 1.0
            outMagWindow.reset()
            suppressedDeadZone = 0L
            suppressedSubpixel = 0L
            hidReportsAccepted = 0L
            hidReportsRejected = 0L
            hidSplitCount = 0L
            hidMagWindow.reset()
            btIntervalMs.reset()
            pendingAgeMs.reset()
            submitDurationMs.reset()
            mergedSamplesSum = 0L
            mergedBatchCount = 0L
        }

        fun snapshot(): SpeedBucketSnapshot = SpeedBucketSnapshot(
            category = category,
            sampleCount = sampleCount,
            inputIntervalMs = inputIntervalMs.snapshot(),
            avgRawMagPx = if (sampleCount > 0L) sumRawMagPx / sampleCount else 0.0,
            avgVelocityPxPerMs = if (sampleCount > 0L) sumVelocity / sampleCount else 0.0,
            velocityPxPerMs = velocityWindow.snapshot(),
            avgAccelGain = if (sampleCount > 0L) sumAccelGain / sampleCount else 1.0,
            maxAccelGain = maxAccelGain,
            outMag = outMagWindow.snapshot(),
            suppressedDeadZone = suppressedDeadZone,
            suppressedSubpixel = suppressedSubpixel,
            hidReportsAccepted = hidReportsAccepted,
            hidReportsRejected = hidReportsRejected,
            hidSplitCount = hidSplitCount,
            hidMag = hidMagWindow.snapshot(),
            btIntervalMs = btIntervalMs.snapshot(),
            pendingAgeMs = pendingAgeMs.snapshot(),
            submitDurationMs = submitDurationMs.snapshot(),
            mergedSamplesAvg = if (mergedBatchCount > 0L) mergedSamplesSum.toDouble() / mergedBatchCount else 0.0
        )
    }
}
