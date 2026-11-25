package com.androidremote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.androidremote.R
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

enum class PairingDialogStep {
    ENTER_CODE,
    VERIFYING,
    WAITING_WINDOWS_APPROVAL,
    ERROR
}

data class PairingDialogState(
    val host: String,
    val port: Int,
    val pcName: String,
    val digits: String = "",
    val step: PairingDialogStep = PairingDialogStep.ENTER_CODE,
    val errorMessage: String? = null,
    val attemptsUsedOnAndroid: Int = 0
)

/**
 * Accessible 3-digit numeric pairing dialog (Phase C.2).
 * - Preserves leading zeros (e.g. 007, 073).
 * - Automatically submits as soon as the 3rd digit is tapped.
 * - Large high-contrast numeric keypad, Backspace and Cancel buttons.
 */
@Composable
fun ThreeDigitPairingDialog(
    state: PairingDialogState,
    onDigitTap: (Char) -> Unit,
    onBackspace: () -> Unit,
    onCancel: () -> Unit
) {
    val busy = state.step == PairingDialogStep.VERIFYING ||
        state.step == PairingDialogStep.WAITING_WINDOWS_APPROVAL

    Dialog(
        onDismissRequest = { if (!busy) onCancel() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = false)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.pair_dialog_title),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(R.string.pair_dialog_subtitle, state.pcName),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // 3 large numeric digit slots (supports leading zeros)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                ) {
                    for (i in 0 until 3) {
                        val ch = state.digits.getOrNull(i)?.toString() ?: ""
                        val isFilled = ch.isNotEmpty()
                        Surface(
                            modifier = Modifier.size(width = 74.dp, height = 74.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                width = 2.dp,
                                color = if (isFilled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (isFilled) ch else "•",
                                    fontSize = 32.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isFilled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                )
                            }
                        }
                    }
                }

                // Status / Progress / Error message
                when (state.step) {
                    PairingDialogStep.VERIFYING -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            Text(
                                text = stringResource(R.string.pair_status_verifying),
                                fontSize = 14.sp,
                                color = AndroidRemoteThemeTokens.colors.statusWarning,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    PairingDialogStep.WAITING_WINDOWS_APPROVAL -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            Text(
                                text = stringResource(R.string.pair_status_waiting_windows),
                                fontSize = 14.sp,
                                color = AndroidRemoteThemeTokens.colors.statusConnected,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    PairingDialogStep.ERROR -> {
                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage,
                                fontSize = 14.sp,
                                color = AndroidRemoteThemeTokens.colors.statusError,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    PairingDialogStep.ENTER_CODE -> {
                        if (!state.errorMessage.isNullOrBlank()) {
                            Text(
                                text = state.errorMessage,
                                fontSize = 13.sp,
                                color = AndroidRemoteThemeTokens.colors.statusError,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                // Accessible numeric keypad (1-9, Backspace, 0, Clear/Cancel)
                val keypadRows = listOf(
                    listOf('1', '2', '3'),
                    listOf('4', '5', '6'),
                    listOf('7', '8', '9')
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    keypadRows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            row.forEach { digit ->
                                Button(
                                    onClick = { onDigitTap(digit) },
                                    enabled = !busy && state.digits.length < 3,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(54.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(0.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = MaterialTheme.colorScheme.onSurface
                                    )
                                ) {
                                    Text(text = digit.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pair_btn_cancel),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Button(
                            onClick = { onDigitTap('0') },
                            enabled = !busy && state.digits.length < 3,
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text(text = "0", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onBackspace,
                            enabled = !busy && state.digits.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(text = "⌫", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
