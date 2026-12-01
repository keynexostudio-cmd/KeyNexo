package com.androidremote.data.transport

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Deterministic single-owner transport router guaranteeing:
 * - Only ONE transport owns physical input events at any time (WIFI or BLUETOOTH).
 * - NO automatic transport switching (channel changes are strictly user-initiated).
 * - Safe switching protocol: releases all held mouse buttons, discards pending batches,
 *   disconnects the outgoing transport cleanly, advances ownership generation, and then
 *   switches active channel so no stale input can replay on the new transport.
 */
class ActiveTransportRouter(
    private val wifiTransport: RemoteTransport,
    private val bluetoothTransport: RemoteTransport,
    private val scope: CoroutineScope,
    initialChannel: ConnectionChannel = ConnectionChannel.WIFI,
    private val usbTransport: RemoteTransport = wifiTransport,
    private val usbEsp32HidTransport: RemoteTransport? = null
) : RemoteTransport {

    private val switchLock = Any()

    private val _activeChannel = MutableStateFlow(sanitizeChannel(initialChannel))
    val activeChannel: StateFlow<ConnectionChannel> = _activeChannel.asStateFlow()

    private val _ownershipGeneration = MutableStateFlow(1L)
    val ownershipGeneration: StateFlow<Long> = _ownershipGeneration.asStateFlow()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _pingState = MutableStateFlow<PingState>(PingState.Idle)
    override val pingState: StateFlow<PingState> = _pingState.asStateFlow()

    private val _remoteInputStatus = MutableStateFlow(RemoteInputStatus.NORMAL)
    override val remoteInputStatus: StateFlow<RemoteInputStatus> = _remoteInputStatus.asStateFlow()

    private val _lastDisconnectWasManual = MutableStateFlow(false)
    override val lastDisconnectWasManual: StateFlow<Boolean> = _lastDisconnectWasManual.asStateFlow()

    // Authoritative session-scoped held modifier bitmask (Phase D.5.1.2.1):
    // survives Activity recreation, Compose recomposition, one-handed mode, and temporary app switches.
    private val _heldModifierMask = MutableStateFlow(0)
    val heldModifierMask: StateFlow<Int> = _heldModifierMask.asStateFlow()

    private var mirrorJobs: List<Job> = emptyList()

    init {
        attachMirrorCollectors(currentTransport())
    }

    fun currentTransport(): RemoteTransport = when (_activeChannel.value) {
        ConnectionChannel.BLUETOOTH -> bluetoothTransport
        ConnectionChannel.USB_WINDOWS_RECEIVER -> usbTransport
        ConnectionChannel.USB_ESP32_HID -> usbEsp32HidTransport ?: wifiTransport
        else -> wifiTransport
    }

    /**
     * Safely switches the active manual transport:
     * 1. Discards pending scroll/move batches on outgoing transport.
     * 2. Releases any held mouse buttons and cleanly disconnects outgoing transport.
     * 3. Advances ownershipGeneration so stale queued UI events cannot replay.
     * 4. Rebinds mirrored StateFlows to the newly selected transport.
     */
    fun switchChannelSafely(targetChannel: ConnectionChannel): Boolean {
        val sanitized = sanitizeChannel(targetChannel)
        synchronized(switchLock) {
            if (_activeChannel.value == sanitized) return false
            val outgoing = currentTransport()

            // Release held inputs and cleanly disconnect outgoing transport before switching ownership
            outgoing.abortPendingRecovery()
            outgoing.discardPendingScrollBatch()
            if (outgoing.connectionState.value is ConnectionState.Connected) {
                if (_heldModifierMask.value != 0) {
                    outgoing.setHeldModifiers(0)
                }
                outgoing.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)
                outgoing.sendMouseButton(MouseButton.RIGHT, MouseButtonAction.UP)
                outgoing.sendMouseButton(MouseButton.MIDDLE, MouseButtonAction.UP)
            }
            _heldModifierMask.value = 0
            if (outgoing.connectionState.value !is ConnectionState.Disconnected) {
                outgoing.disconnect(isUserInitiated = true)
            }

            _ownershipGeneration.value = _ownershipGeneration.value + 1L
            _activeChannel.value = sanitized
            attachMirrorCollectors(currentTransport())
            return true
        }
    }

    override fun connect(
        host: String,
        port: Int,
        autoReconnect: Boolean,
        expectedReceiverId: String?,
        maxInitialAttempts: Int,
        connectTimeoutMs: Int,
        pinnedServerSpkiSha256: String?
    ) {
        currentTransport().connect(
            host = host,
            port = port,
            autoReconnect = autoReconnect,
            expectedReceiverId = expectedReceiverId,
            maxInitialAttempts = maxInitialAttempts,
            connectTimeoutMs = connectTimeoutMs,
            pinnedServerSpkiSha256 = pinnedServerSpkiSha256
        )
    }

    override fun disconnect(isUserInitiated: Boolean) {
        synchronized(switchLock) {
            val target = currentTransport()
            if (target.connectionState.value is ConnectionState.Connected && _heldModifierMask.value != 0) {
                target.setHeldModifiers(0)
            }
            _heldModifierMask.value = 0
        }
        currentTransport().disconnect(isUserInitiated)
    }

    override fun sendPing() {
        currentTransport().sendPing()
    }

    override fun sendPointerDelta(dx: Int, dy: Int) {
        currentTransport().sendPointerDelta(dx, dy)
    }

    override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) {
        currentTransport().sendMouseButton(button, action)
    }

    override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {
        currentTransport().sendVerticalScroll(wheelDelta, isIntentionalTap, isTouchScroll)
    }

    override fun discardPendingScrollBatch() {
        currentTransport().discardPendingScrollBatch()
    }

    override fun sendProductivityAction(action: ProductivityAction) {
        currentTransport().sendProductivityAction(action)
    }

    override fun sendUnicodeText(text: String) {
        currentTransport().sendUnicodeText(text)
    }

    override fun sendVirtualKey(keyCode: String, modifierMask: Int) {
        currentTransport().sendVirtualKey(keyCode, modifierMask)
    }

    override fun setHeldModifiers(modifierMask: Int) {
        val sanitized = modifierMask and 0x0F
        synchronized(switchLock) {
            if (_heldModifierMask.value == sanitized) return
            val target = currentTransport()
            if (target.connectionState.value !is ConnectionState.Connected) {
                _heldModifierMask.value = 0
                return
            }
            _heldModifierMask.value = sanitized
            target.setHeldModifiers(sanitized)
        }
    }

    private fun attachMirrorCollectors(target: RemoteTransport) {
        mirrorJobs.forEach { it.cancel() }
        _connectionState.value = target.connectionState.value
        if (target.connectionState.value !is ConnectionState.Connected) {
            _heldModifierMask.value = 0
        }
        _pingState.value = target.pingState.value
        _remoteInputStatus.value = target.remoteInputStatus.value
        _lastDisconnectWasManual.value = target.lastDisconnectWasManual.value

        mirrorJobs = listOf(
            scope.launch {
                target.connectionState.collect { st ->
                    _connectionState.value = st
                    if (st is ConnectionState.Disconnected || (st is ConnectionState.Error && !st.isRetrying)) {
                        _heldModifierMask.value = 0
                    }
                }
            },
            scope.launch { target.pingState.collect { _pingState.value = it } },
            scope.launch { target.remoteInputStatus.collect { _remoteInputStatus.value = it } },
            scope.launch { target.lastDisconnectWasManual.collect { _lastDisconnectWasManual.value = it } }
        )
    }

    companion object {
        fun sanitizeChannel(channel: ConnectionChannel): ConnectionChannel = when (channel) {
            ConnectionChannel.BLUETOOTH -> ConnectionChannel.BLUETOOTH
            ConnectionChannel.USB_WINDOWS_RECEIVER -> ConnectionChannel.USB_WINDOWS_RECEIVER
            ConnectionChannel.USB_ESP32_HID -> ConnectionChannel.USB_ESP32_HID
            else -> ConnectionChannel.WIFI
        }
    }
}
