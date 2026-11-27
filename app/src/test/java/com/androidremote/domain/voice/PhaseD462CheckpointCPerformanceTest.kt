package com.androidremote.domain.voice

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.hid.HidKeyboardLayout
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD462CheckpointCPerformanceTest {

    @Test
    fun `wifi 500 char transcript transmits rapidly in bounded 96 char chunks without losing characters`() = runBlocking {
        val longText = buildString {
            while (length < 480) {
                append("Hola España y Colombia, prueba de dictado largo con tildes. ")
            }
        }.trim().take(500)

        val chunks = mutableListOf<String>()
        val result = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = longText,
            channel = ConnectionChannel.WIFI,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { chunks.add(it) },
            sendVirtualKey = { _, _ -> }
        )

        assertEquals(DictationInsertionStatus.TRANSMITTED, result.status)
        assertEquals(longText, chunks.joinToString(""))
        assertTrue("500 chars over Wi-Fi must use <= 6 chunks (got ${chunks.size})", chunks.size <= 6)
        println("PHASE_D462_WIFI_500_MS=${result.durationMs} chunks=${chunks.size}")
        assertTrue("Wi-Fi 500-char paced dispatch should complete well under 250 ms", result.durationMs < 250L)
    }

    @Test
    fun `bluetooth HID 160 char transcript uses bounded 8 char chunks with safe pacing`() = runBlocking {
        val btText = "Hola mundo y amigos, esta es una frase larga dictada por Bluetooth HID en español con ñ y acentos para medir fluidez y estabilidad real."
        val chunks = mutableListOf<String>()
        val result = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = btText,
            channel = ConnectionChannel.BLUETOOTH,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { chunks.add(it) },
            sendVirtualKey = { _, _ -> }
        )

        assertEquals(DictationInsertionStatus.TRANSMITTED, result.status)
        assertEquals(btText, chunks.joinToString(""))
        assertTrue("All BT chunks must be <= ${VoiceDictationInserter.BT_CHUNK_SIZE} chars", chunks.all { it.length <= VoiceDictationInserter.BT_CHUNK_SIZE })
        println("PHASE_D462_BT_136_MS=${result.durationMs} chunks=${chunks.size}")
    }

    @Test
    fun `rapid back to back finalized segments queued FIFO never cancel or drop short words like y`() = runBlocking {
        val queue = Channel<String>(capacity = 32)
        val coord = VoiceSegmentCommitCoordinator()
        val transmitted = StringBuilder()

        val consumer = launch {
            for (seg in queue) {
                val payload = coord.prepareSegmentForInsertion(seg)
                val res = VoiceDictationInserter.insertConfirmedTranscript(
                    rawText = payload,
                    channel = ConnectionChannel.WIFI,
                    bluetoothLayout = HidKeyboardLayout.ES_LATAM,
                    isStillConnectedAndSameTransport = { true },
                    sendUnicodeText = { transmitted.append(it) },
                    sendVirtualKey = { _, _ -> },
                    sleepFn = { }
                )
                assertEquals(DictationInsertionStatus.TRANSMITTED, res.status)
                coord.onSegmentTransmitted(payload)
            }
        }

        listOf("Pan", "y", "queso", "y", "café", "a", "la", "mesa.").forEach { queue.send(it) }
        queue.close()
        consumer.join()

        assertEquals("Pan y queso y café a la mesa.", transmitted.toString())
    }
}
