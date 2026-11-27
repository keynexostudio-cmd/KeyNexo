package com.androidremote.domain.voice

import java.util.Locale

/**
 * Dictation language preference (Phase D.4.6 / D.4.6.1), intentionally independent from the
 * predictive keyboard dictionary language setting.
 */
enum class DictationLanguageMode(val prefValue: String) {
    SPANISH("SPANISH"),
    ENGLISH("ENGLISH"),
    AUTOMATIC("AUTOMATIC");

    /**
     * Ordered preference list of BCP-47 locale tags to check against device-installed languages.
     */
    fun preferredLocaleChain(deviceLocale: Locale = Locale.getDefault()): List<String> = when (this) {
        SPANISH -> listOf("es-CO", "es-ES", "es-419", "es-US", "es")
        ENGLISH -> listOf("en-US", "en-GB", "en")
        AUTOMATIC -> {
            val lang = deviceLocale.language.lowercase(Locale.ROOT)
            if (lang == "en") listOf("en-US", "en-GB", "en")
            else listOf("es-CO", "es-ES", "es-419", "es-US", "es")
        }
    }

    fun resolveLocaleTag(deviceLocale: Locale = Locale.getDefault()): String =
        preferredLocaleChain(deviceLocale).first()

    fun fallbackLocaleTag(deviceLocale: Locale = Locale.getDefault()): String =
        preferredLocaleChain(deviceLocale).getOrElse(1) { resolveLocaleTag(deviceLocale) }

    companion object {
        val DEFAULT: DictationLanguageMode = SPANISH

        fun fromPrefValue(raw: String?): DictationLanguageMode =
            entries.firstOrNull { it.prefValue == raw } ?: DEFAULT

        /**
         * Matches the highest-priority preferred locale tag against a device's installed/supported
         * language list (case-insensitive, exact match first, then base-language prefix match).
         */
        fun matchBestSupportedLocale(
            preferredChain: List<String>,
            availableTags: Collection<String>
        ): String? {
            if (availableTags.isEmpty()) return null
            val normalizedAvailable = availableTags.map { it.replace('_', '-') }
            for (pref in preferredChain) {
                val exact = normalizedAvailable.firstOrNull { it.equals(pref, ignoreCase = true) }
                if (exact != null) return exact
            }
            val baseLang = preferredChain.firstOrNull()?.substringBefore('-')?.lowercase(Locale.ROOT) ?: return null
            return normalizedAvailable.firstOrNull {
                it.substringBefore('-').equals(baseLang, ignoreCase = true)
            }
        }
    }
}

/**
 * Honest classification of Android speech recognition availability on the current device.
 */
enum class VoiceRecognitionCapability {
    /** On-device recognition is available and the requested language is verified installed. */
    ON_DEVICE,

    /** On-device engine exists, but the requested language model is not installed locally; standard system recognizer may be used with consent. */
    ON_DEVICE_LANGUAGE_MISSING,

    /** Standard Android system recognition service is available, but may use network/cloud services. */
    NETWORK_OR_SYSTEM,

    /** No speech recognition service is available on this device. */
    UNAVAILABLE
}

/**
 * Deterministic UI phase for accessible voice dictation (Phase D.4.6.1 inline flow).
 */
enum class VoiceDictationPhase {
    IDLE,
    NEEDS_NETWORK_CONSENT,
    LISTENING,
    PROCESSING,
    STREAMING,
    PAUSED,
    REVIEW,
    INSERTING,
    ERROR
}

enum class VoiceDictationError {
    PERMISSION_DENIED,
    UNAVAILABLE,
    LANGUAGE_NOT_SUPPORTED,
    LANGUAGE_UNAVAILABLE,
    RECOGNIZER_BUSY,
    SERVER_DISCONNECTED,
    NO_SPEECH,
    AUDIO_ERROR,
    NETWORK_ERROR,
    CLIENT_ERROR,
    SERVICE_ERROR,
    DISCONNECTED,
    EMPTY_TRANSCRIPT,
    TRANSCRIPT_TOO_LONG,
    PARTIAL_INSERTION_FAILED
}

/**
 * Exact Android SpeechRecognizer error code + symbolic constant so failures are never masked
 * behind a single generic message (Phase D.4.6.1 Checkpoint A).
 */
