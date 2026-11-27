package com.androidremote.domain.voice

import java.util.Locale

/**
 * Dictation language preference (Phase D.4.6), intentionally independent from the
 * predictive keyboard dictionary language setting.
 */
enum class DictationLanguageMode(val prefValue: String) {
    SPANISH("SPANISH"),
    ENGLISH("ENGLISH"),
    AUTOMATIC("AUTOMATIC");

    /**
     * Resolves the BCP-47 locale tag passed to Android's RecognizerIntent.
     * Prefers `es-CO` for Spanish and `en-US` for English; in AUTOMATIC mode, falls back
     * deterministically to `es-CO` or `en-US` based on the active locale.
     */
    fun resolveLocaleTag(deviceLocale: Locale = Locale.getDefault()): String = when (this) {
        SPANISH -> "es-CO"
        ENGLISH -> "en-US"
        AUTOMATIC -> {
            val lang = deviceLocale.language.lowercase(Locale.ROOT)
            when (lang) {
                "es" -> "es-CO"
                "en" -> "en-US"
                else -> "es-CO"
            }
        }
    }

    /**
     * Fallback BCP-47 locale tag if the preferred regional variant is unavailable on the device.
     */
    fun fallbackLocaleTag(deviceLocale: Locale = Locale.getDefault()): String = when (this) {
        SPANISH -> "es-ES"
        ENGLISH -> "en-US"
        AUTOMATIC -> if (deviceLocale.language.equals("en", ignoreCase = true)) "en-US" else "es-ES"
    }

    companion object {
        val DEFAULT: DictationLanguageMode = SPANISH

        fun fromPrefValue(raw: String?): DictationLanguageMode =
            entries.firstOrNull { it.prefValue == raw } ?: DEFAULT
    }
}

/**
 * Honest classification of Android speech recognition availability on the current device.
 */
enum class VoiceRecognitionCapability {
    /** Android API 31+ confirmed on-device recognition is available. */
    ON_DEVICE,

    /** System recognition service is available, but may use network/cloud services. */
    NETWORK_OR_SYSTEM,

    /** No speech recognition service is available on this device. */
    UNAVAILABLE
}

/**
 * Deterministic UI phase for accessible voice dictation.
 */
enum class VoiceDictationPhase {
    IDLE,
    NEEDS_NETWORK_CONSENT,
    LISTENING,
    PROCESSING,
    REVIEW,
    INSERTING,
    ERROR
}

enum class VoiceDictationError {
    PERMISSION_DENIED,
    UNAVAILABLE,
    NO_SPEECH,
    AUDIO_ERROR,
    NETWORK_ERROR,
    SERVICE_ERROR,
    DISCONNECTED,
    EMPTY_TRANSCRIPT,
    TRANSCRIPT_TOO_LONG,
    PARTIAL_INSERTION_FAILED
}

/**
 * Honest status for Windows text insertion (never claims guaranteed Windows receipt without protocol ACK).
 */
enum class DictationInsertionStatus {
    NONE,
    QUEUED_TRANSMITTING,
    TRANSMITTED,
    PARTIALLY_TRANSMITTED,
    FAILED
}

/**
 * Immutable UI state for Phase D.4.6 voice dictation.
 * Never persisted to disk or written to logs.
 */
data class VoiceDictationUiState(
    val phase: VoiceDictationPhase = VoiceDictationPhase.IDLE,
    val capability: VoiceRecognitionCapability = VoiceRecognitionCapability.UNAVAILABLE,
    val languageMode: DictationLanguageMode = DictationLanguageMode.DEFAULT,
    val punctuationCommandsEnabled: Boolean = true,
    val networkConsentGranted: Boolean = false,
    val activeSessionId: Long = 0L,
    val partialTranscript: String = "",
    val draftTranscript: String = "",
    val error: VoiceDictationError? = null,
    val unsupportedBluetoothChars: List<Char> = emptyList(),
    val insertionStatus: DictationInsertionStatus = DictationInsertionStatus.NONE,
    val transmittedChars: Int = 0,
    val totalCharsToTransmit: Int = 0
) {
    val isListening: Boolean get() = phase == VoiceDictationPhase.LISTENING
    val isProcessing: Boolean get() = phase == VoiceDictationPhase.PROCESSING
    val isInserting: Boolean get() = phase == VoiceDictationPhase.INSERTING
    val showReviewSheet: Boolean
        get() = phase == VoiceDictationPhase.REVIEW ||
            phase == VoiceDictationPhase.INSERTING ||
            (phase == VoiceDictationPhase.ERROR && draftTranscript.isNotBlank()) ||
            phase == VoiceDictationPhase.NEEDS_NETWORK_CONSENT

    companion object {
        const val MAX_TRANSCRIPT_LENGTH: Int = 500
    }
}
