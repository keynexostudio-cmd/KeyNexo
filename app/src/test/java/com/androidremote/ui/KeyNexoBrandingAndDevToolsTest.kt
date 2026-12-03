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
        assertEquals("keynexostudio@gmail.com", KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL)
        assertEquals("keynexostudio@gmail.com", KeyNexoBranding.PAYPAL_ACCOUNT_EMAIL)
        assertNull("No se debe inventar ni derivar una URL de PayPal sin aprobación explícita", KeyNexoBranding.OFFICIAL_SUPPORT_URL)
    }

    @Test
    fun supportEmailUriPrepopulatesRecipientAndSubjectWithoutPrivateData() {
        val uri = SupportEmailIntentBuilder.buildMailtoUriString(
            recipient = KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL,
            subject = "KeyNexo+ — Reporte o sugerencia"
        )
        assertTrue(uri.startsWith("mailto:keynexostudio@gmail.com?subject="))
        assertTrue(uri.contains("KeyNexo%2B"))
        assertFalse("No debe incluir cuerpo automático con datos del dispositivo", uri.contains("&body="))
        assertFalse("No debe incluir adjuntos", uri.contains("attachment"))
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

    @Test
    fun androidLauncherIconsSavageArtworkAndWindowsIcoExistWithExpectedDimensions() {
        val projectRoot = java.io.File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (java.io.File(cwd, "src/main/res").exists()) cwd.parentFile else cwd
        }
        val resDir = java.io.File(projectRoot, "app/src/main/res")

        val densities = listOf("mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi")
        val variants = listOf("ic_launcher.png", "ic_launcher_round.png", "ic_launcher_foreground.png", "ic_launcher_monochrome.png")
        for (density in densities) {
            for (variant in variants) {
                val f = java.io.File(resDir, "$density/$variant")
                assertTrue("Falta recurso Android $density/$variant", f.exists() && f.length() > 0)
            }
        }
        assertTrue(java.io.File(resDir, "mipmap-anydpi-v26/ic_launcher.xml").exists())
        assertTrue(java.io.File(resDir, "mipmap-anydpi-v26/ic_launcher_round.xml").exists())
        assertTrue(java.io.File(resDir, "values/ic_launcher_background.xml").exists())
        assertTrue(java.io.File(resDir, "drawable-nodpi/savage_studio_presentation.png").exists())

        val icoFile = java.io.File(projectRoot, "windows-receiver/AndroidRemote.Receiver/Assets/keynexo.ico")
        assertTrue("Falta keynexo.ico en Windows Receiver", icoFile.exists() && icoFile.length() > 1024)
        val bytes = icoFile.readBytes()
        val count = ((bytes[5].toInt() and 0xFF) shl 8) or (bytes[4].toInt() and 0xFF)
        assertEquals("keynexo.ico debe contener 7 resoluciones", 7, count)
        val widths = (0 until count).map { i ->
            val w = bytes[6 + i * 16].toInt() and 0xFF
            if (w == 0) 256 else w
        }
        assertEquals(listOf(16, 24, 32, 48, 64, 128, 256), widths)
    }
}