data class SpeechErrorDetail(
    val code: Int,
    val symbol: String,
    val mappedError: VoiceDictationError
) {
    val diagnosticTag: String get() = "$code: $symbol"

    companion object {
        fun fromAndroidErrorCode(code: Int): SpeechErrorDetail = when (code) {
            1 -> SpeechErrorDetail(1, "ERROR_NETWORK_TIMEOUT", VoiceDictationError.NETWORK_ERROR)
            2 -> SpeechErrorDetail(2, "ERROR_NETWORK", VoiceDictationError.NETWORK_ERROR)
            3 -> SpeechErrorDetail(3, "ERROR_AUDIO", VoiceDictationError.AUDIO_ERROR)
            4 -> SpeechErrorDetail(4, "ERROR_SERVER", VoiceDictationError.SERVICE_ERROR)
            5 -> SpeechErrorDetail(5, "ERROR_CLIENT", VoiceDictationError.CLIENT_ERROR)
            6 -> SpeechErrorDetail(6, "ERROR_SPEECH_TIMEOUT", VoiceDictationError.NO_SPEECH)
            7 -> SpeechErrorDetail(7, "ERROR_NO_MATCH", VoiceDictationError.NO_SPEECH)
            8 -> SpeechErrorDetail(8, "ERROR_RECOGNIZER_BUSY", VoiceDictationError.RECOGNIZER_BUSY)
            9 -> SpeechErrorDetail(9, "ERROR_INSUFFICIENT_PERMISSIONS", VoiceDictationError.PERMISSION_DENIED)
            10 -> SpeechErrorDetail(10, "ERROR_TOO_MANY_REQUESTS", VoiceDictationError.SERVICE_ERROR)
            11 -> SpeechErrorDetail(11, "ERROR_SERVER_DISCONNECTED", VoiceDictationError.SERVER_DISCONNECTED)
            12 -> SpeechErrorDetail(12, "ERROR_LANGUAGE_NOT_SUPPORTED", VoiceDictationError.LANGUAGE_NOT_SUPPORTED)
            13 -> SpeechErrorDetail(13, "ERROR_LANGUAGE_UNAVAILABLE", VoiceDictationError.LANGUAGE_UNAVAILABLE)
            14 -> SpeechErrorDetail(14, "ERROR_CANNOT_CHECK_SUPPORT", VoiceDictationError.SERVICE_ERROR)
            15 -> SpeechErrorDetail(15, "ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS", VoiceDictationError.SERVICE_ERROR)
            else -> SpeechErrorDetail(code, "ERROR_UNKNOWN_$code", VoiceDictationError.SERVICE_ERROR)
        }

        fun isOnDeviceLanguageOrBindingFailure(code: Int): Boolean =
            code == 11 || code == 12 || code == 13 || code == 14
    }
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
 * Immutable UI state for Phase D.4.6 / D.4.6.1 voice dictation.
 * Never persisted to disk or written to logs.
 */
data class VoiceDictationUiState(
    val phase: VoiceDictationPhase = VoiceDictationPhase.IDLE,
    val capability: VoiceRecognitionCapability = VoiceRecognitionCapability.UNAVAILABLE,
    val languageMode: DictationLanguageMode = DictationLanguageMode.DEFAULT,
    val resolvedLocaleTag: String? = null,
    val usingStandardSystemFallback: Boolean = false,
    val segmentedSessionActive: Boolean = false,
    val punctuationCommandsEnabled: Boolean = true,
    val networkConsentGranted: Boolean = false,
    val activeSessionId: Long = 0L,
    val partialTranscript: String = "",
    val draftTranscript: String = "",
    val lastCommittedText: String = "",
    val committedSegmentCount: Int = 0,
    val error: VoiceDictationError? = null,
    val lastErrorDetail: SpeechErrorDetail? = null,
    val unsupportedBluetoothChars: List<Char> = emptyList(),
    val pendingBluetoothBlockedText: String = "",
    val insertionStatus: DictationInsertionStatus = DictationInsertionStatus.NONE,
    val transmittedChars: Int = 0,
    val totalCharsToTransmit: Int = 0
) {
    val isListening: Boolean get() = phase == VoiceDictationPhase.LISTENING || phase == VoiceDictationPhase.STREAMING
    val isProcessing: Boolean get() = phase == VoiceDictationPhase.PROCESSING
    val isInserting: Boolean get() = phase == VoiceDictationPhase.INSERTING
    val isInlineBarVisible: Boolean
        get() = phase == VoiceDictationPhase.LISTENING ||
            phase == VoiceDictationPhase.PROCESSING ||
            phase == VoiceDictationPhase.STREAMING ||
            phase == VoiceDictationPhase.INSERTING ||
            phase == VoiceDictationPhase.ERROR ||
            (phase == VoiceDictationPhase.PAUSED && (partialTranscript.isNotBlank() || lastCommittedText.isNotBlank() || error != null))

    companion object {
        const val MAX_TRANSCRIPT_LENGTH: Int = 500
    }
}
