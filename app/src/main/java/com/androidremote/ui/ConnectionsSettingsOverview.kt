package com.androidremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Internal navigation destinations inside Settings -> Connections (Phase D.5.3.5).
 * Opening a CONFIGURE_* destination NEVER changes the active transport.
 */
enum class ConnectionSettingsDestination(val prefValue: String, val channel: ConnectionChannel?) {
    OVERVIEW("OVERVIEW", null),
    CONFIGURE_ESP32_USB("CONFIGURE_ESP32_USB", ConnectionChannel.USB_ESP32_HID),
    CONFIGURE_WIFI("CONFIGURE_WIFI", ConnectionChannel.WIFI),
    CONFIGURE_USB_TETHERING("CONFIGURE_USB_TETHERING", ConnectionChannel.USB_WINDOWS_RECEIVER),
    CONFIGURE_BLUETOOTH("CONFIGURE_BLUETOOTH", ConnectionChannel.BLUETOOTH);

    companion object {
        fun fromPrefValue(raw: String?): ConnectionSettingsDestination =
            entries.firstOrNull { it.prefValue.equals(raw?.trim(), ignoreCase = true) } ?: OVERVIEW

        fun forChannel(channel: ConnectionChannel): ConnectionSettingsDestination = when (channel) {
            ConnectionChannel.USB_ESP32_HID -> CONFIGURE_ESP32_USB
            ConnectionChannel.WIFI -> CONFIGURE_WIFI
            ConnectionChannel.USB_WINDOWS_RECEIVER -> CONFIGURE_USB_TETHERING
            ConnectionChannel.BLUETOOTH -> CONFIGURE_BLUETOOTH
            ConnectionChannel.USB_ROOT_HID -> OVERVIEW
        }
    }
}

enum class TransportDisplayStatus {
    CONNECTED,
    CONNECTING,
    ACTIVE_DISCONNECTED,
    AVAILABLE
}

/**
 * Pure helper computing the exact, non-invented display status for each connection method
 * based strictly on the real active channel and live [ConnectionState].
 */
object ConnectionOverviewStatusResolver {
    val orderedMethods: List<ConnectionChannel> = listOf(
        ConnectionChannel.USB_ESP32_HID,
        ConnectionChannel.WIFI,
        ConnectionChannel.USB_WINDOWS_RECEIVER,
        ConnectionChannel.BLUETOOTH
    )

    fun resolveStatus(
        method: ConnectionChannel,
        activeChannel: ConnectionChannel,
        connectionState: ConnectionState
    ): TransportDisplayStatus {
        if (connectionState is ConnectionState.Connected && connectionState.channel == method) {
            return TransportDisplayStatus.CONNECTED
        }
        if (connectionState is ConnectionState.Connecting && connectionState.channel == method) {
            return TransportDisplayStatus.CONNECTING
        }
        return if (activeChannel == method) {
            TransportDisplayStatus.ACTIVE_DISCONNECTED
        } else {
            TransportDisplayStatus.AVAILABLE
        }
    }
}

/**
 * Clean, one-hand-friendly landing screen for Settings -> Connections (Phase D.5.3.5).
 * Displays all 4 connection methods with independent Configure and Activate actions.
 * Configure NEVER changes the active transport.
 */
@Composable
fun ConnectionsOverviewScreen(
    activeChannel: ConnectionChannel,
    connectionState: ConnectionState,
    onConfigureMethod: (ConnectionSettingsDestination) -> Unit,
    onActivateMethod: (ConnectionChannel) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.connections_overview_title),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = stringResource(R.string.connections_overview_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        ConnectionOverviewStatusResolver.orderedMethods.forEach { method ->
            val status = ConnectionOverviewStatusResolver.resolveStatus(
                method = method,
                activeChannel = activeChannel,
                connectionState = connectionState
            )
            ConnectionMethodOverviewCard(
                method = method,
                isActive = activeChannel == method,
                status = status,
                onConfigure = {
                    onConfigureMethod(ConnectionSettingsDestination.forChannel(method))
                },
                onActivate = {
                    onActivateMethod(method)
                }
            )
        }
    }
}

@Composable
private fun ConnectionMethodOverviewCard(
    method: ConnectionChannel,
    isActive: Boolean,
    status: TransportDisplayStatus,
    onConfigure: () -> Unit,
    onActivate: () -> Unit
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val (iconGlyph, titleRes, descRes) = when (method) {
        ConnectionChannel.USB_ESP32_HID -> Triple("USB", R.string.channel_usb_esp32_hid, R.string.connections_esp32_short_desc)
        ConnectionChannel.WIFI -> Triple("Wi-Fi", R.string.channel_wifi, R.string.connections_wifi_short_desc)
        ConnectionChannel.USB_WINDOWS_RECEIVER -> Triple("Teth", R.string.channel_usb_windows_receiver, R.string.connections_usb_tether_short_desc)
        ConnectionChannel.BLUETOOTH -> Triple("BT", R.string.channel_bluetooth, R.string.connections_bt_short_desc)
        ConnectionChannel.USB_ROOT_HID -> Triple("HID", R.string.channel_usb_root_hid, R.string.connections_usb_tether_short_desc)
    }

    val (statusText, statusColor) = when (status) {
        TransportDisplayStatus.CONNECTED -> stringResource(R.string.connections_state_connected) to extColors.statusConnected
        TransportDisplayStatus.CONNECTING -> stringResource(R.string.connections_state_connecting) to extColors.statusWarning
        TransportDisplayStatus.ACTIVE_DISCONNECTED -> stringResource(R.string.connections_state_active_idle) to MaterialTheme.colorScheme.primary
        TransportDisplayStatus.AVAILABLE -> stringResource(R.string.connections_state_available) to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (isActive) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = iconGlyph,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isActive) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(titleRes),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(descRes),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = statusText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onConfigure,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.connections_btn_configure),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (isActive) {
                    Button(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 46.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.connections_badge_active),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    Button(
                        onClick = onActivate,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 46.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.connections_btn_activate),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ConnectionDetailBackBar(
    title: String,
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedButton(
            onClick = onBack,
            modifier = Modifier.defaultMinSize(minHeight = 46.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                text = "← ${stringResource(R.string.connections_back_to_list)}",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f)
        )
    }
}
