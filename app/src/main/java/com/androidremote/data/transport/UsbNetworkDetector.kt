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
