package com.androidremote.data.transport

import android.hardware.usb.UsbConstants
import com.androidremote.data.usb.UsbEsp32DeviceInfo
import com.androidremote.data.usb.UsbEsp32InterfaceSummary
import com.androidremote.data.usb.UsbEsp32Protocol
import com.androidremote.data.usb.UsbEsp32SerialChannel
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.ProductivityAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

class UsbEsp32HidTransportTest {

    private fun ch343Device(hasPermission: Boolean = true): UsbEsp32DeviceInfo =
        UsbEsp32DeviceInfo(
            deviceName = "/dev/bus/usb/001/005",
            vendorId = UsbEsp32Protocol.CH343_VENDOR_ID,
            productId = UsbEsp32Protocol.CH343_PRODUCT_ID,
            productName = "USB Single Serial",
            hasPermission = hasPermission,
            interfaces = listOf(
                UsbEsp32InterfaceSummary(0, UsbConstants.USB_CLASS_COMM, 2, 1, false, false),
                UsbEsp32InterfaceSummary(1, UsbConstants.USB_CLASS_CDC_DATA, 0, 0, true, true)
            )
        )

    private suspend fun waitUntil(timeoutMs: Long = 2000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(10)
        }
    }

    @Test
    fun uartCommands_fragmentMoveAndWheelConservingExactDisplacement() {
        val steps = UsbEsp32UartCommands.fragmentMove(300, -260)
        assertEquals(3, steps.size)
        var sumX = 0
        var sumY = 0
        for ((dx, dy) in steps) {
            assertTrue(dx in -127..127)
            assertTrue(dy in -127..127)
            sumX += dx
            sumY += dy
        }
        assertEquals(300, sumX)
        assertEquals(-260, sumY)

        val wheelSteps = UsbEsp32UartCommands.fragmentWheel(-260)
        assertEquals(-260, wheelSteps.sum())
        assertTrue(wheelSteps.all { it in -127..127 })
    }

    @Test
    fun discoveryAndPermission_missingDeviceOrPermissionNeverOpensChannel() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val noDevBridge = FakeHostBridge(device = null)
            val t1 = UsbEsp32HidTransport(noDevBridge, scope)
            t1.connect(host = "esp32", port = 0)
            assertTrue(t1.connectionState.value is ConnectionState.Error)
            assertEquals(0, noDevBridge.openCount)

            val noPermBridge = FakeHostBridge(device = ch343Device(hasPermission = false))
            val t2 = UsbEsp32HidTransport(noPermBridge, scope)
            t2.connect(host = "esp32", port = 0)
            assertTrue(t2.connectionState.value is ConnectionState.Error)
            assertTrue(noPermBridge.permissionRequested)
            assertEquals(0, noPermBridge.openCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sessionInitAndInputFlow_preservesOrderingButtonsScrollModifiersAndSpanishText() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val channel = InteractiveFakeEsp32Channel(mounted = true)
            val bridge = FakeHostBridge(device = ch343Device(hasPermission = true), channelFactory = { channel })
            val transport = UsbEsp32HidTransport(bridge, scope)
            transport.keyboardLayout = HidKeyboardLayout.ES_LATAM

            transport.connect(host = "esp32", port = 0)
            waitUntil { transport.connectionState.value is ConnectionState.Connected }
            assertTrue(transport.connectionState.value is ConnectionState.Connected)
            assertTrue(transport.stats.value.isHidMountedOnHost)
            assertTrue(transport.stats.value.dtrRtsDeasserted)

            // 1. Move + Button DOWN (persistent lock) + Move + Button UP
            transport.sendPointerDelta(200, -50)
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            // Duplicate DOWN while already held must NOT emit a second MOUSE_BUTTON_DOWN
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            transport.sendPointerDelta(15, 10)
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

            // 2. Scroll intentional tap & continuous accumulation
            transport.sendVerticalScroll(wheelDelta = -30, isIntentionalTap = true) // guarantees -1 notch
            transport.sendVerticalScroll(wheelDelta = 60, isIntentionalTap = false)
            transport.sendVerticalScroll(wheelDelta = 60, isIntentionalTap = false) // crosses 120 -> +1 notch

            // 3. Persistent latched Ctrl+Shift -> virtual key -> modifier stays latched!
            // App mask: CTRL=0x01, SHIFT=0x04 -> HID mask: LEFT_CTRL=0x01 | LEFT_SHIFT=0x02 = 0x03
            transport.setHeldModifiers(KeyboardModifierMask.CTRL or KeyboardModifierMask.SHIFT)
            transport.sendVirtualKey("RIGHT", modifierMask = 0)
            transport.sendProductivityAction(ProductivityAction.COPY)

            // 4. Release modifiers and type Spanish text "ñá"
            transport.setHeldModifiers(0)
            transport.sendUnicodeText("ñá")

            waitUntil { channel.sentCommands.count { it == "KEY_UP|4" } >= 1 } // 'a' from 'á'

            val cmds = channel.sentCommands.toList()
            // Handshake first
            assertEquals("PING", cmds[0])
            assertEquals("STATUS", cmds[1])

            // Exact ordering: movement (200,-50) flushed BEFORE MOUSE_BUTTON_DOWN|L
            val firstBtnDownIdx = cmds.indexOf("MOUSE_BUTTON_DOWN|L")
            val btnUpIdx = cmds.indexOf("MOUSE_BUTTON_UP|L")
            assertTrue(firstBtnDownIdx > 2)
            assertEquals(1, cmds.count { it == "MOUSE_BUTTON_DOWN|L" }) // no duplicate DOWN
            assertTrue(btnUpIdx > firstBtnDownIdx)

            // Scroll commands emitted
            assertTrue(cmds.contains("MOUSE_WHEEL|-1"))
            assertTrue(cmds.contains("MOUSE_WHEEL|1"))

            // Latched Ctrl+Shift translated to HID mask 3 (0x01 | 0x02)
            assertTrue(cmds.contains("MODIFIER_STATE|3"))
            assertTrue(cmds.contains("KEY_DOWN|79")) // RIGHT arrow usage 0x4F = 79
            assertTrue(cmds.contains("KEY_UP|79"))

            // Spanish 'ñ' (usage 0x33 = 51) and 'á' (dead acute 0x2F = 47 then 'a' 0x04 = 4)
            assertTrue(cmds.contains("KEY_DOWN|51"))
            assertTrue(cmds.contains("KEY_DOWN|47"))
            assertTrue(cmds.contains("KEY_DOWN|4"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun disconnectDetachAndReconnect_sendsReleaseAllAndPreventsStaleDeltas() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ch1 = InteractiveFakeEsp32Channel(mounted = false)
            val ch2 = InteractiveFakeEsp32Channel(mounted = false)
            var opens = 0
            val bridge = FakeHostBridge(
                device = ch343Device(hasPermission = true),
                channelFactory = { if (opens++ == 0) ch1 else ch2 }
            )
            val transport = UsbEsp32HidTransport(bridge, scope)

            transport.connect(host = "esp32", port = 0)
            waitUntil { transport.connectionState.value is ConnectionState.Connected }
            transport.setHeldModifiers(KeyboardModifierMask.CTRL)
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
            waitUntil { ch1.sentCommands.contains("MOUSE_BUTTON_DOWN|L") }

            // User disconnect must release held inputs cleanly with RELEASE_ALL and close channel
            transport.disconnect(isUserInitiated = true)
            waitUntil { ch1.closed }
            assertTrue(ch1.sentCommands.contains("RELEASE_ALL"))
            assertEquals(ConnectionState.Disconnected, transport.connectionState.value)

            // Stale delta while disconnected must be ignored
            transport.sendPointerDelta(99, 99)

            // Reconnect opens ch2 cleanly with zero stale deltas from ch1
            transport.connect(host = "esp32", port = 0)
            waitUntil { transport.connectionState.value is ConnectionState.Connected }
            assertEquals(listOf("PING", "STATUS"), ch2.sentCommands.toList())

            // Simulate physical USB detach -> transitions to Error and closes ch2
            transport.onUsbDeviceDetached(ch343Device().deviceName)
            waitUntil { ch2.closed }
            assertTrue(transport.connectionState.value is ConnectionState.Error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun boundedQueueOverflow_neverDropsReleaseTransitionsAndTracksDrops() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Channel blocks briefly after handshake so queue fills up deterministically
            val ch = InteractiveFakeEsp32Channel(mounted = true, delayOnMoveMs = 80L)
            val bridge = FakeHostBridge(device = ch343Device(hasPermission = true), channelFactory = { ch })
            val transport = UsbEsp32HidTransport(
                hostBridge = bridge,
                scope = scope,
                maxCriticalQueueSize = 4
            )
            transport.connect(host = "esp32", port = 0)
            waitUntil { transport.connectionState.value is ConnectionState.Connected }

            // Trigger slow command then flood critical queue beyond maxCriticalQueueSize=4
            transport.sendPointerDelta(10, 0)
            repeat(8) { transport.sendVirtualKey("A") }
            // Final release transition MUST never be dropped
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)

            waitUntil(3000L) { ch.sentCommands.contains("MOUSE_BUTTON_UP|L") }
            assertTrue(transport.stats.value.queueOverflowDrops > 0L)
            assertTrue(ch.sentCommands.contains("MOUSE_BUTTON_UP|L"))
            transport.disconnect(isUserInitiated = true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun activeTransportRouter_isolatesEsp32FromWifiUsbAndBluetoothWithoutDuplication() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val wifi = RecordingFakeTransport(ConnectionChannel.WIFI)
            val usb = RecordingFakeTransport(ConnectionChannel.USB_WINDOWS_RECEIVER)
            val bt = RecordingFakeTransport(ConnectionChannel.BLUETOOTH)
            val esp32 = RecordingFakeTransport(ConnectionChannel.USB_ESP32_HID)

            val router = ActiveTransportRouter(
                wifiTransport = wifi,
                bluetoothTransport = bt,
                scope = scope,
                initialChannel = ConnectionChannel.WIFI,
                usbTransport = usb,
                usbEsp32HidTransport = esp32
            )

            // Default Wi-Fi still works untouched
            router.sendPointerDelta(5, 5)
            assertEquals(1, wifi.moveCalls)
            assertEquals(0, esp32.moveCalls)

            // Switch to ESP32-S3 -> only ESP32 receives input (zero duplication to Wi-Fi/USB/BT)
            assertTrue(router.switchChannelSafely(ConnectionChannel.USB_ESP32_HID))
            router.sendPointerDelta(10, -10)
            router.sendMouseButton(MouseButton.LEFT, MouseButtonAction.CLICK)
            router.setHeldModifiers(KeyboardModifierMask.CTRL)

            assertEquals(1, esp32.moveCalls)
            assertEquals(1, esp32.buttonCalls)
            assertEquals(1, esp32.modifierCalls)
            assertEquals(1, wifi.moveCalls) // unchanged
            assertEquals(0, usb.moveCalls)
            assertEquals(0, bt.moveCalls)

            // Switch to Bluetooth -> preserves Bluetooth functionality untouched
            assertTrue(router.switchChannelSafely(ConnectionChannel.BLUETOOTH))
            router.sendPointerDelta(3, 3)
            assertEquals(1, bt.moveCalls)
            assertEquals(1, esp32.moveCalls) // unchanged
        } finally {
            scope.cancel()
        }
    }

    private class FakeHostBridge(
        private val device: UsbEsp32DeviceInfo?,
        private val channelFactory: () -> UsbEsp32SerialChannel = { InteractiveFakeEsp32Channel(mounted = false) }
    ) : UsbEsp32HostBridge {
        override val isUsbHostSupported: Boolean = true
        var permissionRequested: Boolean = false
        var openCount: Int = 0

        override fun findCh343Device(): UsbEsp32DeviceInfo? = device
        override fun requestPermission(): Boolean {
            permissionRequested = true
            return device != null
        }
        override fun startListening() {}
        override fun stopListening() {}
        override fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel {
            openCount++
            return channelFactory()
        }
    }

    private class InteractiveFakeEsp32Channel(
        private val mounted: Boolean,
        private val delayOnMoveMs: Long = 0L
    ) : UsbEsp32SerialChannel {
        override val deviceName: String = "/dev/bus/usb/001/005"
        override val dtrRtsDeasserted: Boolean = true

        val sentCommands: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val replies = ArrayDeque<String>()
        @Volatile
        var closed: Boolean = false

        override fun writeLine(line: String, timeoutMs: Int) {
            if (closed) throw IOException("Closed")
            sentCommands.add(line)
            if (delayOnMoveMs > 0 && line.startsWith("MOUSE_MOVE|")) {
                Thread.sleep(delayOnMoveMs)
            }
            val reply = when {
                line == "PING" -> "PONG"
                line == "STATUS" -> "STATUS|fw=D5.2.1|mounted=${if (mounted) 1 else 0}|mod=0x00|keys=0|btns=0x00"
                line == "RELEASE_ALL" -> "OK|RELEASE_ALL"
                line.startsWith("MODIFIER_STATE|") -> "OK|MOD|${line.substringAfter('|')}"
                line.startsWith("KEY_DOWN|") -> "OK|KEY_DOWN|${line.substringAfter('|')}"
                line.startsWith("KEY_UP|") -> "OK|KEY_UP|${line.substringAfter('|')}"
                line.startsWith("MOUSE_MOVE|") -> "OK|MOUSE_MOVE"
                line.startsWith("MOUSE_BUTTON_DOWN|") -> "OK|MOUSE_BUTTON_DOWN"
                line.startsWith("MOUSE_BUTTON_UP|") -> "OK|MOUSE_BUTTON_UP"
                line.startsWith("MOUSE_WHEEL|") -> "OK|MOUSE_WHEEL"
                else -> "ERR|UNKNOWN_CMD"
            }
            synchronized(replies) { replies.addLast(reply) }
        }

        override fun readLine(timeoutMs: Int, shouldCancel: () -> Boolean): String? {
            if (closed) throw IOException("Closed")
            synchronized(replies) {
                return if (replies.isNotEmpty()) replies.removeFirst() else null
            }
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingFakeTransport(private val channel: ConnectionChannel) : RemoteTransport {
        override val connectionState: StateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.Connected(channel = channel, target = "fake"))
        override val pingState: StateFlow<PingState> = MutableStateFlow(PingState.Idle)
        override val remoteInputStatus: StateFlow<RemoteInputStatus> = MutableStateFlow(RemoteInputStatus.NORMAL)
        override val lastDisconnectWasManual: StateFlow<Boolean> = MutableStateFlow(false)

        var moveCalls = 0
        var buttonCalls = 0
        var modifierCalls = 0

        override fun connect(host: String, port: Int, autoReconnect: Boolean, expectedReceiverId: String?, maxInitialAttempts: Int, connectTimeoutMs: Int, pinnedServerSpkiSha256: String?) {}
        override fun disconnect(isUserInitiated: Boolean) {}
        override fun sendPing() {}
        override fun sendPointerDelta(dx: Int, dy: Int) { moveCalls++ }
        override fun sendMouseButton(button: MouseButton, action: MouseButtonAction) { buttonCalls++ }
        override fun sendVerticalScroll(wheelDelta: Int, isIntentionalTap: Boolean, isTouchScroll: Boolean) {}
        override fun sendProductivityAction(action: ProductivityAction) {}
        override fun sendUnicodeText(text: String) {}
        override fun sendVirtualKey(keyCode: String, modifierMask: Int) {}
        override fun setHeldModifiers(modifierMask: Int) { modifierCalls++ }
    }
}
