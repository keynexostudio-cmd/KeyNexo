package com.androidremote.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.domain.hid.BluetoothHidDiagnosticsState
import com.androidremote.domain.hid.HidCapabilityStatus
import com.androidremote.domain.hid.HidDiagnosticRow
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Selector exclusivo de tipo de conexión dentro de la pestaña Ajustes -> Conexión (Enmienda Fase D.3.4):
 * - Wi-Fi (por defecto en instalaciones existentes).
 * - Bluetooth HID (teclado y mouse nativos sin receptor Windows).
 * - USB HID (reservado para implementación futura, claramente marcado como no disponible).
 */
@Composable
fun ConnectionTransportSelectorCard(
    selectedChannel: ConnectionChannel,
    onSelectChannel: (ConnectionChannel) -> Unit
) {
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
                text = stringResource(R.string.conn_transport_selector_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.conn_transport_selector_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            TransportOptionRow(
                title = stringResource(R.string.channel_wifi),
                description = stringResource(R.string.conn_transport_wifi_desc),
                selected = selectedChannel == ConnectionChannel.WIFI,
                enabled = true,
                onClick = { onSelectChannel(ConnectionChannel.WIFI) }
            )

            TransportOptionRow(
                title = stringResource(R.string.conn_transport_bluetooth_title),
                description = stringResource(R.string.conn_transport_bluetooth_desc),
                selected = selectedChannel == ConnectionChannel.BLUETOOTH,
                enabled = true,
                onClick = { onSelectChannel(ConnectionChannel.BLUETOOTH) }
            )

            TransportOptionRow(
                title = stringResource(R.string.conn_transport_usb_title),
                description = stringResource(R.string.conn_transport_usb_ready_desc),
                selected = selectedChannel == ConnectionChannel.USB_WINDOWS_RECEIVER,
                enabled = true,
                onClick = { onSelectChannel(ConnectionChannel.USB_WINDOWS_RECEIVER) }
            )

            TransportOptionRow(
                title = "ESP32-S3 — USB HID directo",
                description = "Experimental: USB OTG directo a CH343 -> ESP32-S3 USB HID nativo sin receptor Windows.",
                selected = selectedChannel == ConnectionChannel.USB_ESP32_HID,
                enabled = true,
                onClick = { onSelectChannel(ConnectionChannel.USB_ESP32_HID) }
            )
        }
    }
}

