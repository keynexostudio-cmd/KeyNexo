package com.androidremote.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD463CheckpointAError11RecoveryTest {

    @Test
    fun `error 11 on on-device with prior network consent recovers ONCE on standard recognizer without infinite loop`() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            initialNetworkConsent = true
        )
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, resolvedLocaleTag = "es-CO")
        assertTrue(s1 > 0L)

        // First Error 11 on on-device -> recovers ONCE to consented standard recognizer
        sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(11),
            wasOnDeviceAttempt = true,
            standardRecognizerAvailable = true
        )
        assertEquals(SpeechRecoveryAction.RETRY_ONCE_CONSENTED_STANDARD_RECOGNIZER, sm.pendingRecoveryAction)
        assertTrue(sm.state.usingStandardSystemFallback)

        // Start automatic recovery session s2
        val s2 = sm.requestStartRecognition(
            hasAudioPermission = true,
            resolvedLocaleTag = "es-CO",
            isAutomaticRecovery = true
        )
        assertTrue(s2 > s1)

        // If s2 ALSO fails with Error 11 -> MUST stop cleanly (NO infinite loop!) and show exact error 11
        sm.onRecognitionErrorDetail(
            sessionId = s2,
            detail = SpeechErrorDetail.fromAndroidErrorCode(11),
            wasOnDeviceAttempt = false,
            standardRecognizerAvailable = true
        )
        assertEquals(SpeechRecoveryAction.NONE, sm.pendingRecoveryAction)
        assertEquals(VoiceDictationPhase.ERROR, sm.state.phase)
        assertEquals(11, sm.state.lastErrorDetail?.code)
        assertEquals("ERROR_SERVER_DISCONNECTED", sm.state.lastErrorDetail?.symbol)

        // Explicit new user tap resets recovery budget and allows clean retry
        val s3 = sm.requestStartRecognition(
            hasAudioPermission = true,
            resolvedLocaleTag = "es-CO",
            isAutomaticRecovery = false
        )
        assertTrue(s3 > s2)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
    }

    @Test
    fun `error 11 on on-device WITHOUT network consent never silently switches to network`() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            initialNetworkConsent = false
        )
        val s1 = sm.requestStartRecognition(hasAudioPermission = true)
        sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(11),
            wasOnDeviceAttempt = true,
            standardRecognizerAvailable = true
        )
        assertEquals(SpeechRecoveryAction.REQUEST_NETWORK_CONSENT, sm.pendingRecoveryAction)
        assertEquals(VoiceDictationPhase.NEEDS_NETWORK_CONSENT, sm.state.phase)
    }

    @Test
    fun `error 11 on standard segmented recognizer recreates ONCE without segmented session`() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.NETWORK_OR_SYSTEM,
            initialNetworkConsent = true
        )
        val s1 = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = true)
        sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(11),
            wasOnDeviceAttempt = false,
            standardRecognizerAvailable = true
        )
        assertEquals(SpeechRecoveryAction.RETRY_ONCE_RECREATED_FRESH_NO_SEGMENTED, sm.pendingRecoveryAction)
        assertEquals(false, sm.state.segmentedSessionActive)

        // Stale callback from s1 after recovery starts must be rejected
        val s2 = sm.requestStartRecognition(hasAudioPermission = true, segmentedSessionActive = false, isAutomaticRecovery = true)
        sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(11),
            wasOnDeviceAttempt = false,
            standardRecognizerAvailable = true
        )
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)
        assertEquals(s2, sm.state.activeSessionId)
    }
}
