package com.androidremote.ui

import androidx.compose.foundation.BorderStroke
import com.androidremote.domain.keyboard.PredictionLanguage
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.keyboard.SpacebarCaretSensitivity
import com.androidremote.domain.keyboard.TouchCorrectionStrength
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.VoiceRecognitionCapability
import com.androidremote.domain.model.AppAccentTheme
import com.androidremote.domain.model.AppAppearanceMode
import com.androidremote.domain.model.AppLanguage
import com.androidremote.domain.model.BackspaceRepeatConfig
import com.androidremote.domain.model.FunctionKeysConfig
import com.androidremote.domain.model.DragReleaseMethod
import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.HapticDiagTestMode
import com.androidremote.domain.model.HapticEngine
import com.androidremote.domain.model.HapticIntensity
import com.androidremote.domain.model.HapticScope
import com.androidremote.domain.model.KeyboardHapticTriggerMode
import com.androidremote.domain.model.KeyboardSize
import com.androidremote.domain.model.NavigationButtonsPosition
import com.androidremote.domain.model.PointerInertiaConfig
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.domain.model.SettingsTabId
import com.androidremote.domain.model.SpecialKeysPosition
import com.androidremote.domain.model.ToolbarPosition
import com.androidremote.domain.model.VoiceMicrophonePosition
import com.androidremote.ui.components.HapticFeedbackHelper
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import com.androidremote.ui.theme.accentPreviewColor
import com.androidremote.ui.theme.appearanceSwatchColor
import com.androidremote.ui.theme.resolveRemoteTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.roundToInt

/**
 * ScrollState persistente e independiente por pestaña de Ajustes (Etapa C5.2-C20):
 * - Restaura la posición vertical guardada una sola vez en cuanto el layout conoce su altura real.
 * - Acota al rango válido (0..maxValue) y guarda solo al detenerse el scroll o al desmontar.
 */
@Composable
fun rememberPersistentSettingsScrollState(
    tab: SettingsTabId,
    viewModel: ConnectionViewModel
): ScrollState {
    val savedTarget = remember(tab) { viewModel.getSavedSettingsScroll(tab) }
    val scrollState = rememberScrollState(initial = 0)
    var restored by remember(tab) { mutableStateOf(false) }

    LaunchedEffect(tab, savedTarget) {
        if (!restored && savedTarget > 0) {
            withTimeoutOrNull(250L) {
                snapshotFlow { scrollState.maxValue }.first { it > 0 }
            }
            if (scrollState.maxValue > 0) {
                val clamped = savedTarget.coerceIn(0, scrollState.maxValue)
                if (scrollState.value != clamped) {
                    scrollState.scrollTo(clamped)
                }
            }
        }
        restored = true
    }

    LaunchedEffect(tab, scrollState) {
        snapshotFlow { scrollState.isScrollInProgress to scrollState.value }
            .collect { (inProgress, value) ->
                if (restored && !inProgress) {
                    viewModel.saveSettingsScroll(tab, value)
                }
            }
    }

    DisposableEffect(tab, scrollState) {
        onDispose {
            if (restored) {
                viewModel.saveSettingsScroll(tab, scrollState.value)
            }
        }
    }

    return scrollState
}

/**
 * Sección de ajustes de Mouse y Trackpad (sensibilidad, aceleración, suavizado,
 * retención, liberación de arrastre, scroll, clics e inercia).
 * Todos los cambios se aplican y persisten al instante sin recrear la conexión.
 */
