package com.androidremote.domain.connection

import kotlin.math.roundToLong

/**
 * Clasificación estricta de fallos de conexión para la Fase D.2.5.
 * Separa fallos transitorios (reintentables con backoff acotado),
 * exclusividad de cliente (BUSY acotado sin desplazar al cliente activo)
 * y fallos de seguridad (fail-closed inmediato, sin reemplazo silencioso de confianza).
 */
enum class ReconnectFailureKind {
    // Fallos transitorios (reintentables indefinidamente mientras la intención siga activa)
    CONNECTION_REFUSED,
    RECEIVER_UNAVAILABLE,
    NETWORK_LOST,
    SOCKET_TIMEOUT,
    GRACEFUL_SHUTDOWN,
    STARTUP_DELAY,
    UNKNOWN_TRANSIENT,

    // Exclusividad de cliente (otro dispositivo autorizado conectado)
    SERVER_BUSY,

    // Fallos de seguridad (fail-closed estricto)
    CERT_PIN_MISMATCH,
    DEVICE_REVOKED,
    INVALID_AUTH,
    MISSING_TRUST,
    IDENTITY_MISMATCH
}

/**
 * Estados legibles y no intrusivos del supervisor de reconexión automática.
 */
enum class ReconnectUiState {
    IDLE,
    CONNECTED,
    RECONNECTING,
    WAITING_FOR_COMPUTER,
    WAITING_FOR_WIFI,
    MANUALLY_DISCONNECTED,
    VERIFY_COMPUTER_IDENTITY,
    PAIRING_REQUIRED,
    SERVER_BUSY
}

/**
 * Resultado determinístico de la evaluación de reconexión.
 */
sealed interface ReconnectDecision {
    data class RetryAfter(
        val delayMs: Long,
        val attemptNumber: Int,
        val useUdpRediscovery: Boolean,
        val generation: Long,
        val uiState: ReconnectUiState
    ) : ReconnectDecision

    data class WaitForWifi(
        val generation: Long
    ) : ReconnectDecision

    data class StopFailClosed(
        val reason: ReconnectFailureKind,
        val uiState: ReconnectUiState
    ) : ReconnectDecision

    data object StopManuallyDisconnected : ReconnectDecision
    data object StopDisabled : ReconnectDecision
}

/**
 * Resultado de validación de un endpoint descubierto por UDP.
 * El descubrimiento UDP nunca establece confianza por sí solo.
 */
sealed interface DiscoveryValidationResult {
    data class AcceptedAfterAuth(
        val host: String,
        val port: Int,
        val receiverId: String
    ) : DiscoveryValidationResult

    data class Rejected(
        val reason: ReconnectFailureKind
    ) : DiscoveryValidationResult
}

/**
 * Directiva de limpieza de sesión al desconectar o reconectar.
 */
data class SessionCleanupDirective(
    val clearHeldMouseButtons: Boolean = true,
    val clearPendingDragRelease: Boolean = true,
    val clearPendingMoveAndScrollBatches: Boolean = true,
    val clearKeyboardModifiers: Boolean = true,
    val restorePreviousDrag: Boolean = false
)

/**
 * Política determinística de backoff exponencial acotado, jitter y clasificación de fallos (Fase D.2.5).
 */
