package com.androidremote.domain.voice

/**
 * Privacy-safe, count-only diagnostics snapshot for Phase D.4.6.2 voice dictation.
 * Strictly stores numeric counters, sequence IDs, and error codes — NEVER words, transcripts,
 * passwords, or audio content.
 */
data class VoiceDictationDiagnostics(
    val recognitionSegmentsReceived: Int = 0,
    val finalizedSegmentsAccepted: Int = 0,
    val duplicateCallbacksSuppressed: Int = 0,
    val lastSegmentSequenceId: Long = 0L,
    val committedChars: Int = 0,
    val queuedChars: Int = 0,
    val transmittedChars: Int = 0,
    val currentQueueDepth: Int = 0,
    val lastTransmissionDurationMs: Long = 0L,
    val errorCount: Int = 0,
    val lastErrorCode: Int? = null
)
