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
 * USB-scoped UDP receiver discovery (Phase D.5.0 Checkpoint B).
 *
 * Guarantees:
 * - Binds the UDP socket strictly to the active USB tethering interface's local IPv4 address.
 * - Sends discovery probes ONLY to that USB interface's subnet broadcast address (never scans Wi-Fi).
 * - Filters responses strictly to the same USB IPv4 subnet so Wi-Fi hosts cannot leak into USB mode.
 * - Requires zero Wi-Fi MulticastLock, zero root, and zero ADB.
 */
class UsbPcDiscovery(
    private val scope: CoroutineScope,
    private val interfaceDetector: () -> UsbInterfaceSnapshot = UsbNetworkDetector::detectActiveUsbInterface
) {
    private val _discoveryState = MutableStateFlow<PcDiscoveryState>(PcDiscoveryState.Idle)
    val discoveryState: StateFlow<PcDiscoveryState> = _discoveryState.asStateFlow()

    private val _usbInterface = MutableStateFlow(UsbInterfaceSnapshot())
    val usbInterface: StateFlow<UsbInterfaceSnapshot> = _usbInterface.asStateFlow()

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
                _discoveryState.value = PcDiscoveryState.Empty
                return@launch
            }

            _discoveryState.value = PcDiscoveryState.Searching()
            val foundMap = LinkedHashMap<String, DiscoveredPc>()

            try {
                withContext(Dispatchers.IO) {
                    val localBind = InetSocketAddress(InetAddress.getByName(usb.localIpv4), 0)
                    DatagramSocket(localBind).use { socket ->
                        socket.broadcast = true
                        socket.reuseAddress = true
                        socket.soTimeout = RECEIVE_STEP_TIMEOUT_MS

                        val targetBroadcast = InetAddress.getByName(usb.broadcastIpv4)
                        val requestBytes = DISCOVER_REQUEST_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
                        val receiveBuffer = ByteArray(1024)

                        val startTime = System.currentTimeMillis()
                        var nextSendTime = startTime

                        while (isActive && (System.currentTimeMillis() - startTime) < TOTAL_SEARCH_DURATION_MS) {
                            val now = System.currentTimeMillis()
                            if (now >= nextSendTime) {
                                try {
                                    val packet = DatagramPacket(
                                        requestBytes,
                                        requestBytes.size,
                                        targetBroadcast,
                                        discoveryPort
                                    )
                                    socket.send(packet)
                                } catch (_: Exception) {
                                }
                                nextSendTime = now + BROADCAST_INTERVAL_MS
                            }

                            try {
                                val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                                socket.receive(receivePacket)
                                val senderIp = receivePacket.address?.hostAddress.orEmpty()
                                // Strictly ignore any packet outside the USB subnet or echoed from ourselves
                                if (senderIp == usb.localIpv4 ||
                                    !UsbNetworkDetector.isSameIpv4Subnet(usb.localIpv4, senderIp, usb.prefixLength)
                                ) {
                                    continue
                                }
                                val responseText = String(
                                    receivePacket.data,
                                    receivePacket.offset,
                                    receivePacket.length,
                                    StandardCharsets.UTF_8
                                ).trim()
                                val parsed = parseOfferPacket(responseText, senderIp)
                                if (parsed != null && !foundMap.containsKey(parsed.uniqueKey)) {
                                    foundMap[parsed.uniqueKey] = parsed
                                    _discoveryState.value = PcDiscoveryState.Searching(
                                        partialResults = foundMap.values.toList()
                                    )
                                }
                            } catch (_: SocketTimeoutException) {
                            }
                        }
                    }
                }

                val finalDevices = foundMap.values.toList()
                _discoveryState.value = if (finalDevices.isNotEmpty()) {
                    PcDiscoveryState.Results(finalDevices)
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
        const val DISCOVER_REQUEST_PAYLOAD = "ANDROIDREMOTE_DISCOVER_V1"
        private const val TOTAL_SEARCH_DURATION_MS = 2800L
        private const val BROADCAST_INTERVAL_MS = 550L
        private const val RECEIVE_STEP_TIMEOUT_MS = 220

        fun parseOfferPacket(rawMessage: String, senderAddress: String?): DiscoveredPc? {
            if (rawMessage.isBlank() || senderAddress.isNullOrBlank()) return null
            val parts = rawMessage.split("|")
            if (parts.size < 3) return null
            val header = parts[0].trim()
            if (header != "ANDROIDREMOTE_OFFER_V1" && header != "ANDROIDREMOTE_OFFER_V2") return null
            val pcName = parts[1].trim().ifEmpty { "Windows PC" }
            val tcpPort = parts[2].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val receiverId = parts.getOrNull(3)?.trim().orEmpty()
            return DiscoveredPc(
                pcName = pcName,
                ipAddress = senderAddress.trim(),
                tcpPort = tcpPort,
                receiverId = receiverId
            )
        }
    }
}
