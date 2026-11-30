package com.androidremote.data.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class PhaseD511CheckpointCUsbReconnectTest {

    @Test
    fun `exponential backoff is bounded with jitter and never exceeds cap`() {
        assertEquals(1500L, UsbAutoReconnectController.computeBackoffMs(1, 0.0))
        assertEquals(3000L, UsbAutoReconnectController.computeBackoffMs(2, 0.0))
        assertEquals(6000L, UsbAutoReconnectController.computeBackoffMs(3, 0.0))
        assertEquals(12000L, UsbAutoReconnectController.computeBackoffMs(4, 0.0))
        assertEquals(20000L, UsbAutoReconnectController.computeBackoffMs(5, 0.0))
        assertEquals(20000L, UsbAutoReconnectController.computeBackoffMs(10, 0.2))
        assertTrue(UsbAutoReconnectController.computeBackoffMs(1, -0.15) in 1200L..1400L)
    }

    @Test
    fun `auto reconnect waits for USB interface then discovers and connects when receiver appears`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val iface = AtomicReference(UsbInterfaceSnapshot(isDetected = false))
            val receiverReady = AtomicBoolean(false)
            val connected = AtomicBoolean(false)
            val connectCalls = CopyOnWriteArrayList<DiscoveredPc>()

            val controller = UsbAutoReconnectController(
                scope = scope,
                interfaceDetector = { iface.get() },
                discoverReceiver = { _ ->
                    if (receiverReady.get()) {
                        DiscoveredPc("DESKTOP-WIN11", "10.223.195.21", 45678, "rec-01")
                    } else null
                },
                expectedReceiverIdProvider = { "rec-01" },
                connectAction = { pc ->
                    connectCalls.add(pc)
                    connected.set(true)
                },
                isConnected = { connected.get() },
                isConnecting = { false },
                delayFn = { delay(15L) },
                jitterFractionProvider = { 0.0 }
            )

            controller.setChannelAndAutoReconnect(isUsbActive = true, autoReconnectEnabled = true)
            delay(50L)
            assertEquals(UsbAutoReconnectPhase.WAITING_FOR_USB_INTERFACE, controller.status.value.phase)
            assertTrue(connectCalls.isEmpty())

            // Cable plugged & tethering enabled, receiver starts slightly later
            iface.set(UsbInterfaceSnapshot(true, "rndis0", "10.223.195.56", "10.223.195.255", 24))
            controller.onNetworkSignal()
            delay(40L)
            receiverReady.set(true)
            delay(150L)

            assertEquals(1, connectCalls.size)
            assertEquals("10.223.195.21", connectCalls[0].ipAddress)
            assertTrue(connected.get())
            assertEquals(UsbAutoReconnectPhase.IDLE, controller.status.value.phase)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `manual disconnect stops all reconnection immediately until explicitly resumed`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val discoverAttempts = AtomicInteger(0)
            val connectCalls = AtomicInteger(0)
            val controller = UsbAutoReconnectController(
                scope = scope,
                interfaceDetector = {
                    UsbInterfaceSnapshot(true, "rndis0", "10.223.195.56", "10.223.195.255", 24)
                },
                discoverReceiver = {
                    discoverAttempts.incrementAndGet()
                    DiscoveredPc("WIN11", "10.223.195.21", 45678, "rec-01")
                },
                expectedReceiverIdProvider = { "rec-01" },
                connectAction = { connectCalls.incrementAndGet() },
                isConnected = { false },
                isConnecting = { false },
                delayFn = { delay(20L) },
                jitterFractionProvider = { 0.0 }
            )

            controller.onManualDisconnect()
            controller.setChannelAndAutoReconnect(isUsbActive = true, autoReconnectEnabled = true)
            controller.onNetworkSignal()
            controller.onUnexpectedDisconnect()
            delay(80L)

            assertEquals(UsbAutoReconnectPhase.PAUSED_MANUAL_DISCONNECT, controller.status.value.phase)
            assertEquals(0, discoverAttempts.get())
            assertEquals(0, connectCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `subnet change triggers rediscovery and rejects out-of-subnet discovered host`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val connected = AtomicBoolean(false)
            val connectCalls = CopyOnWriteArrayList<DiscoveredPc>()
            val iface = AtomicReference(
                UsbInterfaceSnapshot(true, "rndis0", "10.223.195.56", "10.223.195.255", 24)
            )
            val discoveredCandidate = AtomicReference(
                // Out-of-subnet Wi-Fi host MUST be ignored!
                DiscoveredPc("WIFI-PC", "192.168.1.50", 45678, "rec-01")
            )

            val controller = UsbAutoReconnectController(
                scope = scope,
                interfaceDetector = { iface.get() },
                discoverReceiver = { discoveredCandidate.get() },
                expectedReceiverIdProvider = { "rec-01" },
                connectAction = { pc ->
                    connectCalls.add(pc)
                    connected.set(true)
                },
                isConnected = { connected.get() },
                isConnecting = { false },
                delayFn = { delay(15L) },
                jitterFractionProvider = { 0.0 }
            )

            controller.setChannelAndAutoReconnect(isUsbActive = true, autoReconnectEnabled = true)
            delay(60L)
            assertTrue("Must never connect to a Wi-Fi host outside USB subnet", connectCalls.isEmpty())

            // USB tethering subnet changes to 192.168.42.0/24 and Windows PC appears there
            iface.set(UsbInterfaceSnapshot(true, "rndis0", "192.168.42.129", "192.168.42.255", 24))
            discoveredCandidate.set(DiscoveredPc("USB-WIN11", "192.168.42.10", 45678, "rec-01"))
            controller.onNetworkSignal()
            delay(100L)

            assertEquals(1, connectCalls.size)
            assertEquals("192.168.42.10", connectCalls[0].ipAddress)
        } finally {
            scope.cancel()
        }
    }
}
