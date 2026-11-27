package com.androidremote.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhaseD462CheckpointBVoiceIntegrityTest {

    @Test
    fun `short Spanish words at segment boundaries are never dropped or stripped`() {
        val shortWords = listOf("y", "a", "o", "de", "en", "que", "la", "el")
        val coord = VoiceSegmentCommitCoordinator()
        val assembled = StringBuilder()

        for (w in shortWords) {
            val normalized = VoicePunctuationNormalizer.normalize(w, DictationLanguageMode.SPANISH)
            assertEquals("Short word '$w' must survive normalization intact", w, normalized)
            val payload = coord.prepareSegmentForInsertion(normalized)
            coord.onSegmentTransmitted(payload)
            assembled.append(payload)
        }

        assertEquals("y a o de en que la el", assembled.toString())
    }

    @Test
    fun `genuine repeated short words spoken after a natural pause are preserved while immediate duplicate callbacks are suppressed`() {
        var nowMs = 1000L
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            clockMs = { nowMs }
        )
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = true)

        // First segment: "y"
        assertEquals("y", sm.onSegmentFinalized(s1, "y"))

        // Immediate duplicate callback 50 ms later -> suppressed
        nowMs += 50L
        assertNull(sm.onSegmentFinalized(s1, "y"))
        assertEquals(1, sm.diagnostics.duplicateCallbacksSuppressed)

        // Genuine repeated "y" spoken 600 ms later -> MUST be accepted!
        nowMs += 600L
        assertEquals("y", sm.onSegmentFinalized(s1, "y"))
        assertEquals(2, sm.diagnostics.finalizedSegmentsAccepted)
        assertEquals(2L, sm.diagnostics.lastSegmentSequenceId)
    }

    @Test
    fun `mixed short word phrase with punctuation preserves every word including y`() {
        val phrase = VoicePunctuationNormalizer.normalize(
            "Pan y queso coma agua y café punto",
            DictationLanguageMode.SPANISH
        )
        assertEquals("Pan y queso, agua y café.", phrase)

        val coord = VoiceSegmentCommitCoordinator()
        val p1 = coord.prepareSegmentForInsertion("Hola")
        coord.onSegmentTransmitted(p1)
        val p2 = coord.prepareSegmentForInsertion("y")
        coord.onSegmentTransmitted(p2)
        val p3 = coord.prepareSegmentForInsertion("adiós.")
        coord.onSegmentTransmitted(p3)
        assertEquals("Hola y adiós.", p1 + p2 + p3)
    }

    @Test
    fun `privacy safe diagnostics track counts and sequence IDs without storing any text`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = true)
        assertNotNull(sm.onSegmentFinalized(s1, "secreto"))
        assertEquals(1, sm.diagnostics.recognitionSegmentsReceived)
        assertEquals(1, sm.diagnostics.finalizedSegmentsAccepted)
        assertEquals(7, sm.diagnostics.committedChars)
        assertEquals(1L, sm.diagnostics.lastSegmentSequenceId)
    }
}
