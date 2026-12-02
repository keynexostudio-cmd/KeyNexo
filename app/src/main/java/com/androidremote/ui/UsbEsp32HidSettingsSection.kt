package com.androidremote.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.PingState
import com.androidremote.data.usb.UsbEsp32AutoConnectPhase
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Pure UI state helper for the collapsible Advanced Diagnostics section (testable in JVM unit tests).
 */
data class Esp32DiagnosticsUiState(
    val expanded: Boolean = false
) {
    fun toggle(): Esp32DiagnosticsUiState = copy(expanded = !expanded)
}

/**
 * Simplified everyday ESP32-S3 direct USB HID connection section (Phase D.5.3.4).
 * Keeps everyday controls clean and moves technical telemetry into a collapsible Advanced Diagnostics card.
 */
@Composable
fun UsbEsp32HidSettingsSection(
    viewModel: ConnectionViewModel
) {
    val connectionState by viewModel.connectionState.collectAsState()
    val pingState by viewModel.pingState.collectAsState()
    val esp32UsbSnap by viewModel.usbEsp32Ch343Snapshot.collectAsState()
    val autoConnectEnabled by viewModel.usbEsp32AutoConnect.collectAsState()
    val autoConnectStatus by viewModel.usbEsp32AutoConnectStatus.collectAsState()
    val stats by viewModel.usbEsp32TransportStats.collectAsState()
    val selectedLayout by viewModel.hidKeyboardLayout.collectAsState()

    var showAdvancedDiagnostics by rememberSaveable { mutableStateOf(false) }

    val isConnected = connectionState is ConnectionState.Connected &&
        (connectionState as ConnectionState.Connected).channel == ConnectionChannel.USB_ESP32_HID
    val isConnecting = connectionState is ConnectionState.Connecting &&
        (connectionState as ConnectionState.Connecting).channel == ConnectionChannel.USB_ESP32_HID
    val device = esp32UsbSnap.detectedDevice
    val needsPermission = device != null && !device.hasPermission

    LaunchedEffect(Unit) {
        viewModel.startUsbEsp32Ch343Detection()
    }

    // 1. Everyday Connection Control Card
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.esp32_section_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.esp32_section_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Concise everyday status line
            val (statusLabel, statusColor) = when {
                isConnected -> {
                    val mountSuffix = if (stats.isHidMountedOnHost) " (HID listo)" else " (solo teléfono)"
                    "Conectado a ESP32-S3$mountSuffix" to AndroidRemoteThemeTokens.colors.statusConnected
                }
                isConnecting -> "Conectando con ESP32-S3..." to AndroidRemoteThemeTokens.colors.statusWarning
                !esp32UsbSnap.usbHostSupported -> "USB Host (OTG) no soportado" to AndroidRemoteThemeTokens.colors.statusError
                needsPermission || autoConnectStatus.phase == UsbEsp32AutoConnectPhase.PERMISSION_DENIED ->
                    "Permiso USB requerido para ESP32-S3" to AndroidRemoteThemeTokens.colors.statusWarning
                autoConnectStatus.phase == UsbEsp32AutoConnectPhase.MANUAL_DISCONNECT_PAUSED ->
                    "Desconectado manualmente" to MaterialTheme.colorScheme.onSurfaceVariant
                connectionState is ConnectionState.Error ->
                    "Error: ${(connectionState as ConnectionState.Error).message}" to AndroidRemoteThemeTokens.colors.statusError
                device != null -> "ESP32-S3 detectado y listo" to AndroidRemoteThemeTokens.colors.statusConnected
                else -> "Esperando conexión USB del ESP32-S3" to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(
                text = statusLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = statusColor
            )

            // Persistent Auto-Connect Switch (default ON for ESP32-S3 mode)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.esp32_auto_connect_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.esp32_auto_connect_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoConnectEnabled,
                    onCheckedChange = viewModel::setUsbEsp32AutoConnect
                )
            }

            // Contextual USB permission prompt (shown only when Android requires permission)
            if (needsPermission || autoConnectStatus.phase == UsbEsp32AutoConnectPhase.PERMISSION_DENIED) {
                Text(
                    text = stringResource(R.string.esp32_perm_hint),
                    fontSize = 12.sp,
                    color = AndroidRemoteThemeTokens.colors.statusWarning
                )
                OutlinedButton(
                    onClick = viewModel::requestUsbEsp32Ch343Permission,
                    enabled = !isConnecting && esp32UsbSnap.usbHostSupported,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.esp32_perm_btn),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Primary Manual Connect / Disconnect Control
            if (!isConnected && !isConnecting) {
                Button(
                    onClick = viewModel::connectUsbEsp32Hid,
                    enabled = esp32UsbSnap.usbHostSupported && device != null && device.hasPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text(
                        text = stringResource(R.string.esp32_btn_connect),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                OutlinedButton(
                    onClick = viewModel::disconnectUsbEsp32Hid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = AndroidRemoteThemeTokens.colors.statusError
                    )
                ) {
                    Text(
                        text = stringResource(if (isConnected) R.string.esp32_btn_disconnect else R.string.esp32_btn_cancel),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    // 2. HID Keyboard Layout Selector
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
                text = stringResource(R.string.esp32_layout_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.esp32_layout_desc),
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

    // 3. Collapsible Advanced Diagnostics (collapsed by default; all technical telemetry preserved)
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(role = Role.Button) { showAdvancedDiagnostics = !showAdvancedDiagnostics },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.esp32_adv_diag_title),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        if (showAdvancedDiagnostics) R.string.esp32_adv_diag_hide else R.string.esp32_adv_diag_show
                    ),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = showAdvancedDiagnostics) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val diagDetails = buildString {
                        append("AutoConnect: ${autoConnectStatus.phase.name}")
                        if (autoConnectStatus.detail.isNotBlank()) {
                            append(" — ${autoConnectStatus.detail}")
                        }
                        if (device != null) {
                            append("\nCH343: ${device.deviceName} | CDC-ACM=${device.isCdcAcmCompatible} | Permiso=${device.hasPermission}")
                            append("\nInterfaces: ${device.describeInterfaces()}")
                        } else {
                            append("\nCH343 (1A86:55D3): no detectado")
                        }
                        append("\nFirmware=${stats.firmwareVersion ?: "-"} | mounted=${if (stats.isHidMountedOnHost) 1 else 0} | DTR/RTS off=${stats.dtrRtsDeasserted}")
                        append("\nUART ACK=${stats.uartAcknowledgedCommands} | Queue drops=${stats.queueOverflowDrops}")
                        append("\nRTT: PING=${stats.lastPingRttMs ?: "-"} ms | STATUS=${stats.lastStatusRttMs ?: "-"} ms")
                        append("\nRetenidos: botones=${stats.heldMouseButtonsCount} | modHID=0x%02X".format(stats.heldHidModifierMask))
                        if (pingState is PingState.PongReceived) {
                            val p = pingState as PingState.PongReceived
                            append("\nÚltimo PONG: ${p.latencyMs} ms (${p.timeFormatted})")
                        }
                        stats.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                            append("\nÚltimo error: $err")
                        }
                    }
                    Text(
                        text = diagDetails,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = viewModel::requestUsbEsp32Ch343Permission,
                            enabled = !isConnecting && esp32UsbSnap.usbHostSupported,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.esp32_adv_detect_btn),
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = viewModel::sendUsbEsp32HidPing,
                            enabled = isConnected,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(text = "PING", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = viewModel::refreshUsbEsp32HidStatus,
                            enabled = isConnected,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(text = "STATUS", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
