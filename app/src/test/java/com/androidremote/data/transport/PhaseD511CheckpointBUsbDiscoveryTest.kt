package com.androidremote.data.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PhaseD511CheckpointBUsbDiscoveryTest {

    @Test
    fun `request payload matches Windows UdpDiscoveryResponder prefix exactly`() {
        assertTrue(
            "USB discovery request must start with ANDROID_REMOTE_DISCOVER to match UdpDiscoveryResponder.cs",
            UsbPcDiscovery.DISCOVER_REQUEST_PAYLOAD.startsWith("ANDROID_REMOTE_DISCOVER")
        )
        assertEquals("ANDROID_REMOTE_DISCOVER|1.0", UsbPcDiscovery.DISCOVER_REQUEST_PAYLOAD)
    }

    @Test
    fun `parseOfferPacket parses real Windows UdpDiscoveryResponder 6-field TLS1 response`() {
        val raw = "ANDROID_REMOTE_OFFER|DESKTOP-ANFRE|45678|10.223.195.21|rec-abc-999|TLS1"
        val parsed = UsbPcDiscovery.parseOfferPacket(raw, "10.223.195.21")
        assertNotNull(parsed)
        assertEquals("DESKTOP-ANFRE", parsed!!.pcName)
        assertEquals(45678, parsed.tcpPort)
        assertEquals("10.223.195.21", parsed.ipAddress)
        assertEquals("rec-abc-999", parsed.receiverId)
    }

    @Test
    fun `parseOfferPacket parses Windows 4-field response without receiverId and prefers sender IP`() {
        val raw = "ANDROID_REMOTE_OFFER|WIN11-PC|45678|192.168.42.10"
        val parsed = UsbPcDiscovery.parseOfferPacket(raw, "10.223.195.77")
        assertNotNull(parsed)
        assertEquals("WIN11-PC", parsed!!.pcName)
        assertEquals(45678, parsed.tcpPort)
        assertEquals("10.223.195.77", parsed.ipAddress)
        assertEquals("", parsed.receiverId)
    }

    @Test
    fun `parseOfferPacket rejects unrelated or malformed UDP packets`() {
        assertNull(UsbPcDiscovery.parseOfferPacket("", "10.223.195.21"))
        assertNull(UsbPcDiscovery.parseOfferPacket("RANDOM_PACKET|FOO|45678", "10.223.195.21"))
        assertNull(UsbPcDiscovery.parseOfferPacket("ANDROID_REMOTE_OFFER|ONLY_TWO", "10.223.195.21"))
    }

    @Test
    fun `private and CGNAT subnet guard blocks public Internet and large subnets from unicast fallback`() {
        assertTrue(UsbNetworkDetector.isPrivateOrCgnatIpv4("10.223.195.56"))
        assertTrue(UsbNetworkDetector.isPrivateOrCgnatIpv4("192.168.42.129"))
        assertTrue(UsbNetworkDetector.isPrivateOrCgnatIpv4("172.16.5.1"))
        assertTrue(UsbNetworkDetector.isPrivateOrCgnatIpv4("100.64.10.1"))

        assertFalse(UsbNetworkDetector.isPrivateOrCgnatIpv4("8.8.8.8"))
        assertFalse(UsbNetworkDetector.isPrivateOrCgnatIpv4("1.1.1.1"))
        assertFalse(UsbNetworkDetector.isPrivateOrCgnatIpv4("172.32.0.1"))

        // /24 produces 253 hosts (254 minus phone's own IP)
        val hosts24 = UsbNetworkDetector.enumerateBoundedUsbSubnetHosts("10.223.195.56", 24)
        assertEquals(253, hosts24.size)
        assertFalse(hosts24.contains("10.223.195.56"))
        assertFalse(hosts24.contains("10.223.195.0"))
        assertFalse(hosts24.contains("10.223.195.255"))
        assertTrue(hosts24.contains("10.223.195.1"))
        assertTrue(hosts24.contains("10.223.195.254"))

        // /16 and public IP must never be scanned
        assertTrue(UsbNetworkDetector.enumerateBoundedUsbSubnetHosts("10.223.195.56", 16).isEmpty())
        assertTrue(UsbNetworkDetector.enumerateBoundedUsbSubnetHosts("8.8.8.8", 24).isEmpty())
    }

    @Test
    fun `end-to-end UDP exchange discovers mock Windows responder with exact wire format`() = runBlocking {
        val serverReady = CountDownLatch(1)
        val receivedRequest = AtomicReference<String>("")
        val mockServerSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val mockPort = mockServerSocket.localPort
        mockServerSocket.soTimeout = 3000

        val serverThread = Thread {
            serverReady.countDown()
            try {
                val buf = ByteArray(512)
                val pkt = DatagramPacket(buf, buf.size)
                mockServerSocket.receive(pkt)
                val req = String(pkt.data, pkt.offset, pkt.length, StandardCharsets.UTF_8).trim()
                receivedRequest.set(req)
                if (req.startsWith("ANDROID_REMOTE_DISCOVER", ignoreCase = true)) {
                    val reply = "ANDROID_REMOTE_OFFER|MOCK-WIN11|45678|127.0.0.1|rec-usb-01|TLS1"
                        .toByteArray(StandardCharsets.UTF_8)
                    val out = DatagramPacket(reply, reply.size, pkt.address, pkt.port)
                    mockServerSocket.send(out)
                }
            } catch (_: Exception) {
            } finally {
                mockServerSocket.close()
            }
        }
        serverThread.start()
        assertTrue(serverReady.await(2, TimeUnit.SECONDS))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Simulate a USB interface whose broadcast points to 127.0.0.1 for local loopback test,
            // using a distinct local IP check? Note: sender == localIpv4 is filtered to prevent self-echo,
            // so bind to 127.0.0.2 and send to 127.0.0.1 within 127.0.0.0/24!
            val discovery = UsbPcDiscovery(
                scope = scope,
                interfaceDetector = {
                    UsbInterfaceSnapshot(
                        isDetected = true,
                        interfaceName = "rndis0",
                        localIpv4 = "127.0.0.2",
                        broadcastIpv4 = "127.0.0.1",
                        prefixLength = 24
                    )
                },
                cachedUsbIpProvider = { "127.0.0.1" },
                enableSubnetUnicastFallback = false
            )

            val found = discovery.findUsbReceiver(
                expectedReceiverId = "rec-usb-01",
                discoveryPort = mockPort
            )
            serverThread.join(2000)

            assertEquals("ANDROID_REMOTE_DISCOVER|1.0", receivedRequest.get())
            assertNotNull("UsbPcDiscovery should discover Windows responder using exact protocol", found)
            assertEquals("MOCK-WIN11", found!!.pcName)
            assertEquals("127.0.0.1", found.ipAddress)
            assertEquals(45678, found.tcpPort)
            assertEquals("rec-usb-01", found.receiverId)
        } finally {
            scope.cancel()
        }
    }
}