object AutoReconnectPolicy {
    val BACKOFF_STEPS_MS: LongArray = longArrayOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L)
    val BUSY_BACKOFF_STEPS_MS: LongArray = longArrayOf(10_000L, 20_000L, 30_000L)
    const val MAX_NORMAL_RETRY_INTERVAL_MS: Long = 30_000L
    const val MAX_BUSY_RETRIES: Int = 3
    const val JITTER_RATIO: Double = 0.10

    fun isSecurityFailure(kind: ReconnectFailureKind): Boolean = when (kind) {
        ReconnectFailureKind.CERT_PIN_MISMATCH,
        ReconnectFailureKind.DEVICE_REVOKED,
        ReconnectFailureKind.INVALID_AUTH,
        ReconnectFailureKind.MISSING_TRUST,
        ReconnectFailureKind.IDENTITY_MISMATCH -> true
        else -> false
    }

    fun isTransientFailure(kind: ReconnectFailureKind): Boolean = when (kind) {
        ReconnectFailureKind.CONNECTION_REFUSED,
        ReconnectFailureKind.RECEIVER_UNAVAILABLE,
        ReconnectFailureKind.NETWORK_LOST,
        ReconnectFailureKind.SOCKET_TIMEOUT,
        ReconnectFailureKind.GRACEFUL_SHUTDOWN,
        ReconnectFailureKind.STARTUP_DELAY,
        ReconnectFailureKind.UNKNOWN_TRANSIENT -> true
        else -> false
    }

    /**
     * Calcula el retraso acotado para el intento [attemptNumber] (1-based).
     * [jitterUnit] en rango [-1.0, +1.0] aplica un jitter acotado de ±10%.
     * Devuelve null si no se debe reintentar (fallo de seguridad o límite de BUSY alcanzado).
     */
    fun nextDelayMs(
        attemptNumber: Int,
        failureKind: ReconnectFailureKind,
        jitterUnit: Double = 0.0
    ): Long? {
        if (isSecurityFailure(failureKind)) {
            return null
        }

        val clampedJitter = jitterUnit.coerceIn(-1.0, 1.0)

        if (failureKind == ReconnectFailureKind.SERVER_BUSY) {
            if (attemptNumber > MAX_BUSY_RETRIES) return null
            val idx = (attemptNumber - 1).coerceIn(0, BUSY_BACKOFF_STEPS_MS.lastIndex)
            val base = BUSY_BACKOFF_STEPS_MS[idx]
            val delta = (base * JITTER_RATIO * clampedJitter).roundToLong()
            return (base + delta).coerceIn(1_000L, MAX_NORMAL_RETRY_INTERVAL_MS)
        }

        val idx = (attemptNumber - 1).coerceIn(0, BACKOFF_STEPS_MS.lastIndex)
        val base = BACKOFF_STEPS_MS[idx]
        val delta = (base * JITTER_RATIO * clampedJitter).roundToLong()
        return (base + delta).coerceIn(1_000L, (MAX_NORMAL_RETRY_INTERVAL_MS * (1.0 + JITTER_RATIO)).roundToLong())
    }

    /**
     * Decide si el intento actual debe incluir redescubrimiento UDP del receiverId guardado.
     * - En el primer intento se prueba directamente la última IP conocida.
     * - Si el endpoint falla o cambia la IP, se activa el redescubrimiento autenticado.
     */
    fun shouldAttemptUdpRediscovery(
        attemptNumber: Int,
        failureKind: ReconnectFailureKind
    ): Boolean {
        if (isSecurityFailure(failureKind) || failureKind == ReconnectFailureKind.SERVER_BUSY) {
            return false
        }
        if (attemptNumber <= 1) return false
        return attemptNumber == 2 || attemptNumber % 2 == 0
    }

    /**
     * Valida un endpoint descubierto por UDP: el receiverId anunciado NO otorga confianza.
     * Solo se acepta tras verificar coincidencia exacta de receiverId, SPKI fijado y autenticación ECDSA.
     */
    fun validateDiscoveredEndpoint(
        discoveredHost: String,
        discoveredPort: Int,
        discoveredReceiverId: String,
        expectedReceiverId: String,
        pinnedSpkiSha256: String?,
        observedSpkiSha256: String?,
        ecdsaAuthSucceeded: Boolean,
        isRevokedOrUnauthorized: Boolean = false
    ): DiscoveryValidationResult {
        if (pinnedSpkiSha256.isNullOrBlank() || pinnedSpkiSha256.length != 64) {
            return DiscoveryValidationResult.Rejected(ReconnectFailureKind.MISSING_TRUST)
        }
        if (discoveredReceiverId.isBlank() || !discoveredReceiverId.equals(expectedReceiverId, ignoreCase = true)) {
            return DiscoveryValidationResult.Rejected(ReconnectFailureKind.IDENTITY_MISMATCH)
        }
        if (observedSpkiSha256.isNullOrBlank() || !observedSpkiSha256.equals(pinnedSpkiSha256, ignoreCase = true)) {
            return DiscoveryValidationResult.Rejected(ReconnectFailureKind.CERT_PIN_MISMATCH)
        }
        if (isRevokedOrUnauthorized) {
            return DiscoveryValidationResult.Rejected(ReconnectFailureKind.DEVICE_REVOKED)
        }
        if (!ecdsaAuthSucceeded) {
            return DiscoveryValidationResult.Rejected(ReconnectFailureKind.INVALID_AUTH)
        }
        return DiscoveryValidationResult.AcceptedAfterAuth(
            host = discoveredHost.trim(),
            port = discoveredPort,
            receiverId = discoveredReceiverId.trim()
        )
    }
}

/**
 * Máquina de estados determinística y sin dependencias de Android para supervisar
 * la intención de conexión, la generación de trabajos de reconexión, el backoff,
 * la disponibilidad Wi-Fi y la limpieza de sesión (Fase D.2.5).
 */
