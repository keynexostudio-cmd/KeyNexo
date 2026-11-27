package com.androidremote.data.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.VoiceDictationError
import com.androidremote.domain.voice.VoiceRecognitionCapability
import java.util.Locale

/**
 * Android platform adapter around [SpeechRecognizer] (Phase D.4.6 Checkpoint A).
 *
 * Guarantees:
 * - Always inspects on-device availability first on API 31+ (`isOnDeviceRecognitionAvailable`).
 * - Uses `createOnDeviceSpeechRecognizer` when available; never silently falls back to a
 *   network-backed service without explicit caller/user consent.
 * - Destroys the recognizer cleanly on stop/cancel/background to guarantee zero background mic capture.
 * - Never records audio files, never saves transcript history, and never logs recognized speech.
 */
class AndroidSpeechRecognizerController(
    private val appContext: Context
) {
    interface Listener {
        fun onPartialTranscript(sessionId: Long, text: String)
        fun onEndOfSpeech(sessionId: Long)
        fun onFinalTranscript(sessionId: Long, text: String)
        fun onRecognitionError(sessionId: Long, error: VoiceDictationError)
    }

    private var activeRecognizer: SpeechRecognizer? = null
    private var activeSessionId: Long = -1L

    fun detectCapability(): VoiceRecognitionCapability {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
                    return VoiceRecognitionCapability.ON_DEVICE
                }
            } catch (_: Exception) {
            }
        }
        return try {
            if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                VoiceRecognitionCapability.NETWORK_OR_SYSTEM
            } else {
                VoiceRecognitionCapability.UNAVAILABLE
            }
        } catch (_: Exception) {
            VoiceRecognitionCapability.UNAVAILABLE
        }
    }

    /**
     * Must be called on the Android Main thread.
     */
    fun startListening(
        sessionId: Long,
        capability: VoiceRecognitionCapability,
        languageMode: DictationLanguageMode,
        listener: Listener
    ): Boolean {
        destroyActiveRecognizer()
        val recognizer: SpeechRecognizer? = try {
            when (capability) {
                VoiceRecognitionCapability.ON_DEVICE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
                    ) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    } else {
                        null
                    }
                }
                VoiceRecognitionCapability.NETWORK_OR_SYSTEM -> {
                    if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                        SpeechRecognizer.createSpeechRecognizer(appContext)
                    } else {
                        null
                    }
                }
                VoiceRecognitionCapability.UNAVAILABLE -> null
            }
        } catch (_: Exception) {
            null
        }

        if (recognizer == null) {
            listener.onRecognitionError(sessionId, VoiceDictationError.UNAVAILABLE)
            return false
        }

        activeRecognizer = recognizer
        activeSessionId = sessionId

        val localeTag = languageMode.resolveLocaleTag(Locale.getDefault())
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (capability == VoiceRecognitionCapability.ON_DEVICE) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (activeSessionId == sessionId) {
                    listener.onEndOfSpeech(sessionId)
                }
            }

            override fun onError(error: Int) {
                if (activeSessionId != sessionId) return
                val mapped = when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceDictationError.PERMISSION_DENIED
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceDictationError.NO_SPEECH
                    SpeechRecognizer.ERROR_AUDIO -> VoiceDictationError.AUDIO_ERROR
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> VoiceDictationError.NETWORK_ERROR
                    else -> VoiceDictationError.SERVICE_ERROR
                }
                destroyActiveRecognizer()
                listener.onRecognitionError(sessionId, mapped)
            }

            override fun onResults(results: Bundle?) {
                if (activeSessionId != sessionId) return
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                destroyActiveRecognizer()
                listener.onFinalTranscript(sessionId, text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (activeSessionId != sessionId) return
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (partial.isNotBlank()) {
                    listener.onPartialTranscript(sessionId, partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        return try {
            recognizer.startListening(intent)
            true
        } catch (_: Exception) {
            destroyActiveRecognizer()
            listener.onRecognitionError(sessionId, VoiceDictationError.SERVICE_ERROR)
            false
        }
    }

    /**
     * Signals the recognizer to finish capturing audio and deliver final results.
     * Must be called on the Android Main thread.
     */
    fun stopListening() {
        try {
            activeRecognizer?.stopListening()
        } catch (_: Exception) {
        }
    }

    /**
     * Immediately aborts and destroys any active recognition session.
     * Must be called on the Android Main thread.
     */
    fun cancelAndDestroy() {
        activeSessionId = -1L
        destroyActiveRecognizer()
    }

    private fun destroyActiveRecognizer() {
        val current = activeRecognizer
        activeRecognizer = null
        if (current != null) {
            try {
                current.cancel()
            } catch (_: Exception) {
            }
            try {
                current.destroy()
            } catch (_: Exception) {
            }
        }
    }
}
