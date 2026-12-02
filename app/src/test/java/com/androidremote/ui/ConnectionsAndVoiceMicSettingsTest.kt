package com.androidremote.ui

import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.domain.model.VoiceMicrophonePosition
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsAndVoiceMicSettingsTest {

    @Test
    fun connectionsOverview_listsAllFourMethodsInExpectedOrder() {
        assertEquals(
            listOf(
                ConnectionChannel.USB_ESP32_HID,
                ConnectionChannel.WIFI,
                ConnectionChannel.USB_WINDOWS_RECEIVER,
                ConnectionChannel.BLUETOOTH
            ),
            ConnectionOverviewStatusResolver.orderedMethods
        )
    }

    @Test
    fun connectionSettingsDestination_roundTripsPersistenceAndMapsChannels() {
        assertEquals(ConnectionSettingsDestination.OVERVIEW, ConnectionSettingsDestination.fromPrefValue(null))
        assertEquals(ConnectionSettingsDestination.OVERVIEW, ConnectionSettingsDestination.fromPrefValue("UNKNOWN"))
        for (dest in ConnectionSettingsDestination.entries) {
            assertEquals(dest, ConnectionSettingsDestination.fromPrefValue(dest.prefValue))
        }

        assertEquals(
            ConnectionSettingsDestination.CONFIGURE_ESP32_USB,
            ConnectionSettingsDestination.forChannel(ConnectionChannel.USB_ESP32_HID)
        )
        assertEquals(
            ConnectionSettingsDestination.CONFIGURE_WIFI,
            ConnectionSettingsDestination.forChannel(ConnectionChannel.WIFI)
        )
        assertEquals(
            ConnectionSettingsDestination.CONFIGURE_USB_TETHERING,
            ConnectionSettingsDestination.forChannel(ConnectionChannel.USB_WINDOWS_RECEIVER)
        )
        assertEquals(
            ConnectionSettingsDestination.CONFIGURE_BLUETOOTH,
            ConnectionSettingsDestination.forChannel(ConnectionChannel.BLUETOOTH)
        )
    }

    @Test
    fun connectionStatusResolver_reportsOnlyActualTransportStateWithoutInventingStatuses() {
        val esp32Connected = ConnectionState.Connected(
            channel = ConnectionChannel.USB_ESP32_HID,
            target = "/dev/bus/usb/001/005",
            serverInfo = "fw=D5.2.1"
        )

        assertEquals(
            TransportDisplayStatus.CONNECTED,
            ConnectionOverviewStatusResolver.resolveStatus(
                method = ConnectionChannel.USB_ESP32_HID,
                activeChannel = ConnectionChannel.USB_ESP32_HID,
                connectionState = esp32Connected
            )
        )
        // Other methods must NOT show Connected when ESP32 is connected
        assertEquals(
            TransportDisplayStatus.AVAILABLE,
            ConnectionOverviewStatusResolver.resolveStatus(
                method = ConnectionChannel.WIFI,
                activeChannel = ConnectionChannel.USB_ESP32_HID,
                connectionState = esp32Connected
            )
        )
        assertEquals(
            TransportDisplayStatus.AVAILABLE,
            ConnectionOverviewStatusResolver.resolveStatus(
                method = ConnectionChannel.USB_WINDOWS_RECEIVER,
                activeChannel = ConnectionChannel.USB_ESP32_HID,
                connectionState = esp32Connected
            )
        )
        assertEquals(
            TransportDisplayStatus.AVAILABLE,
            ConnectionOverviewStatusResolver.resolveStatus(
                method = ConnectionChannel.BLUETOOTH,
                activeChannel = ConnectionChannel.USB_ESP32_HID,
                connectionState = esp32Connected
            )
        )

        // Active but disconnected channel reports ACTIVE_DISCONNECTED
        assertEquals(
            TransportDisplayStatus.ACTIVE_DISCONNECTED,
            ConnectionOverviewStatusResolver.resolveStatus(
                method = ConnectionChannel.BLUETOOTH,
                activeChannel = ConnectionChannel.BLUETOOTH,
                connectionState = ConnectionState.Disconnected
            )
        )
    }

    @Test
    fun voiceMicrophonePosition_defaultsToBottomToolbarAndPersistsAllThreeModes() {
        assertEquals(VoiceMicrophonePosition.BOTTOM_TOOLBAR, VoiceMicrophonePosition.DEFAULT)
        assertEquals(VoiceMicrophonePosition.BOTTOM_TOOLBAR, VoiceMicrophonePosition.fromPrefValue(null))
        assertEquals(VoiceMicrophonePosition.BOTTOM_TOOLBAR, VoiceMicrophonePosition.fromPrefValue("invalid"))

        // Bottom toolbar (default)
        assertTrue(VoiceMicrophonePosition.BOTTOM_TOOLBAR.showInBottomToolbar)
        assertFalse(VoiceMicrophonePosition.BOTTOM_TOOLBAR.showInTopStrip)

        // Top strip
        assertFalse(VoiceMicrophonePosition.TOP_STRIP.showInBottomToolbar)
        assertTrue(VoiceMicrophonePosition.TOP_STRIP.showInTopStrip)

        // Both positions
        assertTrue(VoiceMicrophonePosition.BOTH.showInBottomToolbar)
        assertTrue(VoiceMicrophonePosition.BOTH.showInTopStrip)

        // Round-trip persistence
        for (pos in VoiceMicrophonePosition.entries) {
            assertEquals(pos, VoiceMicrophonePosition.fromPrefValue(pos.prefValue))
        }
    }

    @Test
    fun sharedDictationStateMachine_preventsDuplicateRecordingSessionsWhenBothButtonsExist() {
        val sm = VoiceDictationStateMachine(
            initialCapability = com.androidremote.domain.voice.VoiceRecognitionCapability.NETWORK_OR_SYSTEM,
            initialNetworkConsent = true
        )
        // First tap (e.g., from bottom toolbar) returns sessionId > 0 and enters LISTENING
        val sessionId = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue(sessionId > 0L)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)

        // Second tap while LISTENING (e.g., from top strip when BOTH enabled) returns 0L (stop) instead of duplicating
        val secondResult = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertEquals(0L, secondResult)
        assertEquals(VoiceDictationPhase.PROCESSING, sm.state.phase)
    }
}