class AutoReconnectCoordinator(
    private val jitterProvider: () -> Double = { 0.0 }
) {
    var autoReconnectEnabled: Boolean = true
        private set
    var hasTrustedSavedComputer: Boolean = false
        private set
    var isUserManuallyDisconnected: Boolean = false
        private set
    var isWifiAvailable: Boolean = true
        private set
    var isConnected: Boolean = false
        private set
    var activeGeneration: Long = 0L
        private set
    var consecutiveTransientAttempts: Int = 0
        private set
    var consecutiveBusyAttempts: Int = 0
        private set
    var uiState: ReconnectUiState = ReconnectUiState.IDLE
        private set

    var disconnectStartedMonotonicMs: Long = 0L
        private set
    var lastReconnectElapsedMs: Long? = null
        private set

    fun configure(
        autoReconnectEnabled: Boolean,
        hasTrustedSavedComputer: Boolean
    ) {
        this.autoReconnectEnabled = autoReconnectEnabled
        this.hasTrustedSavedComputer = hasTrustedSavedComputer
        if (!autoReconnectEnabled || !hasTrustedSavedComputer) {
            activeGeneration++
            if (!isConnected && !isUserManuallyDisconnected) {
                uiState = ReconnectUiState.IDLE
            }
        }
    }

    /**
     * Desconexión explícita iniciada por el usuario desde Android.
     * Suprime la reconexión automática hasta que el usuario pulse Conectar de nuevo.
     */
    fun onUserManualDisconnect(): SessionCleanupDirective {
        isUserManuallyDisconnected = true
        isConnected = false
        activeGeneration++
        consecutiveTransientAttempts = 0
        consecutiveBusyAttempts = 0
        disconnectStartedMonotonicMs = 0L
        uiState = ReconnectUiState.MANUALLY_DISCONNECTED
        return SessionCleanupDirective()
    }

    /**
     * Destrucción del servicio por el sistema operativo (onDestroy).
     * Cancela trabajos pendientes, pero NUNCA marca desconexión manual del usuario.
     */
    fun onServiceSystemTeardown(): SessionCleanupDirective {
        isConnected = false
        activeGeneration++
        return SessionCleanupDirective()
    }

    /**
     * El usuario pulsa explícitamente Conectar: restaura la intención de conexión.
     */
    fun onUserExplicitConnect(): Long {
        isUserManuallyDisconnected = false
        consecutiveTransientAttempts = 0
        consecutiveBusyAttempts = 0
        activeGeneration++
        uiState = ReconnectUiState.RECONNECTING
        return activeGeneration
    }

    /**
     * Conexión autenticada exitosa: reinicia backoff y registra el tiempo monotónico de recuperación.
     */
    fun onAuthenticatedConnectionEstablished(nowMonotonicMs: Long): SessionCleanupDirective {
        if (disconnectStartedMonotonicMs > 0L && nowMonotonicMs >= disconnectStartedMonotonicMs) {
            lastReconnectElapsedMs = nowMonotonicMs - disconnectStartedMonotonicMs
        }
        disconnectStartedMonotonicMs = 0L
        isConnected = true
        isUserManuallyDisconnected = false
        consecutiveTransientAttempts = 0
        consecutiveBusyAttempts = 0
        activeGeneration++
        uiState = ReconnectUiState.CONNECTED
        return SessionCleanupDirective()
    }

    /**
     * Registra una desconexión o fallo de intento y devuelve la decisión exacta de reconexión.
     */
    fun onConnectionLostOrFailed(
        failureKind: ReconnectFailureKind,
        nowMonotonicMs: Long
    ): Pair<ReconnectDecision, SessionCleanupDirective> {
        val cleanup = SessionCleanupDirective()
        isConnected = false

        if (isUserManuallyDisconnected) {
            uiState = ReconnectUiState.MANUALLY_DISCONNECTED
            return ReconnectDecision.StopManuallyDisconnected to cleanup
        }

        if (AutoReconnectPolicy.isSecurityFailure(failureKind)) {
            activeGeneration++
            consecutiveTransientAttempts = 0
            consecutiveBusyAttempts = 0
            uiState = when (failureKind) {
                ReconnectFailureKind.CERT_PIN_MISMATCH,
                ReconnectFailureKind.IDENTITY_MISMATCH -> ReconnectUiState.VERIFY_COMPUTER_IDENTITY
                ReconnectFailureKind.DEVICE_REVOKED,
                ReconnectFailureKind.INVALID_AUTH,
                ReconnectFailureKind.MISSING_TRUST -> ReconnectUiState.PAIRING_REQUIRED
                else -> ReconnectUiState.VERIFY_COMPUTER_IDENTITY
            }
            return ReconnectDecision.StopFailClosed(failureKind, uiState) to cleanup
        }

        if (!autoReconnectEnabled || !hasTrustedSavedComputer) {
            activeGeneration++
            uiState = ReconnectUiState.IDLE
            return ReconnectDecision.StopDisabled to cleanup
        }

        if (disconnectStartedMonotonicMs == 0L) {
            disconnectStartedMonotonicMs = nowMonotonicMs
        }

        if (!isWifiAvailable) {
            val gen = ++activeGeneration
            uiState = ReconnectUiState.WAITING_FOR_WIFI
            return ReconnectDecision.WaitForWifi(gen) to cleanup
        }

        if (failureKind == ReconnectFailureKind.SERVER_BUSY) {
            consecutiveBusyAttempts++
            val delayMs = AutoReconnectPolicy.nextDelayMs(
                attemptNumber = consecutiveBusyAttempts,
                failureKind = ReconnectFailureKind.SERVER_BUSY,
                jitterUnit = jitterProvider()
            )
            if (delayMs == null) {
                activeGeneration++
                uiState = ReconnectUiState.SERVER_BUSY
                return ReconnectDecision.StopFailClosed(
                    reason = ReconnectFailureKind.SERVER_BUSY,
                    uiState = ReconnectUiState.SERVER_BUSY
                ) to cleanup
            }
            val gen = ++activeGeneration
            uiState = ReconnectUiState.SERVER_BUSY
            return ReconnectDecision.RetryAfter(
                delayMs = delayMs,
                attemptNumber = consecutiveBusyAttempts,
                useUdpRediscovery = false,
                generation = gen,
                uiState = ReconnectUiState.SERVER_BUSY
            ) to cleanup
        }

        // Fallo transitorio: backoff exponencial acotado indefinido mientras la intención esté activa
        consecutiveBusyAttempts = 0
        consecutiveTransientAttempts++
        val delayMs = AutoReconnectPolicy.nextDelayMs(
            attemptNumber = consecutiveTransientAttempts,
            failureKind = failureKind,
            jitterUnit = jitterProvider()
        ) ?: AutoReconnectPolicy.MAX_NORMAL_RETRY_INTERVAL_MS

        val useRediscovery = AutoReconnectPolicy.shouldAttemptUdpRediscovery(
            attemptNumber = consecutiveTransientAttempts,
            failureKind = failureKind
        )
        val nextUi = if (consecutiveTransientAttempts <= 1) {
            ReconnectUiState.RECONNECTING
        } else {
            ReconnectUiState.WAITING_FOR_COMPUTER
        }
        val gen = ++activeGeneration
        uiState = nextUi
        return ReconnectDecision.RetryAfter(
            delayMs = delayMs,
            attemptNumber = consecutiveTransientAttempts,
            useUdpRediscovery = useRediscovery,
            generation = gen,
            uiState = nextUi
        ) to cleanup
    }

    /**
     * Reacciona a cambios de conectividad Wi-Fi sin bucles activos ni drenaje de batería.
     */
    fun onWifiAvailabilityChanged(
        available: Boolean,
        nowMonotonicMs: Long
    ): ReconnectDecision? {
        val previous = isWifiAvailable
        isWifiAvailable = available

        if (!available) {
            if (!isConnected && !isUserManuallyDisconnected && autoReconnectEnabled && hasTrustedSavedComputer) {
                val gen = ++activeGeneration
                uiState = ReconnectUiState.WAITING_FOR_WIFI
                return ReconnectDecision.WaitForWifi(gen)
            }
            return null
        }

        // Wi-Fi recuperado: reanudar de inmediato si hay intención activa y no estamos conectados
        if (!previous && !isConnected && !isUserManuallyDisconnected && autoReconnectEnabled && hasTrustedSavedComputer) {
            consecutiveTransientAttempts = 0
            consecutiveBusyAttempts = 0
            if (disconnectStartedMonotonicMs == 0L) {
                disconnectStartedMonotonicMs = nowMonotonicMs
            }
            val gen = ++activeGeneration
            uiState = ReconnectUiState.RECONNECTING
            return ReconnectDecision.RetryAfter(
                delayMs = 0L,
                attemptNumber = 1,
                useUdpRediscovery = false,
                generation = gen,
                uiState = ReconnectUiState.RECONNECTING
            )
        }
        return null
    }

    fun isGenerationCurrent(generation: Long): Boolean =
        generation == activeGeneration && !isUserManuallyDisconnected && !isConnected
}
