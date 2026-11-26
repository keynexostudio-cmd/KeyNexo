package com.androidremote.domain.hid

import java.util.Locale

data class BluetoothHidPerfSnapshot(
    val sampleCount: Long = 0L,
    val avgIntervalMs: Double = 0.0,
    val medianIntervalMs: Double = 0.0,
    val p95IntervalMs: Double = 0.0,
    val p99IntervalMs: Double = 0.0,
    val maxIntervalMs: Double = 0.0,
    val avgSubmitDurationMs: Double = 0.0,
    val maxObservedQueueDepth: Int = 0,
    val coalescedMoveEvents: Long = 0L,
    val movementSplitCount: Long = 0L,
    val droppedPackets: Long = 0L,
    val failedSubmissions: Long = 0L
) {
    fun formatSummary(): String = if (sampleCount == 0L) {
        "Sin muestras de movimiento todavía"
    } else {
        String.format(
            Locale.US,
            "n=%d | avg=%.1fms p50=%.1fms p95=%.1fms p99=%.1fms max=%.1fms | submit=%.2fms | qMax=%d coal=%d split=%d drop=%d fail=%d",
            sampleCount,
            avgIntervalMs,
            medianIntervalMs,
            p95IntervalMs,
            p99IntervalMs,
            maxIntervalMs,
            avgSubmitDurationMs,
            maxObservedQueueDepth,
            coalescedMoveEvents,
            movementSplitCount,
            droppedPackets,
            failedSubmissions
        )
    }
}

/**
 * Lightweight, bounded ring-buffer telemetry collector for Bluetooth HID report timing.
 * Collects ONLY aggregate timing and queue counters — never logs coordinates, text or credentials.
 */
class BluetoothHidPerfTracker(
    private val windowSize: Int = DEFAULT_WINDOW_SIZE
) {
    private val lock = Any()
    private val intervalsMs = DoubleArray(windowSize)
    private var intervalCursor = 0
    private var intervalCount = 0
    private var lastMoveReportNs = 0L

    private var totalSamples = 0L
    private var totalSubmitDurationNs = 0L
    private var submitCount = 0L
    private var maxIntervalMs = 0.0
    private var maxQueueDepth = 0
    private var coalescedMoves = 0L
    private var splitEvents = 0L
    private var droppedPackets = 0L
    private var failedSubmissions = 0L

    fun recordMovementReportTiming(nowNs: Long, submitDurationNs: Long, queueDepth: Int) = synchronized(lock) {
        if (lastMoveReportNs > 0L) {
            val deltaMs = (nowNs - lastMoveReportNs) / 1_000_000.0
            // Ignore idle gaps > 250 ms between separate gestures so gesture pauses don't skew active fluidity stats
            if (deltaMs in 0.01..250.0) {
                intervalsMs[intervalCursor] = deltaMs
                intervalCursor = (intervalCursor + 1) % windowSize
                if (intervalCount < windowSize) intervalCount++
                if (deltaMs > maxIntervalMs) maxIntervalMs = deltaMs
                totalSamples++
            }
        }
        lastMoveReportNs = nowNs
        totalSubmitDurationNs += submitDurationNs.coerceAtLeast(0L)
        submitCount++
        if (queueDepth > maxQueueDepth) maxQueueDepth = queueDepth
    }

    fun onGestureGapReset() = synchronized(lock) {
        lastMoveReportNs = 0L
    }

    fun updateCounters(coalesced: Long, splits: Long, dropped: Long, failed: Long) = synchronized(lock) {
        coalescedMoves = coalesced
        splitEvents = splits
        droppedPackets = dropped
        failedSubmissions = failed
    }

    fun reset() = synchronized(lock) {
        intervalCursor = 0
        intervalCount = 0
        lastMoveReportNs = 0L
        totalSamples = 0L
        totalSubmitDurationNs = 0L
        submitCount = 0L
        maxIntervalMs = 0.0
        maxQueueDepth = 0
        coalescedMoves = 0L
        splitEvents = 0L
        droppedPackets = 0L
        failedSubmissions = 0L
    }

    fun snapshot(): BluetoothHidPerfSnapshot = synchronized(lock) {
        if (intervalCount == 0) {
            return BluetoothHidPerfSnapshot(
                sampleCount = totalSamples,
                avgSubmitDurationMs = if (submitCount > 0L) (totalSubmitDurationNs / submitCount.toDouble()) / 1_000_000.0 else 0.0,
                maxObservedQueueDepth = maxQueueDepth,
                coalescedMoveEvents = coalescedMoves,
                movementSplitCount = splitEvents,
                droppedPackets = droppedPackets,
                failedSubmissions = failedSubmissions
            )
        }
        val sorted = DoubleArray(intervalCount)
        for (i in 0 until intervalCount) {
            sorted[i] = intervalsMs[i]
        }
        sorted.sort()
        val avg = sorted.sum() / intervalCount.toDouble()
        fun pct(p: Double): Double {
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }
        return BluetoothHidPerfSnapshot(
            sampleCount = totalSamples,
            avgIntervalMs = avg,
            medianIntervalMs = pct(0.50),
            p95IntervalMs = pct(0.95),
            p99IntervalMs = pct(0.99),
            maxIntervalMs = maxIntervalMs,
            avgSubmitDurationMs = if (submitCount > 0L) (totalSubmitDurationNs / submitCount.toDouble()) / 1_000_000.0 else 0.0,
            maxObservedQueueDepth = maxQueueDepth,
            coalescedMoveEvents = coalescedMoves,
            movementSplitCount = splitEvents,
            droppedPackets = droppedPackets,
            failedSubmissions = failedSubmissions
        )
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE = 256
    }
}
