package com.androidremote.domain.input

import com.androidremote.domain.model.PointerMovementConfig
import kotlin.math.abs
import kotlin.math.hypot

enum class MovementSuppressionReason {
    NONE,
    DEAD_ZONE,
    SUBPIXEL_REMAINDER
}

/**
 * Procesador de desplazamiento relativo del trackpad con soporte de:
 * 1. Sensibilidad ajustable.
 * 2. Aceleración proporcional a la velocidad del dedo.
 * 3. Suavizado (filtro paso-bajo exponencial) para reducir temblores y saltos bruscos.
 * 4. Inercia / impulso post-deslizamiento independiente de la sensibilidad del puntero,
 *    con intensidad, duración y desaceleración configurables, y parada inmediata al desactivarse.
 */
class PointerMovementProcessor(
    @Volatile var config: PointerMovementConfig = PointerMovementConfig()
) {
    private var remainderX: Float = 0f
    private var remainderY: Float = 0f

    private var smoothedDx: Float = 0f
    private var smoothedDy: Float = 0f
    private var hasSmoothedSample: Boolean = false

    private var lastMoveTimeNs: Long = 0L
    private var releaseVelocityX: Float = 0f
    private var releaseVelocityY: Float = 0f

    private var inertiaVx: Float = 0f
    private var inertiaVy: Float = 0f
    private var inertiaRemainderX: Float = 0f
    private var inertiaRemainderY: Float = 0f

    @Synchronized
    fun onTouchStart() {
        remainderX = 0f
        remainderY = 0f
        smoothedDx = 0f
        smoothedDy = 0f
        hasSmoothedSample = false
        releaseVelocityX = 0f
        releaseVelocityY = 0f
        lastMoveTimeNs = System.nanoTime()
        stopInertia()
    }

    /**
     * Transforma el desplazamiento táctil en píxeles de pantalla (rawDx, rawDy)
     * en deltas enteros (dx, dy) aplicando suavizado, aceleración y sensibilidad.
     * Devuelve null si el desplazamiento efectivo es 0 para evitar envíos innecesarios.
     */
    @Synchronized
    fun processDelta(rawDx: Float, rawDy: Float): Pair<Int, Int>? =
        processDeltaWithMetrics(rawDx, rawDy, null)

    /**
     * Variante instrumentada sin cambiar la ecuación ni los resultados de [processDelta].
     * Permite registrar telemetría agregada por velocidad sin alojar objetos extra en la ruta caliente.
     */
    @Synchronized
    fun processDeltaWithMetrics(
        rawDx: Float,
        rawDy: Float,
        onMetrics: ((rawMagPx: Float, fingerSpeedPxPerMs: Float, accelGain: Float, outDx: Int, outDy: Int, suppression: MovementSuppressionReason) -> Unit)?
    ): Pair<Int, Int>? {
        val nowNs = System.nanoTime()
        val dtMs = if (lastMoveTimeNs > 0L) {
            ((nowNs - lastMoveTimeNs) / 1_000_000f).coerceIn(2f, 50f)
        } else {
            8f
        }
        lastMoveTimeNs = nowNs

        val rawMagPx = hypot(rawDx, rawDy)
        val currentConfig = config
        if (abs(rawDx) < currentConfig.deadZonePx && abs(rawDy) < currentConfig.deadZonePx) {
            releaseVelocityX *= 0.5f
            releaseVelocityY *= 0.5f
            onMetrics?.invoke(rawMagPx, rawMagPx / dtMs, 1.0f, 0, 0, MovementSuppressionReason.DEAD_ZONE)
            return null
        }

        // 1. Registrar velocidad física del dedo (px/ms) de forma independiente a la sensibilidad
        val instVx = rawDx / dtMs
        val instVy = rawDy / dtMs
        releaseVelocityX = (0.65f * instVx) + (0.35f * releaseVelocityX)
        releaseVelocityY = (0.65f * instVy) + (0.35f * releaseVelocityY)

        // 2. Suavizado (Exponential Moving Average) para filtrar temblores
        val smoothing = currentConfig.smoothingFactor.coerceIn(0f, 0.85f)
        val alpha = 1.0f - smoothing
        if (!hasSmoothedSample || smoothing <= 0.001f) {
            smoothedDx = rawDx
            smoothedDy = rawDy
            hasSmoothedSample = true
        } else {
            smoothedDx = (alpha * rawDx) + ((1.0f - alpha) * smoothedDx)
            smoothedDy = (alpha * rawDy) + ((1.0f - alpha) * smoothedDy)
        }

        // 3. Aceleración proporcional a la velocidad del dedo
        val fingerSpeedPxPerMs = hypot(smoothedDx, smoothedDy) / dtMs
        val accelGain = 1.0f + (fingerSpeedPxPerMs * currentConfig.accelerationFactor * ACCEL_VELOCITY_SCALE)

        // 4. Sensibilidad + conservación de residuo sub-píxel
        val totalGain = currentConfig.sensitivity * accelGain
        val scaledX = (smoothedDx * totalGain) + remainderX
        val scaledY = (smoothedDy * totalGain) + remainderY

        val outDx = scaledX.toInt()
        val outDy = scaledY.toInt()

        remainderX = scaledX - outDx
        remainderY = scaledY - outDy

        if (outDx == 0 && outDy == 0) {
            onMetrics?.invoke(rawMagPx, fingerSpeedPxPerMs, accelGain, 0, 0, MovementSuppressionReason.SUBPIXEL_REMAINDER)
            return null
        }

        onMetrics?.invoke(rawMagPx, fingerSpeedPxPerMs, accelGain, outDx, outDy, MovementSuppressionReason.NONE)
        return outDx to outDy
    }

    /**
     * Evalúa al levantar el dedo si debe iniciarse el movimiento por inercia.
     * La velocidad inicial de inercia depende únicamente de la velocidad física del gesto
     * y de `impulseIntensity` (independiente de `sensitivity`).
     */
    @Synchronized
    fun prepareInertiaOnTouchEnd(): Boolean {
        remainderX = 0f
        remainderY = 0f
        hasSmoothedSample = false

        val inertiaCfg = config.inertia
        if (!inertiaCfg.isEnabled) {
            stopInertia()
            return false
        }

        // Si el dedo se detuvo antes de levantarse (> 75 ms sin moverse), no disparar inercia
        val idleBeforeLiftMs = (System.nanoTime() - lastMoveTimeNs) / 1_000_000L
        if (lastMoveTimeNs == 0L || idleBeforeLiftMs > MAX_IDLE_BEFORE_LIFT_MS) {
            stopInertia()
            return false
        }

        val releaseSpeed = hypot(releaseVelocityX, releaseVelocityY)
        if (releaseSpeed < MIN_FLICK_SPEED_PX_PER_MS) {
            stopInertia()
            return false
        }

        // Impulso inicial calculado independientemente de la sensibilidad del puntero
        val impulseScale = inertiaCfg.impulseIntensity * INERTIA_FRAME_VELOCITY_SCALE
        inertiaVx = releaseVelocityX * impulseScale
        inertiaVy = releaseVelocityY * impulseScale
        inertiaRemainderX = 0f
        inertiaRemainderY = 0f
        return true
    }

    /**
     * Calcula el siguiente paso de inercia (cada ~16 ms).
     * Devuelve null cuando la inercia termina por tiempo, por desaceleración o por desactivarse.
     */
    @Synchronized
    fun nextInertiaStep(elapsedMs: Long): Pair<Int, Int>? {
        val inertiaCfg = config.inertia
        if (!inertiaCfg.isEnabled || elapsedMs >= inertiaCfg.durationMs) {
            stopInertia()
            return null
        }

        val decel = inertiaCfg.decelerationRate.coerceIn(0.05f, 0.95f)
        val retentionPerTick = (1.0f - (decel * DECEL_TICK_FACTOR)).coerceIn(0.75f, 0.992f)

        inertiaVx *= retentionPerTick
        inertiaVy *= retentionPerTick

        if (hypot(inertiaVx, inertiaVy) < MIN_INERTIA_STEP_PX) {
            stopInertia()
            return null
        }

        val stepX = inertiaVx + inertiaRemainderX
        val stepY = inertiaVy + inertiaRemainderY

        val outDx = stepX.toInt()
        val outDy = stepY.toInt()

        inertiaRemainderX = stepX - outDx
        inertiaRemainderY = stepY - outDy

        return outDx to outDy
    }

    @Synchronized
    fun stopInertia() {
        inertiaVx = 0f
        inertiaVy = 0f
        inertiaRemainderX = 0f
        inertiaRemainderY = 0f
    }

    companion object {
        private const val ACCEL_VELOCITY_SCALE = 0.45f
        private const val MAX_IDLE_BEFORE_LIFT_MS = 75L
        private const val MIN_FLICK_SPEED_PX_PER_MS = 0.22f
        private const val INERTIA_FRAME_VELOCITY_SCALE = 14.0f
        private const val DECEL_TICK_FACTOR = 0.18f
        private const val MIN_INERTIA_STEP_PX = 0.25f
    }
}
