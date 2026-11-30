package com.androidremote.data.transport

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/**
 * Snapshot of an active Android USB tethering (RNDIS / CDC-NCM / ECM) IPv4 network interface
 * (Phase D.5.0 Checkpoint B). Never hardcodes a fixed IP address or subnet.
 */
data class UsbInterfaceSnapshot(
    val isDetected: Boolean = false,
    val interfaceName: String = "",
    val localIpv4: String = "",
    val broadcastIpv4: String = "",
    val prefixLength: Int = 24
)

/**
 * Enumerates Android network interfaces to detect an active USB tethering interface
 * without requiring root, ADB, or privileged system APIs.
 */
object UsbNetworkDetector {

    private val USB_INTERFACE_PREFIXES = listOf("rndis", "usb", "ncm", "ecm", "enx")
    private val EXCLUDED_PREFIXES = listOf("lo", "wlan", "rmnet", "ccmni", "p2p", "tun", "tap", "dummy", "bt-pan", "v4-rmnet")

    fun isUsbTetheringInterfaceName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.trim().lowercase(Locale.ROOT)
        if (EXCLUDED_PREFIXES.any { lower.startsWith(it) }) return false
        return USB_INTERFACE_PREFIXES.any { lower.startsWith(it) }
    }

    /**
     * Checks whether [ipA] and [ipB] belong to the same IPv4 subnet given [prefixLength] (`1..31`).
     */
    fun isSameIpv4Subnet(ipA: String, ipB: String, prefixLength: Int): Boolean {
        val a = parseIpv4ToInt(ipA) ?: return false
        val b = parseIpv4ToInt(ipB) ?: return false
        val p = prefixLength.coerceIn(1, 31)
        val mask = (-1) shl (32 - p)
        return (a and mask) == (b and mask)
    }

    fun computeSubnetBroadcast(localIpv4: String, prefixLength: Int): String? {
        val ipInt = parseIpv4ToInt(localIpv4) ?: return null
        val p = prefixLength.coerceIn(1, 30)
        val mask = (-1) shl (32 - p)
        val bcast = ipInt or mask.inv()
        return intToIpv4(bcast)
    }

    /**
     * Returns true only for RFC 1918 private networks or RFC 6598 CGNAT ranges commonly used
     * by Android USB tethering (e.g. 192.168.42.0/24, 10.x.x.0/24, 172.16-31.x.x).
     * Prevents any controlled subnet probe from ever targeting public Internet addresses.
     */
    fun isPrivateOrCgnatIpv4(ip: String): Boolean {
        val value = parseIpv4ToInt(ip) ?: return false
        val first = (value ushr 24) and 0xFF
        val second = (value ushr 16) and 0xFF
        return when {
            first == 10 -> true
            first == 172 && second in 16..31 -> true
            first == 192 && second == 168 -> true
            first == 100 && second in 64..127 -> true
            else -> false
        }
    }

    /**
     * Enumerates candidate unicast IPv4 host addresses strictly inside a small verified USB subnet
     * (`prefixLength` in `24..30`, private/CGNAT only), excluding the phone's own [localIpv4],
     * the network address, and the broadcast address.
     */
    fun enumerateBoundedUsbSubnetHosts(
        localIpv4: String,
        prefixLength: Int,
        maxHosts: Int = 254
    ): List<String> {
        if (prefixLength !in 24..30) return emptyList()
        if (!isPrivateOrCgnatIpv4(localIpv4)) return emptyList()
        val ipInt = parseIpv4ToInt(localIpv4) ?: return emptyList()
        val mask = (-1) shl (32 - prefixLength)
        val network = ipInt and mask
        val broadcast = ipInt or mask.inv()
        val hostCount = (broadcast - network - 1).coerceAtMost(maxHosts)
        if (hostCount <= 0) return emptyList()

        val result = ArrayList<String>(hostCount)
        var current = network + 1
        while (current < broadcast && result.size < maxHosts) {
            if (current != ipInt) {
                result.add(intToIpv4(current))
            }
            current++
        }
        return result
    }

    fun detectActiveUsbInterface(): UsbInterfaceSnapshot {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return UsbInterfaceSnapshot()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                if (!isUsbTetheringInterfaceName(nif.name)) continue

                for (ifAddr in nif.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val localIp = addr.hostAddress.orEmpty()
                        val prefix = ifAddr.networkPrefixLength.toInt().coerceIn(8, 30)
                        val bcast = ifAddr.broadcast?.hostAddress
                            ?: computeSubnetBroadcast(localIp, prefix)
                            ?: continue
                        return UsbInterfaceSnapshot(
                            isDetected = true,
                            interfaceName = nif.name,
                            localIpv4 = localIp,
                            broadcastIpv4 = bcast,
                            prefixLength = prefix
                        )
                    }
                }
            }
            UsbInterfaceSnapshot()
        } catch (_: Exception) {
            UsbInterfaceSnapshot()
        }
    }

    private fun parseIpv4ToInt(ip: String): Int? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        var acc = 0
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            acc = (acc shl 8) or octet
        }
        return acc
    }

    private fun intToIpv4(value: Int): String =
        "${(value ushr 24) and 0xFF}.${(value ushr 16) and 0xFF}.${(value ushr 8) and 0xFF}.${value and 0xFF}"
}
