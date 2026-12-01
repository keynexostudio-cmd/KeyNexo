package com.androidremote.ui

import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.PcDiscoveryState
import com.androidremote.data.transport.UsbAutoReconnectPhase
import com.androidremote.data.usb.UsbEsp32DiagnosticOutcome
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Wired USB Tethering (RNDIS/NCM) connection panel inside Settings -> Connection (Phase D.5.0).
 * Reuses the authenticated TLS/TCP protocol and existing Windows receiver without requiring root or ADB.
 */
@Composable
fun UsbConnectionSettingsSection(
    viewModel: ConnectionViewModel
) {
    val context = LocalContext.current
    val connectionState by viewModel.connectionState.collectAsState()
    val usbInterface by viewModel.usbInterfaceSnapshot.collectAsState()
    val usbDiscoveryState by viewModel.usbDiscoveryState.collectAsState()
    val usbAutoReconnect by viewModel.usbAutoReconnect.collectAsState()
    val usbAutoReconnectStatus by viewModel.usbAutoReconnectStatus.collectAsState()
    val usbIpAddress by viewModel.usbIpAddress.collectAsState()
    val usbPortText by viewModel.usbPortText.collectAsState()
    val esp32UsbSnap by viewModel.usbEsp32Ch343Snapshot.collectAsState()

    val isConnected = connectionState is ConnectionState.Connected
    val isBusy = connectionState is ConnectionState.Connecting

    LaunchedEffect(Unit) {
        viewModel.refreshUsbInterfaceStatus()
    }

    // 1. Estado de interfaz USB y acceso rápido a Ajustes de Anclaje USB de Android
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
                text = stringResource(R.string.usb_section_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.usb_section_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.usb_hyperos_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val statusText = if (usbInterface.isDetected) {
                stringResource(
                    R.string.usb_iface_detected,
                    usbInterface.interfaceName,
                    usbInterface.localIpv4
                )
            } else {
                stringResource(R.string.usb_iface_not_detected)
            }
            Text(
                text = statusText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (usbInterface.isDetected) {
                    AndroidRemoteThemeTokens.colors.statusConnected
                } else {
                    AndroidRemoteThemeTokens.colors.statusWarning
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val intents = listOf(
                            Intent(Intent.ACTION_MAIN).apply {
                                component = ComponentName(
                                    "com.android.settings",
                                    "com.android.settings.TetherSettings"
                                )
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                            Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                            Intent(Settings.ACTION_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                        for (candidate in intents) {
                            val opened = try {
                                context.startActivity(candidate)
                                true
                            } catch (_: Exception) {
                                false
                            }
                            if (opened) break
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.usb_btn_open_tethering_settings),
                        fontSize = 13.sp
                    )
                }

                OutlinedButton(
                    onClick = viewModel::refreshUsbInterfaceStatus,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.usb_btn_refresh),
                        fontSize = 13.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.usb_auto_reconnect_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.usb_auto_reconnect_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = usbAutoReconnect,
                    onCheckedChange = viewModel::updateUsbAutoReconnect
                )
            }

            val autoStatusLabel = when (usbAutoReconnectStatus.phase) {
                UsbAutoReconnectPhase.WAITING_FOR_USB_INTERFACE ->
                    stringResource(R.string.usb_auto_status_waiting)
                UsbAutoReconnectPhase.SEARCHING_RECEIVER ->
                    stringResource(R.string.usb_auto_status_searching, usbAutoReconnectStatus.attempt)
                UsbAutoReconnectPhase.CONNECTING ->
                    stringResource(
                        R.string.usb_auto_status_connecting,
                        usbAutoReconnectStatus.lastFoundPcName.ifBlank { "Windows PC" },
                        usbAutoReconnectStatus.lastFoundPcIp
                    )
                UsbAutoReconnectPhase.BACKOFF_WAIT ->
                    stringResource(R.string.usb_auto_status_backoff, usbAutoReconnectStatus.attempt)
                UsbAutoReconnectPhase.PAUSED_MANUAL_DISCONNECT ->
                    stringResource(R.string.usb_auto_status_paused)
                UsbAutoReconnectPhase.IDLE -> null
            }
            if (autoStatusLabel != null && !isConnected) {
                Text(
                    text = autoStatusLabel,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // 2. Búsqueda acotada exclusivamente a la interfaz USB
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
                text = stringResource(R.string.usb_discovery_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Button(
                onClick = viewModel::searchPcsOverUsb,
                enabled = !isConnected && usbDiscoveryState !is PcDiscoveryState.Searching,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    text = stringResource(
                        if (usbDiscoveryState is PcDiscoveryState.Searching) {
                            R.string.usb_btn_searching
                        } else {
                            R.string.usb_btn_search
                        }
                    ),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            when (val st = usbDiscoveryState) {
                is PcDiscoveryState.Idle -> Unit
                is PcDiscoveryState.Searching -> {
                    st.partialResults.forEach { pc ->
                        OutlinedButton(
                            onClick = { viewModel.selectAndConnectUsbPc(pc) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("${pc.pcName} · ${pc.ipAddress}:${pc.tcpPort}")
                        }
                    }
                }
                is PcDiscoveryState.Results -> {
                    st.devices.forEach { pc ->
                        Button(
                            onClick = { viewModel.selectAndConnectUsbPc(pc) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("${pc.pcName} · ${pc.ipAddress}:${pc.tcpPort}")
                        }
                    }
                }
                is PcDiscoveryState.Empty -> {
                    Text(
                        text = stringResource(R.string.usb_discovery_empty),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is PcDiscoveryState.Error -> {
                    Text(
                        text = st.message,
                        fontSize = 13.sp,
                        color = AndroidRemoteThemeTokens.colors.statusError
                    )
                }
            }
        }
    }

    // 3. Respaldo manual IP/Puerto USB (por si el Firewall de Windows bloquea UDP 45679 pero permite TCP 45678)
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
                text = stringResource(R.string.usb_manual_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            OutlinedTextField(
                value = usbIpAddress,
                onValueChange = viewModel::updateUsbIpAddress,
                enabled = !isConnected && !isBusy,
                label = { Text(stringResource(R.string.conn_manual_ip_label)) },
                placeholder = { Text("192.168.42.10") },
                singleLine = true,
                textStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = usbPortText,
                onValueChange = viewModel::updateUsbPortText,
                enabled = !isConnected && !isBusy,
                label = { Text(stringResource(R.string.conn_manual_port_label)) },
                placeholder = { Text("45678") },
                singleLine = true,
                textStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // 4. Información sobre prioridad de internet e inicio automático en Windows
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.usb_win_routing_info_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.usb_win_routing_info_desc),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (!isConnected && !isBusy) {
        Button(
            onClick = viewModel::connectUsb,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Text(
                text = stringResource(R.string.usb_btn_connect),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else {
        OutlinedButton(
            onClick = viewModel::disconnectUsb,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = AndroidRemoteThemeTokens.colors.statusError
            )
        ) {
            Text(
                text = stringResource(if (isConnected) R.string.conn_btn_disconnect else R.string.conn_btn_cancel),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }

    // 5. Diagnóstico opcional USB Host directo -> CH343 / ESP32-S3 (Fase D.5.3.1, solo lectura)
    val esp32Running = esp32UsbSnap.lastResult.outcome == UsbEsp32DiagnosticOutcome.RUNNING
    val esp32Device = esp32UsbSnap.detectedDevice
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
                text = "Diagnóstico USB Host ESP32-S3 / CH343 (D.5.3.1)",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Solo lectura (PING/STATUS a 115200 8N1, DTR/RTS inactivos). No cambia el transporte activo ni envía entrada HID. Prueba primero solo teléfono -> puerto derecho CH343 (sin conectar el PC al puerto izquierdo hasta verificar aislamiento VBUS).",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val hostLine = if (esp32UsbSnap.usbHostSupported) {
                if (esp32Device != null) {
                    "CH343 detectado (${esp32Device.deviceName}) | CDC-ACM=${esp32Device.isCdcAcmCompatible} | Permiso=${esp32Device.hasPermission}"
                } else {
                    "USB Host disponible — ningún CH343 (1A86:55D3) detectado"
                }
            } else {
                "USB Host (OTG) no soportado por el dispositivo"
            }
            Text(
                text = hostLine,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (esp32Device != null) {
                    AndroidRemoteThemeTokens.colors.statusConnected
                } else {
                    AndroidRemoteThemeTokens.colors.statusWarning
                }
            )

            if (esp32Device != null) {
                Text(
                    text = "Interfaces: ${esp32Device.describeInterfaces()}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val diagRes = esp32UsbSnap.lastResult
            val summaryText = buildString {
                append("Estado: ${diagRes.outcome.name}")
                if (diagRes.detail.isNotBlank()) {
                    append("\n${diagRes.detail}")
                }
                if (diagRes.pingRttMs != null || diagRes.statusRttMs != null) {
                    append("\nRTT: PING=${diagRes.pingRttMs ?: "-"} ms | STATUS=${diagRes.statusRttMs ?: "-"} ms | Total=${diagRes.totalElapsedMs} ms | DTR/RTS off=${diagRes.dtrRtsDeasserted}")
                }
                diagRes.status?.let { st ->
                    append("\nFirmware=${st.firmwareVersion} | mounted=${if (st.isMounted) 1 else 0} | mod=0x%02X | keys=${st.pressedKeyCount} | btns=0x%02X".format(st.modifierMask, st.mouseButtonsMask))
                }
            }
            Text(
                text = summaryText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = viewModel::requestUsbEsp32Ch343Permission,
                    enabled = !esp32Running && esp32UsbSnap.usbHostSupported,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = if (esp32Device != null && !esp32Device.hasPermission) "Pedir permiso" else "Detectar CH343",
                        fontSize = 13.sp
                    )
                }

                if (!esp32Running) {
                    Button(
                        onClick = viewModel::runUsbEsp32Ch343Diagnostic,
                        enabled = esp32Device != null && esp32Device.hasPermission,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "PING / STATUS",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = viewModel::cancelUsbEsp32Ch343Diagnostic,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = "Cancelar",
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}
