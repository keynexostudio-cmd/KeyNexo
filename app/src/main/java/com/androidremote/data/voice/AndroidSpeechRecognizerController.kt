package com.androidremote.data.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.SpeechErrorDetail
import com.androidremote.domain.voice.VoiceDictationError
import com.androidremote.domain.voice.VoiceRecognitionCapability
import java.util.Locale

/**
 * Resolved engine plan produced before starting a recognition session (Phase D.4.6.1 Checkpoint A).
 */
data class ResolvedSpeechEnginePlan(
    val capability: VoiceRecognitionCapability,
    val useOnDeviceRecognizer: Boolean,
    val localeTag: String,
    val supportsSegmentedSession: Boolean
)

/**
 * Android platform adapter around [SpeechRecognizer] (Phase D.4.6.1 Checkpoint A).
 *
 * Root-cause fixes over D.4.6:
 * - On Android 13+ (API 33+), uses `checkRecognitionSupport()` to verify whether the requested
 *   language (`es-CO` / `es-ES` / `en-US`) is ACTUALLY installed on-device before calling
 *   `createOnDeviceSpeechRecognizer()`. Previously, calling `createOnDeviceSpeechRecognizer()`
 *   without checking installed models caused immediate `ERROR_LANGUAGE_UNAVAILABLE (13)` or
 *   `ERROR_LANGUAGE_NOT_SUPPORTED (12)` / `ERROR_SERVER_DISCONNECTED (11)` masked as a generic error.
 * - Propagates the exact Android `SpeechRecognizer.ERROR_*` code and symbolic name.
 * - Never silently falls back to a network-backed recognizer without explicit user consent.
 * - Enables Android 13+ `EXTRA_SEGMENTED_SESSION` (`onSegmentResults`) where supported so genuinely
 *   finalized speech segments can be streamed safely during a single listening session.
 * - Destroys recognizers cleanly on stop/cancel/background to guarantee zero background mic capture.
 */
