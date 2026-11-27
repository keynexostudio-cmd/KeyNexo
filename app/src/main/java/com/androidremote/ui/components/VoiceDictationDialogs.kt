package com.androidremote.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.voice.DictationInsertionStatus
import com.androidremote.domain.voice.VoiceDictationError
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationUiState
import com.androidremote.domain.voice.VoiceRecognitionCapability
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Accessible overlay host for Phase D.4.6 voice dictation.
 * Always renders as a modal dialog overlay so trackpad and keyboard geometry never change.
 */
@Composable
fun VoiceDictationOverlayHost(
    state: VoiceDictationUiState,
    isConnected: Boolean,
    activeChannel: ConnectionChannel,
    onStopListening: () -> Unit,
    onCancel: () -> Unit,
    onAllowNetworkAndStart: () -> Unit,
    onEditDraft: (String) -> Unit,
    onRetry: () -> Unit,
    onSendToWindows: () -> Unit,
    onRemoveUnsupportedBluetoothChars: () -> Unit
) {
    when (state.phase) {
        VoiceDictationPhase.IDLE -> return

        VoiceDictationPhase.NEEDS_NETWORK_CONSENT -> {
            AlertDialog(
                onDismissRequest = onCancel,
                title = {
                    Text(
                        text = stringResource(R.string.voice_network_consent_title),
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.voice_network_consent_body),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = onAllowNetworkAndStart,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.voice_network_consent_allow))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onCancel,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.voice_btn_cancel))
                    }
                }
            )
        }

        VoiceDictationPhase.LISTENING,
        VoiceDictationPhase.STREAMING,
        VoiceDictationPhase.PROCESSING -> {
            val isListening = state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.STREAMING
            val capabilityLabel = when (state.capability) {
                VoiceRecognitionCapability.ON_DEVICE -> stringResource(R.string.voice_cap_on_device)
                VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING -> stringResource(R.string.voice_cap_on_device_lang_missing)
                VoiceRecognitionCapability.NETWORK_OR_SYSTEM -> stringResource(R.string.voice_cap_network_system)
                VoiceRecognitionCapability.UNAVAILABLE -> stringResource(R.string.voice_cap_unavailable)
            }
            AlertDialog(
                onDismissRequest = onCancel,
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(
                                if (isListening) R.string.voice_status_listening else R.string.voice_status_processing
                            ),
                            fontWeight = FontWeight.Bold,
                            color = if (isListening) {
                                AndroidRemoteThemeTokens.colors.statusError
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        )
                        Text(
                            text = capabilityLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = if (state.partialTranscript.isNotBlank()) {
                                state.partialTranscript
                            } else {
                                stringResource(
                                    if (isListening) R.string.voice_hint_speak_now else R.string.voice_hint_finishing
                                )
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.voice_preview_not_sent_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    if (isListening) {
                        Button(
                            onClick = onStopListening,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AndroidRemoteThemeTokens.colors.statusError
                            )
                        ) {
                            Text(stringResource(R.string.voice_btn_stop))
                        }
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.voice_btn_cancel))
                    }
                }
            )
        }

        VoiceDictationPhase.PAUSED -> return

        VoiceDictationPhase.REVIEW,
        VoiceDictationPhase.INSERTING,
        VoiceDictationPhase.ERROR -> {
            val isInserting = state.phase == VoiceDictationPhase.INSERTING
            val canSend = !isInserting &&
                isConnected &&
                state.draftTranscript.trim().isNotEmpty() &&
                state.draftTranscript.length <= VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH

            val errorText = state.error?.let { err ->
                val base = voiceErrorMessage(err)
                val detailTag = state.lastErrorDetail?.diagnosticTag
                if (detailTag != null) "$base ($detailTag)" else base
            }

            AlertDialog(
                onDismissRequest = { if (!isInserting) onCancel() },
                title = {
                    Text(
                        text = stringResource(
                            if (state.phase == VoiceDictationPhase.ERROR && state.draftTranscript.isBlank()) {
                                R.string.voice_title_error
                            } else {
                                R.string.voice_title_review
                            }
                        ),
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (errorText != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = AndroidRemoteThemeTokens.colors.statusError.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = errorText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AndroidRemoteThemeTokens.colors.statusError,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (state.insertionStatus == DictationInsertionStatus.PARTIALLY_TRANSMITTED) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = AndroidRemoteThemeTokens.colors.statusWarning.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.voice_partial_insert_warning,
                                        state.transmittedChars,
                                        state.totalCharsToTransmit
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AndroidRemoteThemeTokens.colors.statusWarning,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (state.phase != VoiceDictationPhase.ERROR || state.draftTranscript.isNotBlank()) {
                            OutlinedTextField(
                                value = state.draftTranscript,
                                onValueChange = onEditDraft,
                                enabled = !isInserting,
                                minLines = 3,
                                maxLines = 6,
                                label = { Text(stringResource(R.string.voice_review_field_label)) },
                                supportingText = {
                                    Text("${state.draftTranscript.length}/${VoiceDictationUiState.MAX_TRANSCRIPT_LENGTH}")
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (activeChannel == ConnectionChannel.BLUETOOTH && state.unsupportedBluetoothChars.isNotEmpty()) {
                            val charsPreview = state.unsupportedBluetoothChars.joinToString(" ")
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = AndroidRemoteThemeTokens.colors.statusWarning.copy(alpha = 0.14f)
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.voice_bt_unsupported_warning, charsPreview),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    OutlinedButton(
                                        onClick = onRemoveUnsupportedBluetoothChars,
                                        enabled = !isInserting,
                                        modifier = Modifier.defaultMinSize(minHeight = 42.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.voice_bt_remove_unsupported),
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }

                        if (!isConnected && state.draftTranscript.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.voice_err_disconnected),
                                style = MaterialTheme.typography.bodySmall,
                                color = AndroidRemoteThemeTokens.colors.statusWarning
                            )
                        }

                        if (isInserting) {
                            Text(
                                text = stringResource(
                                    R.string.voice_status_inserting,
                                    state.transmittedChars,
                                    state.totalCharsToTransmit
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onRetry,
                            enabled = !isInserting,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(stringResource(R.string.voice_btn_retry))
                        }
                        Button(
                            onClick = onSendToWindows,
                            enabled = canSend,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(stringResource(R.string.voice_btn_send))
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onCancel,
                        enabled = !isInserting,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(stringResource(R.string.voice_btn_cancel))
                    }
                }
            )
        }
    }
}

@Composable
private fun voiceErrorMessage(error: VoiceDictationError): String = when (error) {
    VoiceDictationError.PERMISSION_DENIED -> stringResource(R.string.voice_err_permission)
    VoiceDictationError.UNAVAILABLE -> stringResource(R.string.voice_err_unavailable)
    VoiceDictationError.LANGUAGE_NOT_SUPPORTED -> stringResource(R.string.voice_err_lang_not_supported)
    VoiceDictationError.LANGUAGE_UNAVAILABLE -> stringResource(R.string.voice_err_lang_unavailable)
    VoiceDictationError.RECOGNIZER_BUSY -> stringResource(R.string.voice_err_busy)
    VoiceDictationError.SERVER_DISCONNECTED -> stringResource(R.string.voice_err_server_disconnected)
    VoiceDictationError.NO_SPEECH -> stringResource(R.string.voice_err_no_speech)
    VoiceDictationError.AUDIO_ERROR -> stringResource(R.string.voice_err_audio)
    VoiceDictationError.NETWORK_ERROR -> stringResource(R.string.voice_err_network)
    VoiceDictationError.CLIENT_ERROR -> stringResource(R.string.voice_err_client)
    VoiceDictationError.SERVICE_ERROR -> stringResource(R.string.voice_err_service)
    VoiceDictationError.DISCONNECTED -> stringResource(R.string.voice_err_disconnected)
    VoiceDictationError.EMPTY_TRANSCRIPT -> stringResource(R.string.voice_err_empty)
    VoiceDictationError.TRANSCRIPT_TOO_LONG -> stringResource(R.string.voice_err_too_long)
    VoiceDictationError.PARTIAL_INSERTION_FAILED -> stringResource(R.string.voice_err_partial_failed)
}
