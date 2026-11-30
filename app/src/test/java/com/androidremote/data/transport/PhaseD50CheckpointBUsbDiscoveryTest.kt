package com.androidremote.data.transport

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseD50CheckpointBUsbDiscoveryTest {

    @Test
    fun `usb interface name classifier accepts standard Android USB tethering interfaces and rejects Wi-Fi and cellular`() {
        assertTrue(UsbNetworkDetector.isUsbTetheringInterfaceName("rndis0"))
        assertTrue(UsbNetworkDetector.isUsbTetheringInterfaceName("usb0"))
        assertTrue(UsbNetworkDetector.isUsbTetheringInterfaceName("ncm0"))
        assertTrue(UsbNetworkDetector.isUsbTetheringInterfaceName("ecm0"))
        assertTrue(UsbNetworkDetector.isUsbTetheringInterfaceName("enx021122334455"))

        assertFalse(UsbNetworkDetector.isUsbTetheringInterfaceName("wlan0"))
        assertFalse(UsbNetworkDetector.isUsbTetheringInterfaceName("rmnet_data0"))
        assertFalse(UsbNetworkDetector.isUsbTetheringInterfaceName("lo"))
        assertFalse(UsbNetworkDetector.isUsbTetheringInterfaceName("tun0"))
        assertFalse(UsbNetworkDetector.isUsbTetheringInterfaceName("bt-pan"))
    }

    @Test
    fun `subnet membership and broadcast calculation work for dynamic USB tethering subnets`() {
        assertEquals("192.168.42.255", UsbNetworkDetector.computeSubnetBroadcast("192.168.42.129", 24))
        assertEquals("192.168.187.255", UsbNetworkDetector.computeSubnetBroadcast("192.168.187.45", 24))
        assertTrue(UsbNetworkDetector.isSameIpv4Subnet("192.168.42.129", "192.168.42.10", 24))
        assertFalse(UsbNetworkDetector.isSameIpv4Subnet("192.168.42.129", "192.168.1.50", 24))

        val offer = UsbPcDiscovery.parseOfferPacket("ANDROIDREMOTE_OFFER_V2|DESKTOP-WIN11|45678|rec-123", "192.168.42.10")
        assertNotNull(offer)
        assertEquals("DESKTOP-WIN11", offer!!.pcName)
        assertEquals("192.168.42.10", offer.ipAddress)
        assertEquals(45678, offer.tcpPort)
        assertEquals("rec-123", offer.receiverId)
    }

    private class StubTransport(val id: String) : RemoteTransport {
        val sentText = mutableListOf<String>()
        val sentMoves = mutableListOf<Pair<Int, Int>>()
        var disconnectedCount = 0
        override val connectionState: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Disconnected)
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)
        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) = Unit
        override fun disconnect(isUserInitiated: Boolean) { disconnectedCount++ }
        override fun sendPing() = Unit
        override fun sendPointerDelta(dx: Int, dy: Int) { sentMoves.add(dx to dy) }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) = Unit
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) = Unit
        override fun sendProductivityAction(action: ProductivityAction) = Unit
        override fun sendUnicodeText(text: String) { sentText.add(text) }
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) = Unit
    }

    @Test
    fun `ActiveTransportRouter isolates Wi-Fi Bluetooth and USB_WINDOWS_RECEIVER without duplicate input`() {
        val wifi = StubTransport("wifi")
        val bt = StubTransport("bt")
        val usb = StubTransport("usb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val router = ActiveTransportRouter(
            wifiTransport = wifi,
            bluetoothTransport = bt,
            scope = scope,
            initialChannel = ConnectionChannel.WIFI,
            usbTransport = usb
        )

        router.sendUnicodeText("wifi-msg")
        assertEquals(listOf("wifi-msg"), wifi.sentText)
        assertTrue(usb.sentText.isEmpty())

        assertTrue(router.switchChannelSafely(ConnectionChannel.USB_WINDOWS_RECEIVER))
        assertEquals(ConnectionChannel.USB_WINDOWS_RECEIVER, router.activeChannel.value)
        router.sendUnicodeText("Hola USB España")
        router.sendPointerDelta(12, -4)
        assertEquals(listOf("Hola USB España"), usb.sentText)
        assertEquals(listOf(12 to -4), usb.sentMoves)
        assertEquals(1, wifi.sentText.size) // No cross-transport leak!
        assertTrue(bt.sentText.isEmpty())
    }
}