class AndroidSpeechRecognizerController(
    private val appContext: Context
) {
    interface Listener {
        fun onPartialTranscript(sessionId: Long, text: String)
        fun onSegmentFinalized(sessionId: Long, text: String)
        fun onEndOfSpeech(sessionId: Long)
        fun onFinalTranscript(sessionId: Long, text: String)
        fun onSegmentedSessionEnded(sessionId: Long)
        fun onRecognitionError(sessionId: Long, detail: SpeechErrorDetail, wasOnDeviceAttempt: Boolean)
    }

    private var activeRecognizer: SpeechRecognizer? = null
    private var activeSessionId: Long = -1L
    private var activeUsedOnDevice: Boolean = false
    private var activeSegmentedSession: Boolean = false
    private val cachedSupportPlans = HashMap<DictationLanguageMode, ResolvedSpeechEnginePlan>()

    fun clearCachedSupportPlans() {
        cachedSupportPlans.clear()
    }

    /**
     * Quick synchronous capability probe for Settings display.
     * Note: on API 33+, installed language models are verified asynchronously via [resolveEnginePlan].
     */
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

    fun isStandardSystemRecognizerAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(appContext)
    } catch (_: Exception) {
        false
    }

    /**
     * Verifies actual language support on Android 13+ (API 33+) via `checkRecognitionSupport`
     * before selecting on-device vs standard system recognition.
     * Must be called on the Android Main thread.
     */
    fun resolveEnginePlan(
        languageMode: DictationLanguageMode,
        forceStandardSystem: Boolean = false,
        disableSegmentedSession: Boolean = false,
        onResolved: (ResolvedSpeechEnginePlan) -> Unit
    ) {
        val preferredChain = languageMode.preferredLocaleChain(Locale.getDefault())
        val defaultLocale = preferredChain.first()
        val standardAvailable = isStandardSystemRecognizerAvailable()
        val allowSegmented = !disableSegmentedSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val onDeviceApiAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        } catch (_: Exception) {
            false
        }

        if (forceStandardSystem || !onDeviceApiAvailable) {
            if (standardAvailable) {
                onResolved(
                    ResolvedSpeechEnginePlan(
                        capability = VoiceRecognitionCapability.NETWORK_OR_SYSTEM,
                        useOnDeviceRecognizer = false,
                        localeTag = defaultLocale,
                        supportsSegmentedSession = allowSegmented
                    )
                )
            } else {
                onResolved(
                    ResolvedSpeechEnginePlan(
                        capability = VoiceRecognitionCapability.UNAVAILABLE,
                        useOnDeviceRecognizer = false,
                        localeTag = defaultLocale,
                        supportsSegmentedSession = false
                    )
                )
            }
            return
        }

        cachedSupportPlans[languageMode]?.let { cached ->
            onResolved(cached.copy(supportsSegmentedSession = cached.supportsSegmentedSession && allowSegmented))
            return
        }

        // API 33+: verify installedOnDeviceLanguages so we never blindly launch an uninstalled model
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            var probeRecognizer: SpeechRecognizer? = null
            try {
                probeRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                val probeIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, defaultLocale)
                }
                val executor = ContextCompat.getMainExecutor(appContext)
                probeRecognizer.checkRecognitionSupport(
                    probeIntent,
                    executor,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                            safeDestroy(probeRecognizer)
                            val installed = recognitionSupport.installedOnDeviceLanguages
                            val matchedInstalled = DictationLanguageMode.matchBestSupportedLocale(
                                preferredChain = preferredChain,
                                availableTags = installed
                            )
                            if (matchedInstalled != null) {
                                val resolved = ResolvedSpeechEnginePlan(
                                    capability = VoiceRecognitionCapability.ON_DEVICE,
                                    useOnDeviceRecognizer = true,
                                    localeTag = matchedInstalled,
                                    supportsSegmentedSession = allowSegmented
                                )
                                cachedSupportPlans[languageMode] = resolved
                                onResolved(resolved)
                            } else if (standardAvailable) {
                                // On-device engine exists, but language model is NOT installed locally
                                val onlineMatch = DictationLanguageMode.matchBestSupportedLocale(
                                    preferredChain = preferredChain,
                                    availableTags = recognitionSupport.onlineLanguages
                                ) ?: defaultLocale
                                val resolved = ResolvedSpeechEnginePlan(
                                    capability = VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING,
                                    useOnDeviceRecognizer = false,
                                    localeTag = onlineMatch,
                                    supportsSegmentedSession = allowSegmented
                                )
                                cachedSupportPlans[languageMode] = resolved
                                onResolved(resolved)
                            } else {
                                onResolved(
                                    ResolvedSpeechEnginePlan(
                                        capability = VoiceRecognitionCapability.UNAVAILABLE,
                                        useOnDeviceRecognizer = false,
                                        localeTag = defaultLocale,
                                        supportsSegmentedSession = false
                                    )
                                )
                            }
                        }

                        override fun onError(error: Int) {
                            safeDestroy(probeRecognizer)
                            if (standardAvailable) {
                                onResolved(
                                    ResolvedSpeechEnginePlan(
                                        capability = VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING,
                                        useOnDeviceRecognizer = false,
                                        localeTag = defaultLocale,
                                        supportsSegmentedSession = true
                                    )
                                )
                            } else {
                                onResolved(
                                    ResolvedSpeechEnginePlan(
                                        capability = VoiceRecognitionCapability.UNAVAILABLE,
                                        useOnDeviceRecognizer = false,
                                        localeTag = defaultLocale,
                                        supportsSegmentedSession = false
                                    )
                                )
                            }
                        }
                    }
                )
                return
            } catch (_: Exception) {
                safeDestroy(probeRecognizer)
            }
        }

        // API 31-32 fallback: try on-device directly; runtime errors (11/12/13) will trigger explicit consent fallback
        onResolved(
            ResolvedSpeechEnginePlan(
                capability = VoiceRecognitionCapability.ON_DEVICE,
                useOnDeviceRecognizer = true,
                localeTag = defaultLocale,
                supportsSegmentedSession = false
            )
        )
    }

    /**
     * Must be called on the Android Main thread.
     */
    fun startListening(
        sessionId: Long,
        plan: ResolvedSpeechEnginePlan,
        listener: Listener
    ): Boolean {
        destroyActiveRecognizer()
        val recognizer: SpeechRecognizer? = try {
            if (plan.useOnDeviceRecognizer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
            } else if (isStandardSystemRecognizerAvailable()) {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

        if (recognizer == null) {
            listener.onRecognitionError(
                sessionId = sessionId,
                detail = SpeechErrorDetail(-1, "RECOGNIZER_CREATE_FAILED", VoiceDictationError.UNAVAILABLE),
                wasOnDeviceAttempt = plan.useOnDeviceRecognizer
            )
            return false
        }

        activeRecognizer = recognizer
        activeSessionId = sessionId
        activeUsedOnDevice = plan.useOnDeviceRecognizer
        activeSegmentedSession = plan.supportsSegmentedSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, plan.localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, plan.localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (plan.useOnDeviceRecognizer) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            if (activeSegmentedSession && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS
                )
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
                val wasOnDevice = activeUsedOnDevice
                val detail = SpeechErrorDetail.fromAndroidErrorCode(error)
                destroyActiveRecognizer()
                listener.onRecognitionError(sessionId, detail, wasOnDevice)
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

            override fun onSegmentResults(segmentResults: Bundle) {
                if (activeSessionId != sessionId) return
                val segment = segmentResults
                    .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                if (segment.isNotBlank()) {
                    listener.onSegmentFinalized(sessionId, segment)
                }
            }

            override fun onEndOfSegmentedSession() {
                if (activeSessionId != sessionId) return
                destroyActiveRecognizer()
                listener.onSegmentedSessionEnded(sessionId)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        return try {
            recognizer.startListening(intent)
            true
        } catch (e: Exception) {
            val wasOnDevice = activeUsedOnDevice
            destroyActiveRecognizer()
            listener.onRecognitionError(
                sessionId = sessionId,
                detail = SpeechErrorDetail(-2, "START_LISTENING_EXCEPTION_${e.javaClass.simpleName}", VoiceDictationError.SERVICE_ERROR),
                wasOnDeviceAttempt = wasOnDevice
            )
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
        activeUsedOnDevice = false
        activeSegmentedSession = false
        safeDestroy(current)
    }

    private fun safeDestroy(recognizer: SpeechRecognizer?) {
        if (recognizer == null) return
        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }
        try {
            recognizer.destroy()
        } catch (_: Exception) {
        }
    }
}
