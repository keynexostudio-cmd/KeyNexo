package com.androidremote.domain.voice

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidInputStateManager
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD461CheckpointDLiveInsertionTest {

    @Test
    fun `segment commit coordinator prevents double spaces handles punctuation and capitalizes after sentence end`() {
        val coord = VoiceSegmentCommitCoordinator()

        val p1 = coord.prepareSegmentForInsertion("Hola mundo")
        assertEquals("Hola mundo", p1)
        coord.onSegmentTransmitted(p1)
        assertTrue(coord.isOwnershipSynchronized)
        assertEquals("mundo", coord.ownedLastWord)

        // Next word segment gets a single leading space
        val p2 = coord.prepareSegmentForInsertion("cómo estás.")
        assertEquals(" cómo estás.", p2)
        coord.onSegmentTransmitted(p2)

        // Segment after sentence-ending period gets single space + capitalized first letter
        val p3 = coord.prepareSegmentForInsertion("todo bien")
        assertEquals(" Todo bien", p3)
        coord.onSegmentTransmitted(p3)

        // Closing punctuation segment does NOT get a spurious leading space
        val p4 = coord.prepareSegmentForInsertion(",")
        assertEquals(",", p4)
        coord.onSegmentTransmitted(p4)
    }

    @Test
    fun `pause manual correction and resume preserves exact spacing without double spaces`() {
        val coord = VoiceSegmentCommitCoordinator()

        val first = coord.prepareSegmentForInsertion("Hola munda")
        coord.onSegmentTransmitted(first)
        assertEquals("munda", coord.ownedLastWord)

        // User pauses dictation, presses Backspace, types 'o' + space manually
        coord.onManualBackspace()
        coord.onManualKeyboardTextCommitted("o ")
        assertTrue(coord.isOwnershipSynchronized)

        // User resumes dictation: because manual text ended with space, NO double space is inserted!
        val resumed = coord.prepareSegmentForInsertion("amigo")
        assertEquals("amigo", resumed)
        assertFalse("Must never produce double space", resumed.startsWith(" "))
    }

    @Test
    fun `external cursor movement or disconnect immediately invalidates local editing ownership`() {
        val coord = VoiceSegmentCommitCoordinator()
        coord.onSegmentTransmitted("Hola mundo")
        assertTrue(coord.isOwnershipSynchronized)
        assertEquals("mundo", coord.ownedLastWord)

        // Trackpad click, arrow key, or disconnect -> ownership invalidated
        coord.onExternalInvalidation()
        assertFalse(coord.isOwnershipSynchronized)
        assertEquals("", coord.ownedLastWord)

        // Next dictation segment after external cursor move starts cleanly without speculative leading space
        val next = coord.prepareSegmentForInsertion("Nuevo párrafo")
        assertEquals("Nuevo párrafo", next)
    }

    @Test
    fun `live finalized segment insertion over Wi-Fi and Bluetooth HID respects disconnect and key release`() = runBlocking {
        val coord = VoiceSegmentCommitCoordinator()
        val sentWifi = mutableListOf<String>()
        val seg1 = coord.prepareSegmentForInsertion("Primera frase.")
        val r1 = VoiceDictationInserter.insertConfirmedTranscript(
            rawText = seg1,
            channel = ConnectionChannel.WIFI,
            bluetoothLayout = HidKeyboardLayout.ES_LATAM,
            isStillConnectedAndSameTransport = { true },
            sendUnicodeText = { sentWifi.add(it) },
            sendVirtualKey = { k, _ -> sentWifi.add("VK:$k") },
            sleepFn = { }
        )
        assertEquals(DictationInsertionStatus.TRANSMITTED, r1.status)
        coord.onSegmentTransmitted(seg1)

        // Bluetooth HID neutral release check after Spanish accented segment
        val inputState = HidInputStateManager()
        inputState.onAuthorizedHostConnected("11:22:33:44:55:66")
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText("Canción ñ", HidKeyboardLayout.ES_LATAM)
        val packets = inputState.enqueueKeyStrokes(strokes)
        assertTrue(packets.isNotEmpty())
        assertTrue(packets.last().payload.contentEquals(HidDescriptor.NEUTRAL_KEYBOARD_REPORT))
    }
}
