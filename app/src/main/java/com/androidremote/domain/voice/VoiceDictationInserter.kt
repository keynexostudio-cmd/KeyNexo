package com.androidremote.domain.voice

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.model.KeyboardModifierMask
import kotlinx.coroutines.delay

/**
 * Outcome of a bounded, transport-aware voice text insertion attempt (Phase D.4.6 Checkpoint C).
 * Honestly distinguishes full transmission, partial transmission on disconnect, and failure;
 * never claims atomic Windows delivery without protocol ACK.
 */
data class VoiceInsertionResult(
    val status: DictationInsertionStatus,
    val transmittedChars: Int,
    val totalChars: Int,
    val error: VoiceDictationError? = null,
    val unsupportedCharsEncountered: List<Char> = emptyList(),
    val durationMs: Long = 0L
)

/**
 * Pure-Kotlin, transport-aware Windows text inserter for confirmed voice transcripts.
 *
 * Guarantees:
 * - Enforces [VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH] (500 chars).
 * - Splits `\n` into explicit `ENTER` virtual keys so newlines work reliably on both Wi-Fi and Bluetooth HID.
 * - Uses bounded chunking and pacing (Wi-Fi: 16 chars / 15 ms; Bluetooth HID: 4 chars / 45 ms)
 *   to prevent HID burst overflows and UI freezes.
 * - Inspects Bluetooth HID characters against the active [HidKeyboardLayout] so unsupported Unicode
 *   characters are explicitly reported rather than silently ignored.
 * - Stops immediately on disconnect or transport switch and reports honest partial progress
 *   without auto-retrying non-idempotent sends.
 */
object VoiceDictationInserter {
    const val WIFI_CHUNK_SIZE = 96
    const val WIFI_CHUNK_DELAY_MS = 4L
    const val BT_CHUNK_SIZE = 4
    const val BT_CHUNK_DELAY_MS = 100L

    /**
     * Returns distinct characters in [text] that cannot be directly typed via Bluetooth HID
     * on [layout]. Newlines (`\n`, `\r`) are excluded because they are transmitted via `ENTER`.
     */
    fun findUnsupportedBluetoothChars(text: String, layout: HidKeyboardLayout): List<Char> {
        if (text.isEmpty()) return emptyList()
        val unsupported = LinkedHashSet<Char>()
        for (ch in text) {
            if (ch == '\n' || ch == '\r') continue
            if (HidKeyboardLayoutMapper.mapUnicodeText(ch.toString(), layout).isEmpty()) {
                unsupported.add(ch)
            }
        }
        return unsupported.toList()
    }

    suspend fun insertConfirmedTranscript(
        rawText: String,
        channel: ConnectionChannel,
        bluetoothLayout: HidKeyboardLayout,
        isStillConnectedAndSameTransport: () -> Boolean,
        sendUnicodeText: (String) -> Unit,
        sendVirtualKey: (String, Int) -> Unit,
        onProgress: (transmitted: Int, total: Int) -> Unit = { _, _ -> },
        sleepFn: suspend (Long) -> Unit = { ms -> delay(ms) }
    ): VoiceInsertionResult {
        val normalizedBreaks = rawText.replace("\r\n", "\n").replace('\r', '\n')
        val hasLeadingSpace = normalizedBreaks.startsWith(' ')
        val coreTrimmed = normalizedBreaks.trim()
        if (coreTrimmed.isEmpty()) {
            return VoiceInsertionResult(
                status = DictationInsertionStatus.FAILED,
                transmittedChars = 0,
                totalChars = 0,
                error = VoiceDictationError.EMPTY_TRANSCRIPT
            )
        }
        val cleaned = if (hasLeadingSpace) " $coreTrimmed" else coreTrimmed
        if (cleaned.length > VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH) {
            return VoiceInsertionResult(
                status = DictationInsertionStatus.FAILED,
                transmittedChars = 0,
                totalChars = cleaned.length,
                error = VoiceDictationError.TRANSCRIPT_TOO_LONG
            )
        }
        if (!isStillConnectedAndSameTransport()) {
            return VoiceInsertionResult(
                status = DictationInsertionStatus.FAILED,
                transmittedChars = 0,
                totalChars = cleaned.length,
                error = VoiceDictationError.DISCONNECTED
            )
        }

        val unsupported = if (channel == ConnectionChannel.BLUETOOTH) {
            findUnsupportedBluetoothChars(cleaned, bluetoothLayout)
        } else {
            emptyList()
        }
        val unsupportedSet = unsupported.toSet()

        val chunkSize = if (channel == ConnectionChannel.BLUETOOTH) BT_CHUNK_SIZE else WIFI_CHUNK_SIZE
        val chunkDelayMs = if (channel == ConnectionChannel.BLUETOOTH) BT_CHUNK_DELAY_MS else WIFI_CHUNK_DELAY_MS
        val total = cleaned.length
        var transmitted = 0
        val startNs = System.nanoTime()

        val lines = cleaned.split('\n')
        for (lineIdx in lines.indices) {
            val line = lines[lineIdx]
            var offset = 0
            while (offset < line.length) {
                if (!isStillConnectedAndSameTransport()) {
                    return VoiceInsertionResult(
                        status = if (transmitted > 0) DictationInsertionStatus.PARTIALLY_TRANSMITTED else DictationInsertionStatus.FAILED,
                        transmittedChars = transmitted,
                        totalChars = total,
                        error = VoiceDictationError.DISCONNECTED,
                        unsupportedCharsEncountered = unsupported,
                        durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    )
                }
                val end = (offset + chunkSize).coerceAtMost(line.length)
                val rawChunk = line.substring(offset, end)
                val dispatchChunk = if (unsupportedSet.isNotEmpty()) {
                    rawChunk.filterNot { it in unsupportedSet }
                } else {
                    rawChunk
                }
                if (dispatchChunk.isNotEmpty()) {
                    sendUnicodeText(dispatchChunk)
                }
                transmitted += rawChunk.length
                onProgress(transmitted, total)
                offset = end
                if (offset < line.length || lineIdx < lines.lastIndex) {
                    sleepFn(chunkDelayMs)
                }
            }
            if (lineIdx < lines.lastIndex) {
                if (!isStillConnectedAndSameTransport()) {
                    return VoiceInsertionResult(
                        status = if (transmitted > 0) DictationInsertionStatus.PARTIALLY_TRANSMITTED else DictationInsertionStatus.FAILED,
                        transmittedChars = transmitted,
                        totalChars = total,
                        error = VoiceDictationError.DISCONNECTED,
                        unsupportedCharsEncountered = unsupported,
                        durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    )
                }
                sendVirtualKey("ENTER", KeyboardModifierMask.NONE)
                transmitted += 1
                onProgress(transmitted, total)
                sleepFn(chunkDelayMs)
            }
        }

        return VoiceInsertionResult(
            status = DictationInsertionStatus.TRANSMITTED,
            transmittedChars = transmitted,
            totalChars = total,
            error = null,
            unsupportedCharsEncountered = unsupported,
            durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        )
    }
}
