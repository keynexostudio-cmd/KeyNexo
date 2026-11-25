package com.androidremote.data.transport

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

data class DiscoveredPc(
    val pcName: String,
    val ipAddress: String,
    val tcpPort: Int,
    val receiverId: String = ""
) {
    val uniqueKey: String get() = "$ipAddress:$tcpPort"
}

sealed interface PcDiscoveryState {
    data object Idle : PcDiscoveryState
    data class Searching(val partialResults: List<DiscoveredPc> = emptyList()) : PcDiscoveryState
    data class Results(val devices: List<DiscoveredPc>) : PcDiscoveryState
    data object Empty : PcDiscoveryState
    data class Error(val message: String) : PcDiscoveryState
}

/**
 * Cliente de descubrimiento local mediante UDP Broadcast (puerto 45679).
 * Envía ráfagas tanto a la dirección de broadcast global (255.255.255.255) como al broadcast
 * específico de la subred Wi-Fi actual (ej. 192.168.1.255) para máxima compatibilidad en routers domésticos.
 */
class LanPcDiscovery(
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    private val _discoveryState = MutableStateFlow<PcDiscoveryState>(PcDiscoveryState.Idle)
    val discoveryState: StateFlow<PcDiscoveryState> = _discoveryState.asStateFlow()

    private var searchJob: Job? = null

    fun startSearch(discoveryPort: Int = DEFAULT_DISCOVERY_PORT) {
        searchJob?.cancel()
        searchJob = scope.launch {
            _discoveryState.value = PcDiscoveryState.Searching()
            val foundMap = LinkedHashMap<String, DiscoveredPc>()
            val wifiManager = appContext.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val multicastLock = wifiManager?.createMulticastLock("AndroidRemoteUdpDiscovery")?.apply {
                setReferenceCounted(false)
                try {
                    acquire()
                } catch (_: Exception) {
                }
            }

            try {
                withContext(Dispatchers.IO) {
                    DatagramSocket().use { socket ->
                        socket.broadcast = true
                        socket.reuseAddress = true
                        socket.soTimeout = RECEIVE_STEP_TIMEOUT_MS

                        val targets = resolveBroadcastTargets()
                        val requestBytes = DISCOVER_REQUEST_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
                        val receiveBuffer = ByteArray(1024)

                        val startTime = System.currentTimeMillis()
                        var nextSendTime = startTime

                        while (isActive && (System.currentTimeMillis() - startTime) < TOTAL_SEARCH_DURATION_MS) {
                            val now = System.currentTimeMillis()
                            if (now >= nextSendTime) {
                                for (targetAddress in targets) {
                                    try {
                                        val packet = DatagramPacket(
                                            requestBytes,
                                            requestBytes.size,
                                            targetAddress,
                                            discoveryPort
                                        )
                                        socket.send(packet)
                                    } catch (_: Exception) {
                                    }
                                }
                                nextSendTime = now + BROADCAST_INTERVAL_MS
                            }

                            try {
                                val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                                socket.receive(receivePacket)
                                val responseText = String(
                                    receivePacket.data,
                                    receivePacket.offset,
                                    receivePacket.length,
                                    StandardCharsets.UTF_8
                                ).trim()

                                val parsed = parseOfferPacket(
                                    rawMessage = responseText,
                                    senderAddress = receivePacket.address?.hostAddress
                                )
                                if (parsed != null && !foundMap.containsKey(parsed.uniqueKey)) {
                                    foundMap[parsed.uniqueKey] = parsed
                                    _discoveryState.value = PcDiscoveryState.Searching(
                                        partialResults = foundMap.values.toList()
                                    )
                                }
                            } catch (_: SocketTimeoutException) {
                                // Continúa escuchando hasta agotar la ventana de búsqueda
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
                        "No se pudo explorar la red Wi-Fi: ${e.message ?: "Error de red"}"
                    )
                }
            } finally {
                try {
                    if (multicastLock?.isHeld == true) {
                        multicastLock.release()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Búsqueda acotada y cancelable por identificador persistente de receptor (Fase A.2).
     * Retorna inmediatamente en cuanto recibe una oferta con [targetReceiverId] coincidente.
     * No modifica el estado visual de la búsqueda manual ([discoveryState]).
     */
    suspend fun findReceiverById(
        targetReceiverId: String,
        discoveryPort: Int = DEFAULT_DISCOVERY_PORT
    ): DiscoveredPc? {
        val cleanTargetId = targetReceiverId.trim()
        if (cleanTargetId.isEmpty()) return null

        val wifiManager = appContext.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("AndroidRemoteAutoRediscovery")?.apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (_: Exception) {
            }
        }

        return try {
            withContext(Dispatchers.IO) {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.reuseAddress = true
                    socket.soTimeout = RECEIVE_STEP_TIMEOUT_MS

                    val targets = resolveBroadcastTargets()
                    val requestBytes = DISCOVER_REQUEST_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
                    val receiveBuffer = ByteArray(1024)

                    val startTime = System.currentTimeMillis()
                    var nextSendTime = startTime

                    while (isActive && (System.currentTimeMillis() - startTime) < TOTAL_SEARCH_DURATION_MS) {
                        val now = System.currentTimeMillis()
                        if (now >= nextSendTime) {
                            for (targetAddress in targets) {
                                try {
                                    val packet = DatagramPacket(
                                        requestBytes,
                                        requestBytes.size,
                                        targetAddress,
                                        discoveryPort
                                    )
                                    socket.send(packet)
                                } catch (_: Exception) {
                                }
                            }
                            nextSendTime = now + BROADCAST_INTERVAL_MS
                        }

                        try {
                            val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                            socket.receive(receivePacket)
                            val responseText = String(
                                receivePacket.data,
                                receivePacket.offset,
                                receivePacket.length,
                                StandardCharsets.UTF_8
                            ).trim()

                            val parsed = parseOfferPacket(
                                rawMessage = responseText,
                                senderAddress = receivePacket.address?.hostAddress
                            )
                            if (parsed != null &&
                                parsed.receiverId.isNotBlank() &&
                                parsed.receiverId.equals(cleanTargetId, ignoreCase = true)
                            ) {
                                return@withContext parsed
                            }
                        } catch (_: SocketTimeoutException) {
                            // Continúa escuchando hasta encontrar coincidencia o agotar la ventana
                        }
                    }
                    null
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun parseOfferPacket(rawMessage: String, senderAddress: String?): DiscoveredPc? {
        val parts = rawMessage.split("|")
        if (parts.isEmpty() || !parts[0].equals(DISCOVER_RESPONSE_PREFIX, ignoreCase = true)) {
            return null
        }

        val pcName = parts.getOrNull(1)?.trim().orEmpty().ifEmpty { "PC Windows" }
        val tcpPort = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: DEFAULT_TCP_PORT
        val reportedIp = parts.getOrNull(3)?.trim().orEmpty()
        val receiverId = parts.getOrNull(4)?.trim().orEmpty()

        val resolvedIp = when {
            !senderAddress.isNullOrBlank() && senderAddress != "0.0.0.0" -> senderAddress
            reportedIp.isNotBlank() && reportedIp != "127.0.0.1" -> reportedIp
            else -> return null
        }

        return DiscoveredPc(
            pcName = pcName,
            ipAddress = resolvedIp,
            tcpPort = tcpPort,
            receiverId = receiverId
        )
    }

    private fun resolveBroadcastTargets(): List<InetAddress> {
        val addresses = LinkedHashSet<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) {
                    continue
                }
                for (interfaceAddress in networkInterface.interfaceAddresses) {
                    val broadcast = interfaceAddress.broadcast
                    if (broadcast is Inet4Address) {
                        addresses.add(broadcast)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            addresses.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }

        return addresses.toList()
    }

    companion object {
        const val DEFAULT_DISCOVERY_PORT = 45679
        private const val DEFAULT_TCP_PORT = 45678
        private const val DISCOVER_REQUEST_PAYLOAD = "ANDROID_REMOTE_DISCOVER|1.0"
        private const val DISCOVER_RESPONSE_PREFIX = "ANDROID_REMOTE_OFFER"
        private const val RECEIVE_STEP_TIMEOUT_MS = 250
        private const val BROADCAST_INTERVAL_MS = 650L
        private const val TOTAL_SEARCH_DURATION_MS = 2200L
    }
}
