package com.androidremote.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD461CheckpointARecognitionFixTest {

    @Test
    fun `exact Android SpeechRecognizer error codes map to distinct symbolic names and errors`() {
        val e12 = SpeechErrorDetail.fromAndroidErrorCode(12)
        assertEquals(12, e12.code)
        assertEquals("ERROR_LANGUAGE_NOT_SUPPORTED", e12.symbol)
        assertEquals(VoiceDictationError.LANGUAGE_NOT_SUPPORTED, e12.mappedError)
        assertEquals("12: ERROR_LANGUAGE_NOT_SUPPORTED", e12.diagnosticTag)

        val e13 = SpeechErrorDetail.fromAndroidErrorCode(13)
        assertEquals("ERROR_LANGUAGE_UNAVAILABLE", e13.symbol)
        assertEquals(VoiceDictationError.LANGUAGE_UNAVAILABLE, e13.mappedError)

        val e11 = SpeechErrorDetail.fromAndroidErrorCode(11)
        assertEquals("ERROR_SERVER_DISCONNECTED", e11.symbol)
        assertEquals(VoiceDictationError.SERVER_DISCONNECTED, e11.mappedError)

        val e8 = SpeechErrorDetail.fromAndroidErrorCode(8)
        assertEquals("ERROR_RECOGNIZER_BUSY", e8.symbol)
        assertEquals(VoiceDictationError.RECOGNIZER_BUSY, e8.mappedError)
    }

    @Test
    fun `locale matching prefers es-CO then falls back cleanly to es-ES or es`() {
        val spanishChain = DictationLanguageMode.SPANISH.preferredLocaleChain()
        assertEquals("es-CO", DictationLanguageMode.matchBestSupportedLocale(spanishChain, listOf("en-US", "es-ES", "es-CO")))
        assertEquals("es-ES", DictationLanguageMode.matchBestSupportedLocale(spanishChain, listOf("en-US", "es-ES")))
        assertEquals("es-MX", DictationLanguageMode.matchBestSupportedLocale(spanishChain, listOf("en-US", "es-MX")))
        assertNull(DictationLanguageMode.matchBestSupportedLocale(spanishChain, listOf("en-US", "fr-FR")))
    }

    @Test
    fun `on-device language unavailable triggers explicit consent instead of generic failure loop`() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            initialNetworkConsent = false
        )
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, resolvedLocaleTag = "es-CO")
        assertTrue(s1 > 0L)

        // Simulate Android 13-15 on-device recognizer returning ERROR_LANGUAGE_UNAVAILABLE (13)
        val next = sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(13),
            wasOnDeviceAttempt = true,
            standardRecognizerAvailable = true
        )
        assertEquals(VoiceDictationPhase.NEEDS_NETWORK_CONSENT, next.phase)
        assertEquals(VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING, next.capability)
        assertEquals(13, next.lastErrorDetail?.code)
        assertEquals("ERROR_LANGUAGE_UNAVAILABLE", next.lastErrorDetail?.symbol)

        // After user explicitly grants consent, next start succeeds cleanly
        sm.grantNetworkConsent()
        val s2 = sm.requestStartRecognition(hasAudioPermission = true, resolvedLocaleTag = "es-CO")
        assertTrue(s2 > s1)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
    }

    @Test
    fun `segmented session deduplicates identical consecutive segments and ignores stale sessions`() {
        val sm = VoiceDictationStateMachine(initialCapability = VoiceRecognitionCapability.ON_DEVICE)
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = true)
        val seg1 = sm.onSegmentFinalized(s1, "Hola mundo")
        assertEquals("Hola mundo", seg1)
        assertEquals(VoiceDictationPhase.STREAMING, sm.state.phase)
        assertEquals(1, sm.state.committedSegmentCount)

        // Duplicate callback for same segment ignored
        assertNull(sm.onSegmentFinalized(s1, "Hola mundo"))
        assertEquals(1, sm.state.committedSegmentCount)

        // Stale session ignored
        assertNull(sm.onSegmentFinalized(s1 - 1, "Otro texto"))

        // Second distinct segment accepted
        val seg2 = sm.onSegmentFinalized(s1, "cómo estás")
        assertEquals("cómo estás", seg2)
        assertEquals(2, sm.state.committedSegmentCount)
    }
}
