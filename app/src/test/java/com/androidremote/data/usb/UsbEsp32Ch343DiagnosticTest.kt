package com.androidremote.data.usb

import android.hardware.usb.UsbConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UsbEsp32Ch343DiagnosticTest {

    private fun sampleCh343Device(hasPermission: Boolean = true): UsbEsp32DeviceInfo =
        UsbEsp32DeviceInfo(
            deviceName = "/dev/bus/usb/001/002",
            vendorId = UsbEsp32Protocol.CH343_VENDOR_ID,
            productId = UsbEsp32Protocol.CH343_PRODUCT_ID,
            productName = "USB Single Serial",
            hasPermission = hasPermission,
            interfaces = listOf(
                UsbEsp32InterfaceSummary(
                    interfaceId = 0,
                    interfaceClass = UsbConstants.USB_CLASS_COMM,
                    interfaceSubclass = 2,
                    interfaceProtocol = 1,
                    hasBulkIn = false,
                    hasBulkOut = false
                ),
                UsbEsp32InterfaceSummary(
                    interfaceId = 1,
                    interfaceClass = UsbConstants.USB_CLASS_CDC_DATA,
                    interfaceSubclass = 0,
                    interfaceProtocol = 0,
                    hasBulkIn = true,
                    hasBulkOut = true
                )
            )
        )

    @Test
    fun cdcAcmLineCoding115200_matchesExactUsbPstnBytes() {
        val bytes = UsbEsp32Protocol.buildCdcAcmLineCoding(baudRate = 115200)
        // 115200 = 0x0001C200 little-endian -> 00 C2 01 00, stop=0 (1 stop), parity=0 (None), data=8
        val expected = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0x00, 0x00, 0x08)
        assertArrayEquals(expected, bytes)
        assertEquals(0x0000, UsbEsp32Protocol.CDC_CONTROL_LINE_DTR_RTS_OFF)
    }

    @Test
    fun statusParser_validatesNeutralUnmountedNonNeutralAndMalformed() {
        val ok = UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00")
        assertTrue(ok is StatusParseResult.Success)
        val snap = (ok as StatusParseResult.Success).snapshot
        assertEquals("D5.2.1", snap.firmwareVersion)
        assertTrue(snap.isMounted)
        assertTrue(snap.isNeutralHidState)

        val unmounted = UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=0|mod=0x00|keys=0|btns=0x00")
        assertTrue(unmounted is StatusParseResult.Success)
        assertFalse((unmounted as StatusParseResult.Success).snapshot.isMounted)
        assertTrue(unmounted.snapshot.isNeutralHidState)

        val held = UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0x01|keys=2|btns=0x01")
        assertTrue(held is StatusParseResult.Success)
        assertFalse((held as StatusParseResult.Success).snapshot.isNeutralHidState)

        assertTrue(UsbEsp32Protocol.parseStatusLine("") is StatusParseResult.Failure)
        assertTrue(UsbEsp32Protocol.parseStatusLine("PONG") is StatusParseResult.Failure)
        assertTrue(UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=2|mod=0x00|keys=0|btns=0x00") is StatusParseResult.Failure)
        assertTrue(UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0xZZ|keys=0|btns=0x00") is StatusParseResult.Failure)
        assertTrue(UsbEsp32Protocol.parseStatusLine("STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=9|btns=0x00") is StatusParseResult.Failure)
    }

    @Test
    fun deviceInfo_detectsCdcAcmCompatibilityAndFormatsSummary() {
        val dev = sampleCh343Device()
        assertTrue(dev.isCdcAcmCompatible)
        assertTrue(dev.hasAnyBulkPair)
        assertTrue(dev.describeInterfaces().contains("cls=0x02"))
        assertTrue(dev.describeInterfaces().contains("cls=0x0A"))
    }

    @Test
    fun runner_withoutPermission_refusesOpeningChannel() = runBlocking {
        var openCalled = false
        val factory = object : UsbEsp32SerialChannelFactory {
            override fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel {
                openCalled = true
                throw AssertionError("Must not open channel without permission")
            }
        }

        val res = UsbEsp32DiagnosticRunner.runDiagnostic(sampleCh343Device(hasPermission = false), factory)
        assertEquals(UsbEsp32DiagnosticOutcome.PERMISSION_REQUIRED, res.outcome)
        assertFalse(openCalled)
    }

    @Test
    fun runner_mountedWithBootNoise_sendsOnlyPingAndStatusAndClosesCleanly() = runBlocking {
        val channel = SimulatedUsbSerialChannel(
            rxLines = listOf(
                "W (522) AR_HID: USB HID mounted by host",
                "PONG",
                "STATUS|fw=D5.2.1|mounted=1|mod=0x00|keys=0|btns=0x00"
            )
        )
        val res = UsbEsp32DiagnosticRunner.runDiagnostic(
            device = sampleCh343Device(),
            channelFactory = SingleChannelFactory(channel)
        )

        assertEquals(UsbEsp32DiagnosticOutcome.VERIFIED_MOUNTED, res.outcome)
        assertTrue(res.pongReceived)
        assertTrue(res.dtrRtsDeasserted)
        assertNotNull(res.status)
        assertEquals("D5.2.1", res.status?.firmwareVersion)
        assertEquals(listOf("PING", "STATUS"), channel.sentLines)
        assertTrue(channel.closed)
    }

    @Test
    fun runner_singleHostUnmounted_reportsVerifiedUnmountedAndCloses() = runBlocking {
        val channel = SimulatedUsbSerialChannel(
            rxLines = listOf(
                "PONG",
                "STATUS|fw=D5.2.1|mounted=0|mod=0x00|keys=0|btns=0x00"
            )
        )
        val res = UsbEsp32DiagnosticRunner.runDiagnostic(
            device = sampleCh343Device(),
            channelFactory = SingleChannelFactory(channel)
        )

        assertEquals(UsbEsp32DiagnosticOutcome.VERIFIED_UNMOUNTED, res.outcome)
        assertTrue(res.pongReceived)
        assertFalse(res.status!!.isMounted)
        assertTrue(res.status!!.isNeutralHidState)
        assertTrue(channel.closed)
    }

    @Test
    fun runner_timeoutAndDetachErrors_failCleanlyAndCloseChannel() = runBlocking {
        val silentChannel = SimulatedUsbSerialChannel(rxLines = emptyList())
        val timeoutRes = UsbEsp32DiagnosticRunner.runDiagnostic(
            device = sampleCh343Device(),
            channelFactory = SingleChannelFactory(silentChannel)
        )
        assertEquals(UsbEsp32DiagnosticOutcome.PING_FAILED, timeoutRes.outcome)
        assertNull(timeoutRes.status)
        assertTrue(silentChannel.closed)

        val detachedChannel = SimulatedUsbSerialChannel(
            rxLines = listOf("PONG"),
            throwOnWriteCommand = "STATUS"
        )
        val detachRes = UsbEsp32DiagnosticRunner.runDiagnostic(
            device = sampleCh343Device(),
            channelFactory = SingleChannelFactory(detachedChannel)
        )
        assertEquals(UsbEsp32DiagnosticOutcome.STATUS_FAILED, detachRes.outcome)
        assertTrue(detachedChannel.closed)
    }

    @Test
    fun runner_cancellation_closesChannelCleanly() = runBlocking {
        val channel = SimulatedUsbSerialChannel(rxLines = emptyList(), throwCancelOnRead = true)
        var captured: UsbEsp32DiagnosticResult? = null
        val job = launch {
            captured = UsbEsp32DiagnosticRunner.runDiagnostic(
                device = sampleCh343Device(),
                channelFactory = SingleChannelFactory(channel)
            )
        }
        job.join()
        assertEquals(UsbEsp32DiagnosticOutcome.CANCELLED, captured?.outcome)
        assertTrue(channel.closed)
    }

    private class SingleChannelFactory(
        private val channel: UsbEsp32SerialChannel
    ) : UsbEsp32SerialChannelFactory {
        override fun open(deviceName: String, baudRate: Int, ioTimeoutMs: Int): UsbEsp32SerialChannel = channel
    }

    private class SimulatedUsbSerialChannel(
        rxLines: List<String>,
        private val throwOnWriteCommand: String? = null,
        private val throwCancelOnRead: Boolean = false
    ) : UsbEsp32SerialChannel {
        override val deviceName: String = "/dev/bus/usb/001/002"
        override val dtrRtsDeasserted: Boolean = true

        private val queue = ArrayDeque(rxLines)
        val sentLines = mutableListOf<String>()
        var closed: Boolean = false

        override fun writeLine(line: String, timeoutMs: Int) {
            if (throwOnWriteCommand != null && line == throwOnWriteCommand) {
                throw IOException("Simulated USB detach during $line")
            }
            sentLines.add(line)
        }

        override fun readLine(timeoutMs: Int, shouldCancel: () -> Boolean): String? {
            if (throwCancelOnRead) throw CancellationException("Cancelled in test")
            return if (queue.isNotEmpty()) queue.removeFirst() else null
        }

        override fun close() {
            closed = true
        }
    }
}
