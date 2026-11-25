package com.androidremote.ui.components

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.RequiresApi
import com.androidremote.domain.model.HapticEngine
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.HapticIntensity
import com.androidremote.domain.model.HapticScope

/**
 * Utilidad ligera y no bloqueante para respuesta háptica configurable con comparación A/B (Etapa C5.2-C4):
 * - Motor A (VIBRATION_EFFECT): VibrationEffect.createOneShot + VibrationAttributes.USAGE_TOUCH (API 33+).
 * - Motor B (NATIVE_HAPTIC_FEEDBACK): View.performHapticFeedback(KEYBOARD_TAP / LONG_PRESS).
 * Nunca dispara ambos motores para una misma pulsación y registra trazas bajo la etiqueta "HapticDiag".
 */
object HapticFeedbackHelper {

    private const val DIAG_TAG = "HapticDiag"

    @Volatile
    private var lastRequestMonoMs: Long = 0L

    @get:RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val touchVibrationAttributes: VibrationAttributes by lazy {
        VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_TOUCH)
            .build()
    }

    fun performKeyboardTap(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig,
        keyTag: String = "KEY",
        kbPos: String = "UNKNOWN",
        testLocation: String = "NA",
        pointerEvent: String? = null
    ) {
        val resolvedEvent = pointerEvent ?: "UP"
        val triggerName = config.triggerMode.name
        if (!config.enabled) {
            val (nowMonoMs, dtMs) = recordRequestTiming()
            Log.d(
                DIAG_TAG,
                "key=$keyTag trigger=$triggerName event=$resolvedEvent canceled=false kbPos=$kbPos testLocation=$testLocation engine=${config.engine.name} api=${Build.VERSION.SDK_INT} enabled=false intensity=${config.intensity.name} viewAttached=${view?.isAttachedToWindow == true} submitted=false reason=disabled monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }
        dispatchHaptic(
            context = context,
            view = view,
            config = config,
            strongConfirmation = false,
            keyTag = keyTag,
            kbPos = kbPos,
            testLocation = testLocation,
            pointerEvent = resolvedEvent,
            triggerModeTag = triggerName
        )
    }

    /**
     * Registra la cancelación de un gesto diagnóstico (Etapa C5.2-C12) sin disparar vibración.
     */
    fun logDiagnosticGestureCanceled(
        config: HapticFeedbackConfig,
        keyTag: String,
        pointerEvent: String,
        kbPos: String
    ) {
        val (nowMonoMs, dtMs) = recordRequestTiming()
        Log.d(
            DIAG_TAG,
            "key=$keyTag trigger=${config.triggerMode.name} event=$pointerEvent canceled=true kbPos=$kbPos testLocation=INSIDE engine=${config.engine.name} api=${Build.VERSION.SDK_INT} enabled=${config.enabled} intensity=${config.intensity.name} submitted=false monoMs=$nowMonoMs dtMs=$dtMs"
        )
    }

    fun performKeyboardConfirmation(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig,
        keyTag: String = "KEY_CONFIRM",
        kbPos: String = "UNKNOWN",
        testLocation: String = "NA",
        pointerEvent: String? = null
    ) {
        val resolvedEvent = pointerEvent ?: "UP"
        val triggerName = config.triggerMode.name
        if (!config.enabled) {
            val (nowMonoMs, dtMs) = recordRequestTiming()
            Log.d(
                DIAG_TAG,
                "key=$keyTag trigger=$triggerName event=$resolvedEvent canceled=false kbPos=$kbPos testLocation=$testLocation engine=${config.engine.name} api=${Build.VERSION.SDK_INT} enabled=false intensity=${config.intensity.name} viewAttached=${view?.isAttachedToWindow == true} submitted=false reason=disabled monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }
        dispatchHaptic(
            context = context,
            view = view,
            config = config,
            strongConfirmation = true,
            keyTag = keyTag,
            kbPos = kbPos,
            testLocation = testLocation,
            pointerEvent = resolvedEvent,
            triggerModeTag = triggerName
        )
    }

    fun performMouseButtonTap(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig,
        keyTag: String = "MOUSE_BTN"
    ) {
        if (!config.enabled || config.scope != HapticScope.KEYBOARD_AND_MOUSE_BUTTONS) return
        dispatchHaptic(context, view, config, strongConfirmation = false, keyTag = keyTag, kbPos = "NA", testLocation = "MOUSE")
    }

    fun performMouseButtonConfirmation(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig,
        keyTag: String = "MOUSE_LOCK"
    ) {
        if (!config.enabled || config.scope != HapticScope.KEYBOARD_AND_MOUSE_BUTTONS) return
        dispatchHaptic(context, view, config, strongConfirmation = true, keyTag = keyTag, kbPos = "NA", testLocation = "MOUSE")
    }

    fun performPreviewPulse(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig
    ) {
        dispatchHaptic(context, view, config, strongConfirmation = false, keyTag = "PREVIEW", kbPos = "SETTINGS", testLocation = "SETTINGS")
    }

    /**
     * Efectos predefinidos temporales para diagnóstico de compatibilidad háptica (Etapa C5.2-C9).
     * Independientes de Motor A / Motor B y sin duración ni amplitud personalizadas.
     */
    enum class PredefinedDiagnosticEffect(
        val buttonLabel: String,
        val effectName: String,
        val effectId: Int
    ) {
        CLICK("TEST CLICK", "EFFECT_CLICK", 0),
        TICK("TEST TICK", "EFFECT_TICK", 2),
        HEAVY_CLICK("TEST HEAVY CLICK", "EFFECT_HEAVY_CLICK", 5)
    }

    /**
     * Ejecuta exactamente un efecto predefinido de Android (API 29+: VibrationEffect.createPredefined)
     * con VibrationAttributes.USAGE_TOUCH en API 33+, registrando trazas completas bajo HapticDiag.
     */
    fun performPredefinedEffectDiagnostic(
        context: Context,
        view: View?,
        effectType: PredefinedDiagnosticEffect,
        kbPos: String
    ) {
        val (nowMonoMs, dtMs) = recordRequestTiming()
        val attached = view?.isAttachedToWindow == true
        val winFocus = view?.hasWindowFocus() == true
        val manufacturer = Build.MANUFACTURER ?: "unknown"
        val model = Build.MODEL ?: "unknown"

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Log.w(
                DIAG_TAG,
                "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=${effectType.effectId} manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus vibratorAvail=false submitted=false reason=api_below_29 monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        val sysHaptic = isSystemHapticEnabled(context)
        if (!sysHaptic) {
            Log.d(
                DIAG_TAG,
                "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=${effectType.effectId} manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus sysHaptic=false vibratorAvail=false submitted=false reason=system_disabled monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        val vibrator = resolveVibrator(context)
        if (vibrator == null) {
            Log.w(
                DIAG_TAG,
                "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=${effectType.effectId} manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus vibratorAvail=false submitted=false reason=null_vibrator monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        try {
            val hasVibrator = vibrator.hasVibrator()
            if (!hasVibrator) {
                Log.w(
                    DIAG_TAG,
                    "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=${effectType.effectId} manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus vibratorAvail=false submitted=false reason=no_vibrator monoMs=$nowMonoMs dtMs=$dtMs"
                )
                return
            }

            val predefinedId = when (effectType) {
                PredefinedDiagnosticEffect.CLICK -> VibrationEffect.EFFECT_CLICK
                PredefinedDiagnosticEffect.TICK -> VibrationEffect.EFFECT_TICK
                PredefinedDiagnosticEffect.HEAVY_CLICK -> VibrationEffect.EFFECT_HEAVY_CLICK
            }
            val effect = VibrationEffect.createPredefined(predefinedId)

            val attributesPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, touchVibrationAttributes)
                "USAGE_TOUCH"
            } else {
                vibrator.vibrate(effect)
                "LEGACY"
            }

            Log.d(
                DIAG_TAG,
                "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=$predefinedId manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus vibratorAvail=true attributes=$attributesPath submitted=true monoMs=$nowMonoMs dtMs=$dtMs"
            )
        } catch (e: Exception) {
            Log.w(
                DIAG_TAG,
                "key=DIAG_PREDEFINED effect=${effectType.effectName} effectId=${effectType.effectId} manufacturer=$manufacturer model=$model api=${Build.VERSION.SDK_INT} kbPos=$kbPos viewAttached=$attached winFocus=$winFocus vibratorAvail=true submitted=false ex=${e.javaClass.simpleName}:${e.message} monoMs=$nowMonoMs dtMs=$dtMs"
            )
        }
    }

    private fun recordRequestTiming(): Pair<Long, Long> {
        val nowMonoMs = SystemClock.elapsedRealtime()
        val prevMonoMs = lastRequestMonoMs
        val dtMs = if (prevMonoMs > 0L) nowMonoMs - prevMonoMs else -1L
        lastRequestMonoMs = nowMonoMs
        return nowMonoMs to dtMs
    }

    private fun dispatchHaptic(
        context: Context,
        view: View?,
        config: HapticFeedbackConfig,
        strongConfirmation: Boolean,
        keyTag: String,
        kbPos: String,
        testLocation: String,
        pointerEvent: String? = null,
        triggerModeTag: String? = null
    ) {
        val (nowMonoMs, dtMs) = recordRequestTiming()
        when (config.engine) {
            HapticEngine.VIBRATION_EFFECT ->
                vibrateWithEffect(context, view, config.intensity, strongConfirmation, keyTag, kbPos, testLocation, nowMonoMs, dtMs, pointerEvent, triggerModeTag)
            HapticEngine.NATIVE_HAPTIC_FEEDBACK ->
                vibrateWithNativeView(view, config.intensity, strongConfirmation, keyTag, kbPos, testLocation, nowMonoMs, dtMs, pointerEvent, triggerModeTag)
        }
    }

    private fun vibrateWithNativeView(
        view: View?,
        intensity: HapticIntensity,
        strongConfirmation: Boolean,
        keyTag: String,
        kbPos: String,
        testLocation: String,
        nowMonoMs: Long,
        dtMs: Long,
        pointerEvent: String? = null,
        triggerModeTag: String? = null
    ) {
        val triggerSuffix = if (triggerModeTag != null) " trigger=$triggerModeTag" else ""
        val eventSuffix = if (pointerEvent != null) " event=$pointerEvent canceled=false" else ""
        val constant = if (strongConfirmation) {
            HapticFeedbackConstants.LONG_PRESS
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        val constantName = if (strongConfirmation) "LONG_PRESS" else "KEYBOARD_TAP"

        if (view == null) {
            Log.w(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=NATIVE_HAPTIC_FEEDBACK api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} constant=$constantName viewAttached=false performResult=false reason=null_view monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        try {
            val attached = view.isAttachedToWindow
            val performed = if (attached) {
                // Respeta la configuración global de vibración táctil del sistema (sin FLAG_IGNORE_GLOBAL_SETTING)
                view.performHapticFeedback(constant)
            } else {
                false
            }
            Log.d(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=NATIVE_HAPTIC_FEEDBACK api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} constant=$constantName viewAttached=$attached performResult=$performed monoMs=$nowMonoMs dtMs=$dtMs"
            )
        } catch (e: Exception) {
            Log.w(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=NATIVE_HAPTIC_FEEDBACK api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} constant=$constantName viewAttached=${view.isAttachedToWindow} performResult=false ex=${e.javaClass.simpleName}:${e.message} monoMs=$nowMonoMs dtMs=$dtMs"
            )
        }
    }

    private fun vibrateWithEffect(
        context: Context,
        view: View?,
        intensity: HapticIntensity,
        strongConfirmation: Boolean,
        keyTag: String,
        kbPos: String,
        testLocation: String,
        nowMonoMs: Long,
        dtMs: Long,
        pointerEvent: String? = null,
        triggerModeTag: String? = null
    ) {
        val triggerSuffix = if (triggerModeTag != null) " trigger=$triggerModeTag" else ""
        val eventSuffix = if (pointerEvent != null) " event=$pointerEvent canceled=false" else ""
        val attached = view?.isAttachedToWindow == true
        val sysHaptic = isSystemHapticEnabled(context)
        if (!sysHaptic) {
            Log.d(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=VIBRATION_EFFECT api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} sysHaptic=false viewAttached=$attached submitted=false reason=system_disabled monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        val vibrator = resolveVibrator(context)
        if (vibrator == null) {
            Log.w(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=VIBRATION_EFFECT api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} vibratorAvail=false viewAttached=$attached submitted=false reason=null_vibrator monoMs=$nowMonoMs dtMs=$dtMs"
            )
            return
        }

        try {
            val hasVibrator = vibrator.hasVibrator()
            if (!hasVibrator) {
                Log.w(
                    DIAG_TAG,
                    "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=VIBRATION_EFFECT api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} vibratorAvail=false viewAttached=$attached submitted=false reason=no_vibrator monoMs=$nowMonoMs dtMs=$dtMs"
                )
                return
            }

            val (durationMs, amplitude) = when (intensity) {
                HapticIntensity.SOFT -> if (strongConfirmation) 24L to 115 else 12L to 65
                HapticIntensity.MEDIUM -> if (strongConfirmation) 38L to 195 else 22L to 145
                HapticIntensity.STRONG -> if (strongConfirmation) 52L to 255 else 34L to 230
            }

            val hasAmpCtrl = vibrator.hasAmplitudeControl()
            val effectiveAmp = if (hasAmpCtrl) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
            val effect = VibrationEffect.createOneShot(durationMs, effectiveAmp)

            val attributesPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, touchVibrationAttributes)
                "USAGE_TOUCH"
            } else {
                vibrator.vibrate(effect)
                "LEGACY"
            }

            Log.d(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=VIBRATION_EFFECT api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} durMs=$durationMs amp=$effectiveAmp hasAmpCtrl=$hasAmpCtrl vibratorAvail=true viewAttached=$attached attributes=$attributesPath submitted=true monoMs=$nowMonoMs dtMs=$dtMs"
            )
        } catch (e: Exception) {
            Log.w(
                DIAG_TAG,
                "key=$keyTag$triggerSuffix$eventSuffix kbPos=$kbPos testLocation=$testLocation engine=VIBRATION_EFFECT api=${Build.VERSION.SDK_INT} enabled=true intensity=${intensity.name} vibratorAvail=true viewAttached=$attached submitted=false ex=${e.javaClass.simpleName}:${e.message} monoMs=$nowMonoMs dtMs=$dtMs"
            )
        }
    }

    private fun isSystemHapticEnabled(context: Context): Boolean {
        return try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            ) != 0
        } catch (_: Exception) {
            true
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveVibrator(context: Context): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Exception) {
            null
        }
    }
}
