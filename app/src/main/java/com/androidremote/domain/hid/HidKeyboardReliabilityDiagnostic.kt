package com.androidremote.domain.hid

import kotlin.math.roundToLong

/**
 * Configurable per-HID-report pacing presets for Bluetooth HID keyboard reliability (Phase D.4.6.4).
 * Each keystroke emits 2 HID reports (PRESS + NEUTRAL RELEASE), so total per-keystroke cadence
 * is `2 * interReportDelayMs` (e.g. BALANCED_12MS = 24 ms/keystroke ≈ 41 chars/sec, safely within
 * Windows 11 Bluetooth Classic HID interrupt poll intervals of 7.5–15 ms).
 */
enum class HidKeyboardCadencePreset(
    val label: String,
    val interReportDelayMs: Long
) {
    FAST_8MS("8 ms/report (16 ms/key)", 8L),
    BALANCED_12MS("12 ms/report (24 ms/key)", 12L),
    CONSERVATIVE_16MS("16 ms/report (32 ms/key)", 16L);

    companion object {
        val DEFAULT: HidKeyboardCadencePreset = BALANCED_12MS
    }
}

/**
 * Privacy-safe, deterministic telemetry snapshot for Bluetooth HID keyboard report transmission.
 * Stores counts and timing statistics only — never user speech or private typed content.
 */
data class HidKeyboardTransmissionMetrics(
    val charsSubmitted: Int = 0,
    val totalReportsCreated: Int = 0,
    val pressReports: Int = 0,
    val releaseReports: Int = 0,
    val reportsSucceeded: Int = 0,
    val reportsFailed: Int = 0,
    val minInterReportMs: Double = 0.0,
    val maxInterReportMs: Double = 0.0,
    val avgInterReportMs: Double = 0.0,
    val totalDurationMs: Long = 0L,
    val maxQueueDepth: Int = 0,
    val abortedByDisconnect: Boolean = false
)

/**
 * Result of comparing an expected deterministic test string against text received in Windows.
 */
data class HidTextComparisonResult(
    val expectedLength: Int,
    val receivedLength: Int,
    val exactMatch: Boolean,
    val missingCharsEstimate: Int,
    val firstMismatchIndex: Int
)

/**
 * Development-only deterministic Bluetooth HID keyboard test vectors and metrics tracker
 * (Phase D.4.6.4 Checkpoint A).
 */
object HidKeyboardReliabilityDiagnostic {
    const val STANDARD_TEST_TEXT: String =
        "ABC abc 123 123 hola mundo y y y de de de 9876543210"

    const val REPEATED_CHARS_TEXT: String =
        "aaaa bbbb cccc 1111 2222 3333"

    fun compareExpectedVsReceived(expected: String, received: String): HidTextComparisonResult {
        val exact = expected == received
        val minLen = minOf(expected.length, received.length)
        var firstMismatch = -1
        for (i in 0 until minLen) {
            if (expected[i] != received[i]) {
                firstMismatch = i
                break
            }
        }
        if (firstMismatch == -1 && expected.length != received.length) {
            firstMismatch = minLen
        }
        val missing = (expected.length - received.length).coerceAtLeast(0)
        return HidTextComparisonResult(
            expectedLength = expected.length,
            receivedLength = received.length,
            exactMatch = exact,
            missingCharsEstimate = missing,
            firstMismatchIndex = firstMismatch
        )
    }

    /**
     * Computes exact report-cadence metrics from a sequence of submission timestamps (in ns).
     */
    fun buildMetrics(
        charsSubmitted: Int,
        pressReports: Int,
        releaseReports: Int,
        reportsSucceeded: Int,
        reportsFailed: Int,
        submitTimestampsNs: List<Long>,
        totalDurationNs: Long,
        maxQueueDepth: Int,
        abortedByDisconnect: Boolean
    ): HidKeyboardTransmissionMetrics {
        val intervalsMs = ArrayList<Double>((submitTimestampsNs.size - 1).coerceAtLeast(0))
        for (i in 1 until submitTimestampsNs.size) {
            val dtNs = (submitTimestampsNs[i] - submitTimestampsNs[i - 1]).coerceAtLeast(0L)
            intervalsMs.add(dtNs / 1_000_000.0)
        }
        val minMs = intervalsMs.minOrNull() ?: 0.0
        val maxMs = intervalsMs.maxOrNull() ?: 0.0
        val avgMs = if (intervalsMs.isNotEmpty()) intervalsMs.average() else 0.0
        return HidKeyboardTransmissionMetrics(
            charsSubmitted = charsSubmitted,
            totalReportsCreated = pressReports + releaseReports,
            pressReports = pressReports,
            releaseReports = releaseReports,
            reportsSucceeded = reportsSucceeded,
            reportsFailed = reportsFailed,
            minInterReportMs = minMs,
            maxInterReportMs = maxMs,
            avgInterReportMs = avgMs,
            totalDurationMs = (totalDurationNs / 1_000_000.0).roundToLong().coerceAtLeast(0L),
            maxQueueDepth = maxQueueDepth,
            abortedByDisconnect = abortedByDisconnect
        )
    }
}