@Composable
fun MouseTrackpadSettingsSection(
    viewModel: ConnectionViewModel,
    modifier: Modifier = Modifier
) {
    val config by viewModel.pointerConfig.collectAsState()
    val selectedChannel by viewModel.selectedChannel.collectAsState()
    val inertia = config.inertia
    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.MOUSE, viewModel)
    val isBluetooth = selectedChannel == ConnectionChannel.BLUETOOTH

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Indicador claro del perfil de calibración independiente activo (Fase D.3.4.2)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(
                        if (isBluetooth) R.string.mouse_calibration_active_bt else R.string.mouse_calibration_active_wifi
                    ),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.mouse_calibration_independent_desc),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.mouse_group_movement)) {
            SettingSlider(
                label = stringResource(R.string.mouse_sensitivity_label),
                description = stringResource(R.string.mouse_sensitivity_desc),
                value = config.sensitivity,
                range = PointerMovementConfig.SENSITIVITY_RANGE,
                valueText = String.format(Locale.US, "%.2f", config.sensitivity),
                onValueChange = viewModel::updateSensitivity
            )
            SettingSlider(
                label = stringResource(R.string.mouse_acceleration_label),
                description = stringResource(R.string.mouse_acceleration_desc),
                value = config.accelerationFactor,
                range = PointerMovementConfig.ACCELERATION_RANGE,
                valueText = String.format(Locale.US, "%.2f", config.accelerationFactor),
                onValueChange = viewModel::updateAcceleration
            )
            SettingSlider(
                label = stringResource(R.string.mouse_smoothing_label),
                description = stringResource(R.string.mouse_smoothing_desc),
                value = config.smoothingFactor,
                range = PointerMovementConfig.SMOOTHING_RANGE,
                valueText = String.format(Locale.US, "%d %%", (config.smoothingFactor * 100f).roundToInt()),
                onValueChange = viewModel::updateSmoothing
            )
            SettingSlider(
                label = stringResource(R.string.mouse_hold_duration_label),
                description = stringResource(R.string.mouse_hold_duration_desc),
                value = config.buttonLockHoldDurationMs.toFloat(),
                range = PointerMovementConfig.BUTTON_LOCK_HOLD_DURATION_MS_RANGE,
                valueText = String.format(Locale.US, "%.1f s", config.buttonLockHoldDurationMs / 1000f),
                onValueChange = { raw ->
                    val roundedMs = ((raw / 100f).roundToInt() * 100).toLong()
                    viewModel.updateButtonLockHoldDurationMs(roundedMs)
                }
            )
            DragReleaseMethodSelector(
                selectedMethod = config.dragReleaseMethod,
                onSelectMethod = viewModel::updateDragReleaseMethod
            )
            if (config.dragReleaseMethod == DragReleaseMethod.DOUBLE_TAP) {
                SettingSlider(
                    label = stringResource(R.string.mouse_double_tap_interval_label),
                    description = stringResource(R.string.mouse_double_tap_interval_desc),
                    value = config.doubleTapReleaseIntervalMs.toFloat(),
                    range = PointerMovementConfig.DOUBLE_TAP_RELEASE_INTERVAL_MS_RANGE,
                    valueText = "${config.doubleTapReleaseIntervalMs} ms",
                    onValueChange = { raw ->
                        val roundedMs = ((raw / 50f).roundToInt() * 50).toLong()
                        viewModel.updateDoubleTapReleaseIntervalMs(roundedMs)
                    }
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.mouse_group_scroll)) {
            SettingSlider(
                label = stringResource(R.string.mouse_scroll_speed_label),
                description = stringResource(R.string.mouse_scroll_speed_desc),
                value = config.scrollSpeed,
                range = PointerMovementConfig.SCROLL_SPEED_RANGE,
                valueText = String.format(Locale.US, "%d%%", (config.scrollSpeed * 100f).roundToInt()),
                onValueChange = { raw ->
                    // Incrementos de 5% (0.05f) dentro de 0.10f..1.50f (Etapa C5.2-C22: +50% en velocidad máxima)
                    val roundedSteps = (raw * 20f).roundToInt().coerceIn(2, 30)
                    viewModel.updateScrollSpeed(roundedSteps / 20f)
                }
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.mouse_nav_buttons_pos_label),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                DragActivationRadioRow(
                    title = stringResource(R.string.mouse_nav_buttons_pos_top),
                    description = stringResource(R.string.mouse_nav_buttons_pos_top_desc),
                    selected = config.navigationButtonsPosition == NavigationButtonsPosition.TOP,
                    onSelect = { viewModel.updateNavigationButtonsPosition(NavigationButtonsPosition.TOP) }
                )
                DragActivationRadioRow(
                    title = stringResource(R.string.mouse_nav_buttons_pos_bottom),
                    description = stringResource(R.string.mouse_nav_buttons_pos_bottom_desc),
                    selected = config.navigationButtonsPosition == NavigationButtonsPosition.BOTTOM,
                    onSelect = { viewModel.updateNavigationButtonsPosition(NavigationButtonsPosition.BOTTOM) }
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.mouse_group_clicks)) {
            SettingToggleRow(
                label = stringResource(R.string.mouse_left_handed_mode_label),
                description = stringResource(R.string.mouse_left_handed_mode_desc),
                checked = config.leftHandedMode,
                onCheckedChange = viewModel::updateLeftHandedMode
            )
            SettingToggleRow(
                label = stringResource(R.string.mouse_tap_to_click_label),
                description = stringResource(R.string.mouse_tap_to_click_desc),
                checked = config.tapToClickEnabled,
                onCheckedChange = viewModel::updateTapToClickEnabled
            )
            SettingToggleRow(
                label = stringResource(R.string.mouse_tap_releases_label),
                description = stringResource(R.string.mouse_tap_releases_desc),
                checked = config.trackpadTapReleasesButtonsEnabled,
                onCheckedChange = viewModel::updateTrackpadTapReleasesButtonsEnabled
            )
        }

        SettingsGroupCard(title = stringResource(R.string.mouse_group_drag_activation)) {
            DragActivationRadioRow(
                title = stringResource(R.string.mouse_drag_mode_single_hold_label),
                description = stringResource(R.string.mouse_drag_mode_single_hold_desc),
                selected = config.dragActivationMode == PersistentDragActivationMode.SINGLE_TOUCH_HOLD,
                onSelect = { viewModel.updateDragActivationMode(PersistentDragActivationMode.SINGLE_TOUCH_HOLD) }
            )
            DragActivationRadioRow(
                title = stringResource(R.string.mouse_drag_mode_double_tap_label),
                description = stringResource(R.string.mouse_drag_mode_double_tap_desc),
                selected = config.dragActivationMode == PersistentDragActivationMode.DOUBLE_TAP_HOLD,
                onSelect = { viewModel.updateDragActivationMode(PersistentDragActivationMode.DOUBLE_TAP_HOLD) }
            )

            if (config.dragActivationMode == PersistentDragActivationMode.SINGLE_TOUCH_HOLD) {
                SettingSlider(
                    label = stringResource(R.string.mouse_single_hold_activation_label),
                    description = stringResource(R.string.mouse_single_hold_activation_desc),
                    value = config.singleTouchHoldActivationMs.toFloat(),
                    range = PointerMovementConfig.SINGLE_TOUCH_HOLD_ACTIVATION_MS_RANGE,
                    valueText = "${config.singleTouchHoldActivationMs} ms",
                    onValueChange = { raw ->
                        val roundedMs = ((raw / 10f).roundToInt() * 10).toLong()
                        viewModel.updateSingleTouchHoldActivationMs(roundedMs)
                    }
                )
            } else {
                SettingSlider(
                    label = stringResource(R.string.mouse_double_tap_protection_label),
                    description = stringResource(R.string.mouse_double_tap_protection_desc),
                    value = config.doubleTapProtectionIntervalMs.toFloat(),
                    range = PointerMovementConfig.DOUBLE_TAP_PROTECTION_INTERVAL_MS_RANGE,
                    valueText = "${config.doubleTapProtectionIntervalMs} ms",
                    onValueChange = { raw ->
                        val roundedMs = ((raw / 10f).roundToInt() * 10).toLong()
                        viewModel.updateDoubleTapProtectionIntervalMs(roundedMs)
                    }
                )
            }

            val isDefaultTimings = config.doubleTapProtectionIntervalMs == PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS &&
                config.singleTouchHoldActivationMs == PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS
            OutlinedButton(
                onClick = viewModel::restoreDefaultDragActivationTimings,
                enabled = !isDefaultTimings,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.mouse_drag_timing_restore),
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.mouse_group_inertia)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 72.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(if (inertia.isEnabled) R.string.mouse_inertia_enabled else R.string.mouse_inertia_disabled),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (inertia.isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.mouse_inertia_desc),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = inertia.isEnabled,
                    onCheckedChange = viewModel::updateInertiaEnabled,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }

            val inertiaAlpha = if (inertia.isEnabled) 1f else 0.35f
            Column(
                modifier = Modifier.alpha(inertiaAlpha),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SettingSlider(
                    label = stringResource(R.string.mouse_inertia_intensity_label),
                    description = stringResource(R.string.mouse_inertia_intensity_desc),
                    value = inertia.impulseIntensity,
                    range = PointerInertiaConfig.IMPULSE_INTENSITY_RANGE,
                    valueText = String.format(Locale.US, "%.2f", inertia.impulseIntensity),
                    enabled = inertia.isEnabled,
                    onValueChange = viewModel::updateInertiaIntensity
                )
                SettingSlider(
                    label = stringResource(R.string.mouse_inertia_duration_label),
                    description = stringResource(R.string.mouse_inertia_duration_desc),
                    value = inertia.durationMs.toFloat(),
                    range = PointerInertiaConfig.DURATION_MS_RANGE,
                    valueText = "${inertia.durationMs} ms",
                    enabled = inertia.isEnabled,
                    onValueChange = { raw ->
                        val rounded = ((raw / 50f).roundToInt() * 50).toLong()
                        viewModel.updateInertiaDurationMs(rounded)
                    }
                )
                SettingSlider(
                    label = stringResource(R.string.mouse_inertia_decel_label),
                    description = stringResource(R.string.mouse_inertia_decel_desc),
                    value = inertia.decelerationRate,
                    range = PointerInertiaConfig.DECELERATION_RANGE,
                    valueText = String.format(Locale.US, "%.2f", inertia.decelerationRate),
                    enabled = inertia.isEnabled,
                    onValueChange = viewModel::updateInertiaDeceleration
                )
            }
        }

        Button(
            onClick = viewModel::resetPointerSettingsToDefault,
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = AndroidRemoteThemeTokens.colors.statusWarning
            )
        ) {
            Text(
                text = stringResource(
                    if (isBluetooth) R.string.mouse_btn_reset_bt else R.string.mouse_btn_reset_wifi
                ),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Sección dedicada de ajustes del teclado (posición de teclas especiales y futuras opciones).
 */
@Composable
fun KeyboardSettingsSection(
    viewModel: ConnectionViewModel,
    modifier: Modifier = Modifier
) {
    val specialKeysPosition by viewModel.specialKeysPosition.collectAsState()
    val toolbarPosition by viewModel.toolbarPosition.collectAsState()
    val voiceMicPosition by viewModel.voiceMicrophonePosition.collectAsState()
    val keyboardSize by viewModel.keyboardSize.collectAsState()
    val hapticConfig by viewModel.hapticConfig.collectAsState()
    val hapticDiagTestMode by viewModel.hapticDiagTestMode.collectAsState()
    val backspaceRepeatConfig by viewModel.backspaceRepeatConfig.collectAsState()
    val functionKeysConfig by viewModel.functionKeysConfig.collectAsState()
    val predictionConfig by viewModel.keyboardPredictionConfig.collectAsState()
    val adaptiveTouchConfig by viewModel.adaptiveTouchConfig.collectAsState()
    val adaptiveTouchSampleCount by viewModel.adaptiveTouchSampleCount.collectAsState()
    val spacebarCaretConfig by viewModel.spacebarCaretConfig.collectAsState()
    val keepModifiersOnAppSwitch by viewModel.keepModifiersOnAppSwitch.collectAsState()
    val voiceDictationState by viewModel.voiceDictationState.collectAsState()
    val personalDictEnabled by viewModel.personalDictionaryEnabled.collectAsState()
    val autoLearningEnabled by viewModel.autoLearningEnabled.collectAsState()
    var newPersonalWordInput by remember { mutableStateOf("") }
    var showClearPersonalDialog by remember { mutableStateOf(false) }
    val isWorkspaceSwapped by viewModel.isWorkspaceSwapped.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.KEYBOARD, viewModel)

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SettingsGroupCard(title = stringResource(R.string.kb_group_keyboard)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.kb_special_pos_label),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.kb_special_pos_desc),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SpecialKeysPosition.entries.forEach { option ->
                        val label = stringResource(option.labelRes())
                        DragReleaseOptionButton(
                            label = if (option == specialKeysPosition) "✓ $label" else label,
                            selected = option == specialKeysPosition,
                            onClick = { viewModel.updateSpecialKeysPosition(option) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.kb_toolbar_pos_label),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(toolbarPosition.descriptionRes()),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ToolbarPosition.entries.forEach { option ->
                        val label = stringResource(option.labelRes())
                        DragReleaseOptionButton(
                            label = if (option == toolbarPosition) "✓ $label" else label,
                            selected = option == toolbarPosition,
                            onClick = { viewModel.updateToolbarPosition(option) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Posición accesible del botón de micrófono de dictado por voz (Fase D.5.3.5)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.mic_pos_section_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.mic_pos_section_desc),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceMicrophonePosition.entries.forEach { option ->
                        val labelRes = when (option) {
                            VoiceMicrophonePosition.BOTTOM_TOOLBAR -> R.string.mic_pos_bottom
                            VoiceMicrophonePosition.TOP_STRIP -> R.string.mic_pos_top
                            VoiceMicrophonePosition.BOTH -> R.string.mic_pos_both
                        }
                        val label = stringResource(labelRes)
                        DragReleaseOptionButton(
                            label = if (option == voiceMicPosition) "✓ $label" else label,
                            selected = option == voiceMicPosition,
                            onClick = { viewModel.updateVoiceMicrophonePosition(option) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.kb_size_label),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.kb_size_desc),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KeyboardSize.entries.forEach { sizeOption ->
                        val isSelected = sizeOption == keyboardSize
                        val label = stringResource(sizeOption.labelRes())
                        Button(
                            onClick = { viewModel.updateKeyboardSize(sizeOption) },
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(13.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        ) {
                            Text(
                                text = if (isSelected) "✓ $label" else label,
                                fontSize = 12.sp,
                                maxLines = 1,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.kb_active_layout_title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.kb_active_layout_desc),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SettingToggleRow(
                label = stringResource(R.string.kb_keep_modifiers_app_switch_label),
                description = stringResource(R.string.kb_keep_modifiers_app_switch_desc),
                checked = keepModifiersOnAppSwitch,
                onCheckedChange = viewModel::updateKeepModifiersOnAppSwitch
            )

            SettingToggleRow(
                label = stringResource(R.string.kb_spacebar_caret_label),
                description = stringResource(R.string.kb_spacebar_caret_desc),
                checked = spacebarCaretConfig.enabled,
                onCheckedChange = viewModel::updateSpacebarCaretEnabled
            )
            if (spacebarCaretConfig.enabled) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_spacebar_caret_sens_label),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SpacebarCaretSensitivity.entries.forEach { preset ->
                            val isSelected = preset == spacebarCaretConfig.sensitivity
                            val label = when (preset) {
                                SpacebarCaretSensitivity.LOW -> stringResource(R.string.kb_spacebar_caret_low)
                                SpacebarCaretSensitivity.MEDIUM -> stringResource(R.string.kb_spacebar_caret_medium)
                                SpacebarCaretSensitivity.HIGH -> stringResource(R.string.kb_spacebar_caret_high)
                            }
                            Button(
                                onClick = { viewModel.updateSpacebarCaretSensitivity(preset) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            ) {
                                Text(
                                    text = if (isSelected) "✓ $label" else label,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        SettingsGroupCard(title = stringResource(R.string.kb_group_backspace)) {
            SettingToggleRow(
                label = stringResource(R.string.kb_backspace_auto_label),
                description = stringResource(R.string.kb_backspace_auto_desc),
                checked = backspaceRepeatConfig.enabled,
                onCheckedChange = viewModel::updateBackspaceRepeatEnabled
            )

            val repeatAlpha = if (backspaceRepeatConfig.enabled) 1f else 0.38f
            Column(
                modifier = Modifier.alpha(repeatAlpha),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingSlider(
                    label = stringResource(R.string.kb_backspace_delay_label),
                    description = stringResource(R.string.kb_backspace_delay_desc),
                    value = backspaceRepeatConfig.initialDelayMs.toFloat(),
                    range = BackspaceRepeatConfig.INITIAL_DELAY_MS_RANGE,
                    valueText = "${backspaceRepeatConfig.initialDelayMs} ms",
                    enabled = backspaceRepeatConfig.enabled,
                    onValueChange = { raw ->
                        val step = BackspaceRepeatConfig.INITIAL_DELAY_STEP_MS.toFloat()
                        val rounded = ((raw / step).roundToInt() * BackspaceRepeatConfig.INITIAL_DELAY_STEP_MS)
                        viewModel.updateBackspaceInitialDelayMs(rounded)
                    }
                )
                SettingSlider(
                    label = stringResource(R.string.kb_backspace_speed_label),
                    description = stringResource(R.string.kb_backspace_speed_desc),
                    value = backspaceRepeatConfig.repeatIntervalMs.toFloat(),
                    range = BackspaceRepeatConfig.REPEAT_INTERVAL_MS_RANGE,
                    valueText = "${backspaceRepeatConfig.repeatIntervalMs} ms",
                    enabled = backspaceRepeatConfig.enabled,
                    onValueChange = { raw ->
                        val step = BackspaceRepeatConfig.REPEAT_INTERVAL_STEP_MS.toFloat()
                        val rounded = ((raw / step).roundToInt() * BackspaceRepeatConfig.REPEAT_INTERVAL_STEP_MS)
                        viewModel.updateBackspaceRepeatIntervalMs(rounded)
                    }
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.kb_group_function_keys)) {
            SettingToggleRow(
                label = stringResource(R.string.kb_fn_long_press_label),
                description = stringResource(R.string.kb_fn_long_press_desc),
                checked = functionKeysConfig.longPressEnabled,
                onCheckedChange = viewModel::updateFunctionKeysLongPressEnabled
            )

            val fnDurationAlpha = if (functionKeysConfig.longPressEnabled) 1f else 0.38f
            Column(
                modifier = Modifier.alpha(fnDurationAlpha),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val secondsFormatted = String.format(
                    java.util.Locale.getDefault(),
                    "%.2f s",
                    functionKeysConfig.activationDurationMs / 1000.0
                )
                SettingSlider(
                    label = stringResource(R.string.kb_fn_duration_label),
                    description = stringResource(R.string.kb_fn_duration_desc),
                    value = functionKeysConfig.activationDurationMs.toFloat(),
                    range = FunctionKeysConfig.ACTIVATION_DURATION_MS_RANGE,
                    valueText = secondsFormatted,
                    enabled = functionKeysConfig.longPressEnabled,
                    onValueChange = { raw ->
                        val step = FunctionKeysConfig.ACTIVATION_DURATION_STEP_MS.toFloat()
                        val rounded = ((raw / step).roundToInt() * FunctionKeysConfig.ACTIVATION_DURATION_STEP_MS)
                        viewModel.updateFunctionKeysActivationDurationMs(rounded)
                    }
                )
                androidx.compose.material3.OutlinedButton(
                    onClick = viewModel::restoreDefaultFunctionKeysActivationDuration,
                    enabled = functionKeysConfig.longPressEnabled &&
                        functionKeysConfig.activationDurationMs != FunctionKeysConfig.DEFAULT_ACTIVATION_DURATION_MS,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = stringResource(R.string.kb_fn_restore_default))
                }
            }

            SettingToggleRow(
                label = stringResource(R.string.kb_fn_secondary_labels_label),
                description = stringResource(R.string.kb_fn_secondary_labels_desc),
                checked = functionKeysConfig.showSecondaryLabels,
                onCheckedChange = viewModel::updateFunctionKeysShowSecondaryLabels
            )

            SettingToggleRow(
                label = stringResource(R.string.kb_fn_allow_lock_label),
                description = stringResource(R.string.kb_fn_allow_lock_desc),
                checked = functionKeysConfig.allowFnLock,
                onCheckedChange = viewModel::updateFunctionKeysAllowFnLock
            )
        }

        SettingsGroupCard(title = stringResource(R.string.kb_group_prediction)) {
            SettingToggleRow(
                label = stringResource(R.string.kb_pred_toggle_label),
                description = stringResource(R.string.kb_pred_toggle_desc),
                checked = predictionConfig.enabled,
                onCheckedChange = viewModel::updateKeyboardPredictionEnabled
            )
            if (predictionConfig.enabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PredictionLangChip(
                        label = stringResource(R.string.kb_pred_lang_es_en),
                        selected = predictionConfig.language == PredictionLanguage.SPANISH_FIRST,
                        onClick = { viewModel.updateKeyboardPredictionLanguage(PredictionLanguage.SPANISH_FIRST) },
                        modifier = Modifier.weight(1f)
                    )
                    PredictionLangChip(
                        label = stringResource(R.string.kb_pred_lang_en_es),
                        selected = predictionConfig.language == PredictionLanguage.ENGLISH_FIRST,
                        onClick = { viewModel.updateKeyboardPredictionLanguage(PredictionLanguage.ENGLISH_FIRST) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PredictionLangChip(
                        label = stringResource(R.string.kb_pred_lang_es_only),
                        selected = predictionConfig.language == PredictionLanguage.SPANISH_ONLY,
                        onClick = { viewModel.updateKeyboardPredictionLanguage(PredictionLanguage.SPANISH_ONLY) },
                        modifier = Modifier.weight(1f)
                    )
                    PredictionLangChip(
                        label = stringResource(R.string.kb_pred_lang_en_only),
                        selected = predictionConfig.language == PredictionLanguage.ENGLISH_ONLY,
                        onClick = { viewModel.updateKeyboardPredictionLanguage(PredictionLanguage.ENGLISH_ONLY) },
                        modifier = Modifier.weight(1f)
                    )
                }
                SettingToggleRow(
                    label = stringResource(R.string.kb_pred_next_word_label),
                    description = stringResource(R.string.kb_pred_next_word_desc),
                    checked = predictionConfig.nextWordEnabled,
                    onCheckedChange = viewModel::updateKeyboardPredictionNextWordEnabled
                )
                SettingToggleRow(
                    label = stringResource(R.string.kb_pred_spelling_label),
                    description = stringResource(R.string.kb_pred_spelling_desc),
                    checked = predictionConfig.spellingCorrectionEnabled,
                    onCheckedChange = viewModel::updateKeyboardPredictionSpellingEnabled
                )
                SettingToggleRow(
                    label = stringResource(R.string.kb_touch_intel_label),
                    description = stringResource(R.string.kb_touch_intel_desc),
                    checked = adaptiveTouchConfig.enabled,
                    onCheckedChange = viewModel::updateAdaptiveTouchEnabled
                )
                if (adaptiveTouchConfig.enabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.kb_touch_strength_label),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TouchCorrectionStrength.entries.forEach { preset ->
                                val isSelected = preset == adaptiveTouchConfig.strength
                                val label = when (preset) {
                                    TouchCorrectionStrength.LOW -> stringResource(R.string.kb_touch_strength_low)
                                    TouchCorrectionStrength.MEDIUM -> stringResource(R.string.kb_touch_strength_medium)
                                    TouchCorrectionStrength.HIGH -> stringResource(R.string.kb_touch_strength_high)
                                }
                                Button(
                                    onClick = { viewModel.updateAdaptiveTouchStrength(preset) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        contentColor = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                ) {
                                    Text(
                                        text = if (isSelected) "✓ $label" else label,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                    SettingToggleRow(
                        label = stringResource(R.string.kb_touch_learn_label),
                        description = stringResource(R.string.kb_touch_learn_desc),
                        checked = adaptiveTouchConfig.personalizedLearningEnabled,
                        onCheckedChange = viewModel::updateAdaptiveTouchLearningEnabled
                    )
                    if (adaptiveTouchConfig.personalizedLearningEnabled || adaptiveTouchSampleCount > 0) {
                        OutlinedButton(
                            onClick = viewModel::resetAdaptiveTouchLearning,
                            enabled = adaptiveTouchSampleCount > 0,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.kb_touch_learn_reset))
                        }
                    }
                }
                SettingToggleRow(
                    label = stringResource(R.string.kb_pred_personal_label),
                    description = stringResource(R.string.kb_pred_personal_desc),
                    checked = personalDictEnabled,
                    onCheckedChange = viewModel::updatePersonalDictionaryEnabled
                )
                if (personalDictEnabled) {
                    SettingToggleRow(
                        label = stringResource(R.string.kb_pred_auto_learn_label),
                        description = stringResource(R.string.kb_pred_auto_learn_desc),
                        checked = autoLearningEnabled,
                        onCheckedChange = viewModel::updateAutoLearningEnabled
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newPersonalWordInput,
                            onValueChange = { newPersonalWordInput = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.kb_pred_personal_placeholder)) },
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (viewModel.addPersonalDictionaryWord(newPersonalWordInput)) {
                                    newPersonalWordInput = ""
                                }
                            },
                            enabled = newPersonalWordInput.trim().isNotEmpty()
                        ) {
                            Text(stringResource(R.string.kb_pred_personal_add))
                        }
                    }
                    // Fase D.4.3 Checkpoint C: sin lista persistente de palabras guardadas en Ajustes;
                    // borrado protegido con confirmación explícita.
                    OutlinedButton(
                        onClick = { showClearPersonalDialog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.kb_pred_personal_clear_all))
                    }
                }
                if (showClearPersonalDialog) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { showClearPersonalDialog = false },
                        title = { Text(stringResource(R.string.kb_pred_personal_clear_confirm_title)) },
                        text = { Text(stringResource(R.string.kb_pred_personal_clear_confirm_body)) },
                        confirmButton = {
                            Button(
                                onClick = {
                                    viewModel.clearPersonalDictionary()
                                    showClearPersonalDialog = false
                                }
                            ) {
                                Text(stringResource(R.string.kb_pred_personal_clear_confirm_btn))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showClearPersonalDialog = false }) {
                                Text(stringResource(R.string.kb_edu_close))
                            }
                        }
                    )
                }
            }
        }

        SettingsGroupCard(title = stringResource(R.string.kb_group_voice)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.voice_lang_label),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.voice_lang_desc),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DictationLanguageMode.entries.forEach { mode ->
                        val isSelected = mode == voiceDictationState.languageMode
                        val label = when (mode) {
                            DictationLanguageMode.SPANISH -> stringResource(R.string.voice_lang_es)
                            DictationLanguageMode.ENGLISH -> stringResource(R.string.voice_lang_en)
                            DictationLanguageMode.AUTOMATIC -> stringResource(R.string.voice_lang_auto)
                        }
                        Button(
                            onClick = { viewModel.updateDictationLanguageMode(mode) },
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        ) {
                            Text(
                                text = if (isSelected) "✓ $label" else label,
                                fontSize = 12.sp,
                                maxLines = 1,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            SettingToggleRow(
                label = stringResource(R.string.voice_punct_label),
                description = stringResource(R.string.voice_punct_desc),
                checked = voiceDictationState.punctuationCommandsEnabled,
                onCheckedChange = viewModel::updateDictationPunctuationEnabled
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.voice_cap_label),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when (voiceDictationState.capability) {
                        VoiceRecognitionCapability.ON_DEVICE -> stringResource(R.string.voice_cap_on_device)
                        VoiceRecognitionCapability.ON_DEVICE_LANGUAGE_MISSING -> stringResource(R.string.voice_cap_on_device_lang_missing)
                        VoiceRecognitionCapability.NETWORK_OR_SYSTEM -> stringResource(R.string.voice_cap_network_system)
                        VoiceRecognitionCapability.UNAVAILABLE -> stringResource(R.string.voice_cap_unavailable)
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        SettingsGroupCard(title = stringResource(R.string.kb_group_haptics)) {
            SettingToggleRow(
                label = stringResource(R.string.kb_haptics_toggle_label),
                description = stringResource(R.string.kb_haptics_toggle_desc),
                checked = hapticConfig.enabled,
                onCheckedChange = viewModel::updateHapticEnabled
            )

            val controlsAlpha = if (hapticConfig.enabled) 1f else 0.38f
            Column(
                modifier = Modifier.alpha(controlsAlpha),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Selector A/B de motor de vibración (Etapa C5.2-C4)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_haptics_engine_label),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HapticEngine.entries.forEach { engineOption ->
                            val isSelected = engineOption == hapticConfig.engine
                            val label = stringResource(engineOption.labelRes())
                            Button(
                                onClick = {
                                    viewModel.updateHapticEngine(engineOption)
                                    HapticFeedbackHelper.performPreviewPulse(
                                        context = context,
                                        view = view,
                                        config = hapticConfig.copy(engine = engineOption)
                                    )
                                },
                                enabled = hapticConfig.enabled,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                shape = RoundedCornerShape(13.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            ) {
                                Text(
                                    text = if (isSelected) "✓ $label" else label,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Selector de momento de vibración del teclado (Etapa C5.2-C13: Al presionar vs Al soltar)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_haptics_trigger_label),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(hapticConfig.triggerMode.descriptionRes()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        KeyboardHapticTriggerMode.entries.forEach { triggerOption ->
                            val isSelected = triggerOption == hapticConfig.triggerMode
                            val label = stringResource(triggerOption.labelRes())
                            Button(
                                onClick = {
                                    viewModel.updateHapticTriggerMode(triggerOption)
                                    HapticFeedbackHelper.performPreviewPulse(
                                        context = context,
                                        view = view,
                                        config = hapticConfig.copy(triggerMode = triggerOption)
                                    )
                                },
                                enabled = hapticConfig.enabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp),
                                shape = RoundedCornerShape(13.dp),
                                contentPadding = PaddingValues(horizontal = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            ) {
                                Text(
                                    text = if (isSelected) "✓ $label" else label,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_haptics_intensity_label),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (hapticConfig.engine == HapticEngine.NATIVE_HAPTIC_FEEDBACK) {
                        Text(
                            text = stringResource(R.string.kb_haptics_native_note),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HapticIntensity.entries.forEach { level ->
                            val isSelected = level == hapticConfig.intensity
                            val label = stringResource(level.labelRes())
                            Button(
                                onClick = {
                                    viewModel.updateHapticIntensity(level)
                                    HapticFeedbackHelper.performPreviewPulse(
                                        context = context,
                                        view = view,
                                        config = hapticConfig.copy(intensity = level)
                                    )
                                },
                                enabled = hapticConfig.enabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp),
                                shape = RoundedCornerShape(13.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            ) {
                                Text(
                                    text = if (isSelected) "✓ $label" else label,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_haptics_scope_label),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HapticScope.entries.forEach { scopeOption ->
                            val isSelected = scopeOption == hapticConfig.scope
                            val label = stringResource(scopeOption.labelRes())
                            Button(
                                onClick = { viewModel.updateHapticScope(scopeOption) },
                                enabled = hapticConfig.enabled,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                shape = RoundedCornerShape(13.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            ) {
                                Text(
                                    text = if (isSelected) "✓ $label" else label,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                // Selector temporal de diagnóstico háptico (Etapas C5.2-C7 y C5.2-C12)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_diag_temp_label),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.kb_diag_temp_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HapticDiagTestMode.entries.chunked(2).forEach { rowModes ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowModes.forEach { diagMode ->
                                val isSelected = diagMode == hapticDiagTestMode
                                val label = stringResource(diagMode.labelRes())
                                Button(
                                    onClick = { viewModel.updateHapticDiagTestMode(diagMode) },
                                    enabled = hapticConfig.enabled,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        contentColor = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                ) {
                                    Text(
                                        text = if (isSelected) "✓ $label" else label,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Pruebas temporales de efectos predefinidos de Android (Etapa C5.2-C9)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.kb_diag_predefined_label),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.kb_diag_predefined_desc),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val kbPosTag = if (isWorkspaceSwapped) "BOTTOM" else "TOP"
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HapticFeedbackHelper.PredefinedDiagnosticEffect.entries.forEach { effectOption ->
                            Button(
                                onClick = {
                                    HapticFeedbackHelper.performPredefinedEffectDiagnostic(
                                        context = context,
                                        view = view,
                                        effectType = effectOption,
                                        kbPos = kbPosTag
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                shape = RoundedCornerShape(13.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                )
                            ) {
                                Text(
                                    text = effectOption.buttonLabel,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Sección dedicada de Apariencia (Etapa C3):
 * - 5 modos de apariencia (Oscuro, Claro, Gris suave, Crema / Beige, Automático).
 * - 4 colores de acento (Verde, Azul, Morado, Naranja).
 * - Vista previa en vivo con fondo, teclas, trackpad, scroll, botón normal y botón bloqueado.
 * - Botones explícitos Aplicar y Cancelar: los cambios no se aplican al resto de la app hasta
 *   confirmar con Aplicar, y se descartan al cancelar o salir de Ajustes.
 */
@Composable
fun AppearanceSettingsSection(
    viewModel: ConnectionViewModel,
    modifier: Modifier = Modifier
) {
    val savedAppearance by viewModel.appearanceMode.collectAsState()
    val savedAccent by viewModel.accentTheme.collectAsState()
    val savedLanguage by viewModel.appLanguage.collectAsState()
    val systemDark = isSystemInDarkTheme()

    var draftAppearance by remember(savedAppearance) { mutableStateOf(savedAppearance) }
    var draftAccent by remember(savedAccent) { mutableStateOf(savedAccent) }
    val hasPendingChanges = draftAppearance != savedAppearance || draftAccent != savedAccent
    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.APPEARANCE, viewModel)

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 0. Selector persistente de idioma de la aplicación (Etapa C5.2-C18, aplicación inmediata)
        SettingsGroupCard(title = stringResource(R.string.theme_group_language)) {
            Text(
                text = stringResource(R.string.theme_language_desc),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppLanguage.entries.forEach { langOption ->
                    val isSelected = langOption == savedLanguage
                    val label = stringResource(langOption.labelRes())
                    Button(
                        onClick = { viewModel.updateAppLanguage(langOption) },
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                        shape = RoundedCornerShape(13.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    ) {
                        Text(
                            text = if (isSelected) "✓ $label" else label,
                            fontSize = 12.sp,
                            maxLines = 1,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // 1. Vista previa en vivo compacta
        SettingsGroupCard(title = stringResource(R.string.theme_group_preview)) {
            ThemeLivePreviewCard(
                appearanceMode = draftAppearance,
                accentTheme = draftAccent,
                systemDarkTheme = systemDark
            )

            // Acciones Aplicar / Cancelar accesibles justo debajo de la vista previa
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        draftAppearance = savedAppearance
                        draftAccent = savedAccent
                    },
                    enabled = hasPendingChanges,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = stringResource(R.string.theme_btn_cancel),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        viewModel.updateAppearanceSettings(
                            appearanceMode = draftAppearance,
                            accentTheme = draftAccent
                        )
                    },
                    enabled = hasPendingChanges,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(
                        text = stringResource(if (hasPendingChanges) R.string.theme_btn_apply else R.string.theme_btn_applied),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // 2. Selección de modo de apariencia
        SettingsGroupCard(title = stringResource(R.string.theme_group_appearance)) {
            AppearanceModeSelector(
                selectedMode = draftAppearance,
                systemDarkTheme = systemDark,
                onSelectMode = { draftAppearance = it }
            )
        }

        // 3. Selección de color de acento
        SettingsGroupCard(title = stringResource(R.string.theme_group_accent)) {
            AccentThemeSelector(
                selectedTheme = draftAccent,
                appearanceMode = draftAppearance,
                systemDarkTheme = systemDark,
                onSelectTheme = { draftAccent = it }
            )
        }
    }
}

@Composable
private fun ThemeLivePreviewCard(
    appearanceMode: AppAppearanceMode,
    accentTheme: AppAccentTheme,
    systemDarkTheme: Boolean
) {
    val preview = resolveRemoteTheme(appearanceMode, accentTheme, systemDarkTheme)
    val scheme = preview.colorScheme
    val ext = preview.extendedColors

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "${stringResource(appearanceMode.labelRes())} · ${stringResource(accentTheme.labelRes())}",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = scheme.background,
            border = BorderStroke(1.2.dp, scheme.onSurfaceVariant.copy(alpha = 0.30f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                // Mini fila de teclas (tecla normal + tecla ñ + modificador activo)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    PreviewKeyPill(
                        label = "Ctrl",
                        bg = scheme.primaryContainer,
                        fg = scheme.onPrimaryContainer,
                        borderColor = scheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    PreviewKeyPill(
                        label = "A",
                        bg = scheme.surfaceVariant,
                        fg = scheme.onSurface,
                        borderColor = scheme.onSurfaceVariant.copy(alpha = 0.25f),
                        modifier = Modifier.weight(1f)
                    )
                    PreviewKeyPill(
                        label = "Ñ",
                        bg = scheme.surfaceVariant,
                        fg = scheme.onSurface,
                        borderColor = scheme.onSurfaceVariant.copy(alpha = 0.25f),
                        modifier = Modifier.weight(1f)
                    )
                    PreviewKeyPill(
                        label = "↵",
                        bg = ext.enterKeyBackground,
                        fg = ext.enterKeyContent,
                        borderColor = ext.enterKeyBackground,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Mini Trackpad + Franja de scroll
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(10.dp),
                        color = ext.trackpadBackground,
                        border = BorderStroke(1.6.dp, scheme.primary.copy(alpha = 0.75f))
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "TRACKPAD",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.65f)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .width(24.dp)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(9.dp),
                        color = ext.scrollStripBackground,
                        border = BorderStroke(1.dp, scheme.onSurfaceVariant.copy(alpha = 0.35f))
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ext.scrollCapsuleBackground)
                                    .border(
                                        width = 0.8.dp,
                                        color = ext.scrollCapsuleBorder,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                            )
                        }
                    }
                }

                // Mini botones de mouse: normal + bloqueado (arrastre persistente)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(9.dp),
                        color = scheme.primaryContainer,
                        border = if (!ext.isDarkSurface) {
                            BorderStroke(1.dp, scheme.onSurfaceVariant.copy(alpha = 0.25f))
                        } else {
                            null
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = stringResource(R.string.mouse_left),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onPrimaryContainer
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(9.dp),
                        color = ext.mouseButtonLockedBackground,
                        border = BorderStroke(2.dp, ext.mouseButtonLockedBorder)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = stringResource(R.string.theme_preview_locked),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ext.mouseButtonLockedContent,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewKeyPill(
    label: String,
    bg: Color,
    fg: Color,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.height(26.dp),
        shape = RoundedCornerShape(6.dp),
        color = bg,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = fg,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AppearanceModeSelector(
    selectedMode: AppAppearanceMode,
    systemDarkTheme: Boolean,
    onSelectMode: (AppAppearanceMode) -> Unit
) {
    val rows = AppAppearanceMode.entries.chunked(2)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.theme_appearance_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        rows.forEach { rowModes ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowModes.forEach { modeOption ->
                    AppearanceModeOptionCard(
                        modeOption = modeOption,
                        selected = modeOption == selectedMode,
                        systemDarkTheme = systemDarkTheme,
                        onClick = { onSelectMode(modeOption) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowModes.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun AppearanceModeOptionCard(
    modeOption: AppAppearanceMode,
    selected: Boolean,
    systemDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val swatchColor = appearanceSwatchColor(modeOption, systemDarkTheme)
    val accent = MaterialTheme.colorScheme.primary
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val border = if (selected) {
        BorderStroke(2.2.dp, accent)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f))
    }

    Surface(
        onClick = onClick,
        modifier = modifier.height(60.dp),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        shape = CircleShape
                    )
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(modeOption.labelRes()),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                if (selected) {
                    Text(
                        text = stringResource(R.string.theme_selected_badge),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun AccentThemeSelector(
    selectedTheme: AppAccentTheme,
    appearanceMode: AppAppearanceMode,
    systemDarkTheme: Boolean,
    onSelectTheme: (AppAccentTheme) -> Unit
) {
    val rows = AppAccentTheme.entries.chunked(2)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.theme_accent_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        rows.forEach { rowThemes ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowThemes.forEach { themeOption ->
                    AccentThemeOptionCard(
                        themeOption = themeOption,
                        appearanceMode = appearanceMode,
                        systemDarkTheme = systemDarkTheme,
                        selected = themeOption == selectedTheme,
                        onClick = { onSelectTheme(themeOption) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AccentThemeOptionCard(
    themeOption: AppAccentTheme,
    appearanceMode: AppAppearanceMode,
    systemDarkTheme: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val swatchColor = accentPreviewColor(themeOption, appearanceMode, systemDarkTheme)
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val border = if (selected) {
        BorderStroke(2.5.dp, swatchColor)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f))
    }

    Surface(
        onClick = onClick,
        modifier = modifier.height(60.dp),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(themeOption.labelRes()),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                if (selected) {
                    Text(
                        text = stringResource(R.string.theme_selected_badge),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = swatchColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun DragActivationRadioRow(
    title: String,
    description: String,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.RadioButton, onClick = onSelect),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = selected,
                onClick = null
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun DragReleaseMethodSelector(
    selectedMethod: DragReleaseMethod,
    onSelectMethod: (DragReleaseMethod) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.mouse_drag_release_label),
            fontSize = 17.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.mouse_drag_release_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DragReleaseOptionButton(
                label = stringResource(R.string.mouse_drag_single_tap),
                selected = selectedMethod == DragReleaseMethod.SINGLE_TAP,
                onClick = { onSelectMethod(DragReleaseMethod.SINGLE_TAP) },
                modifier = Modifier.weight(1f)
            )
            DragReleaseOptionButton(
                label = stringResource(R.string.mouse_drag_double_tap),
                selected = selectedMethod == DragReleaseMethod.DOUBLE_TAP,
                onClick = { onSelectMethod(DragReleaseMethod.DOUBLE_TAP) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun DragReleaseOptionButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(54.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            maxLines = 1,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun SettingToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable () -> Unit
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

/**
 * Callback local para indicar al HorizontalPager de Ajustes que el usuario está interactuando
 * activamente con un Slider habilitado, evitando que un deslizamiento horizontal sobre el slider
 * cambie accidentalmente de pestaña (Etapa C5.2-C17).
 */
val LocalSettingsSliderInteraction = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
private fun SettingSlider(
    label: String,
    description: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
    enabled: Boolean = true
) {
    val onSliderInteractionChanged = LocalSettingsSliderInteraction.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnSliderInteractionChanged by rememberUpdatedState(onSliderInteractionChanged)

    DisposableEffect(Unit) {
        onDispose {
            currentOnSliderInteractionChanged(false)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(96.dp)
            )
        }
        Text(
            text = description,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    // Observador pasivo (no consume eventos) que bloquea temporalmente el deslizamiento
                    // del HorizontalPager únicamente mientras un dedo toca un Slider habilitado.
                    awaitPointerEventScope {
                        var active = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val anyPressed = event.changes.any { it.pressed }
                                val shouldLock = anyPressed && currentEnabled
                                if (shouldLock != active) {
                                    active = shouldLock
                                    currentOnSliderInteractionChanged(shouldLock)
                                }
                            }
                        } finally {
                            if (active) {
                                currentOnSliderInteractionChanged(false)
                            }
                        }
                    }
                }
        ) {
            Slider(
                value = value.coerceIn(range),
                onValueChange = onValueChange,
                valueRange = range,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            )
        }
    }
}

@Composable
private fun PredictionLangChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
        )
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}
