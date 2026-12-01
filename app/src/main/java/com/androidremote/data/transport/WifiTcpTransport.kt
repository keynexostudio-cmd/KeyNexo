package com.androidremote.data.transport

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import com.androidremote.data.security.DeviceKeystoreManager
import com.androidremote.data.security.PairingCryptoClient
import com.androidremote.data.security.TrustedReceiverStore
import com.androidremote.domain.connection.AutoReconnectPolicy
import com.androidremote.domain.connection.ReconnectFailureKind
import com.androidremote.domain.hid.StageCDSnapshot
import com.androidremote.domain.hid.TransportSubmissionTelemetry
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlin.random.Random
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Implementación del cliente TCP seguro (TLS 1.2/1.3 + SPKI pinning + ECDSA P-256)
 * para comunicarse con el servidor .NET 10 en Windows.
 */
class WifiTcpTransport(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val keystoreManager: DeviceKeystoreManager? = null,
    private val trustStore: TrustedReceiverStore? = null,
    private val transportChannel: ConnectionChannel = ConnectionChannel.WIFI
) : RemoteTransport {

    private sealed interface OutboundEvent {
        val sessionId: Long

        class MoveBatch(
            override val sessionId: Long,
            var dx: Int,
            var dy: Int,
            var sealed: Boolean = false,
            var firstPendingNs: Long = System.nanoTime(),
            var mergedSamples: Int = 1
        ) : OutboundEvent

        class ScrollBatch(
            override val sessionId: Long,
            var delta: Int,
            var sealed: Boolean = false
        ) : OutboundEvent

        data class ButtonCommand(
            override val sessionId: Long,
            val command: String
        ) : OutboundEvent

        data class ActionCommand(
            override val sessionId: Long,
            val command: String
        ) : OutboundEvent

        data class KeyboardCommand(
            override val sessionId: Long,
            val command: String
        ) : OutboundEvent
    }

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pingState = MutableStateFlow<PingState>(PingState.Idle)
    override val pingState: StateFlow<PingState> = _pingState.asStateFlow()

    private val _remoteInputStatus = MutableStateFlow(RemoteInputStatus.NORMAL)
    override val remoteInputStatus: StateFlow<RemoteInputStatus> = _remoteInputStatus.asStateFlow()

    private val _lastDisconnectWasManual = MutableStateFlow(false)
    override val lastDisconnectWasManual: StateFlow<Boolean> = _lastDisconnectWasManual.asStateFlow()

    private var connectionJob: Job? = null

    // Protegidos exclusivamente por writeMutex
    private val writeMutex = Mutex()
    private var activeWriter: BufferedWriter? = null
    private var activeWriterSessionId: Long = 0L

    // Protegidos exclusivamente por stagingLock (nunca se anida con writeMutex)
    private val stagingLock = Any()
    private var nextSessionId: Long = 0L
    private var activeSessionId: Long = 0L
    private var activeMoveBatch: OutboundEvent.MoveBatch? = null
    private var activeScrollBatch: OutboundEvent.ScrollBatch? = null

    private val manualDisconnectRequested = AtomicBoolean(false)
    private val pongCounter = AtomicInteger(0)

    // Contadores diagnósticos temporales de movimiento (1 resumen por segundo cuando hay actividad)
    private val diagMoveEventsCount = AtomicInteger(0)
    private val diagMoveBatchesSentCount = AtomicInteger(0)
    private val diagMaxSendRawLineUs = AtomicLong(0L)
    private val diagAllTimeMaxWriteUs = AtomicLong(0L)

    // Telemetría agregada Stage C/D equivalente a Bluetooth HID para comparación lado a lado (Fase D.3.4.3)
    private val stageCDTelemetry = TransportSubmissionTelemetry()

    fun getStageCDSnapshot(): StageCDSnapshot = stageCDTelemetry.snapshot()

    fun resetTelemetrySession() {
        stageCDTelemetry.resetSession()
    }

    @Volatile
    private var pendingPingDeferred: CompletableDeferred<Long>? = null

    // Cola FIFO unificada de lotes de movimiento por época y comandos de botón.
    private val outboundQueue = Channel<OutboundEvent>(Channel.UNLIMITED)

    init {
        scope.launch {
            while (isActive) {
                delay(1000L)
                val events = diagMoveEventsCount.getAndSet(0)
                val batches = diagMoveBatchesSentCount.getAndSet(0)
                val maxWindowUs = diagMaxSendRawLineUs.getAndSet(0L)
                if (events > 0 || batches > 0) {
                    val avgBatchSize = if (batches > 0) events.toDouble() / batches.toDouble() else 0.0
                    val maxWindowMs = maxWindowUs / 1000.0
                    val allTimeMaxMs = diagAllTimeMaxWriteUs.get() / 1000.0
                    Log.i(
                        TAG,
                        String.format(
                            Locale.US,
                            "[DIAG_MOVE_ANDROID] moveEventsPerSec=%d moveBatchesSentPerSec=%d averageBatchSize=%.2f maxSendRawLineMs=%.2f maxObservedWriteMs=%.2f",
                            events,
                            batches,
                            avgBatchSize,
                            maxWindowMs,
                            allTimeMaxMs
                        )
                    )
                }
            }
        }

        scope.launch {
            for (event in outboundQueue) {
                when (event) {
                    is OutboundEvent.MoveBatch -> {
                        while (isActive) {
                            val batchDx: Int
                            val batchDy: Int
                            val wasSealed: Boolean
                            val batchFirstPendingNs: Long
                            val batchMergedSamples: Int

                            val shouldSend = synchronized(stagingLock) {
                                if (event.sessionId != activeSessionId || event.sessionId == 0L) {
                                    event.dx = 0
                                    event.dy = 0
                                    event.sealed = true
                                    if (activeMoveBatch === event) {
                                        activeMoveBatch = null
                                    }
                                    batchDx = 0
                                    batchDy = 0
                                    wasSealed = true
                                    batchFirstPendingNs = 0L
                                    batchMergedSamples = 0
                                    false
                                } else {
                                    batchDx = event.dx
                                    batchDy = event.dy
                                    batchFirstPendingNs = event.firstPendingNs
                                    batchMergedSamples = event.mergedSamples
                                    event.dx = 0
                                    event.dy = 0
                                    event.firstPendingNs = 0L
                                    event.mergedSamples = 0
                                    wasSealed = event.sealed
                                    if ((batchDx == 0 && batchDy == 0) || wasSealed) {
                                        event.sealed = true
                                        if (activeMoveBatch === event) {
                                            activeMoveBatch = null
                                        }
                                    }
                                    batchDx != 0 || batchDy != 0
                                }
                            }

                            if (!shouldSend) {
                                break
                            }

                            try {
                                val startNs = System.nanoTime()
                                val sent = sendRawLine("MOVE|$batchDx|$batchDy", expectedSessionId = event.sessionId)
                                val endNs = System.nanoTime()
                                val elapsedUs = (endNs - startNs) / 1_000L
                                stageCDTelemetry.recordMoveSubmission(
                                    submitStartNs = startNs,
                                    submitEndNs = endNs,
                                    firstPendingEventNs = batchFirstPendingNs,
                                    mergedSamples = batchMergedSamples,
                                    dx = batchDx,
                                    dy = batchDy,
                                    accepted = sent
                                )
                                if (sent) {
                                    diagMoveBatchesSentCount.incrementAndGet()
                                    updateAtomicMax(diagMaxSendRawLineUs, elapsedUs)
                                    updateAtomicMax(diagAllTimeMaxWriteUs, elapsedUs)
                                }
                            } catch (_: Exception) {
                                // El bucle lector de runSession gestiona la reconexión si se corta el socket
                                break
                            }

                            if (wasSealed) {
                                break
                            }
                        }
                    }

                    is OutboundEvent.ScrollBatch -> {
                        while (isActive) {
                            val batchDelta: Int
                            val wasSealed: Boolean

                            val shouldSend = synchronized(stagingLock) {
                                if (event.sessionId != activeSessionId || event.sessionId == 0L) {
                                    event.delta = 0
                                    event.sealed = true
                                    if (activeScrollBatch === event) {
                                        activeScrollBatch = null
                                    }
                                    batchDelta = 0
                                    wasSealed = true
                                    false
                                } else {
                                    batchDelta = event.delta
                                    event.delta = 0
                                    wasSealed = event.sealed
                                    if (batchDelta == 0 || wasSealed) {
                                        event.sealed = true
                                        if (activeScrollBatch === event) {
                                            activeScrollBatch = null
                                        }
                                    }
                                    batchDelta != 0
                                }
                            }

                            if (!shouldSend) {
                                break
                            }

                            try {
                                sendRawLine("SCROLL|$batchDelta", expectedSessionId = event.sessionId)
                            } catch (_: Exception) {
                                break
                            }

                            if (wasSealed) {
                                break
                            }
                        }
                    }

                    is OutboundEvent.ButtonCommand -> {
                        val isCurrentOwner = synchronized(stagingLock) {
                            event.sessionId != 0L && event.sessionId == activeSessionId
                        }
                        if (!isCurrentOwner || _connectionState.value !is ConnectionState.Connected) {
                            Log.w(
                                TAG,
                                "[BTN_DROPPED_INACTIVE] Descartado '${event.command}' (eventSession=${event.sessionId})"
                            )
                            continue
                        }
                        try {
                            val sent = sendRawLine(event.command, expectedSessionId = event.sessionId)
                            if (sent) {
                                Log.d(TAG, "[BTN_SENT_OK] Enviado al socket TCP: ${event.command} (session=${event.sessionId})")
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "[BTN_SEND_FAIL] Fallo al enviar '${event.command}': ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }

                    is OutboundEvent.ActionCommand -> {
                        val isCurrentOwner = synchronized(stagingLock) {
                            event.sessionId != 0L && event.sessionId == activeSessionId
                        }
                        if (!isCurrentOwner || _connectionState.value !is ConnectionState.Connected) {
                            Log.w(
                                TAG,
                                "[ACTION_DROPPED_INACTIVE] Descartado '${event.command}' (eventSession=${event.sessionId})"
                            )
                            continue
                        }
                        try {
                            val sent = sendRawLine(event.command, expectedSessionId = event.sessionId)
                            if (sent) {
                                Log.d(TAG, "[ACTION_SENT_OK] Enviado al socket TCP: ${event.command} (session=${event.sessionId})")
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "[ACTION_SEND_FAIL] Fallo al enviar '${event.command}': ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }

                    is OutboundEvent.KeyboardCommand -> {
                        val isCurrentOwner = synchronized(stagingLock) {
                            event.sessionId != 0L && event.sessionId == activeSessionId
                        }
                        if (!isCurrentOwner || _connectionState.value !is ConnectionState.Connected) {
                            Log.w(
                                TAG,
                                "[KEY_DROPPED_INACTIVE] Descartado '${event.command}' (eventSession=${event.sessionId})"
                            )
                            continue
                        }
                        try {
                            val sent = sendRawLine(event.command, expectedSessionId = event.sessionId)
                            if (sent) {
                                Log.d(TAG, "[KEY_SENT_OK] Enviado al socket TCP: ${event.command} (session=${event.sessionId})")
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "[KEY_SEND_FAIL] Fallo al enviar '${event.command}': ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    private fun allocateAndActivateSession(): Long {
        synchronized(stagingLock) {
            activeMoveBatch?.let {
                it.dx = 0
                it.dy = 0
                it.sealed = true
            }
            activeMoveBatch = null
            activeScrollBatch?.let {
                it.delta = 0
                it.sealed = true
            }
            activeScrollBatch = null
            val newId = ++nextSessionId
            activeSessionId = newId
            return newId
        }
    }

    private fun invalidateSessionIfOwned(expectedSessionId: Long): Boolean {
        if (expectedSessionId == 0L) return false
        synchronized(stagingLock) {
            if (activeSessionId != expectedSessionId) {
                return false
            }
            activeSessionId = 0L
            activeMoveBatch?.let {
                it.dx = 0
                it.dy = 0
                it.sealed = true
            }
            activeMoveBatch = null
            activeScrollBatch?.let {
                it.delta = 0
                it.sealed = true
            }
            activeScrollBatch = null
            return true
        }
    }

    private suspend fun detachAndCloseWriterIfOwned(
        expectedSessionId: Long,
        localWriter: BufferedWriter?,
        localSocket: Socket?
    ) {
        writeMutex.withLock {
            if (expectedSessionId != 0L && activeWriterSessionId == expectedSessionId) {
                activeWriter = null
                activeWriterSessionId = 0L
            }
        }
        try {
            localWriter?.close()
        } catch (_: Exception) {
        }
        try {
            localSocket?.close()
        } catch (_: Exception) {
        }
    }

    private class ReceiverIdentityMismatchException(message: String) : IOException(message)
    private class ServerBusyException(message: String) : IOException(message)
    private class AuthRequiredException(message: String) : IOException(message)
    private class CertificatePinningMismatchException(message: String) : IOException(message)

    override fun connect(
        host: String,
        port: Int,
        autoReconnect: Boolean,
        expectedReceiverId: String?,
        maxInitialAttempts: Int,
        connectTimeoutMs: Int,
        pinnedServerSpkiSha256: String?
    ) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) {
            _connectionState.value = ConnectionState.Error("Introduce una dirección IP válida.")
            return
        }
        if (port !in 1..65535) {
            _connectionState.value = ConnectionState.Error("El puerto debe estar entre 1 y 65535.")
            return
        }

        val cleanExpectedId = expectedReceiverId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPinnedSpki = pinnedServerSpkiSha256?.trim()?.lowercase()?.takeIf { it.length == 64 }
        val safeConnectTimeout = connectTimeoutMs.coerceIn(1500, 10000)

        val previousSessionId = synchronized(stagingLock) { activeSessionId }
        invalidateSessionIfOwned(previousSessionId)
        manualDisconnectRequested.set(false)
        _lastDisconnectWasManual.value = false
        connectionJob?.cancel()

        val newJob = scope.launch {
            var attempt = 1
            var everConnectedInCall = false
            val targetLabel = "$cleanHost:$port"

            while (isActive && !manualDisconnectRequested.get()) {
                _connectionState.value = ConnectionState.Connecting(
                    channel = transportChannel,
                    target = targetLabel,
                    attempt = attempt
                )

                var nextDelayMs = AutoReconnectPolicy.BACKOFF_STEPS_MS.first()
                try {
                    runSession(
                        host = cleanHost,
                        port = port,
                        targetLabel = targetLabel,
                        expectedReceiverId = cleanExpectedId,
                        pinnedServerSpkiSha256 = cleanPinnedSpki,
                        connectTimeoutMs = safeConnectTimeout,
                        onHandshakeVerified = {
                            everConnectedInCall = true
                            attempt = 0
                        }
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (busy: ServerBusyException) {
                    _connectionState.value = ConnectionState.Error(
                        message = busy.message ?: "SERVER_BUSY",
                        isRetrying = false,
                        isServerBusy = true
                    )
                    break
                } catch (authReq: AuthRequiredException) {
                    _connectionState.value = ConnectionState.Error(
                        message = authReq.message ?: "AUTH_REQUIRED",
                        isRetrying = false,
                        isAuthRequired = true
                    )
                    break
                } catch (certErr: CertificatePinningMismatchException) {
                    _connectionState.value = ConnectionState.Error(
                        message = certErr.message ?: "CERT_MISMATCH",
                        isRetrying = false,
                        isCertificateMismatch = true
                    )
                    break
                } catch (mismatch: ReceiverIdentityMismatchException) {
                    _connectionState.value = ConnectionState.Error(
                        message = mismatch.message ?: "El computador en $targetLabel no coincide con el guardado.",
                        isRetrying = false,
                        isIdentityMismatch = true
                    )
                    break
                } catch (e: Exception) {
                    val errorMsg = mapSocketException(e, targetLabel)
                    val retryAttempt = (attempt.coerceAtLeast(0)) + 1
                    val hitInitialLimit = !everConnectedInCall && maxInitialAttempts > 0 && retryAttempt > maxInitialAttempts
                    if (!autoReconnect || manualDisconnectRequested.get() || hitInitialLimit) {
                        _connectionState.value = ConnectionState.Error(
                            message = errorMsg,
                            isRetrying = false
                        )
                        break
                    } else {
                        nextDelayMs = AutoReconnectPolicy.nextDelayMs(
                            attemptNumber = retryAttempt,
                            failureKind = ReconnectFailureKind.RECEIVER_UNAVAILABLE,
                            jitterUnit = Random.nextDouble(-1.0, 1.0)
                        ) ?: AutoReconnectPolicy.MAX_NORMAL_RETRY_INTERVAL_MS
                        val waitSec = ((nextDelayMs + 500L) / 1000L).coerceAtLeast(1L)
                        _connectionState.value = ConnectionState.Error(
                            message = "$errorMsg (Reintentando en ${waitSec} s...)",
                            isRetrying = true
                        )
                    }
                }

                if (manualDisconnectRequested.get() || !autoReconnect) {
                    if (manualDisconnectRequested.get()) {
                        _connectionState.value = ConnectionState.Disconnected
                    }
                    break
                }

                attempt++
                delay(nextDelayMs)
            }
        }
        connectionJob = newJob
    }

    override fun disconnect(isUserInitiated: Boolean) {
        manualDisconnectRequested.set(true)
        _lastDisconnectWasManual.value = isUserInitiated
        pendingPingDeferred?.cancel()
        pendingPingDeferred = null

        val closingSessionId = synchronized(stagingLock) { activeSessionId }
        invalidateSessionIfOwned(closingSessionId)
        val jobToCancel = connectionJob

        scope.launch {
            try {
                if (closingSessionId != 0L) {
                    sendRawLine("DISCONNECT", expectedSessionId = closingSessionId)
                }
            } catch (_: Exception) {
                // Ignorar errores al cerrar
            } finally {
                jobToCancel?.cancel()
                detachAndCloseWriterIfOwned(
                    expectedSessionId = closingSessionId,
                    localWriter = null,
                    localSocket = null
                )
                val currentActive = synchronized(stagingLock) { activeSessionId }
                if (currentActive == 0L && connectionJob === jobToCancel) {
                    _connectionState.value = ConnectionState.Disconnected
                    _pingState.value = PingState.Idle
                }
            }
        }
    }

    override fun sendPing() {
        val currentState = _connectionState.value
        val targetSessionId = synchronized(stagingLock) { activeSessionId }
        if (currentState !is ConnectionState.Connected || targetSessionId == 0L) {
            _pingState.value = PingState.Failed("No hay conexión activa con el PC.")
            return
        }

        scope.launch {
            _pingState.value = PingState.Sending
            val startTimeNs = System.nanoTime()
            val pingId = System.currentTimeMillis().toString()
            val deferred = CompletableDeferred<Long>()
            pendingPingDeferred = deferred

            try {
                val sent = sendRawLine("PING|$pingId", expectedSessionId = targetSessionId)
                if (!sent) {
                    _pingState.value = PingState.Failed("La sesión de conexión cambió antes de enviar PING.")
                    return@launch
                }
                val pongTimeNs = withTimeoutOrNull(4000L) {
                    deferred.await()
                }

                if (pongTimeNs != null) {
                    val rttMs = ((pongTimeNs - startTimeNs) / 1_000_000L).coerceAtLeast(1L)
                    val total = pongCounter.incrementAndGet()
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    _pingState.value = PingState.PongReceived(
                        latencyMs = rttMs,
                        timeFormatted = timeStr,
                        totalPongs = total
                    )
                } else {
                    _pingState.value = PingState.Failed("Tiempo de espera agotado (sin respuesta PONG).")
                }
            } catch (e: Exception) {
                _pingState.value = PingState.Failed("Error al enviar PING: ${e.message ?: "Red no disponible"}")
            } finally {
                if (pendingPingDeferred === deferred) {
                    pendingPingDeferred = null
                }
            }
        }
    }

    override fun sendPointerDelta(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) {
            return
        }
        if (_connectionState.value !is ConnectionState.Connected) {
            return
        }

        diagMoveEventsCount.incrementAndGet()
        stageCDTelemetry.recordInputEnqueued(dx, dy)

        synchronized(stagingLock) {
            val sessionId = activeSessionId
            if (sessionId == 0L) {
                return
            }
            // Sellar cualquier lote de scroll previo para preservar orden FIFO estricto entre SCROLL y MOVE
            activeScrollBatch?.sealed = true
            activeScrollBatch = null

            val nowNs = System.nanoTime()
            val currentBatch = activeMoveBatch
            if (currentBatch != null && !currentBatch.sealed && currentBatch.sessionId == sessionId) {
                currentBatch.dx += dx
                currentBatch.dy += dy
                if (currentBatch.firstPendingNs == 0L) currentBatch.firstPendingNs = nowNs
                currentBatch.mergedSamples++
            } else {
                val newBatch = OutboundEvent.MoveBatch(
                    sessionId = sessionId,
                    dx = dx,
                    dy = dy,
                    firstPendingNs = nowNs,
                    mergedSamples = 1
                )
                activeMoveBatch = newBatch
                outboundQueue.trySend(newBatch)
            }
        }
    }

    override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {
        val state = _connectionState.value
        if (state !is ConnectionState.Connected) {
            Log.w(TAG, "[BTN_SKIP_NOT_CONNECTED] button=$button action=$action state=$state")
            return
        }
        val cmd = "BTN|${button.code}|${action.code}"

        synchronized(stagingLock) {
            val sessionId = activeSessionId
            if (sessionId == 0L) {
                Log.w(TAG, "[BTN_SKIP_NO_ACTIVE_SESSION] cmd=$cmd")
                return
            }
            // Sellar los lotes activos de movimiento y scroll para que todo evento previo se envíe antes de este BTN
            // y todo evento posterior cree un lote nuevo detrás de este BTN.
            activeMoveBatch?.sealed = true
            activeMoveBatch = null
            activeScrollBatch?.sealed = true
            activeScrollBatch = null

            val result = outboundQueue.trySend(
                OutboundEvent.ButtonCommand(
                    sessionId = sessionId,
                    command = cmd
                )
            )
            if (result.isSuccess) {
                Log.d(TAG, "[BTN_ENQUEUED] $cmd (session=$sessionId)")
            } else {
                Log.w(TAG, "[BTN_ENQUEUE_FAIL] No se pudo encolar $cmd")
            }
        }
    }

    override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {
        if (wheelDelta == 0) {
            return
        }
        if (_connectionState.value !is ConnectionState.Connected) {
            return
        }

        synchronized(stagingLock) {
            val sessionId = activeSessionId
            if (sessionId == 0L) {
                return
            }
            // Sellar cualquier lote de movimiento previo para preservar orden FIFO estricto entre MOVE y SCROLL
            activeMoveBatch?.sealed = true
            activeMoveBatch = null

            val currentBatch = activeScrollBatch
            if (currentBatch != null && !currentBatch.sealed && currentBatch.sessionId == sessionId) {
                currentBatch.delta += wheelDelta
            } else {
                val newBatch = OutboundEvent.ScrollBatch(
                    sessionId = sessionId,
                    delta = wheelDelta
                )
                activeScrollBatch = newBatch
                outboundQueue.trySend(newBatch)
            }
        }
    }

    override fun discardPendingScrollBatch() {
        synchronized(stagingLock) {
            activeScrollBatch?.let { batch ->
                batch.delta = 0
                batch.sealed = true
            }
            activeScrollBatch = null
        }
    }

    override fun sendProductivityAction(action: ProductivityAction) {
        val state = _connectionState.value
        if (state !is ConnectionState.Connected) {
            Log.w(TAG, "[ACTION_SKIP_NOT_CONNECTED] action=$action state=$state")
            return
        }
        val cmd = "ACTION|${action.code}"

        synchronized(stagingLock) {
            val sessionId = activeSessionId
            if (sessionId == 0L) {
                Log.w(TAG, "[ACTION_SKIP_NO_ACTIVE_SESSION] cmd=$cmd")
                return
            }
            // Sellar los lotes activos de movimiento y scroll para preservar el orden FIFO estricto
            activeMoveBatch?.sealed = true
            activeMoveBatch = null
            activeScrollBatch?.sealed = true
            activeScrollBatch = null

            val result = outboundQueue.trySend(
                OutboundEvent.ActionCommand(
                    sessionId = sessionId,
                    command = cmd
                )
            )
            if (result.isSuccess) {
                Log.d(TAG, "[ACTION_ENQUEUED] $cmd (session=$sessionId)")
            } else {
                Log.w(TAG, "[ACTION_ENQUEUE_FAIL] No se pudo encolar $cmd")
            }
        }
    }

    override fun sendUnicodeText(text: String) {
        if (text.isEmpty()) return
        val encoded = Base64.encodeToString(text.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        enqueueKeyboardCommand("TEXT_B64|$encoded")
    }

    override fun sendVirtualKey(keyCode: String, modifierMask: Int) {
        val cleanCode = keyCode.trim().uppercase(Locale.ROOT)
        if (cleanCode.isEmpty()) return
        enqueueKeyboardCommand("KEY|$cleanCode|$modifierMask")
    }

    override fun setHeldModifiers(modifierMask: Int) {
        val sanitized = modifierMask and 0x0F
        enqueueKeyboardCommand("MOD|$sanitized")
    }

    private fun enqueueKeyboardCommand(cmd: String) {
        val state = _connectionState.value
        if (state !is ConnectionState.Connected) {
            Log.w(TAG, "[KEY_SKIP_NOT_CONNECTED] cmd=$cmd state=$state")
            return
        }

        synchronized(stagingLock) {
            val sessionId = activeSessionId
            if (sessionId == 0L) {
                Log.w(TAG, "[KEY_SKIP_NO_ACTIVE_SESSION] cmd=$cmd")
                return
            }
            // Sellar los lotes activos de movimiento y scroll para preservar el orden FIFO estricto
            activeMoveBatch?.sealed = true
            activeMoveBatch = null
            activeScrollBatch?.sealed = true
            activeScrollBatch = null

            val result = outboundQueue.trySend(
                OutboundEvent.KeyboardCommand(
                    sessionId = sessionId,
                    command = cmd
                )
            )
            if (result.isSuccess) {
                Log.d(TAG, "[KEY_ENQUEUED] $cmd (session=$sessionId)")
            } else {
                Log.w(TAG, "[KEY_ENQUEUE_FAIL] No se pudo encolar $cmd")
            }
        }
    }

    private suspend fun runSession(
        host: String,
        port: Int,
        targetLabel: String,
        expectedReceiverId: String?,
        pinnedServerSpkiSha256: String?,
        connectTimeoutMs: Int,
        onHandshakeVerified: () -> Unit
    ) = withContext(Dispatchers.IO) {
        val ks = keystoreManager
        val ts = trustStore
        if (pinnedServerSpkiSha256.isNullOrBlank() || ks == null || ts == null) {
            throw AuthRequiredException("PAIRING_REQUIRED")
        }

        val rawSocket = Socket()
        var sslSocket: SSLSocket? = null
        var writer: BufferedWriter? = null
        var sessionId = 0L
        var heartbeat: Job? = null

        try {
            rawSocket.tcpNoDelay = true
            rawSocket.keepAlive = true
            rawSocket.connect(InetSocketAddress(host, port), connectTimeoutMs)

            // Verificación estricta de SPKI SHA-256 en el handshake TLS (nunca TrustManager permisivo).
            var pinningMismatch = false
            val pinnedTm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull()
                        ?: throw CertificateException("Empty server certificate chain")
                    val observed = PairingCryptoClient.computeSpkiSha256Hex(leaf)
                    val matched = MessageDigest.isEqual(
                        observed.toByteArray(StandardCharsets.US_ASCII),
                        pinnedServerSpkiSha256.lowercase(Locale.ROOT).toByteArray(StandardCharsets.US_ASCII)
                    )
                    if (!matched) {
                        pinningMismatch = true
                        throw CertificateException("Server SPKI fingerprint mismatch")
                    }
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(pinnedTm), SecureRandom())
            val tlsSock = (sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                tcpNoDelay = true
                keepAlive = true
                soTimeout = HANDSHAKE_TIMEOUT_MS
            }
            sslSocket = tlsSock

            try {
                tlsSock.startHandshake()
            } catch (e: Exception) {
                if (pinningMismatch) {
                    throw CertificatePinningMismatchException("CERT_MISMATCH")
                }
                throw e
            }

            val reader = BufferedReader(InputStreamReader(tlsSock.inputStream, StandardCharsets.UTF_8))
            val localWriter = BufferedWriter(OutputStreamWriter(tlsSock.outputStream, StandardCharsets.UTF_8))
            writer = localWriter

            if (manualDisconnectRequested.get()) {
                throw CancellationException("Sesión cancelada antes de autenticar.")
            }

            // Paso 1: Solicitar desafío de autenticación ECDSA dentro del túnel TLS verificado
            localWriter.write("AUTH_START|1\n")
            localWriter.flush()

            val challengeLine: String? = try {
                reader.readLine()
            } catch (_: SocketTimeoutException) {
                throw IOException("Tiempo agotado esperando desafío de autenticación.")
            }
            if (challengeLine == null) {
                throw IOException("El receptor cerró la conexión durante la autenticación.")
            }

            val chParts = challengeLine.trim().split("|")
            val firstToken = chParts.firstOrNull()?.uppercase(Locale.ROOT)
            if (firstToken == "SERVER_BUSY") {
                throw ServerBusyException("SERVER_BUSY")
            }
            if (firstToken != "AUTH_CHALLENGE" || chParts.size < 5 || chParts[1] != "1") {
                throw IOException("Respuesta de autenticación inesperada del receptor.")
            }

            val nonceB64 = chParts[2].trim()
            val receivedId = chParts[3].trim()
            val machineName = try {
                String(Base64.decode(chParts[4].trim(), Base64.NO_WRAP), StandardCharsets.UTF_8).trim()
            } catch (_: Exception) {
                ""
            }

            if (!expectedReceiverId.isNullOrBlank() &&
                (receivedId.isBlank() || !receivedId.equals(expectedReceiverId, ignoreCase = true))
            ) {
                throw ReceiverIdentityMismatchException(
                    "El receptor en $targetLabel no coincide con el computador guardado."
                )
            }

            // Paso 2: Firmar el desafío canónico con la clave privada ECDSA P-256 en AndroidKeyStore
            val clientDeviceId = ts.getOrCreateClientDeviceId()
            val transcript = PairingCryptoClient.buildAuthChallengeTranscript(
                serverSpkiSha256Hex = pinnedServerSpkiSha256,
                receiverId = receivedId,
                clientDeviceId = clientDeviceId,
                nonceBase64 = nonceB64
            )
            val sigDer = ks.signEcdsaSha256Der(transcript)
            val sigB64 = Base64.encodeToString(sigDer, Base64.NO_WRAP)

            localWriter.write("AUTH_RESPONSE|1|$clientDeviceId|$sigB64\n")
            localWriter.flush()

            val authResultLine: String? = try {
                reader.readLine()
            } catch (_: SocketTimeoutException) {
                throw IOException("Tiempo agotado esperando confirmación de autenticación.")
            }
            if (authResultLine == null) {
                throw IOException("El receptor cerró la conexión tras AUTH_RESPONSE.")
            }

            val resParts = authResultLine.trim().split("|")
            when (resParts.firstOrNull()?.uppercase(Locale.ROOT)) {
                "SERVER_BUSY" -> throw ServerBusyException("SERVER_BUSY")
                "AUTH_FAIL" -> throw AuthRequiredException(resParts.getOrNull(1) ?: "UNAUTHORIZED")
                "AUTH_OK" -> Unit
                else -> throw IOException("Respuesta inesperada del receptor tras AUTH_RESPONSE.")
            }

            val confirmedName = resParts.getOrNull(3)?.let {
                try {
                    String(Base64.decode(it.trim(), Base64.NO_WRAP), StandardCharsets.UTF_8).trim()
                } catch (_: Exception) {
                    machineName
                }
            }.orEmpty().ifEmpty { machineName }

            // Autenticado y propietario exclusivo concedido: restaurar timeout normal y activar sesión.
            tlsSock.soTimeout = READ_TIMEOUT_MS
            sessionId = allocateAndActivateSession()

            if (manualDisconnectRequested.get()) {
                throw CancellationException("Sesión $sessionId cancelada antes de instalar writer.")
            }
            writeMutex.withLock {
                if (manualDisconnectRequested.get() || sessionId <= activeWriterSessionId) {
                    throw CancellationException("Sesión $sessionId reemplazada antes de instalar writer.")
                }
                activeWriter = localWriter
                activeWriterSessionId = sessionId
            }

            onHandshakeVerified()
            val capturedSessionId = sessionId
            val stillOwnedAtConnect = synchronized(stagingLock) { activeSessionId == capturedSessionId }
            if (stillOwnedAtConnect) {
                _remoteInputStatus.value = RemoteInputStatus.NORMAL
                _connectionState.value = ConnectionState.Connected(
                    channel = transportChannel,
                    target = targetLabel,
                    serverInfo = "TLS",
                    host = host,
                    port = port,
                    pcName = confirmedName,
                    receiverId = receivedId
                )
                // Negociación retrocompatible de capacidades (Fase D.2.3): receptores D.2.1 ignoran CAPS=...
                try {
                    sendRawLine("HELLO|AndroidRemote-Android|CAPS=INPUT_STATUS_V1", expectedSessionId = capturedSessionId)
                } catch (_: Exception) {
                }
            }

            // Latido ligero para detectar conexiones muertas sin interferir con el PING/PONG de prueba.
            heartbeat = launch {
                while (isActive) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    try {
                        val sent = sendRawLine("PING|$HEARTBEAT_ID", expectedSessionId = capturedSessionId)
                        if (!sent) break
                    } catch (_: Exception) {
                        try { tlsSock.close() } catch (_: Exception) {}
                        break
                    }
                }
            }

            // Bucle de lectura continua dentro del túnel TLS
            while (isActive && !manualDisconnectRequested.get()) {
                val line: String? = try {
                    reader.readLine()
                } catch (_: SocketTimeoutException) {
                    throw IOException("Sin respuesta del PC (conexión perdida).")
                }
                if (line == null) {
                    throw IOException("El servidor de Windows cerró la conexión.")
                }

                val parts = line.trim().split("|")
                when (parts.firstOrNull()?.uppercase(Locale.ROOT)) {
                    "PONG" -> {
                        if (parts.getOrNull(1) != HEARTBEAT_ID) {
                            pendingPingDeferred?.complete(System.nanoTime())
                        }
                    }
                    "INPUT_STATUS" -> {
                        _remoteInputStatus.value = RemoteInputStatus.fromProtocol(parts.getOrNull(1))
                    }
                    "BYE" -> {
                        if (!manualDisconnectRequested.get()) {
                            throw IOException("El servidor de Windows cerró la conexión.")
                        }
                        break
                    }
                }
            }
        } finally {
            heartbeat?.cancel()
            _remoteInputStatus.value = RemoteInputStatus.NORMAL
            invalidateSessionIfOwned(sessionId)
            detachAndCloseWriterIfOwned(
                expectedSessionId = sessionId,
                localWriter = writer,
                localSocket = sslSocket ?: rawSocket
            )
        }
    }

    private suspend fun sendRawLine(line: String, expectedSessionId: Long): Boolean {
        if (expectedSessionId == 0L) {
            return false
        }
        return writeMutex.withLock {
            if (expectedSessionId != activeWriterSessionId) {
                Log.d(
                    TAG,
                    "[DROP_STALE_SESSION_WRITE] Descartado '$line' (expectedSession=$expectedSessionId != activeWriterSession=$activeWriterSessionId)"
                )
                return@withLock false
            }
            val writer = activeWriter ?: throw IOException("Socket no conectado.")
            withContext(Dispatchers.IO) {
                writer.write(line)
                writer.write("\n")
                writer.flush()
            }
            true
        }
    }

    private fun updateAtomicMax(target: AtomicLong, candidate: Long) {
        while (true) {
            val current = target.get()
            if (candidate <= current) return
            if (target.compareAndSet(current, candidate)) return
        }
    }

    private fun mapSocketException(e: Exception, target: String): String {
        val raw = e.message ?: ""
        return when {
            raw.contains("Sin respuesta del PC", ignoreCase = true) ->
                "Se perdió la comunicación con $target."
            raw.contains("ECONNREFUSED", ignoreCase = true) ||
                raw.contains("Connection refused", ignoreCase = true) ->
                "Conexión rechazada en $target. Verifica que el receptor de Windows esté abierto."
            raw.contains("timeout", ignoreCase = true) ||
                raw.contains("ETIMEDOUT", ignoreCase = true) ->
                "Tiempo agotado al conectar con $target. Verifica la IP, la red Wi-Fi y el Firewall de Windows."
            raw.contains("ENETUNREACH", ignoreCase = true) ||
                raw.contains("EHOSTUNREACH", ignoreCase = true) ->
                "No se puede alcanzar $target en la red actual."
            else -> raw.ifBlank { "Se perdió la conexión con $target." }
        }
    }

    private companion object {
        const val TAG = "WifiTcpTransport"
        const val HEARTBEAT_ID = "hb"
        const val HEARTBEAT_INTERVAL_MS = 8_000L
        const val HANDSHAKE_TIMEOUT_MS = 4_000
        const val READ_TIMEOUT_MS = 25_000
    }
}