@Composable
private fun TransportOptionRow(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.50f)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RadioButton(
                selected = selected,
                onClick = if (enabled) onClick else null,
                enabled = enabled
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Configuración completa de Bluetooth HID nativo dentro de Ajustes -> Conexión (Fase D.3.4):
 * permisos, descubribilidad temporal, selección explícita de host autorizado, distribución
 * de teclado HID (ES-LATAM / ES-ES / EN-US), diagnóstico de registro, reintento y conexión.
 */
@Composable
fun BluetoothConnectionSettingsSection(
    viewModel: ConnectionViewModel,
    onRequestBluetoothPermissions: ((Boolean) -> Unit) -> Unit = { it(false) },
    onRequestBluetoothDiscoverable: () -> Unit = {}
) {
    val context = LocalContext.current
    val diag by viewModel.bluetoothDiagnostics.collectAsState()
    val savedBtProfile by viewModel.savedBluetoothProfile.collectAsState()
    val hidLayout by viewModel.hidKeyboardLayout.collectAsState()
    val hidFrequency by viewModel.hidReportFrequency.collectAsState()
    val hidSchedulingMode by viewModel.hidSchedulingMode.collectAsState()
    val hidQosMode by viewModel.hidQosMode.collectAsState()
    val effectiveQosMode = diag.qosMode.takeIf { diag.isProfileReady } ?: hidQosMode
    val connectionState by viewModel.connectionState.collectAsState()
    var showDiagnostics by remember { mutableStateOf(false) }

    val isBtConnected = connectionState is ConnectionState.Connected &&
        (connectionState as ConnectionState.Connected).channel == ConnectionChannel.BLUETOOTH
    val isBtConnecting = connectionState is ConnectionState.Connecting &&
        (connectionState as ConnectionState.Connecting).channel == ConnectionChannel.BLUETOOTH

    // 1. Perfil Bluetooth guardado e independiente del perfil Wi-Fi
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
                text = stringResource(R.string.bt_section_hosts_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.bt_section_hosts_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Acciones de permisos, visibilidad temporal, reintento y actualización
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onRequestBluetoothPermissions { granted ->
                            viewModel.refreshBluetoothDiagnostics()
                            if (granted) {
                                viewModel.prepareBluetoothHidProfile()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.bt_btn_permissions_init), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onRequestBluetoothDiscoverable,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.bt_btn_discoverable), fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = viewModel::refreshBluetoothDiagnostics,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.bt_btn_refresh_hosts), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = viewModel::prepareBluetoothHidProfile,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.bt_btn_retry_registration), fontSize = 12.sp)
                }
            }

            if (diag.bondedHosts.isEmpty()) {
                Text(
                    text = stringResource(R.string.bt_no_bonded_hosts),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (host in diag.bondedHosts) {
                        Surface(
                            onClick = { viewModel.selectAndAuthorizeBluetoothHost(host) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (host.isAuthorized) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.2.dp,
                                if (host.isAuthorized) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = host.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = BluetoothHidDiagnosticsState.maskAddress(host.address),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        if (host.isAuthorized) R.string.bt_host_authorized else R.string.bt_host_select
                                    ),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (host.isAuthorized) AndroidRemoteThemeTokens.colors.statusConnected
                                    else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            if (savedBtProfile != null) {
                OutlinedButton(
                    onClick = viewModel::revokeAuthorizedBluetoothHost,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = AndroidRemoteThemeTokens.colors.statusError
                    )
                ) {
                    Text(stringResource(R.string.bt_btn_revoke_host), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // 2. Distribución de teclado de Windows para modo Bluetooth HID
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
                text = stringResource(R.string.bt_layout_title),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.bt_layout_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_layout_es_latam),
                selected = hidLayout == HidKeyboardLayout.ES_LATAM,
                onClick = { viewModel.updateHidKeyboardLayout(HidKeyboardLayout.ES_LATAM) }
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_layout_es_es),
                selected = hidLayout == HidKeyboardLayout.ES_ES,
                onClick = { viewModel.updateHidKeyboardLayout(HidKeyboardLayout.ES_ES) }
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_layout_en_us),
                selected = hidLayout == HidKeyboardLayout.EN_US,
                onClick = { viewModel.updateHidKeyboardLayout(HidKeyboardLayout.EN_US) }
            )
        }
    }

    // 2.5 Modo experimental de transmisión y frecuencia (Bluetooth HID)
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
                text = stringResource(R.string.bt_mode_title),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.bt_mode_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_mode_hybrid),
                selected = hidSchedulingMode == HidSchedulingMode.HYBRID,
                onClick = { viewModel.updateHidSchedulingMode(HidSchedulingMode.HYBRID) }
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_mode_direct),
                selected = hidSchedulingMode == HidSchedulingMode.DIRECT_EVENT_DRIVEN,
                onClick = { viewModel.updateHidSchedulingMode(HidSchedulingMode.DIRECT_EVENT_DRIVEN) }
            )

            val usesFixedPacing = hidSchedulingMode == HidSchedulingMode.HYBRID
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (usesFixedPacing) 1f else 0.45f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.bt_freq_title),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = stringResource(
                        if (usesFixedPacing) R.string.bt_freq_desc else R.string.bt_freq_disabled_in_direct
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (usesFixedPacing) {
                    HidLayoutOptionRow(
                        label = stringResource(R.string.bt_freq_60),
                        selected = hidFrequency == HidReportFrequency.HZ_60,
                        onClick = { viewModel.updateHidReportFrequency(HidReportFrequency.HZ_60) }
                    )
                    HidLayoutOptionRow(
                        label = stringResource(R.string.bt_freq_90),
                        selected = hidFrequency == HidReportFrequency.HZ_90,
                        onClick = { viewModel.updateHidReportFrequency(HidReportFrequency.HZ_90) }
                    )
                    HidLayoutOptionRow(
                        label = stringResource(R.string.bt_freq_120),
                        selected = hidFrequency == HidReportFrequency.HZ_120,
                        onClick = { viewModel.updateHidReportFrequency(HidReportFrequency.HZ_120) }
                    )
                    HidLayoutOptionRow(
                        label = stringResource(R.string.bt_freq_125),
                        selected = hidFrequency == HidReportFrequency.HZ_125,
                        onClick = { viewModel.updateHidReportFrequency(HidReportFrequency.HZ_125) }
                    )
                }
            }

            Text(
                text = stringResource(R.string.bt_qos_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                text = stringResource(R.string.bt_qos_desc),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_qos_default),
                selected = effectiveQosMode == HidQosMode.SYSTEM_DEFAULT,
                onClick = { viewModel.updateHidQosMode(HidQosMode.SYSTEM_DEFAULT) }
            )
            HidLayoutOptionRow(
                label = stringResource(R.string.bt_qos_low_latency),
                selected = effectiveQosMode == HidQosMode.EXPERIMENTAL_LOW_LATENCY,
                onClick = { viewModel.updateHidQosMode(HidQosMode.EXPERIMENTAL_LOW_LATENCY) }
            )
            if (diag.lastQosNote.isNotBlank()) {
                Text(
                    text = diag.lastQosNote,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    // 3. Diagnóstico de registro HID (plegable + copiable)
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
                text = stringResource(R.string.bt_diag_title),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showDiagnostics = !showDiagnostics },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(if (showDiagnostics) R.string.bt_diag_hide else R.string.bt_diag_show),
                        fontSize = 12.sp
                    )
                }
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Bluetooth HID Diagnostics", viewModel.buildBluetoothDiagnosticsSummary()))
                        Toast.makeText(context, context.getString(R.string.bt_diag_copied), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.bt_diag_copy), fontSize = 12.sp)
                }
            }

            OutlinedButton(
                onClick = {
                    viewModel.startNewDiagnosticSession()
                    Toast.makeText(context, context.getString(R.string.bt_diag_session_reset_toast), Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(stringResource(R.string.bt_diag_new_session), fontSize = 12.sp)
            }

            if (showDiagnostics) {
                val rows = listOf(
                    "1. API" to diag.apiSupport,
                    "2. Adapter" to diag.adapterAvailable,
                    "3. Bluetooth" to diag.bluetoothEnabled,
                    "4. Permisos" to diag.runtimePermissions,
                    "5. Proxy HID" to diag.hidProfileProxy,
                    "6. Registro" to diag.hidAppRegistration,
                    "7. Bonding" to diag.hostBonding,
                    "8. Autorizado" to diag.hostAuthorization,
                    "9. Conexión" to diag.hidConnection,
                    "10. Reportes" to diag.reportSubmission
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((label, row) in rows) {
                        HidDiagLine(label = label, row = row)
                    }
                    Text(
                        text = diag.stageCDSnapshot.formatCompact("BT_HID"),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }

    // 4. Botón principal Conectar / Desconectar Bluetooth HID
    if (!isBtConnected && !isBtConnecting) {
        Button(
            onClick = {
                if (diag.runtimePermissions.status != HidCapabilityStatus.OK) {
                    onRequestBluetoothPermissions { granted ->
                        viewModel.refreshBluetoothDiagnostics()
                        if (granted) {
                            viewModel.connectBluetoothHid()
                        }
                    }
                } else {
                    viewModel.connectBluetoothHid()
                }
            },
            enabled = savedBtProfile != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Text(
                text = stringResource(R.string.bt_btn_connect),
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else {
        OutlinedButton(
            onClick = viewModel::disconnectBluetoothHid,
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = AndroidRemoteThemeTokens.colors.statusError
            )
        ) {
            Text(
                text = stringResource(if (isBtConnected) R.string.conn_btn_disconnect else R.string.conn_btn_cancel),
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun HidLayoutOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun HidDiagLine(label: String, row: HidDiagnosticRow) {
    val ext = AndroidRemoteThemeTokens.colors
    val color = when (row.status) {
        HidCapabilityStatus.OK -> ext.statusConnected
        HidCapabilityStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
        HidCapabilityStatus.WARNING -> ext.statusWarning
        HidCapabilityStatus.FAILED, HidCapabilityStatus.UNAVAILABLE -> ext.statusError
        HidCapabilityStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.width(104.dp)
        )
        Text(
            text = row.detail.ifBlank { "-" },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * Tarjeta experimental compartida (Wi-Fi y Bluetooth HID) para ejecutar una prueba reproducible
 * de velocidad constante (3.2 s, ±400 px, 125 Hz, desplazamiento neto 0 px) con inicio y parada
 * explícitos del usuario (Fase D.3.4.9).
 */
@Composable
fun ConstantSpeedDiagnosticCard(viewModel: ConnectionViewModel) {
    val connectionState by viewModel.connectionState.collectAsState()
    val isRunning by viewModel.constantSpeedRunning.collectAsState()
    val lastSummary by viewModel.constantSpeedSummary.collectAsState()
    val isConnected = connectionState is ConnectionState.Connected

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
                text = stringResource(R.string.const_speed_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.const_speed_desc),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { viewModel.startConstantSpeedMotionTest() },
                    enabled = isConnected && !isRunning,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.const_speed_btn_start), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { viewModel.stopConstantSpeedMotionTest() },
                    enabled = isRunning,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.const_speed_btn_stop), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (lastSummary.isNotBlank()) {
                Text(
                    text = lastSummary,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
