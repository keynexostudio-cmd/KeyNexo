package com.androidremote.data.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.random.Random

/**
 * Deterministic, cancellation-safe state machine for automatic USB tethering reconnection
 * (Phase D.5.1.1 Checkpoint C).
 *
 * Guarantees:
 * - Only runs when USB channel is active AND auto-reconnect is enabled AND user did not manually disconnect.
 * - Tracks an ownership generation counter so stale coroutines can never connect after disconnect or channel switch.
 * - Uses bounded exponential backoff with jitter (1.5s -> 3s -> 6s -> 12s -> 20s cap) to avoid aggressive scanning.
 * - Immediately pauses when the USB interface disappears and resumes promptly when [onNetworkSignal] fires.
 * - Detects USB IPv4 subnet changes (common when Android toggles USB tethering) and triggers fresh discovery.
 * - Never claims Connected itself; delegates authenticated TLS connection to [connectAction].
 */
enum class UsbAutoReconnectPhase {
    IDLE,
    WAITING_FOR_USB_INTERFACE,
    SEARCHING_RECEIVER,
    CONNECTING,
    BACKOFF_WAIT,
    PAUSED_MANUAL_DISCONNECT
}

data class UsbAutoReconnectStatus(
    val phase: UsbAutoReconnectPhase = UsbAutoReconnectPhase.IDLE,
    val attempt: Int = 0,
    val lastDetectedLocalIp: String = "",
    val lastFoundPcName: String = "",
    val lastFoundPcIp: String = ""
)

