package com.androidremote.domain.input

import com.androidremote.domain.model.FunctionKeysConfig
import kotlin.math.roundToLong

/**
 * Estados locales de la capa FN (Fase D.2.8).
 * FN es estrictamente una capa local del teclado Android y nunca se transmite como modificador Windows.
 */
enum class FnLayerState {
    OFF,
    ONE_SHOT,
    LOCKED
}

/**
 * Clasificación de la intención de entrada para mantener independencia con el futuro motor
 * de teclado inteligente (las teclas de función jamás entran al búfer de predicción de texto).
 */
enum class KeyboardInputCategory {
    CHARACTER_TEXT,
    FUNCTION_KEY,
    MODIFIER_COMBO,
    FN_LAYER_TRANSITION,
    LONG_PRESS_SECONDARY
}

data class DynamicRowGeometry(
    val normalKeyWidthDp: Float,
    val fnKeyWidthDp: Float,
    val rowWidthDp: Float,
    val normalSpacingDp: Float,
    val fnSpacingDp: Float
)

/**
 * Controlador determinístico y sin dependencias de Android para la fila dinámica de 10→12 teclas,
 * la capa FN (OFF / ONE_SHOT / LOCKED), el mapeo directo 1–0 → F1–F10 por toque sostenido
 * y la invalidación generacional de gestos (Fase D.2.8).
 */
class FunctionKeysController(
    initialConfig: FunctionKeysConfig = FunctionKeysConfig()
) {
    var config: FunctionKeysConfig = clampConfig(initialConfig)
        private set

    var fnState: FnLayerState = FnLayerState.OFF
        private set

    var gestureGeneration: Long = 0L
        private set

    val isFnRowActive: Boolean
        get() = fnState != FnLayerState.OFF

    fun currentRowKeys(): List<String> =
        if (isFnRowActive) FUNCTION_ROW else NORMAL_NUMBER_ROW

    fun updateConfig(newConfig: FunctionKeysConfig) {
        config = clampConfig(newConfig)
        if (!config.allowFnLock && fnState == FnLayerState.LOCKED) {
            fnState = FnLayerState.OFF
            gestureGeneration++
        }
    }

    /**
     * Pulsación corta en FN:
     * - OFF -> ONE_SHOT
     * - ONE_SHOT -> OFF (cancelación)
     * - LOCKED -> OFF (desbloqueo)
     */
    fun onFnShortPress(): FnLayerState {
        fnState = when (fnState) {
            FnLayerState.OFF -> FnLayerState.ONE_SHOT
            FnLayerState.ONE_SHOT -> FnLayerState.OFF
            FnLayerState.LOCKED -> FnLayerState.OFF
        }
        gestureGeneration++
        return fnState
    }

    /**
     * Pulsación sostenida en FN (umbral independiente: 450 ms):
     * - Si allowFnLock está habilitado: activa LOCKED (o desbloquea si ya estaba LOCKED).
     * - Si allowFnLock está deshabilitado: actúa como ONE_SHOT seguro.
     */
    fun onFnLongPress(): FnLayerState {
        fnState = if (config.allowFnLock) {
            if (fnState == FnLayerState.LOCKED) FnLayerState.OFF else FnLayerState.LOCKED
        } else {
            if (fnState == FnLayerState.OFF) FnLayerState.ONE_SHOT else FnLayerState.OFF
        }
        gestureGeneration++
        return fnState
    }

    /**
     * Activar/desactivar un modificador (CTRL, ALT, SHIFT, WIN) JAMÁS consume ONE_SHOT ni LOCKED.
     */
    fun onModifierToggled(): FnLayerState = fnState

    /**
     * Tras enviar con éxito una tecla de función (F1–F12):
     * - ONE_SHOT vuelve automáticamente a OFF y restaura la fila numérica.
     * - LOCKED permanece activo para ejecuciones consecutivas.
     */
    fun onFunctionKeyDispatched(): FnLayerState {
        if (fnState == FnLayerState.ONE_SHOT) {
            fnState = FnLayerState.OFF
            gestureGeneration++
        }
        return fnState
    }

    /**
     * Al escribir una letra o signo de puntuación no relacionado:
     * - ONE_SHOT se cancela predeciblemente a OFF.
     * - LOCKED permanece activo hasta desbloqueo explícito o transición de ciclo de vida.
     */
    fun onUnrelatedKeyTyped(): FnLayerState {
        if (fnState == FnLayerState.ONE_SHOT) {
            fnState = FnLayerState.OFF
            gestureGeneration++
        }
        return fnState
    }

    /**
     * Transición segura por desconexión, reemplazo de sesión, pausa/detención de la app,
     * desmontaje del teclado o cambio de modo/disposición.
     */
    fun onLifecycleOrSessionReset(): Long {
        fnState = FnLayerState.OFF
        gestureGeneration++
        return gestureGeneration
    }

    fun resolveDirectLongPressFunctionKey(digit: String): String? {
        if (!config.longPressEnabled || isFnRowActive) return null
        return DIRECT_LONG_PRESS_MAP[digit]
    }

    fun isGestureValid(capturedGeneration: Long): Boolean =
        capturedGeneration == gestureGeneration

    companion object {
        const val FN_LOCK_HOLD_THRESHOLD_MS: Long = 450L

        val NORMAL_NUMBER_ROW: List<String> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val FUNCTION_ROW: List<String> = listOf(
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"
        )

        val DIRECT_LONG_PRESS_MAP: Map<String, String> = mapOf(
            "1" to "F1",
            "2" to "F2",
            "3" to "F3",
            "4" to "F4",
            "5" to "F5",
            "6" to "F6",
            "7" to "F7",
            "8" to "F8",
            "9" to "F9",
            "0" to "F10"
        )

        fun clampActivationDurationMs(rawMs: Long): Long {
            val min = FunctionKeysConfig.ACTIVATION_DURATION_MIN_MS
            val max = FunctionKeysConfig.ACTIVATION_DURATION_MAX_MS
            val step = FunctionKeysConfig.ACTIVATION_DURATION_STEP_MS
            val clamped = rawMs.coerceIn(min, max)
            val steps = ((clamped - min).toDouble() / step.toDouble()).roundToLong()
            return (min + steps * step).coerceIn(min, max)
        }

        fun clampConfig(raw: FunctionKeysConfig): FunctionKeysConfig = raw.copy(
            activationDurationMs = clampActivationDurationMs(raw.activationDurationMs)
        )

        fun measureRowGeometry(
            rowWidthDp: Float,
            normalSpacingDp: Float = 3f,
            fnSpacingDp: Float = 2f
        ): DynamicRowGeometry {
            val normalWidth = (rowWidthDp - normalSpacingDp * (NORMAL_NUMBER_ROW.size - 1)) / NORMAL_NUMBER_ROW.size
            val fnWidth = (rowWidthDp - fnSpacingDp * (FUNCTION_ROW.size - 1)) / FUNCTION_ROW.size
            return DynamicRowGeometry(
                normalKeyWidthDp = normalWidth,
                fnKeyWidthDp = fnWidth,
                rowWidthDp = rowWidthDp,
                normalSpacingDp = normalSpacingDp,
                fnSpacingDp = fnSpacingDp
            )
        }
    }
}
