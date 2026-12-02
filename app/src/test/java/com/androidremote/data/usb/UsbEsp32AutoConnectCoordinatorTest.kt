package com.androidremote.data.usb

import android.hardware.usb.UsbConstants
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.ui.ConnectionViewModel
import com.androidremote.ui.Esp32DiagnosticsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbEsp32AutoConnectCoordinatorTest {

    private fun ch343(
        hasPermission: Boolean,
        deviceName: String = "/dev/bus/usb/001/005"
    ): UsbEsp32DeviceInfo = UsbEsp32DeviceInfo(
        deviceName = deviceName,
        vendorId = UsbEsp32Protocol.CH343_VENDOR_ID,
        productId = UsbEsp32Protocol.CH343_PRODUCT_ID,
        productName = "USB Single Serial",
        hasPermission = hasPermission,
        interfaces = listOf(
            UsbEsp32InterfaceSummary(0, UsbConstants.USB_CLASS_COMM, 2, 1, false, false),
            UsbEsp32InterfaceSummary(1, UsbConstants.USB_CLASS_CDC_DATA, 0, 0, true, true)
        )
    )

    @Test
    fun attachFiltering_acceptsExactCh343AndIgnoresOtherDevices() {
        var device: UsbEsp32DeviceInfo? = null
        var connectCalls = 0
        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { device },
            requestPermissionAction = { true },
            connectAction = { connectCalls++ },
            currentConnectionState = { ConnectionState.Disconnected }
        )
        coord.setChannelAndPreference(ConnectionChannel.USB_ESP32_HID, enabled = true)

        assertTrue(coord.isMatchingCh343(0x1A86, 0x55D3))
        assertFalse(coord.isMatchingCh343(0x1A86, 0x7523)) // CH340 ignored
        assertFalse(coord.isMatchingCh343(0x303A, 0x4004)) // ESP32 native HID ignored

        // Unrelated USB attach does nothing
        coord.onUsbDeviceAttached(0x1234, 0x5678, "/dev/bus/usb/001/099")
        assertEquals(0, connectCalls)
    }

    @Test
    fun permissionTransitions_requestsOnceAndNeverLoopsOnDenial() {
        var currentDevice: UsbEsp32DeviceInfo? = ch343(hasPermission = false)
        var permRequests = 0
        var connectCalls = 0

        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { currentDevice },
            requestPermissionAction = { permRequests++; true },
            connectAction = { connectCalls++ },
            currentConnectionState = { ConnectionState.Disconnected }
        )

        coord.setChannelAndPreference(ConnectionChannel.USB_ESP32_HID, enabled = true)
        assertEquals(1, permRequests)
        assertEquals(UsbEsp32AutoConnectPhase.PERMISSION_REQUESTED, coord.status.value.phase)

        // Repeated resume while dialog is open must NOT re-prompt
        coord.onAppOrServiceReady()
        assertEquals(1, permRequests)

        // User denies permission -> enters PERMISSION_DENIED and NEVER re-prompts automatically
        coord.onPermissionResult(currentDevice?.deviceName, granted = false)
        assertEquals(UsbEsp32AutoConnectPhase.PERMISSION_DENIED, coord.status.value.phase)
        coord.onAppOrServiceReady()
        coord.onAppOrServiceReady()
        assertEquals(1, permRequests)
        assertEquals(0, connectCalls)

        // User grants permission later -> auto-connects immediately once
        currentDevice = ch343(hasPermission = true)
        coord.onPermissionResult(currentDevice.deviceName, granted = true)
        assertEquals(1, connectCalls)
        assertEquals(UsbEsp32AutoConnectPhase.CONNECTING, coord.status.value.phase)
    }

    @Test
    fun duplicateEventsAndRapidDetachReconnect_areIdempotentAndClean() {
        var currentDevice: UsbEsp32DeviceInfo? = ch343(hasPermission = true)
        var connState: ConnectionState = ConnectionState.Disconnected
        var connectCalls = 0

        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { currentDevice },
            requestPermissionAction = { true },
            connectAction = {
                connectCalls++
                connState = ConnectionState.Connecting(ConnectionChannel.USB_ESP32_HID, currentDevice!!.deviceName)
            },
            currentConnectionState = { connState }
        )

        coord.setChannelAndPreference(ConnectionChannel.USB_ESP32_HID, enabled = true)
        // Multiple rapid attach / resume / permission events must NOT duplicate connectAction
        coord.onAppOrServiceReady()
        coord.onAppOrServiceReady()
        coord.onPermissionResult(currentDevice?.deviceName, granted = true)
        assertEquals(1, connectCalls)

        // Connected state stays stable across app resume (preserves active session & latched inputs)
        connState = ConnectionState.Connected(ConnectionChannel.USB_ESP32_HID, currentDevice!!.deviceName, "fw=D5.2.1")
        coord.onTransportConnectionStateChanged(connState)
        coord.onAppOrServiceReady()
        assertEquals(1, connectCalls)
        assertEquals(UsbEsp32AutoConnectPhase.CONNECTED, coord.status.value.phase)

        // Rapid physical detach + reconnect starts cleanly once
        currentDevice = null
        connState = ConnectionState.Disconnected
        coord.onUsbDeviceDetached(0x1A86, 0x55D3, "/dev/bus/usb/001/005")
        assertEquals(UsbEsp32AutoConnectPhase.WAITING_FOR_DEVICE, coord.status.value.phase)

        currentDevice = ch343(hasPermission = true, deviceName = "/dev/bus/usb/001/006")
        coord.onUsbDeviceAttached(0x1A86, 0x55D3, currentDevice.deviceName)
        assertEquals(2, connectCalls)
    }

    @Test
    fun manualDisconnect_isRespectedUntilNextPhysicalAttachOrManualConnect() {
        val dev = ch343(hasPermission = true)
        var connState: ConnectionState = ConnectionState.Connected(ConnectionChannel.USB_ESP32_HID, dev.deviceName)
        var connectCalls = 0

        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { dev },
            requestPermissionAction = { true },
            connectAction = { connectCalls++ },
            currentConnectionState = { connState }
        )
        coord.setChannelAndPreference(ConnectionChannel.USB_ESP32_HID, enabled = true)
        assertEquals(0, connectCalls) // already connected

        // User taps Disconnect -> auto-connect pauses even on app resume
        coord.onManualDisconnect()
        connState = ConnectionState.Disconnected
        coord.onTransportConnectionStateChanged(connState)
        coord.onAppOrServiceReady()
        coord.onAppOrServiceReady()
        assertEquals(0, connectCalls)
        assertEquals(UsbEsp32AutoConnectPhase.MANUAL_DISCONNECT_PAUSED, coord.status.value.phase)

        // Next physical USB attachment clears manual pause and auto-connects
        coord.onUsbDeviceAttached(0x1A86, 0x55D3, dev.deviceName)
        assertEquals(1, connectCalls)
    }

    @Test
    fun transportIsolation_neverHijacksWifiUsbTetheringOrBluetooth() {
        val dev = ch343(hasPermission = true)
        var connectCalls = 0
        var permCalls = 0

        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { dev },
            requestPermissionAction = { permCalls++; true },
            connectAction = { connectCalls++ },
            currentConnectionState = { ConnectionState.Disconnected }
        )

        for (otherChannel in listOf(
            ConnectionChannel.WIFI,
            ConnectionChannel.USB_WINDOWS_RECEIVER,
            ConnectionChannel.BLUETOOTH
        )) {
            coord.setChannelAndPreference(otherChannel, enabled = true)
            coord.onUsbDeviceAttached(0x1A86, 0x55D3, dev.deviceName)
            coord.onAppOrServiceReady()
            assertEquals(UsbEsp32AutoConnectPhase.INACTIVE_OTHER_CHANNEL, coord.status.value.phase)
        }
        assertEquals(0, connectCalls)
        assertEquals(0, permCalls)
    }

    @Test
    fun autoConnectDisabled_waitsForManualConnect() {
        val dev = ch343(hasPermission = true)
        var connectCalls = 0

        val coord = UsbEsp32AutoConnectCoordinator(
            isUsbHostSupported = { true },
            findCh343Device = { dev },
            requestPermissionAction = { true },
            connectAction = { connectCalls++ },
            currentConnectionState = { ConnectionState.Disconnected }
        )
        coord.setChannelAndPreference(ConnectionChannel.USB_ESP32_HID, enabled = false)
        coord.onUsbDeviceAttached(0x1A86, 0x55D3, dev.deviceName)
        coord.onAppOrServiceReady()
        assertEquals(0, connectCalls)
        assertEquals(UsbEsp32AutoConnectPhase.AUTO_CONNECT_DISABLED, coord.status.value.phase)
    }

    @Test
    fun persistedChannelParsingAndDiagnosticsUiState_workDeterministically() {
        assertEquals(ConnectionChannel.USB_ESP32_HID, ConnectionViewModel.parsePersistedChannel("USB_ESP32_HID"))
        assertEquals(ConnectionChannel.WIFI, ConnectionViewModel.parsePersistedChannel("WIFI"))
        assertEquals(ConnectionChannel.BLUETOOTH, ConnectionViewModel.parsePersistedChannel("BLUETOOTH"))
        assertEquals(
            ConnectionChannel.USB_WINDOWS_RECEIVER,
            ConnectionViewModel.parsePersistedChannel("USB_WINDOWS_RECEIVER")
        )

        val initialDiag = Esp32DiagnosticsUiState()
        assertFalse(initialDiag.expanded)
        assertTrue(initialDiag.toggle().expanded)
        assertFalse(initialDiag.toggle().toggle().expanded)
    }
}
