package com.androidremote.data.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/**
 * Privacy-safe diagnostic snapshot of the latest USB discovery attempt (Phase D.5.1.1).
 * Contains zero credentials, keys, or non-USB LAN data.
 */
data class UsbDiscoveryDiagnostics(
    val interfaceName: String = "",
    val localIpv4: String = "",
    val broadcastIpv4: String = "",
    val prefixLength: Int = 0,
    val usedCachedUnicast: Boolean = false,
    val usedSubnetUnicastFallback: Boolean = false,
    val responsesReceived: Int = 0,
    val filteredOutResponses: Int = 0
)

/**
 * USB-scoped layered UDP receiver discovery (Phase D.5.0 / D.5.1.1 Checkpoint B).
 *
 * Layered strategy strictly bounded to the verified USB tethering interface:
 * 1. USB-bound directed broadcast (`ANDROID_REMOTE_DISCOVER|1.0` -> `usb.broadcastIpv4:45679`).
 * 2. Direct unicast probe to previously verified cached USB IP if it belongs to the active USB subnet.
 * 3. Controlled, bounded unicast UDP probe across the verified private USB `/24..30` subnet ONLY if
 *    broadcast and cached IP receive no response (handles Windows Firewall Public-profile broadcast drops).
 * 4. Strict response validation: ignores packets outside the USB subnet or echoed from the phone itself,
 *    and parses the exact Windows `UdpDiscoveryResponder` wire format (`ANDROID_REMOTE_OFFER|...`).
 */
