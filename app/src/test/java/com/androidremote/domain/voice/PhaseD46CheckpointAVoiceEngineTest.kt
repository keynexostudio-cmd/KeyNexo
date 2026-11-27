package com.androidremote.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PhaseD46CheckpointAVoiceEngineTest {

    @Test
    fun `microphone toggle starts listening on first tap and stops to processing on second tap`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val sessionId = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue(sessionId > 0L)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)

        val secondTap = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertEquals(0L, secondTap)
        assertEquals(VoiceDictationPhase.PROCESSING, sm.state.phase)
    }

    @Test
    fun `network backed recognizer requires explicit user consent before starting`() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.NETWORK_OR_SYSTEM,
            initialNetworkConsent = false
        )
        val blocked = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertEquals(-1L, blocked)
        assertEquals(VoiceDictationPhase.NEEDS_NETWORK_CONSENT, sm.state.phase)

        sm.grantNetworkConsent()
        val started = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue(started > 0L)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
    }

    @Test
    fun `permission denial unavailable no speech service error and backgrounding handled cleanly`() {
        val smPerm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        assertEquals(-1L, smPerm.onMicrophoneButtonTapped(hasAudioPermission = false))
        assertEquals(VoiceDictationPhase.ERROR, smPerm.state.phase)
        assertEquals(VoiceDictationError.PERMISSION_DENIED, smPerm.state.error)

        val smUnavailable = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.UNAVAILABLE)
        assertEquals(-1L, smUnavailable.onMicrophoneButtonTapped(hasAudioPermission = true))
        assertEquals(VoiceDictationError.UNAVAILABLE, smUnavailable.state.error)

        val smErr = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val s1 = smErr.onMicrophoneButtonTapped(hasAudioPermission = true)
        smErr.onFinalResult(s1, "Texto previo válido")
        assertEquals(VoiceDictationPhase.REVIEW, smErr.state.phase)

        // Retry then encounter NO_SPEECH -> existing draft must be preserved!
        val s2 = smErr.requestStartRecognition(hasAudioPermission = true)
        smErr.onRecognitionError(s2, VoiceDictationError.NO_SPEECH)
        assertEquals(VoiceDictationPhase.REVIEW, smErr.state.phase)
        assertEquals("Texto previo válido", smErr.state.draftTranscript)
        assertEquals(VoiceDictationError.NO_SPEECH, smErr.state.error)

        // App backgrounded during listening stops session safely and preserves draft
        val s3 = smErr.requestStartRecognition(hasAudioPermission = true)
        assertEquals(VoiceDictationPhase.LISTENING, smErr.state.phase)
        smErr.onAppBackgrounded()
        assertEquals(VoiceDictationPhase.REVIEW, smErr.state.phase)
        assertEquals("Texto previo válido", smErr.state.draftTranscript)
        // Late callback from cancelled s3 must be ignored
        smErr.onFinalResult(s3, "Resultado tardío")
        assertEquals("Texto previo válido", smErr.state.draftTranscript)
    }

    @Test
    fun `stale and duplicate final callbacks are ignored and partial results never transmit`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val s1 = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        sm.onPartialResult(s1, "Hola mun")
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
        assertEquals("Hola mun", sm.state.partialTranscript)
        assertEquals("", sm.state.draftTranscript)
        assertEquals(DictationInsertionStatus.NONE, sm.state.insertionStatus)

        sm.onFinalResult(s1, "Hola mundo")
        assertEquals(VoiceDictationPhase.REVIEW, sm.state.phase)
        assertEquals("Hola mundo", sm.state.draftTranscript)

        // Duplicate final callback for same session must be ignored
        sm.onFinalResult(s1, "Texto duplicado")
        assertEquals("Hola mundo", sm.state.draftTranscript)

        // Stale callback from s1 after starting s2 must be ignored
        val s2 = sm.requestStartRecognition(hasAudioPermission = true)
        sm.onFinalResult(s1, "Viejo")
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
        sm.onFinalResult(s2, "Nuevo texto")
        assertEquals("Nuevo texto", sm.state.draftTranscript)
    }

    @Test
    fun `language resolution prefers es-CO and en-US with deterministic fallbacks`() {
        assertEquals("es-CO", DictationLanguageMode.SPANISH.resolveLocaleTag())
        assertEquals("es-ES", DictationLanguageMode.SPANISH.fallbackLocaleTag())
        assertEquals("en-US", DictationLanguageMode.ENGLISH.resolveLocaleTag())
        assertEquals("es-CO", DictationLanguageMode.AUTOMATIC.resolveLocaleTag(Locale("es", "MX")))
        assertEquals("en-US", DictationLanguageMode.AUTOMATIC.resolveLocaleTag(Locale("en", "GB")))
    }

    @Test
    fun `punctuation normalizer handles Spanish and English commands while protecting literal words and accents`() {
        // Spanish commands + accents + Ñ + Ü
        assertEquals(
            "Hola España, pingüino.\n¿Cómo estás?",
            VoicePunctuationNormalizer.normalize(
                "Hola España coma pingüino punto nueva línea abrir interrogación Cómo estás signo de interrogación",
                DictationLanguageMode.SPANISH
            )
        )

        // Spanish literal ambiguity: "un punto de vista" and "en coma" MUST NOT be replaced
        assertEquals(
            "Es un punto de vista muy claro y no está en coma.",
            VoicePunctuationNormalizer.normalize(
                "Es un punto de vista muy claro y no está en coma punto",
                DictationLanguageMode.SPANISH
            )
        )

        // English commands + literal "a period of time"
        assertEquals(
            "Hello world, after a period of time.\nAre you ready?",
            VoicePunctuationNormalizer.normalize(
                "Hello world comma after a period of time period new line Are you ready question mark",
                DictationLanguageMode.ENGLISH
            )
        )
    }

    @Test
    fun `long transcript is bounded to MAX_TRANSCRIPT_LENGTH and duplicate send taps are blocked`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val s1 = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        val longText = "a".repeat(VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH + 50)
        sm.onFinalResult(s1, longText)
        assertEquals(VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH, sm.state.draftTranscript.length)
        assertEquals(VoiceDictationError.TRANSCRIPT_TOO_LONG, sm.state.error)

        // Empty transcript cannot send
        sm.updateDraftTranscript("   ")
        assertFalse(sm.beginInsertion(isConnected = true))
        assertEquals(VoiceDictationError.EMPTY_TRANSCRIPT, sm.state.error)

        // Valid transcript: first send succeeds, immediate second tap is blocked
        sm.updateDraftTranscript("Hola")
        assertNull(sm.state.error)
        assertTrue(sm.beginInsertion(isConnected = true))
        assertEquals(VoiceDictationPhase.INSERTING, sm.state.phase)
        assertFalse(sm.beginInsertion(isConnected = true))
    }
}
