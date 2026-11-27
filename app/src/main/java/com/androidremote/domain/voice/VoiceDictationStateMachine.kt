package com.androidremote.domain.voice

/**
 * Pure-Kotlin deterministic state machine for Phase D.4.6 voice dictation.
 *
 * Guarantees:
 * - Single active session at a time (monotonic [sessionId]); no overlapping sessions.
 * - Ignores stale partial/final/error callbacks from earlier sessions.
 * - Ignores duplicate final callbacks within the same session.
 * - Never auto-transmits partial or final results to Windows; always transitions to REVIEW.
 * - Preserves existing draft text when a recoverable recognition error occurs.
 * - Enforces explicit user consent before starting a network-backed recognition service.
 * - Never logs recognized speech content.
 */
class VoiceDictationStateMachine(
    initialCapability: VoiceRecognitionCapability = VoiceRecognitionCapability.UNAVAILABLE,
    initialLanguageMode: DictationLanguageMode = DictationLanguageMode.DEFAULT,
    initialNetworkConsent: Boolean = false
) {
    private var nextSessionId: Long = 0L
    private var finalDeliveredForSession: Long = -1L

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
        state = state.copy(networkConsentGranted = true, error = null)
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
        if (state.phase == VoiceDictationPhase.LISTENING) {
            state = state.copy(phase = VoiceDictationPhase.PROCESSING)
            return 0L
        }
        if (state.phase == VoiceDictationPhase.PROCESSING) {
            // Second tap during processing cancels cleanly
            cancelRecognition(preserveDraft = state.draftTranscript.isNotBlank())
            return -1L
        }
        return requestStartRecognition(hasAudioPermission)
    }

    fun requestStartRecognition(hasAudioPermission: Boolean): Long {
        if (!hasAudioPermission) {
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                error = VoiceDictationError.PERMISSION_DENIED,
                partialTranscript = ""
            )
            return -1L
        }
        if (state.capability == VoiceRecognitionCapability.UNAVAILABLE) {
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                error = VoiceDictationError.UNAVAILABLE,
                partialTranscript = ""
            )
            return -1L
        }
        if (state.capability == VoiceRecognitionCapability.NETWORK_OR_SYSTEM && !state.networkConsentGranted) {
            state = state.copy(
                phase = VoiceDictationPhase.NEEDS_NETWORK_CONSENT,
                error = null,
                partialTranscript = ""
            )
            return -1L
        }
        val sessionId = ++nextSessionId
        finalDeliveredForSession = -1L
        state = state.copy(
            phase = VoiceDictationPhase.LISTENING,
            activeSessionId = sessionId,
            partialTranscript = "",
            error = null,
            insertionStatus = DictationInsertionStatus.NONE,
            transmittedChars = 0,
            totalCharsToTransmit = 0
        )
        return sessionId
    }

    fun onPartialResult(sessionId: Long, rawPartial: String): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (state.phase != VoiceDictationPhase.LISTENING && state.phase != VoiceDictationPhase.PROCESSING) {
            return state
        }
        state = state.copy(partialTranscript = rawPartial.trim())
        return state
    }

    fun onEndOfSpeech(sessionId: Long): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (state.phase == VoiceDictationPhase.LISTENING) {
            state = state.copy(phase = VoiceDictationPhase.PROCESSING)
        }
        return state
    }

    /**
     * Delivers final recognition result for [sessionId].
     * Ignores stale sessions and duplicate final callbacks.
     * Never transmits automatically — always moves to [VoiceDictationPhase.REVIEW].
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
            // Recoverable: keep any existing draft if user was retrying
            state = if (state.draftTranscript.isNotBlank()) {
                state.copy(
                    phase = VoiceDictationPhase.REVIEW,
                    partialTranscript = "",
                    error = VoiceDictationError.NO_SPEECH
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
            error = tooLongError,
            insertionStatus = DictationInsertionStatus.NONE
        )
        return state
    }

    fun onRecognitionError(sessionId: Long, error: VoiceDictationError): VoiceDictationUiState {
        if (sessionId != state.activeSessionId) return state
        if (finalDeliveredForSession == sessionId) return state
        finalDeliveredForSession = sessionId

        // Preserve any prior draft text on recoverable recognition error
        val nextPhase = if (state.draftTranscript.isNotBlank()) {
            VoiceDictationPhase.REVIEW
        } else {
            VoiceDictationPhase.ERROR
        }
        state = state.copy(
            phase = nextPhase,
            partialTranscript = "",
            error = error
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

    fun updateUnsupportedBluetoothChars(chars: List<Char>): VoiceDictationUiState {
        state = state.copy(unsupportedBluetoothChars = chars.distinct())
        return state
    }

    /**
     * Attempts to begin an explicit user-confirmed insertion into Windows.
     * Prevents duplicate sends while already inserting or with empty/over-limit text.
     */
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
        if (state.phase != VoiceDictationPhase.INSERTING) return state
        state = state.copy(
            transmittedChars = transmitted.coerceIn(0, total),
            totalCharsToTransmit = total
        )
        return state
    }

    fun onInsertionCompleted(transmitted: Int, total: Int): VoiceDictationUiState {
        state = state.copy(
            phase = VoiceDictationPhase.IDLE,
            partialTranscript = "",
            draftTranscript = "",
            error = null,
            unsupportedBluetoothChars = emptyList(),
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
        // Keep draft visible so the user sees what may or may not have been sent
        state = state.copy(
            phase = VoiceDictationPhase.REVIEW,
            error = error,
            insertionStatus = status,
            transmittedChars = transmitted,
            totalCharsToTransmit = total
        )
        return state
    }

    fun cancelRecognition(preserveDraft: Boolean = false): VoiceDictationUiState {
        // Bump sessionId so any late platform callback from the cancelled session is ignored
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
            unsupportedBluetoothChars = if (preserveDraft) state.unsupportedBluetoothChars else emptyList(),
            insertionStatus = DictationInsertionStatus.NONE
        )
        return state
    }

    fun discardAndClose(): VoiceDictationUiState = cancelRecognition(preserveDraft = false)

    fun onAppBackgrounded(): VoiceDictationUiState {
        if (state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.PROCESSING) {
            return cancelRecognition(preserveDraft = state.draftTranscript.isNotBlank())
        }
        return state
    }

    fun onPermissionRevoked(): VoiceDictationUiState {
        if (state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.PROCESSING) {
            nextSessionId++
            state = state.copy(
                phase = VoiceDictationPhase.ERROR,
                activeSessionId = nextSessionId,
                partialTranscript = "",
                error = VoiceDictationError.PERMISSION_DENIED
            )
        }
        return state
    }
}
