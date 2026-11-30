package com.androidremote.data.transport

import com.androidremote.domain.voice.DictationInsertionStatus
import com.androidremote.domain.voice.VoiceDictationInserter
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.ui.ConnectionViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD50CheckpointCUsbTransportTest {

    @Test
    fun `persisted channel parser supports WIFI BLUETOOTH and USB_WINDOWS_RECEIVER and rejects root-only channels`() {
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("WIFI"))
        assertEquals(ConnectionChannel.BLUETOOTH, ConnectionViewModel.parsePersistedChannel("BLUETOOTH"))
        assertEquals(ConnectionChannel.USB_WINDOWS_RECEIVER, ConnectionViewModel.parsePersistedChannel("USB_WINDOWS_RECEIVER"))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("USB_ROOT_HID"))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel(null))
    }

    @Test
    fun `voice dictation over USB_WINDOWS_RECEIVER uses high-speed full Unicode UTF-8 chunking without Bluetooth limitations`() = runBlocking {
        val sent = mutableListOf<String>()
        val text = "Hola España, pingüino 😊 y café.\nDictado completo por cable USB."
        val res = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = text,
            channel = ConnectionChannel.USB_WINDOWS_RECEIVER,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { sent.add(it) },
            sendVirtualKey = { key, _ -> sent.add("VK:$key") },
            sleepFn = { }
        )

        assertEquals(DictationInsertionStatus.TRANSMITTED, res.status)
        assertTrue("USB receiver supports full UTF-8 Unicode without unsupported char filtering", res.unsupportedCharsEncountered.isEmpty())
        val reconstructed = sent.joinToString("") { if (it == "VK:ENTER") "\n" else it }
        assertEquals(text, reconstructed)
    }
}
