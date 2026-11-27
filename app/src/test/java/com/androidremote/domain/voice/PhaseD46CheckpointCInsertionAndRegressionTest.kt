package com.androidremote.domain.voice

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.keyboard.KeyTouchSample
import com.androidremote.domain.keyboard.KeyboardPredictionCoordinator
import com.androidremote.domain.keyboard.KeyboardShiftMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD46CheckpointCInsertionAndRegressionTest {

    @Test
    fun `wifi insertion preserves full Unicode accents newlines and chunk ordering`() = runBlocking {
        val sentEvents = mutableListOf<String>()
        val delays = mutableListOf<Long>()
        val text = "Hola España, pingüino 😊.\nSegunda línea completa."

        val result = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = text,
            channel = ConnectionChannel.WIFI,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { chunk -> sentEvents.add("TXT:$chunk") },
            sendVirtualKey = { key, _ -> sentEvents.add("KEY:$key") },
            sleepFn = { ms -> delays.add(ms) }
        )

        assertEquals(DictationInsertionStatus.TRANSMITTED, result.status)
        assertNull(result.error)
        assertTrue(result.unsupportedCharsEncountered.isEmpty())
        assertTrue("Newline must be sent via ENTER virtual key", sentEvents.contains("KEY:ENTER"))
        val reconstructed = sentEvents.joinToString("") {
            if (it == "KEY:ENTER") "\n" else it.removePrefix("TXT:")
        }
        assertEquals(text, reconstructed)
        assertTrue("Wi-Fi chunking must pace multi-chunk payloads", delays.all { it == VoiceDictationInserter.WIFI_CHUNK_DELAY_MS })
    }

    @Test
    fun `bluetooth HID detects unsupported characters honestly and releases every keyboard report`() = runBlocking {
        // ES_LATAM supports Spanish accents and Ñ, but NOT emojis or em-dash
        val unsupportedLatam = VoiceDictationInserter.findUnsupportedBluetoothChars(
            "Hola España — ok 😀",
            HidKeyboardLayout.ES_LATAM
        )
        assertTrue(unsupportedLatam.contains('—'))
        assertFalse(unsupportedLatam.contains('ñ'))

        // EN_US does NOT support Spanish accents or Ñ
        val unsupportedUs = VoiceDictationInserter.findUnsupportedBluetoothChars(
            "Canción ñ",
            HidKeyboardLayout.EN_US
        )
        assertTrue(unsupportedUs.contains('ó'))
        assertTrue(unsupportedUs.contains('ñ'))

        // Verify HidInputStateManager emits a neutral release report after every single keystroke
        val inputState = HidInputStateManager()
        inputState.onAuthorizedHostConnected("AA:BB:CC:DD:EE:FF")
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText("Hola España", HidKeyboardLayout.ES_LATAM)
        val packets = inputState.enqueueKeyStrokes(strokes)
        assertEquals(strokes.size * 2, packets.size)
        // Last packet MUST be neutral keyboard release (zero modifiers, zero keys held)
        assertTrue(packets.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
    }

    @Test
    fun `mid-transmission disconnect stops immediately and reports honest partial transmission`() = runBlocking {
        val sentChunks = mutableListOf<String>()
        var connected = true
        val longText = "Esta es una frase dictada bastante larga para probar desconexión."

        val result = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = longText,
            channel = ConnectionChannel.BLUETOOTH,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { connected },
            sendUnicodeText = { chunk ->
                sentChunks.add(chunk)
                if (sentChunks.size == 2) {
                    // Simulate disconnect after 2 chunks (8 chars)
                    connected = false
                }
            },
            sendVirtualKey = { _, _ -> },
            sleepFn = { }
        )

        assertEquals(DictationInsertionStatus.PARTIALLY_TRANSMITTED, result.status)
        assertEquals(VoiceDictationError.DISCONNECTED, result.error)
        assertEquals(VoiceDictationInserter.BT_CHUNK_SIZE * 2, result.transmittedChars)
        assertEquals(longText.length, result.totalChars)
        assertEquals(2, sentChunks.size)
    }

    @Test
    fun `transcript length limit and empty transcript are enforced safely`() = runBlocking {
        val emptyRes = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = "   ",
            channel = ConnectionChannel.WIFI,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { },
            sendVirtualKey = { _, _ -> },
            sleepFn = { }
        )
        assertEquals(DictationInsertionStatus.FAILED, emptyRes.status)
        assertEquals(VoiceDictationError.EMPTY_TRANSCRIPT, emptyRes.error)

        val tooLongRes = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = "x".repeat(VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH + 1),
            channel = ConnectionChannel.WIFI,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { },
            sendVirtualKey = { _, _ -> },
            sleepFn = { }
        )
        assertEquals(DictationInsertionStatus.FAILED, tooLongRes.status)
        assertEquals(VoiceDictationError.TRANSCRIPT_TOO_LONG, tooLongRes.error)
    }

    @Test
    fun `regression check preserves D45 adaptive touch shift and backspace restoration`() {
        val coordinator = KeyboardPredictionCoordinator()
        // D.4.5 touch proximity still prioritizes "hola" for "hols" near A/S edge
        coordinator.onTouchObserved(KeyTouchSample('h', 0.50f, 0.50f, layoutGeneration = 1L))
        coordinator.onTextCommitted("h")
        coordinator.onTouchObserved(KeyTouchSample('o', 0.50f, 0.50f, layoutGeneration = 1L))
        coordinator.onTextCommitted("o")
        coordinator.onTouchObserved(KeyTouchSample('l', 0.50f, 0.50f, layoutGeneration = 1L))
        coordinator.onTextCommitted("l")
        coordinator.onTouchObserved(KeyTouchSample('s', 0.08f, 0.50f, layoutGeneration = 1L))
        val suggestions = coordinator.onTextCommitted("s")
        assertTrue(suggestions.any { it.text.equals("hola", ignoreCase = true) })

        // Shift mode & Backspace continue to work without regressions
        coordinator.updateShiftMode(KeyboardShiftMode.ONE_SHOT)
        coordinator.onVirtualKeySent("BACKSPACE", 0)
        assertEquals("hol", coordinator.currentWordSnapshot())
    }
}
