package com.androidremote.ui

import com.androidremote.domain.model.AutoConnectStatus
import com.androidremote.domain.model.SettingsTabId
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.ui.components.WorkspaceToolbarItem
import com.androidremote.ui.components.resolveWorkspaceToolbarOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias Fase D.5.3.6:
 * - Identidad pública KeyNexo+ / Savage Studio / Fredy Soto (sin URL de donación inventada).
 * - Pestaña Acerca de (SettingsTabId.ABOUT) con persistencia segura.
 * - Desbloqueo de Herramientas de desarrollo mediante 7 toques y reinicio limpio.
 * - Separación de estado en vivo Wi-Fi vs datos históricos cuando ESP32-S3 o Bluetooth está activo.
 * - Orden exacto de WorkspaceToolbar con el botón de micrófono inmediatamente después de Cambiar ventana.
 */
class KeyNexoBrandingAndDevToolsTest {

    @Test
    fun brandingMetadataMatchesApprovedIdentityAndHasNoInventedDonationUrl() {
        assertEquals("KeyNexo+", KeyNexoBranding.APP_NAME)
        assertEquals("Savage Studio", KeyNexoBranding.STUDIO_NAME)
        assertEquals("Fredy Soto", KeyNexoBranding.CREATOR_NAME)
        assertEquals("Tu computador, a tu alcance.", KeyNexoBranding.TAGLINE_ES)
        assertNull("No se debe inventar una URL de donación sin aprobación explícita", KeyNexoBranding.OFFICIAL_SUPPORT_URL)
    }

    @Test
    fun settingsTabIdIncludesAboutAndRoundTripsFromPrefs() {
        assertEquals(SettingsTabId.ABOUT, SettingsTabId.fromPrefValue("ABOUT"))
        assertEquals("ABOUT", SettingsTabId.ABOUT.prefValue)
        assertEquals(SettingsTabId.CONNECTION, SettingsTabId.fromPrefValue("UNKNOWN_TAB"))
    }

    @Test
    fun developerToolsRequiresSevenTapsAndCanResetCleanly() {
        val tracker = DeveloperModeUnlockTracker()
        for (tap in 1..6) {
            val result = tracker.registerTap(currentlyEnabled = false)
            assertEquals(tap, result.tapCount)
            assertEquals(7 - tap, result.remainingTaps)
            assertFalse("No debe desbloquearse en el toque $tap", result.justUnlocked)
            assertFalse("No debe estar activo en el toque $tap", result.isEnabled)
        }

        val seventh = tracker.registerTap(currentlyEnabled = false)
        assertEquals(7, seventh.tapCount)
        assertEquals(0, seventh.remainingTaps)
        assertTrue(seventh.justUnlocked)
        assertTrue(seventh.isEnabled)

        // Si ya está habilitado, nuevos toques no vuelven a disparar justUnlocked
        val extra = tracker.registerTap(currentlyEnabled = true)
        assertFalse(extra.justUnlocked)
        assertTrue(extra.isEnabled)

        // Al desactivar y reiniciar, vuelve a exigir 7 toques completos
        tracker.reset()
        val afterReset = tracker.registerTap(currentlyEnabled = false)
        assertEquals(1, afterReset.tapCount)
        assertEquals(6, afterReset.remainingTaps)
        assertFalse(afterReset.isEnabled)
    }

    @Test
    fun wifiLiveStatusFilterShowsDisconnectedWhenEsp32OrBluetoothIsActive() {
        val esp32Connected = ConnectionState.Connected(
            channel = ConnectionChannel.USB_ESP32_HID,
            target = "ESP32-S3 CH343",
            serverInfo = "FW=D5.2.1 mounted=1"
        )
        val liveWifiState = WifiLiveStatusFilter.resolveLiveWifiState(
            activeChannel = ConnectionChannel.USB_ESP32_HID,
            connectionState = esp32Connected
        )
        assertEquals(ConnectionState.Disconnected, liveWifiState)
        assertFalse(WifiLiveStatusFilter.isWifiLiveConnected(ConnectionChannel.USB_ESP32_HID, esp32Connected))
        assertFalse(WifiLiveStatusFilter.isWifiActive(ConnectionChannel.USB_ESP32_HID))
        assertEquals(
            AutoConnectStatus.Idle,
            WifiLiveStatusFilter.resolveLiveWifiAutoConnectStatus(
                activeChannel = ConnectionChannel.USB_ESP32_HID,
                autoConnectStatus = AutoConnectStatus.ConnectedTo("DESK-PC")
            )
        )
    }

    @Test
    fun wifiLiveStatusFilterPreservesLiveStateWhenWifiIsActive() {
        val wifiConnected = ConnectionState.Connected(
            channel = ConnectionChannel.WIFI,
            target = "192.168.1.50:45678",
            serverInfo = "Windows Receiver"
        )
        assertEquals(
            wifiConnected,
            WifiLiveStatusFilter.resolveLiveWifiState(ConnectionChannel.WIFI, wifiConnected)
        )
        assertTrue(WifiLiveStatusFilter.isWifiLiveConnected(ConnectionChannel.WIFI, wifiConnected))
        assertTrue(WifiLiveStatusFilter.isWifiActive(ConnectionChannel.WIFI))
        val status = AutoConnectStatus.ConnectedTo("Studio-PC")
        assertEquals(
            status,
            WifiLiveStatusFilter.resolveLiveWifiAutoConnectStatus(ConnectionChannel.WIFI, status)
        )
    }

    @Test
    fun workspaceToolbarPlacesMicrophoneImmediatelyAfterSwitchWindow() {
        val withMic = resolveWorkspaceToolbarOrder(showMicrophoneButton = true)
        assertEquals(
            listOf(
                WorkspaceToolbarItem.SETTINGS,
                WorkspaceToolbarItem.COPY,
                WorkspaceToolbarItem.CUT,
                WorkspaceToolbarItem.PASTE,
                WorkspaceToolbarItem.SWITCH_WINDOW,
                WorkspaceToolbarItem.MICROPHONE,
                WorkspaceToolbarItem.SWAP,
                WorkspaceToolbarItem.KEYBOARD_MODE
            ),
            withMic
        )
        val switchIdx = withMic.indexOf(WorkspaceToolbarItem.SWITCH_WINDOW)
        val micIdx = withMic.indexOf(WorkspaceToolbarItem.MICROPHONE)
        assertEquals("El micrófono debe ubicarse inmediatamente después de Cambiar ventana", switchIdx + 1, micIdx)

        val withoutMic = resolveWorkspaceToolbarOrder(showMicrophoneButton = false)
        assertFalse(withoutMic.contains(WorkspaceToolbarItem.MICROPHONE))
        assertEquals(7, withoutMic.size)
    }
}
