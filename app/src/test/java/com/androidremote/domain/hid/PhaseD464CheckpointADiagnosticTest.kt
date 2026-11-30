package com.androidremote.domain.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD464CheckpointADiagnosticTest {

    @Test
    fun `deterministic standard and repeated test vectors map to exact press and release report pairs`() {
        val inputState = HidInputStateManager()
        inputState.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")

        val standardStrokes = HidKeyboardLayoutMapper.mapUnicodeText(
            HidKeyboardReliabilityDiagnostic.STANDARD_TEST_TEXT,
            HidKeyboardLayout.ES_LATAM
        )
        assertEquals(HidKeyboardReliabilityDiagnostic.STANDARD_TEST_TEXT.length, standardStrokes.size)

        val packets = inputState.enqueueKeyStrokes(standardStrokes)
        assertEquals("Every stroke must emit 1 press + 1 release", standardStrokes.size * 2, packets.size)
        for (i in packets.indices) {
            assertEquals(HidDescriptor.REPORT_ID_KEYBOARD, packets[i].reportId)
            val isNeutral = packets[i].payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT)
            if (i % 2 == 0) {
                assertFalse("Even index $i must be a key-press report", isNeutral)
            } else {
                assertTrue("Odd index $i must be a neutral key-release report", isNeutral)
            }
        }

        // Repeated characters ("aaaa bbbb cccc 1111 2222 3333") must keep every single press/release pair
        val repeatedStrokes = HidKeyboardLayoutMapper.mapUnicodeText(
            HidKeyboardReliabilityDiagnostic.REPEATED_CHARS_TEXT,
            HidKeyboardLayout.ES_LATAM
        )
        assertEquals(HidKeyboardReliabilityDiagnostic.REPEATED_CHARS_TEXT.length, repeatedStrokes.size)
        val repeatedPackets = inputState.enqueueKeyStrokes(repeatedStrokes)
        assertEquals(repeatedStrokes.size * 2, repeatedPackets.size)
    }

    @Test
    fun `comparison helper detects exact match and character loss accurately`() {
        val ok = HidKeyboardReliabilityDiagnostic.compareExpectedVsReceived(
            HidKeyboardReliabilityDiagnostic.STANDARD_TEST_TEXT,
            HidKeyboardReliabilityDiagnostic.STANDARD_TEST_TEXT
        )
        assertTrue(ok.exactMatch)
        assertEquals(0, ok.missingCharsEstimate)
        assertEquals(-1, ok.firstMismatchIndex)

        val corrupted = HidKeyboardReliabilityDiagnostic.compareExpectedVsReceived(
            "Hoy estamos comprobando",
            "Hoy estamos com"
        )
        assertFalse(corrupted.exactMatch)
        assertEquals(8, corrupted.missingCharsEstimate)
        assertEquals(15, corrupted.firstMismatchIndex)
    }

    @Test
    fun `metrics builder calculates accurate inter-report min max and average intervals`() {
        val timestamps = listOf(0L, 12_000_000L, 24_000_000L, 38_000_000L)
        val metrics = HidKeyboardReliabilityDiagnostic.buildMetrics(
            charsSubmitted = 2,
            pressReports = 2,
            releaseReports = 2,
            reportsSucceeded = 4,
            reportsFailed = 0,
            submitTimestampsNs = timestamps,
            totalDurationNs = 38_000_000L,
            maxQueueDepth = 4,
            abortedByDisconnect = false
        )
        assertEquals(4, metrics.totalReportsCreated)
        assertEquals(12.0, metrics.minInterReportMs, 0.01)
        assertEquals(14.0, metrics.maxInterReportMs, 0.01)
        assertEquals(12.66, metrics.avgInterReportMs, 0.05)
        assertEquals(38L, metrics.totalDurationMs)
    }
}
