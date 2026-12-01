package com.androidremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.PingState
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Experimental direct Android USB Host -> CH343 -> ESP32-S3 Native USB HID connection section (Phase D.5.3.3).
 * Operates completely without any Windows receiver software.
 */
@Composable
fun UsbEsp32HidSettingsSection(
    viewModel: ConnectionViewModel
) {
    val connectionState by viewModel.connectionState.collectAsState()
    val pingState by viewModel.pingState.collectAsState()
    val esp32UsbSnap by viewModel.usbEsp32Ch343Snapshot.collectAsState()
    val stats by viewModel.usbEsp32TransportStats.collectAsState()
    val selectedLayout by viewModel.hidKeyboardLayout.collectAsState()

    val isConnected = connectionState is ConnectionState.Connected &&
        (connectionState as ConnectionState.Connected).channel == ConnectionChannel.USB_ESP32_HID
    val isConnecting = connectionState is ConnectionState.Connecting &&
        (connectionState as ConnectionState.Connecting).channel == ConnectionChannel.USB_ESP32_HID
    val device = esp32UsbSnap.detectedDevice

    LaunchedEffect(Unit) {
        viewModel.startUsbEsp32Ch343Detection()
    }

    // 1. Estado del dispositivo CH343 y control de conexión directa
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "ESP32-S3 — USB HID directo (Experimental)",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Control directo por USB OTG hacia el puente CH343 (115200 8N1, DTR/RTS inactivos). No requiere receptor Windows ni red Wi-Fi.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Advertencia explícita de seguridad eléctrica dual-host
            Text(
                text = "Seguridad eléctrica dual-host NO VERIFICADA: prueba inicialmente solo teléfono -> puerto derecho CH343. No conectes simultáneamente el PC Windows al puerto izquierdo hasta verificar aislamiento VBUS de la placa.",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = AndroidRemoteThemeTokens.colors.statusWarning
            )

            val deviceStatusText = when {
                !esp32UsbSnap.usbHostSupported -> "USB Host (OTG) no soportado por este teléfono"
                device != null -> "CH343 detectado (${device.deviceName}) | CDC-ACM=${device.isCdcAcmCompatible} | Permiso=${device.hasPermission}"
                else -> "Ningún CH343 (1A86:55D3) detectado. Conecta cable OTG al puerto USB-C derecho."
            }
            Text(
                text = deviceStatusText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (device != null && device.hasPermission) {
                    AndroidRemoteThemeTokens.colors.statusConnected
                } else {
                    AndroidRemoteThemeTokens.colors.statusWarning
                }
            )

            if (isConnected || stats.firmwareVersion != null) {
                val statsSummary = buildString {
                    append("Firmware=${stats.firmwareVersion ?: "-"} | ")
                    append("USB HID montado=${if (stats.isHidMountedOnHost) "SÍ (1)" else "NO (0 — solo teléfono)"}")
                    append("\nDTR/RTS inactivos=${stats.dtrRtsDeasserted} | UART ACK=${stats.uartAcknowledgedCommands}")
                    if (stats.lastPingRttMs != null || stats.lastStatusRttMs != null) {
                        append("\nRTT: PING=${stats.lastPingRttMs ?: "-"} ms | STATUS=${stats.lastStatusRttMs ?: "-"} ms")
                    }
                    if (stats.heldMouseButtonsCount > 0 || stats.heldHidModifierMask != 0) {
                        append("\nRetenidos: botones=${stats.heldMouseButtonsCount} | modHID=0x%02X".format(stats.heldHidModifierMask))
                    }
                    if (stats.queueOverflowDrops > 0) {
                        append("\nDescartes por cola llena: ${stats.queueOverflowDrops}")
                    }
                }
                Text(
                    text = statsSummary,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (connectionState is ConnectionState.Error) {
                Text(
                    text = "Error: ${(connectionState as ConnectionState.Error).message}",
                    fontSize = 12.sp,
                    color = AndroidRemoteThemeTokens.colors.statusError
                )
            }

            if (pingState is PingState.PongReceived) {
                val p = pingState as PingState.PongReceived
                Text(
                    text = "Último PING: PONG en ${p.latencyMs} ms (${p.timeFormatted})",
                    fontSize = 12.sp,
                    color = AndroidRemoteThemeTokens.colors.statusConnected
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = viewModel::requestUsbEsp32Ch343Permission,
                    enabled = !isConnecting && esp32UsbSnap.usbHostSupported,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = if (device != null && !device.hasPermission) "Pedir permiso" else "Detectar CH343",
                        fontSize = 13.sp
                    )
                }

                if (isConnected) {
                    OutlinedButton(
                        onClick = viewModel::sendUsbEsp32HidPing,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(text = "PING", fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = viewModel::refreshUsbEsp32HidStatus,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(text = "STATUS", fontSize = 13.sp)
                    }
                }
            }
        }
    }

    // 2. Distribución de teclado HID (reutiliza HidKeyboardLayout compartido con Bluetooth HID)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Distribución de teclado HID (ESP32-S3)",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Debe coincidir con el idioma de teclado activo en Windows para ñ, tildes y símbolos.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HidKeyboardLayout.entries.forEach { layout ->
                    val isSel = selectedLayout == layout
                    if (isSel) {
                        Button(
                            onClick = { viewModel.updateHidKeyboardLayout(layout) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(text = layout.prefValue, fontSize = 12.sp)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.updateHidKeyboardLayout(layout) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(text = layout.prefValue, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    // 3. Botón principal Conectar / Desconectar
    if (!isConnected && !isConnecting) {
        Button(
            onClick = viewModel::connectUsbEsp32Hid,
            enabled = esp32UsbSnap.usbHostSupported && device != null && device.hasPermission,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Text(
                text = "Conectar ESP32-S3 USB HID",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else {
        OutlinedButton(
            onClick = viewModel::disconnectUsbEsp32Hid,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = AndroidRemoteThemeTokens.colors.statusError
            )
        ) {
            Text(
                text = if (isConnected) "Desconectar ESP32-S3" else "Cancelar conexión",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