class UsbAutoReconnectController(
    private val scope: CoroutineScope,
    private val interfaceDetector: () -> UsbInterfaceSnapshot,
    private val discoverReceiver: suspend (expectedReceiverId: String?) -> DiscoveredPc?,
    private val expectedReceiverIdProvider: () -> String?,
    private val connectAction: (DiscoveredPc) -> Unit,
    private val isConnected: () -> Boolean,
    private val isConnecting: () -> Boolean,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val jitterFractionProvider: () -> Double = { Random.nextDouble(-0.15, 0.15) }
) {
    private val _status = MutableStateFlow(UsbAutoReconnectStatus())
    val status: StateFlow<UsbAutoReconnectStatus> = _status.asStateFlow()

    private val generation = AtomicLong(0L)
    private var monitorJob: Job? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var usbChannelActive: Boolean = false

    @Volatile
    private var manuallyDisconnected: Boolean = false

    @Volatile
    private var lastObservedLocalIp: String = ""

    fun setChannelAndAutoReconnect(isUsbActive: Boolean, autoReconnectEnabled: Boolean) {
        val changed = (usbChannelActive != isUsbActive) || (enabled != autoReconnectEnabled)
        usbChannelActive = isUsbActive
        enabled = autoReconnectEnabled
        if (!isUsbActive || !autoReconnectEnabled) {
            stopInternal(
                if (manuallyDisconnected && isUsbActive) UsbAutoReconnectPhase.PAUSED_MANUAL_DISCONNECT
                else UsbAutoReconnectPhase.IDLE
            )
            return
        }
        if (changed && !manuallyDisconnected) {
            restartLoopIfEligible()
        }
    }

    /**
     * Called when the user explicitly disconnects. Immediately cancels any in-flight or scheduled
     * reconnection and stays paused until the user manually connects, searches, or re-enables.
     */
    fun onManualDisconnect() {
        manuallyDisconnected = true
        stopInternal(UsbAutoReconnectPhase.PAUSED_MANUAL_DISCONNECT)
    }

    /**
     * Clears the manual-disconnect pause when the user explicitly initiates a USB connect/search
     * or toggles auto-reconnect back on.
     */
    fun clearManualDisconnectAndResume() {
        manuallyDisconnected = false
        if (usbChannelActive && enabled) {
            restartLoopIfEligible()
        } else {
            _status.value = _status.value.copy(phase = UsbAutoReconnectPhase.IDLE, attempt = 0)
        }
    }

    /**
     * Triggered by Android ConnectivityManager callbacks, USB_STATE / TETHER_STATE broadcasts,
     * app foreground resume, or transport disconnect events.
     */
    fun onNetworkSignal() {
        if (!usbChannelActive || !enabled || manuallyDisconnected) return
        if (isConnected() || isConnecting()) return
        restartLoopIfEligible()
    }

    /**
     * Called when the USB transport drops unexpectedly (cable removed, receiver restarted, IP changed).
     */
    fun onUnexpectedDisconnect() {
        if (!usbChannelActive || !enabled || manuallyDisconnected) return
        restartLoopIfEligible()
    }

    fun stop() {
        stopInternal(UsbAutoReconnectPhase.IDLE)
    }

    private fun stopInternal(nextPhase: UsbAutoReconnectPhase) {
        generation.incrementAndGet()
        monitorJob?.cancel()
        monitorJob = null
        _status.value = _status.value.copy(phase = nextPhase, attempt = 0)
    }

    private fun restartLoopIfEligible() {
        val myGen = generation.incrementAndGet()
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var attempt = 0
            while (isActive && generation.get() == myGen) {
                if (!usbChannelActive || !enabled || manuallyDisconnected) {
                    return@launch
                }
                if (isConnected()) {
                    _status.value = _status.value.copy(phase = UsbAutoReconnectPhase.IDLE, attempt = 0)
                    return@launch
                }
                if (isConnecting()) {
                    _status.value = _status.value.copy(phase = UsbAutoReconnectPhase.CONNECTING)
                    delayFn(CONNECTING_POLL_MS)
                    continue
                }

                val usb = interfaceDetector()
                if (!usb.isDetected || usb.localIpv4.isBlank()) {
                    lastObservedLocalIp = ""
                    attempt = 0
                    _status.value = _status.value.copy(
                        phase = UsbAutoReconnectPhase.WAITING_FOR_USB_INTERFACE,
                        attempt = 0,
                        lastDetectedLocalIp = ""
                    )
                    delayFn(INTERFACE_WAIT_POLL_MS)
                    continue
                }

                // If the USB local IPv4 changed (e.g. USB tethering toggled), reset backoff immediately
                if (lastObservedLocalIp.isNotEmpty() && lastObservedLocalIp != usb.localIpv4) {
                    attempt = 0
                }
                lastObservedLocalIp = usb.localIpv4

                attempt++
                _status.value = _status.value.copy(
                    phase = UsbAutoReconnectPhase.SEARCHING_RECEIVER,
                    attempt = attempt,
                    lastDetectedLocalIp = usb.localIpv4
                )

                val expectedId = expectedReceiverIdProvider()
                val discovered = try {
                    discoverReceiver(expectedId)
                } catch (_: Exception) {
                    null
                }

                if (generation.get() != myGen || !usbChannelActive || !enabled || manuallyDisconnected) {
                    return@launch
                }

                if (discovered != null &&
                    UsbNetworkDetector.isSameIpv4Subnet(usb.localIpv4, discovered.ipAddress, usb.prefixLength)
                ) {
                    _status.value = _status.value.copy(
                        phase = UsbAutoReconnectPhase.CONNECTING,
                        attempt = attempt,
                        lastDetectedLocalIp = usb.localIpv4,
                        lastFoundPcName = discovered.pcName,
                        lastFoundPcIp = discovered.ipAddress
                    )
                    connectAction(discovered)
                    // Give the TLS transport a brief window to establish before checking again
                    delayFn(POST_CONNECT_SETTLE_MS)
                    if (isConnected()) {
                        _status.value = _status.value.copy(phase = UsbAutoReconnectPhase.IDLE, attempt = 0)
                        return@launch
                    }
                }

                val backoffMs = computeBackoffMs(attempt, jitterFractionProvider())
                _status.value = _status.value.copy(
                    phase = UsbAutoReconnectPhase.BACKOFF_WAIT,
                    attempt = attempt,
                    lastDetectedLocalIp = usb.localIpv4
                )
                delayFn(backoffMs)
            }
        }
    }

    companion object {
        const val INITIAL_BACKOFF_MS = 1500L
        const val MAX_BACKOFF_MS = 20000L
        private const val INTERFACE_WAIT_POLL_MS = 2500L
        private const val CONNECTING_POLL_MS = 1000L
        private const val POST_CONNECT_SETTLE_MS = 3500L

        fun computeBackoffMs(attempt: Int, jitterFraction: Double): Long {
            val exp = (attempt - 1).coerceIn(0, 5)
            val base = min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl exp)
            val clampedJitter = jitterFraction.coerceIn(-0.2, 0.2)
            return (base * (1.0 + clampedJitter)).toLong().coerceIn(500L, MAX_BACKOFF_MS)
        }
    }
}
