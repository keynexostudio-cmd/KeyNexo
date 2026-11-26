package com.androidremote.domain.input

import com.androidremote.domain.hid.BoundedMetricWindow
import com.androidremote.domain.hid.MetricStatsSnapshot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.truncate

/**
 * Configuration for the experimental, user-triggered, bounded constant-speed pointer test source
 * (Phase D.3.4.9).
 *
 * Default profile:
 * - Cadence: 8 ms monotonic ticks (125 Hz exact logical cadence).
 * - Velocity: 0.50 px/ms (4.0 px per tick = 500 px/s).
 * - Pattern: 4 alternating horizontal legs of 100 ticks each (+400 px, -400 px, +400 px, -400 px).
 * - Total duration: 3.20 seconds (400 ticks), bounded within ±400 px, net displacement = 0 px.
 * - Zero clicks, zero drag changes, zero wheel events; preserves active mouse button state.
 */
data class ConstantSpeedTestConfig(
    val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
    val velocityPxPerMs: Double = DEFAULT_VELOCITY_PX_PER_MS,
    val ticksPerLeg: Int = DEFAULT_TICKS_PER_LEG,
    val legCount: Int = DEFAULT_LEG_COUNT
) {
    init {
        require(tickIntervalMs in 4L..50L) { "tickIntervalMs must be in 4..50 ms" }
        require(velocityPxPerMs > 0.0 && velocityPxPerMs <= 4.0) { "velocityPxPerMs must be in (0, 4.0]" }
        require(ticksPerLeg in 1..500) { "ticksPerLeg must be in 1..500" }
        require(legCount in 1..8) { "legCount must be in 1..8" }
    }

    val totalTicks: Int get() = ticksPerLeg * legCount
    val totalDurationMs: Long get() = totalTicks * tickIntervalMs
    val expectedLegDisplacementPx: Double get() = ticksPerLeg * tickIntervalMs * velocityPxPerMs

    companion object {
        const val DEFAULT_TICK_INTERVAL_MS = 8L
        const val DEFAULT_VELOCITY_PX_PER_MS = 0.50
        const val DEFAULT_TICKS_PER_LEG = 100
        const val DEFAULT_LEG_COUNT = 4
    }
}

data class ConstantSpeedRunSummary(
    val transportLabel: String,
    val ticksEmitted: Int,
    val expectedTicks: Int,
    val completedNormally: Boolean,
    val cancelled: Boolean,
    val totalAbsDx: Long,
    val netDx: Long,
    val intervalStats: MetricStatsSnapshot
) {
    val effectiveHz: Double
        get() = if (intervalStats.avg > 0.0) 1000.0 / intervalStats.avg else 0.0

    fun formatCompact(): String = String.format(
        Locale.US,
        "ConstSpeed[%s](ticks=%d/%d status=%s | %.1fHz p50=%.2fms p95=%.2fms p99=%.2fms max=%.2fms | absDx=%d netDx=%d)",
        transportLabel,
        ticksEmitted,
        expectedTicks,
        when {
            completedNormally -> "OK"
            cancelled -> "CANCELLED"
            else -> "STOPPED"
        },
        effectiveHz,
        intervalStats.p50,
        intervalStats.p95,
        intervalStats.p99,
        intervalStats.max,
        totalAbsDx,
        netDx
    )
}

/**
 * Pure deterministic constant-speed relative delta generator with exact fractional remainder
 * conservation per leg and zero drift across alternating horizontal sweeps.
 */
class ConstantSpeedMotionGenerator(
    val config: ConstantSpeedTestConfig = ConstantSpeedTestConfig()
) {
    private var currentTick: Int = 0
    private var remainderX: Double = 0.0
    private var totalAbsDx: Long = 0L
    private var netDx: Long = 0L
    private val intervalWindow = BoundedMetricWindow(capacity = 512)
    private var lastTickNs: Long = 0L

    val isFinished: Boolean get() = currentTick >= config.totalTicks
    val ticksEmitted: Int get() = currentTick

    /**
     * Generates the next tick's relative (dx, 0) displacement while conserving fractional remainder.
     * Returns null once all configured ticks have been emitted.
     */
    fun nextTick(nowNs: Long = 0L): Pair<Int, Int>? {
        if (currentTick >= config.totalTicks) return null

        val legIndex = currentTick / config.ticksPerLeg
        val isStartOfNewLeg = (currentTick % config.ticksPerLeg) == 0
        if (isStartOfNewLeg) {
            remainderX = 0.0
        }

        val direction = if (legIndex % 2 == 0) 1.0 else -1.0
        val exactStep = direction * config.velocityPxPerMs * config.tickIntervalMs.toDouble()
        val combined = exactStep + remainderX
        val outDx = truncate(combined).toInt()
        remainderX = combined - outDx

        if (nowNs > 0L) {
            if (lastTickNs > 0L) {
                val dtMs = ((nowNs - lastTickNs).coerceAtLeast(0L)) / 1_000_000.0
                intervalWindow.record(dtMs)
            }
            lastTickNs = nowNs
        }

        currentTick++
        totalAbsDx += abs(outDx.toLong())
        netDx += outDx.toLong()
        return outDx to 0
    }

    fun buildSummary(transportLabel: String, cancelled: Boolean): ConstantSpeedRunSummary =
        ConstantSpeedRunSummary(
            transportLabel = transportLabel,
            ticksEmitted = currentTick,
            expectedTicks = config.totalTicks,
            completedNormally = !cancelled && currentTick >= config.totalTicks,
            cancelled = cancelled,
            totalAbsDx = totalAbsDx,
            netDx = netDx,
            intervalStats = intervalWindow.snapshot()
        )
}
