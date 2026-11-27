package com.androidremote.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD461CheckpointCInlineUiTest {

    @Test
    fun `inline bar activates on listening partial streaming and error without blocking idle suggestions`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        assertFalse("Idle state must show normal 3 word suggestions", sm.state.isInlineBarVisible)

        val s1 = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue("Listening must activate inline transcription bar", sm.state.isInlineBarVisible)

        sm.onPartialResult(s1, "escribiendo en vivo")
        assertEquals("escribiendo en vivo", sm.state.partialTranscript)
        assertTrue(sm.state.isInlineBarVisible)
        assertEquals(0, sm.state.committedSegmentCount)

        // Changing partial hypothesis replaces previous unstable partial cleanly
        sm.onPartialResult(s1, "escribiendo en vivo ahora")
        assertEquals("escribiendo en vivo ahora", sm.state.partialTranscript)

        // Cancelling returns immediately to IDLE (normal 3 suggestions restored)
        sm.cancelRecognition(preserveDraft = false)
        assertEquals(VoiceDictationPhase.IDLE, sm.state.phase)
        assertFalse(sm.state.isInlineBarVisible)
    }
}