class UsbPcDiscovery(
    private val scope: CoroutineScope,
    private val interfaceDetector: () -> UsbInterfaceSnapshot = UsbNetworkDetector::detectActiveUsbInterface,
    private val cachedUsbIpProvider: () -> String? = { null },
    private val enableSubnetUnicastFallback: Boolean = true
) {
    private val _discoveryState = MutableStateFlow<PcDiscoveryState>(PcDiscoveryState.Idle)
    val discoveryState: StateFlow<PcDiscoveryState> = _discoveryState.asStateFlow()

    private val _usbInterface = MutableStateFlow(UsbInterfaceSnapshot())
    val usbInterface: StateFlow<UsbInterfaceSnapshot> = _usbInterface.asStateFlow()

    private val _lastDiagnostics = MutableStateFlow(UsbDiscoveryDiagnostics())
    val lastDiagnostics: StateFlow<UsbDiscoveryDiagnostics> = _lastDiagnostics.asStateFlow()

    private var searchJob: Job? = null

    fun refreshUsbInterface(): UsbInterfaceSnapshot {
        val snap = interfaceDetector()
        _usbInterface.value = snap
        return snap
    }

    fun startSearch(discoveryPort: Int = DEFAULT_DISCOVERY_PORT) {
        searchJob?.cancel()
        searchJob = scope.launch {
            val usb = withContext(Dispatchers.IO) { interfaceDetector() }
            _usbInterface.value = usb
            if (!usb.isDetected || usb.localIpv4.isBlank() || usb.broadcastIpv4.isBlank()) {
                _lastDiagnostics.value = UsbDiscoveryDiagnostics()
                _discoveryState.value = PcDiscoveryState.Empty
                return@launch
            }

            _discoveryState.value = PcDiscoveryState.Searching()
            val foundMap = LinkedHashMap<String, DiscoveredPc>()

            try {
                val results = runLayeredUsbDiscovery(
                    usb = usb,
                    discoveryPort = discoveryPort,
                    expectedReceiverId = null,
                    stopOnFirstMatch = false,
                    onPartialResult = { partial ->
                        foundMap.clear()
                        partial.forEach { foundMap[it.uniqueKey] = it }
                        _discoveryState.value = PcDiscoveryState.Searching(partialResults = partial)
                    }
                )
                _discoveryState.value = if (results.isNotEmpty()) {
                    PcDiscoveryState.Results(results)
                } else {
                    PcDiscoveryState.Empty
                }
            } catch (e: Exception) {
                if (foundMap.isNotEmpty()) {
                    _discoveryState.value = PcDiscoveryState.Results(foundMap.values.toList())
                } else {
                    _discoveryState.value = PcDiscoveryState.Error(
                        e.message ?: "USB discovery error"
                    )
                }
            }
        }
    }

    /**
     * Cancelable, bounded discovery used by automatic USB reconnection (Phase D.5.1.1 Checkpoint C).
     * Does not overwrite manual search UI state ([discoveryState]).
     * If [expectedReceiverId] is provided, prioritizes a matching receiver ID; otherwise returns the
     * first verified Windows receiver on the active USB subnet.
     */
    suspend fun findUsbReceiver(
        expectedReceiverId: String? = null,
        discoveryPort: Int = DEFAULT_DISCOVERY_PORT
    ): DiscoveredPc? {
        val usb = withContext(Dispatchers.IO) { interfaceDetector() }
        _usbInterface.value = usb
        if (!usb.isDetected || usb.localIpv4.isBlank() || usb.broadcastIpv4.isBlank()) {
            return null
        }
        val cleanExpectedId = expectedReceiverId?.trim()?.takeIf { it.isNotEmpty() }
        return try {
            val found = runLayeredUsbDiscovery(
                usb = usb,
                discoveryPort = discoveryPort,
                expectedReceiverId = cleanExpectedId,
                stopOnFirstMatch = true,
                onPartialResult = null
            )
            if (cleanExpectedId != null) {
                found.firstOrNull { it.receiverId.equals(cleanExpectedId, ignoreCase = true) }
                    ?: found.firstOrNull()
            } else {
                found.firstOrNull()
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun runLayeredUsbDiscovery(
        usb: UsbInterfaceSnapshot,
        discoveryPort: Int,
        expectedReceiverId: String?,
        stopOnFirstMatch: Boolean,
        onPartialResult: ((List<DiscoveredPc>) -> Unit)?
    ): List<DiscoveredPc> = withContext(Dispatchers.IO) {
        val foundMap = LinkedHashMap<String, DiscoveredPc>()
        var responsesReceived = 0
        var filteredOut = 0
        var usedCachedUnicast = false
        var usedSubnetFallback = false

        val cachedIp = cachedUsbIpProvider()?.trim().orEmpty()
            .takeIf {
                it.isNotEmpty() &&
                    it != usb.localIpv4 &&
                    UsbNetworkDetector.isSameIpv4Subnet(usb.localIpv4, it, usb.prefixLength)
            }

        val localBind = InetSocketAddress(InetAddress.getByName(usb.localIpv4), 0)
        DatagramSocket(localBind).use { socket ->
            socket.broadcast = true
            socket.reuseAddress = true
            socket.soTimeout = RECEIVE_STEP_TIMEOUT_MS

            val targetBroadcast = InetAddress.getByName(usb.broadcastIpv4)
            val cachedTarget = cachedIp?.let {
                try {
                    InetAddress.getByName(it)
                } catch (_: Exception) {
                    null
                }
            }
            val requestBytes = DISCOVER_REQUEST_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
            val receiveBuffer = ByteArray(1024)

            fun drainReceiveOnce(): Boolean {
                return try {
                    val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                    socket.receive(receivePacket)
                    val senderIp = receivePacket.address?.hostAddress.orEmpty()
                    if (senderIp == usb.localIpv4 ||
                        !UsbNetworkDetector.isSameIpv4Subnet(usb.localIpv4, senderIp, usb.prefixLength)
                    ) {
                        filteredOut++
                        return false
                    }
                    val responseText = String(
                        receivePacket.data,
                        receivePacket.offset,
                        receivePacket.length,
                        StandardCharsets.UTF_8
                    ).trim()
                    val parsed = parseOfferPacket(responseText, senderIp)
                    if (parsed != null) {
                        responsesReceived++
                        if (!foundMap.containsKey(parsed.uniqueKey)) {
                            foundMap[parsed.uniqueKey] = parsed
                            onPartialResult?.invoke(foundMap.values.toList())
                        }
                        if (stopOnFirstMatch) {
                            if (expectedReceiverId == null ||
                                parsed.receiverId.equals(expectedReceiverId, ignoreCase = true)
                            ) {
                                return true
                            }
                        }
                    } else {
                        filteredOut++
                    }
                    false
                } catch (_: SocketTimeoutException) {
                    false
                }
            }

            // Phase 1 & 2: USB directed broadcast + cached USB IP direct unicast
            val phase1Start = System.currentTimeMillis()
            var nextSendTime = phase1Start
            var matchedEarly = false

            while (isActive && !matchedEarly && (System.currentTimeMillis() - phase1Start) < BROADCAST_PHASE_DURATION_MS) {
                val now = System.currentTimeMillis()
                if (now >= nextSendTime) {
                    try {
                        socket.send(DatagramPacket(requestBytes, requestBytes.size, targetBroadcast, discoveryPort))
                    } catch (_: Exception) {
                    }
                    if (cachedTarget != null) {
                        usedCachedUnicast = true
                        try {
                            socket.send(DatagramPacket(requestBytes, requestBytes.size, cachedTarget, discoveryPort))
                        } catch (_: Exception) {
                        }
                    }
                    nextSendTime = now + BROADCAST_INTERVAL_MS
                }
                if (drainReceiveOnce()) {
                    matchedEarly = true
                }
            }

            // Phase 3: Controlled, bounded USB-subnet unicast UDP fallback ONLY if broadcast & cache found nothing
            if (!matchedEarly && foundMap.isEmpty() && enableSubnetUnicastFallback && isActive) {
                val hosts = UsbNetworkDetector.enumerateBoundedUsbSubnetHosts(
                    localIpv4 = usb.localIpv4,
                    prefixLength = usb.prefixLength,
                    maxHosts = MAX_SUBNET_FALLBACK_HOSTS
                )
                if (hosts.isNotEmpty()) {
                    usedSubnetFallback = true
                    socket.soTimeout = FALLBACK_RECEIVE_STEP_TIMEOUT_MS
                    var index = 0
                    while (isActive && !matchedEarly && index < hosts.size) {
                        val batchEnd = (index + SUBNET_PROBE_BATCH_SIZE).coerceAtMost(hosts.size)
                        for (i in index until batchEnd) {
                            try {
                                val addr = InetAddress.getByName(hosts[i])
                                socket.send(DatagramPacket(requestBytes, requestBytes.size, addr, discoveryPort))
                            } catch (_: Exception) {
                            }
                        }
                        index = batchEnd
                        if (drainReceiveOnce()) {
                            matchedEarly = true
                        }
                    }
                    // Final brief listen window for straggling unicast replies
                    val tailStart = System.currentTimeMillis()
                    while (isActive && !matchedEarly && (System.currentTimeMillis() - tailStart) < FALLBACK_TAIL_LISTEN_MS) {
                        if (drainReceiveOnce()) {
                            matchedEarly = true
                        }
                    }
                }
            }
        }

        _lastDiagnostics.value = UsbDiscoveryDiagnostics(
            interfaceName = usb.interfaceName,
            localIpv4 = usb.localIpv4,
            broadcastIpv4 = usb.broadcastIpv4,
            prefixLength = usb.prefixLength,
            usedCachedUnicast = usedCachedUnicast,
            usedSubnetUnicastFallback = usedSubnetFallback,
            responsesReceived = responsesReceived,
            filteredOutResponses = filteredOut
        )

        foundMap.values.toList()
    }

    fun stopSearch() {
        searchJob?.cancel()
        searchJob = null
    }

    fun reset() {
        stopSearch()
        _discoveryState.value = PcDiscoveryState.Idle
    }

    companion object {
        const val DEFAULT_DISCOVERY_PORT = 45679
        const val DEFAULT_TCP_PORT = 45678
        const val DISCOVER_REQUEST_PAYLOAD = "ANDROID_REMOTE_DISCOVER|1.0"
        const val DISCOVER_RESPONSE_PREFIX = "ANDROID_REMOTE_OFFER"

        private const val BROADCAST_PHASE_DURATION_MS = 1400L
        private const val BROADCAST_INTERVAL_MS = 450L
        private const val RECEIVE_STEP_TIMEOUT_MS = 180
        private const val FALLBACK_RECEIVE_STEP_TIMEOUT_MS = 45
        private const val FALLBACK_TAIL_LISTEN_MS = 350L
        private const val SUBNET_PROBE_BATCH_SIZE = 32
        private const val MAX_SUBNET_FALLBACK_HOSTS = 254

        /**
         * Parses both the live Windows [UdpDiscoveryResponder] wire format:
         * `ANDROID_REMOTE_OFFER|<pcName>|<tcpPort>|<matchingLocalIp>|[receiverId]|[TLS1]`
         * and the legacy D.5.0 test format `ANDROIDREMOTE_OFFER_V1/V2|<pcName>|<tcpPort>|[receiverId]`.
         */
        fun parseOfferPacket(rawMessage: String, senderAddress: String?): DiscoveredPc? {
            if (rawMessage.isBlank()) return null
            val parts = rawMessage.split("|")
            if (parts.size < 3) return null
            val header = parts[0].trim()

            return when {
                header.equals(DISCOVER_RESPONSE_PREFIX, ignoreCase = true) -> {
                    val pcName = parts[1].trim().ifEmpty { "PC Windows" }
                    val tcpPort = parts[2].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_TCP_PORT
                    val reportedIp = parts.getOrNull(3)?.trim().orEmpty()
                    val receiverId = parts.getOrNull(4)?.trim().orEmpty()
                    val resolvedIp = when {
                        !senderAddress.isNullOrBlank() && senderAddress != "0.0.0.0" -> senderAddress.trim()
                        reportedIp.isNotBlank() && reportedIp != "127.0.0.1" -> reportedIp
                        else -> return null
                    }
                    DiscoveredPc(
                        pcName = pcName,
                        ipAddress = resolvedIp,
                        tcpPort = tcpPort,
                        receiverId = receiverId
                    )
                }
                header == "ANDROIDREMOTE_OFFER_V1" || header == "ANDROIDREMOTE_OFFER_V2" -> {
                    if (senderAddress.isNullOrBlank()) return null
                    val pcName = parts[1].trim().ifEmpty { "Windows PC" }
                    val tcpPort = parts[2].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                    val receiverId = parts.getOrNull(3)?.trim().orEmpty()
                    DiscoveredPc(
                        pcName = pcName,
                        ipAddress = senderAddress.trim(),
                        tcpPort = tcpPort,
                        receiverId = receiverId
                    )
                }
                else -> null
            }
        }
    }
}
