package com.androidremote.domain.voice

/**
 * Bounded, single-shot recovery action for SpeechRecognizer errors (Phase D.4.6.3 Checkpoint A).
 * Guarantees zero infinite retry loops and never silently switches to network without consent.
 */
enum class SpeechRecoveryAction {
    NONE,
    REQUEST_NETWORK_CONSENT,
    RETRY_ONCE_CONSENTED_STANDARD_RECOGNIZER,
    RETRY_ONCE_RECREATED_FRESH_NO_SEGMENTED
}

/**
 * Pure-Kotlin deterministic state machine for Phase D.4.6 / D.4.6.1 / D.4.6.3 voice dictation.
 *
 * Guarantees:
 * - Single active session at a time (monotonic [sessionId]); no overlapping sessions.
 * - Ignores stale partial/final/segment/error callbacks from earlier sessions.
 * - Ignores duplicate final callbacks within the same session.
 * - Never auto-transmits unstable partial results.
 * - Propagates exact Android [SpeechErrorDetail] (code + symbolic constant) on errors.
 * - Enforces explicit user consent before starting a network-backed recognition service
 *   (including when an on-device engine lacks the requested language model).
 * - Never logs recognized speech content.
 */
class VoiceDictationStateMachine(
    initialCapability: VoiceRecognitionCapability = VoiceRecognitionCapability.UNAVAILABLE,
    initialLanguageMode: DictationLanguageMode = DictationLanguageMode.DEFAULT,
    initialNetworkConsent: Boolean = false,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var nextSessionId: Long = 0L
    private var nextSegmentSequenceId: Long = 0L
    private var finalDeliveredForSession: Long = -1L
    private var lastSegmentTextForSession: String? = null
    private var lastSegmentSessionId: Long = -1L
    private var lastSegmentTimestampMs: Long = Long.MIN_VALUE
    private var recoveryAttemptedForCurrentTap: Boolean = false
    private var lastRecoveryAction: SpeechRecoveryAction = SpeechRecoveryAction.NONE
    private var userStoppedSessionId: Long = -1L

    val pendingRecoveryAction: SpeechRecoveryAction get() = lastRecoveryAction

    var diagnostics: VoiceDictationDiagnostics = VoiceDictationDiagnostics()
        private set

    var state: VoiceDictationUiState = VoiceDictationUiState(
        phase = VoiceDictationPhase.IDLE,
        capability = initialCapability,
        languageMode = initialLanguageMode,
        networkConsentGranted = initialNetworkConsent
    )
        private set

    fun updateCapability(capability: VoiceRecognitionCapability): VoiceDictationUiState {
        state = state.copy(capability = capability)
        return state
    }

    fun updateLanguageMode(mode: DictationLanguageMode): VoiceDictationUiState {
        state = state.copy(languageMode = mode)
        return state
    }

    fun updatePunctuationCommandsEnabled(enabled: Boolean): VoiceDictationUiState {
        state = state.copy(punctuationCommandsEnabled = enabled)
        return state
    }

    fun grantNetworkConsent(): VoiceDictationUiState {
        state = state.copy(
            networkConsentGranted = true,
            usingStandardSystemFallback = true,
            error = null,
            lastErrorDetail = null
        )
        return state
    }

    /**
     * Evaluates a user tap on the Microphone button (toggle behavior: tap to start, tap to stop).
     * Returns the resulting sessionId (>0) if a new recognition session should be started,
     * `0L` if an active listening session should be stopped, or `-1L` if blocked (consent/unavailable/permission).
     */
    fun onMicrophoneButtonTapped(hasAudioPermission: Boolean): Long {
        if (state.phase == VoiceDictationPhase.INSERTING) {
            return -1L
        }
        if (state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.STREAMING) {
            userStoppedSessionId = state.activeSessionId
            state = state.copy(phase = VoiceDictationPhase.PROCESSING)
            return 0L
        }
        if (state.phase == VoiceDictationPhase.PROCESSING) {
            cancelRecognition(preserveDraft = state.draftTranscript.isNotBlank())
            return -1L
        }
        return requestStartRecognition(hasAudioPermission)
    }

    fun requestStartRecognition(
        hasAudioPermission: Boolean,
        resolvedLocaleTag: String? = state.resolvedLocaleTag,
        segmentedSessionActive: Boolean = false,
        isAutomaticRecovery: Boolean = false
    ): Long {
        if (!isAutomaticRecovery) {
            recoveryAttemptedForCurrentTap = false
        }
        lastRecoveryAction = SpeechRecoveryAction.NONE
        if (!hasAudioPermission) {
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                error = VoiceDictationError.PERMISSION_DENIED,
                lastErrorDetail = SpeechErrorDetail.fromAndroidErrorCode(9),
                partialTranscript = ""
            )
            return -1L
        }
        if (state.capability == VoiceRecognitionCapability.UNAVAILABLE) {
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                error = VoiceDictationError.UNAVAILABLE,
                lastErrorDetail = null,
                partialTranscript = ""
            )
            return -1L
        }
        val requiresConsent = (state.capability == VoiceRecognitionCapability.NETWORK_OR_SYSTEM ||
            state.capability == VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING) &&
            !state.networkConsentGranted
        if (requiresConsent) {
            state = state.copy(
                phase = VoiceDictationPhase.NEEDS_NETWORK_CONSENT,
                error = null,
                lastErrorDetail = null,
                partialTranscript = ""
            )
            return -1L
        }
        val sessionId = ++nextSessionId
        finalDeliveredForSession = -1L
        userStoppedSessionId = -1L
        lastSegmentTextForSession = null
        lastSegmentSessionId = -1L
        state = state.copy(
            phase = VoiceDictationPhase.LISTENING,
            activeSessionId = sessionId,
            resolvedLocaleTag = resolvedLocaleTag,
            segmentedSessionActive = segmentedSessionActive,
            partialTranscript = "",
            error = null,
            lastErrorDetail = null,
            insertionStatus = DictationInsertionStatus.NONE,
            transmittedChars = 0,
            totalCharsToTransmit = 0
        )
        return sessionId
    }

    fun onPartialResult(sessionId: Long, rawPartial: String): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (state.phase != VoiceDictationPhase.LISTENING &&
            state.phase != VoiceDictationPhase.STREAMING &&
            state.phase != VoiceDictationPhase.PROCESSING
        ) {
            return state
        }
        state = state.copy(partialTranscript = rawPartial.trim())
        return state
    }

    fun markUserStopRequested(sessionId: Long = state.activeSessionId) {
        if (sessionId > 0L && sessionId == state.activeSessionId) {
            userStoppedSessionId = sessionId
        }
    }

    fun onEndOfSpeech(sessionId: Long): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.STREAMING) {
            state = state.copy(phase = VoiceDictationPhase.PROCESSING)
        }
        return state
    }

    /**
     * Handles a genuinely finalized speech segment during an Android 13+ segmented session.
     *
     * Phase D.4.6.2 integrity fix:
     * - Never drops genuine short words (`y`, `a`, `o`, `de`, `en`, `que`, `la`, `el`) or
     *   intentionally repeated words spoken after a natural pause (> 250 ms).
     * - Only suppresses immediate duplicate callbacks arriving within [DUPLICATE_CALLBACK_WINDOW_MS]
     *   for the exact same session and normalized text.
     */
    fun onSegmentFinalized(sessionId: Long, rawSegment: String): String? {
        if (sessionId != state.activeSessionId) return null
        diagnostics = diagnostics.copy(
            recognitionSegmentsReceived = diagnostics.recognitionSegmentsReceived + 1
        )
        val normalized = VoicePunctuationNormalizer.normalize(
            rawText = rawSegment,
            languageMode = state.languageMode,
            enablePunctuationCommands = state.punctuationCommandsEnabled
        )
        if (normalized.isEmpty()) return null

        val nowMs = clockMs()
        val isImmediateDuplicate = lastSegmentSessionId == sessionId &&
            lastSegmentTextForSession == normalized &&
            (nowMs - lastSegmentTimestampMs) in 0L..DUPLICATE_CALLBACK_WINDOW_MS
        if (isImmediateDuplicate) {
            diagnostics = diagnostics.copy(
                duplicateCallbacksSuppressed = diagnostics.duplicateCallbacksSuppressed + 1
            )
            return null
        }

        lastSegmentSessionId = sessionId
        lastSegmentTextForSession = normalized
        lastSegmentTimestampMs = nowMs
        val seqId = ++nextSegmentSequenceId
        diagnostics = diagnostics.copy(
            finalizedSegmentsAccepted = diagnostics.finalizedSegmentsAccepted + 1,
            lastSegmentSequenceId = seqId,
            committedChars = diagnostics.committedChars + normalized.length
        )
        state = state.copy(
            phase = VoiceDictationPhase.STREAMING,
            partialTranscript = "",
            lastCommittedText = normalized,
            committedSegmentCount = state.committedSegmentCount + 1,
            error = null,
            lastErrorDetail = null
        )
        return normalized
    }

    fun onSegmentedSessionEnded(sessionId: Long): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        state = state.copy(
            phase = VoiceDictationPhase.PAUSED,
            partialTranscript = "",
            segmentedSessionActive = false
        )
        return state
    }

    /**
     * Delivers final recognition result for [sessionId].
     * Ignores stale sessions and duplicate final callbacks.
     * Preserves backward compatibility with review mode while also returning normalized text
     * for inline finalized-segment insertion.
     */
    fun onFinalResult(sessionId: Long, rawFinal: String): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (finalDeliveredForSession == sessionId) return state
        finalDeliveredForSession = sessionId

        val normalized = VoicePunctuationNormalizer.normalize(
            rawText = rawFinal,
            languageMode = state.languageMode,
            enablePunctuationCommands = state.punctuationCommandsEnabled
        )
        if (normalized.isEmpty()) {
            val wasIntentionalStop = sessionId == userStoppedSessionId
            state = if (state.draftTranscript.isNotBlank()) {
                state.copy(
                    phase = VoiceDictationPhase.REVIEW,
                    partialTranscript = "",
                    error = if (wasIntentionalStop) null else VoiceDictationError.NO_SPEECH,
                    lastErrorDetail = null
                )
            } else if (wasIntentionalStop) {
                state.copy(
                    phase = VoiceDictationPhase.IDLE,
                    activeSessionId = 0L,
                    partialTranscript = "",
                    error = null,
                    lastErrorDetail = null
                )
            } else {
                state.copy(
                    phase = VoiceDictationPhase.ERROR,
                    partialTranscript = "",
                    error = VoiceDictationError.NO_SPEECH
                )
            }
            return state
        }

        val bounded = normalized.take(VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH)
        val tooLongError = if (normalized.length > VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH) {
            VoiceDictationError.TRANSCRIPT_TOO_LONG
        } else {
            null
        }
        state = state.copy(
            phase = VoiceDictationPhase.REVIEW,
            partialTranscript = "",
            draftTranscript = bounded,
            lastCommittedText = bounded,
            committedSegmentCount = state.committedSegmentCount + 1,
            error = tooLongError,
            lastErrorDetail = null,
            insertionStatus = DictationInsertionStatus.NONE
        )
        return state
    }

    fun onRecognitionError(sessionId: Long, error: VoiceDictationError): VoiceDictationUiState =
        onRecognitionErrorDetail(
            sessionId = sessionId,
            detail = SpeechErrorDetail(-1, error.name, error),
            wasOnDeviceAttempt = false,
            standardRecognizerAvailable = false
        )

    /**
     * Handles an Android SpeechRecognizer error with its exact error code and symbolic name.
     * If an on-device attempt failed due to missing language/service binding (codes 11/12/13/14)
     * and the standard system recognizer is available without prior consent, transitions cleanly
     * to [VoiceDictationPhase.NEEDS_NETWORK_CONSENT] instead of looping in a broken state.
     */
    fun onRecognitionErrorDetail(
        sessionId: Long,
        detail: SpeechErrorDetail,
        wasOnDeviceAttempt: Boolean,
        standardRecognizerAvailable: Boolean
    ): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (finalDeliveredForSession == sessionId) return state
        finalDeliveredForSession = sessionId
        lastRecoveryAction = SpeechRecoveryAction.NONE

        // Fase D.5.3.9.2: cancelación / detención intencional por el usuario antes o durante la escucha.
        // Suprimir ERROR_NO_MATCH (7), ERROR_SPEECH_TIMEOUT (6), ERROR_CLIENT (5) y NO_SPEECH para no
        // mostrar mensajes de error falsos al cancelar deliberadamente.
        val isIntentionalCancellationTerminalError = sessionId == userStoppedSessionId &&
            (detail.code == 7 || detail.code == 6 || detail.code == 5 || detail.mappedError == VoiceDictationError.NO_SPEECH)
        if (isIntentionalCancellationTerminalError) {
            userStoppedSessionId = -1L
            state = if (state.draftTranscript.isNotBlank()) {
                state.copy(
                    phase = VoiceDictationPhase.REVIEW,
                    partialTranscript = "",
                    error = null,
                    lastErrorDetail = null
                )
            } else {
                state.copy(
                    phase = VoiceDictationPhase.IDLE,
                    activeSessionId = 0L,
                    partialTranscript = "",
                    error = null,
                    lastErrorDetail = null
                )
            }
            return state
        }

        diagnostics = diagnostics.copy(
            errorCount = diagnostics.errorCount + 1,
            lastErrorCode = detail.code
        )

        // Case 1: On-device failed with language/binding error (11/12/13/14)
        if (wasOnDeviceAttempt &&
            SpeechErrorDetail.isOnDeviceLanguageOrBindingFailure(detail.code) &&
            standardRecognizerAvailable
        ) {
            if (!state.networkConsentGranted) {
                lastRecoveryAction = SpeechRecoveryAction.REQUEST_NETWORK_CONSENT
                state = state.copy(
                    phase = VoiceDictationPhase.NEEDS_NETWORK_CONSENT,
                    capability = VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING,
                    partialTranscript = "",
                    error = detail.mappedError,
                    lastErrorDetail = detail
                )
                return state
            }
            // User ALREADY granted explicit consent previously: recover ONCE on standard recognizer
            if (!recoveryAttemptedForCurrentTap) {
                recoveryAttemptedForCurrentTap = true
                lastRecoveryAction = SpeechRecoveryAction.RETRY_ONCE_CONSENTED_STANDARD_RECOGNIZER
                state = state.copy(
                    phase = VoiceDictationPhase.PROCESSING,
                    capability = VoiceRecognitionCapability.NETWORK_OR_SYSTEM,
                    usingStandardSystemFallback = true,
                    partialTranscript = "",
                    error = null,
                    lastErrorDetail = detail
                )
                return state
            }
        }

        // Case 2: Standard recognizer disconnected (Error 11) or busy (Error 8) -> recreate ONCE without segmented mode
        if (!wasOnDeviceAttempt &&
            (detail.code == 11 || detail.code == 8) &&
            standardRecognizerAvailable &&
            !recoveryAttemptedForCurrentTap
        ) {
            recoveryAttemptedForCurrentTap = true
            lastRecoveryAction = SpeechRecoveryAction.RETRY_ONCE_RECREATED_FRESH_NO_SEGMENTED
            state = state.copy(
                phase = VoiceDictationPhase.PROCESSING,
                partialTranscript = "",
                segmentedSessionActive = false,
                error = null,
                lastErrorDetail = detail
            )
            return state
        }

        val nextPhase = if (state.draftTranscript.isNotBlank()) {
            VoiceDictationPhase.REVIEW
        } else {
            VoiceDictationPhase.ERROR
        }
        state = state.copy(
            phase = nextPhase,
            partialTranscript = "",
            error = detail.mappedError,
            lastErrorDetail = detail
        )
        return state
    }

    fun updateDraftTranscript(editedText: String): VoiceDictationUiState {
        if (state.phase == VoiceDictationPhase.INSERTING) return state
        val clipped = editedText.take(VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH)
        val err = if (editedText.length > VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH) {
            VoiceDictationError.TRANSCRIPT_TOO_LONG
        } else {
            null
        }
        state = state.copy(
            draftTranscript = clipped,
            error = err
        )
        return state
    }

    fun updateUnsupportedBluetoothChars(chars: List<Char>, blockedText: String = ""): VoiceDictationUiState {
        state = state.copy(
            unsupportedBluetoothChars = chars.distinct(),
            pendingBluetoothBlockedText = if (chars.isNotEmpty()) blockedText else ""
        )
        return state
    }

    fun beginInsertion(isConnected: Boolean): Boolean {
        if (state.phase == VoiceDictationPhase.INSERTING) return false
        if (!isConnected) {
            state = state.copy(error = VoiceDictationError.DISCONNECTED)
            return false
        }
        val text = state.draftTranscript.trim()
        if (text.isEmpty()) {
            state = state.copy(error = VoiceDictationError.EMPTY_TRANSCRIPT)
            return false
        }
        if (text.length > VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH) {
            state = state.copy(error = VoiceDictationError.TRANSCRIPT_TOO_LONG)
            return false
        }
        state = state.copy(
            phase = VoiceDictationPhase.INSERTING,
            error = null,
            insertionStatus = DictationInsertionStatus.QUEUED_TRANSMITTING,
            transmittedChars = 0,
            totalCharsToTransmit = text.length
        )
        return true
    }

    fun onInsertionProgress(transmitted: Int, total: Int): VoiceDictationUiState {
        if (state.phase != VoiceDictationPhase.INSERTING && state.phase != VoiceDictationPhase.STREAMING) return state
        state = state.copy(
            transmittedChars = transmitted.coerceIn(0, total),
            totalCharsToTransmit = total
        )
        return state
    }

    fun onInsertionCompleted(transmitted: Int, total: Int, keepListening: Boolean = false): VoiceDictationUiState {
        state = state.copy(
            phase = if (keepListening) VoiceDictationPhase.STREAMING else VoiceDictationPhase.IDLE,
            partialTranscript = "",
            draftTranscript = "",
            error = null,
            lastErrorDetail = null,
            unsupportedBluetoothChars = emptyList(),
            pendingBluetoothBlockedText = "",
            insertionStatus = DictationInsertionStatus.TRANSMITTED,
            transmittedChars = transmitted,
            totalCharsToTransmit = total
        )
        return state
    }

    fun onInsertionFailed(transmitted: Int, total: Int, error: VoiceDictationError): VoiceDictationUiState {
        val status = if (transmitted > 0) {
            DictationInsertionStatus.PARTIALLY_TRANSMITTED
        } else {
            DictationInsertionStatus.FAILED
        }
        state = state.copy(
            phase = if (state.draftTranscript.isNotBlank()) VoiceDictationPhase.REVIEW else VoiceDictationPhase.ERROR,
            error = error,
            insertionStatus = status,
            transmittedChars = transmitted,
            totalCharsToTransmit = total
        )
        return state
    }

    fun cancelRecognition(preserveDraft: Boolean = false): VoiceDictationUiState {
        nextSessionId++
        state = state.copy(
            phase = if (preserveDraft && state.draftTranscript.isNotBlank()) {
                VoiceDictationPhase.REVIEW
            } else {
                VoiceDictationPhase.IDLE
            },
            activeSessionId = nextSessionId,
            partialTranscript = "",
            draftTranscript = if (preserveDraft) state.draftTranscript else "",
            error = null,
            lastErrorDetail = null,
            unsupportedBluetoothChars = if (preserveDraft) state.unsupportedBluetoothChars else emptyList(),
            pendingBluetoothBlockedText = if (preserveDraft) state.pendingBluetoothBlockedText else "",
            insertionStatus = DictationInsertionStatus.NONE
        )
        return state
    }

    fun discardAndClose(): VoiceDictationUiState = cancelRecognition(preserveDraft = false)

    fun onAppBackgrounded(): VoiceDictationUiState {
        if (state.phase == VoiceDictationPhase.LISTENING ||
            state.phase == VoiceDictationPhase.STREAMING ||
            state.phase == VoiceDictationPhase.PROCESSING
        ) {
            return cancelRecognition(preserveDraft = state.draftTranscript.isNotBlank())
        }
        return state
    }

    fun onPermissionRevoked(): VoiceDictationUiState {
        if (state.phase == VoiceDictationPhase.LISTENING ||
            state.phase == VoiceDictationPhase.STREAMING ||
            state.phase == VoiceDictationPhase.PROCESSING
        ) {
            nextSessionId++
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                activeSessionId = nextSessionId,
                partialTranscript = "",
                error = VoiceDictationError.PERMISSION_DENIED,
                lastErrorDetail = SpeechErrorDetail.fromAndroidErrorCode(9)
            )
        }
        return state
    }

    fun recordQueueAndTransmitMetrics(
        queuedCharsDelta: Int = 0,
        transmittedCharsDelta: Int = 0,
        queueDepth: Int = diagnostics.currentQueueDepth,
        transmissionDurationMs: Long = diagnostics.lastTransmissionDurationMs,
        errorCode: Int? = diagnostics.lastErrorCode,
        incrementError: Boolean = false
    ) {
        diagnostics = diagnostics.copy(
            queuedChars = (diagnostics.queuedChars + queuedCharsDelta).coerceAtLeast(0),
            transmittedChars = (diagnostics.transmittedChars + transmittedCharsDelta).coerceAtLeast(0),
            currentQueueDepth = queueDepth.coerceAtLeast(0),
            lastTransmissionDurationMs = transmissionDurationMs.coerceAtLeast(0L),
            errorCount = if (incrementError) diagnostics.errorCount + 1 else diagnostics.errorCount,
            lastErrorCode = errorCode
        )
    }

    companion object {
        const val DUPLICATE_CALLBACK_WINDOW_MS: Long = 250L
    }
}
