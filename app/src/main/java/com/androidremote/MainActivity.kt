package com.androidremote

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.RemoteInputStatus
import com.androidremote.domain.keyboard.KeyTouchSample
import com.androidremote.domain.keyboard.KeyboardShiftMode
import com.androidremote.domain.keyboard.SpacebarCaretConfig
import com.androidremote.domain.keyboard.WordSuggestion
import com.androidremote.data.transport.DiscoveredPc
import com.androidremote.data.transport.PcDiscoveryState
import com.androidremote.data.transport.PingState
import com.androidremote.domain.model.AutoConnectSettings
import com.androidremote.domain.model.AutoConnectStatus
import com.androidremote.domain.model.BackspaceRepeatConfig
import com.androidremote.domain.model.FunctionKeysConfig
import com.androidremote.domain.model.HapticDiagTestMode
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.KeyboardMode
import com.androidremote.domain.model.KeyboardSize
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseHoldState
import com.androidremote.domain.model.NavigationButtonsPosition
import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.ProductivityAction
import com.androidremote.domain.model.SavedComputerProfile
import com.androidremote.domain.model.SettingsTabId
import com.androidremote.domain.model.SpecialKeysPosition
import com.androidremote.domain.model.ToolbarPosition
import com.androidremote.domain.model.VoiceMicrophonePosition
import com.androidremote.ui.AppLocaleHelper
import com.androidremote.ui.AppearanceSettingsSection
import com.androidremote.ui.BackgroundExecutionCard
import com.androidremote.ui.BluetoothConnectionSettingsSection
import com.androidremote.ui.ConnectionTransportSelectorCard
import com.androidremote.ui.ConstantSpeedDiagnosticCard
import com.androidremote.ui.ConnectionDetailBackBar
import com.androidremote.ui.ConnectionSettingsDestination
import com.androidremote.ui.ConnectionsOverviewScreen
import com.androidremote.ui.ConnectionViewModel
import com.androidremote.ui.WordInspectionDialogState
import com.androidremote.ui.KeyboardSettingsSection
import com.androidremote.ui.LocalSettingsSliderInteraction
import com.androidremote.ui.MouseTrackpadSettingsSection
import com.androidremote.ui.ThreeDigitPairingDialog
import com.androidremote.ui.UsbConnectionSettingsSection
import com.androidremote.ui.AboutAndDeveloperToolsSection
import com.androidremote.ui.EulaFirstLaunchScreen
import com.androidremote.ui.UsbEsp32HidSettingsSection
import com.androidremote.ui.WifiLiveStatusFilter
import com.androidremote.ui.labelRes
import com.androidremote.ui.rememberPersistentSettingsScrollState
import com.androidremote.ui.components.MouseButtonBar
import com.androidremote.ui.components.RemoteKeyboardPanel
import com.androidremote.ui.components.TrackpadSurface
import com.androidremote.ui.components.VoiceDictationOverlayHost
import com.androidremote.ui.components.WorkspaceToolbar
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationUiState
import com.androidremote.ui.theme.AndroidRemoteTheme
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private enum class AppScreen {
    WORKSPACE,
    SETTINGS
}

private enum class SettingsSection(
    val tabId: SettingsTabId,
    @StringRes val labelRes: Int
) {
    CONNECTION(SettingsTabId.CONNECTION, R.string.tab_connection),
    MOUSE(SettingsTabId.MOUSE, R.string.tab_mouse),
    KEYBOARD(SettingsTabId.KEYBOARD, R.string.tab_keyboard),
    APPEARANCE(SettingsTabId.APPEARANCE, R.string.tab_appearance),
    ABOUT(SettingsTabId.ABOUT, R.string.tab_about);

    companion object {
        fun fromTabId(tabId: SettingsTabId): SettingsSection =
            entries.firstOrNull { it.tabId == tabId } ?: CONNECTION
    }
}

class MainActivity : ComponentActivity() {

    private var onBluetoothPermissionsResult: ((Boolean) -> Unit)? = null
    private var onAudioPermissionResult: ((Boolean) -> Unit)? = null
    private var activeViewModel: ConnectionViewModel? = null

    // Android 13+: necesario para mostrar la notificación persistente de conexión.
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Fase D.4.6: permiso de micrófono solicitado únicamente cuando el usuario toca el botón de dictado.
    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onAudioPermissionResult?.invoke(granted)
        }

    // Android 12+: lanzador seguro alojado directamente en ComponentActivity (nunca depende de localizedContext).
    private val bluetoothPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                results[Manifest.permission.BLUETOOTH_CONNECT] == true
            } else {
                true
            }
            onBluetoothPermissionsResult?.invoke(granted)
        }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        activeViewModel?.let { vm ->
            dispatchUsbAttachedIntentIfPresent(intent, vm)
        }
    }

    override fun onResume() {
        super.onResume()
        activeViewModel?.let { vm ->
            if (vm.eulaState.value.isRemoteControlAllowed) {
                vm.onAppResumed()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun dispatchUsbAttachedIntentIfPresent(intent: Intent?, viewModel: ConnectionViewModel) {
        if (!viewModel.eulaState.value.isRemoteControlAllowed) return
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        } ?: return
        viewModel.handleUsbDeviceAttachedIntent(device)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        setContent {
            val viewModel: ConnectionViewModel = viewModel()
            activeViewModel = viewModel
            LaunchedEffect(Unit) {
                dispatchUsbAttachedIntentIfPresent(intent, viewModel)
            }
            val appearanceMode by viewModel.appearanceMode.collectAsState()
            val accentTheme by viewModel.accentTheme.collectAsState()
            val appLanguage by viewModel.appLanguage.collectAsState()

            val baseContext = LocalContext.current
            val baseConfig = LocalConfiguration.current
            val effectiveLocale = remember(appLanguage, baseConfig) {
                AppLocaleHelper.resolveEffectiveLocale(appLanguage, baseConfig)
            }
            val localizedConfig = remember(effectiveLocale, baseConfig) {
                Configuration(baseConfig).apply {
                    setLocale(effectiveLocale)
                }
            }
            val localizedContext = remember(effectiveLocale, baseContext, localizedConfig) {
                baseContext.createConfigurationContext(localizedConfig)
            }

            CompositionLocalProvider(
                LocalConfiguration provides localizedConfig,
                LocalContext provides localizedContext,
                LocalActivityResultRegistryOwner provides this@MainActivity
            ) {
                AndroidRemoteTheme(
                    appearanceMode = appearanceMode,
                    accentTheme = accentTheme
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        val eulaState by viewModel.eulaState.collectAsState()
                        if (eulaState.requiresAcceptance) {
                            EulaFirstLaunchScreen(
                                onAccept = viewModel::acceptEula,
                                onDecline = {
                                    viewModel.declineEula()
                                    finish()
                                }
                            )
                        } else {
                            AndroidRemoteRootScreen(
                                viewModel = viewModel,
                                onRequestBluetoothPermissions = { onResult ->
                                    requestBluetoothPermissionsSafely(onResult)
                                },
                                onRequestBluetoothDiscoverable = {
                                    requestBluetoothDiscoverableSafely()
                                },
                                hasAudioPermission = { hasRecordAudioPermission() },
                                onRequestAudioPermission = { onResult ->
                                    requestAudioPermissionSafely(onResult)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun requestBluetoothPermissionsSafely(onResult: (Boolean) -> Unit) {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (perms.isEmpty()) {
            onResult(true)
            return
        }
        onBluetoothPermissionsResult = onResult
        try {
            bluetoothPermissionsLauncher.launch(perms.toTypedArray())
        } catch (_: Exception) {
            onResult(false)
        }
    }

    private fun requestBluetoothDiscoverableSafely() {
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestAudioPermissionSafely(onResult: (Boolean) -> Unit) {
        if (hasRecordAudioPermission()) {
            onResult(true)
            return
        }
        onAudioPermissionResult = onResult
        try {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } catch (_: Exception) {
            onResult(false)
        }
    }

    override fun onStop() {
        super.onStop()
        activeViewModel?.onAppBackgroundedForVoice()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun AndroidRemoteRootScreen(
    viewModel: ConnectionViewModel = viewModel(),
    onRequestBluetoothPermissions: ((Boolean) -> Unit) -> Unit = { it(false) },
    onRequestBluetoothDiscoverable: () -> Unit = {},
    hasAudioPermission: () -> Boolean = { false },
    onRequestAudioPermission: ((Boolean) -> Unit) -> Unit = { it(false) }
) {
    val connectionState by viewModel.connectionState.collectAsState()
    val selectedChannel by viewModel.selectedChannel.collectAsState()
    val remoteInputStatus by viewModel.remoteInputStatus.collectAsState()
    val mouseHoldState by viewModel.mouseHoldState.collectAsState()
    val pointerConfig by viewModel.pointerConfig.collectAsState()
    val keyboardMode by viewModel.keyboardMode.collectAsState()
    val isWorkspaceSwapped by viewModel.isWorkspaceSwapped.collectAsState()
    val specialKeysPosition by viewModel.specialKeysPosition.collectAsState()
    val toolbarPosition by viewModel.toolbarPosition.collectAsState()
    val keyboardSize by viewModel.keyboardSize.collectAsState()
    val lastSettingsTab by viewModel.lastSettingsTab.collectAsState()
    val hapticConfig by viewModel.hapticConfig.collectAsState()
    val hapticDiagTestMode by viewModel.hapticDiagTestMode.collectAsState()
    val backspaceRepeatConfig by viewModel.backspaceRepeatConfig.collectAsState()
    val functionKeysConfig by viewModel.functionKeysConfig.collectAsState()
    val wordSuggestions by viewModel.wordSuggestions.collectAsState()
    val wordInspectionDialog by viewModel.wordInspectionDialog.collectAsState()
    val voiceDictationState by viewModel.voiceDictationState.collectAsState()
    val voiceMicrophonePosition by viewModel.voiceMicrophonePosition.collectAsState()
    val spacebarCaretConfig by viewModel.spacebarCaretConfig.collectAsState()
    val activeHeldModifierMask by viewModel.activeHeldModifierMask.collectAsState()
    val keepModifiersOnAppSwitch by viewModel.keepModifiersOnAppSwitch.collectAsState()
    val isConnected = connectionState is ConnectionState.Connected

    val activeSettingsSection = SettingsSection.fromTabId(lastSettingsTab)
    var activeScreen by rememberSaveable { mutableStateOf(AppScreen.SETTINGS) }
    var switchedOnFirstConnect by rememberSaveable { mutableStateOf(false) }

    // Al establecer conexión por primera vez, abre automáticamente el espacio de trabajo principal
    LaunchedEffect(isConnected) {
        if (isConnected && !switchedOnFirstConnect) {
            activeScreen = AppScreen.WORKSPACE
            switchedOnFirstConnect = true
        } else if (!isConnected) {
            switchedOnFirstConnect = false
        }
    }

    // Botón Atrás de Android: regresa desde Ajustes al espacio de trabajo sin desconectar
    BackHandler(enabled = activeScreen == AppScreen.SETTINGS) {
        activeScreen = AppScreen.WORKSPACE
    }

    when (activeScreen) {
        AppScreen.WORKSPACE -> {
            // Espacio de trabajo sin fila de estado dedicada: los 30.dp recuperados
            // (24.dp de fila + 6.dp de separación) pasan directamente al trackpad.
            TrackpadWorkspaceView(
                connectionState = connectionState,
                activeChannel = selectedChannel,
                remoteInputStatus = remoteInputStatus,
                keyboardMode = keyboardMode,
                specialKeysPosition = specialKeysPosition,
                toolbarPosition = toolbarPosition,
                keyboardSize = keyboardSize,
                hapticConfig = hapticConfig,
                hapticDiagTestMode = hapticDiagTestMode,
                backspaceRepeatConfig = backspaceRepeatConfig,
                functionKeysConfig = functionKeysConfig,
                wordSuggestions = wordSuggestions,
                onSelectWordSuggestion = viewModel::onSelectWordSuggestion,
                onLongPressWordSuggestion = viewModel::onLongPressWordSuggestion,
                onShiftModeChanged = viewModel::onKeyboardShiftModeChanged,
                onAlphabeticTouchObserved = viewModel::onAlphabeticTouchObserved,
                onKeyboardBackgrounded = viewModel::invalidateTypingPredictionContext,
                isWorkspaceSwapped = isWorkspaceSwapped,
                onToggleWorkspaceSwap = viewModel::toggleWorkspaceSwap,
                onToggleKeyboardMode = viewModel::toggleKeyboardMode,
                onKeyboardTextInput = viewModel::onKeyboardTextInput,
                onKeyboardVirtualKey = viewModel::onKeyboardVirtualKey,
                onKeyboardHeldModifiersChanged = viewModel::onKeyboardHeldModifiersChanged,
                sessionHeldModifierMask = activeHeldModifierMask,
                keepModifiersOnAppSwitch = keepModifiersOnAppSwitch,
                onTouchStart = viewModel::onTrackpadTouchStart,
                onFingerMove = viewModel::onTrackpadFingerMove,
                onTouchEnd = viewModel::onTrackpadTouchEnd,
                mouseHoldState = mouseHoldState,
                buttonHoldDurationMs = pointerConfig.buttonLockHoldDurationMs,
                tapToClickEnabled = pointerConfig.tapToClickEnabled,
                trackpadTapReleasesButtonsEnabled = pointerConfig.trackpadTapReleasesButtonsEnabled,
                dragActivationMode = pointerConfig.dragActivationMode,
                doubleTapProtectionIntervalMs = pointerConfig.doubleTapProtectionIntervalMs,
                singleTouchHoldActivationMs = pointerConfig.singleTouchHoldActivationMs,
                navigationButtonsPosition = pointerConfig.navigationButtonsPosition,
                leftHandedMode = pointerConfig.leftHandedMode,
                onNormalSingleTap = viewModel::onTrackpadNormalSingleTap,
                onPersistentDragLock = viewModel::onTrackpadPersistentDragLock,
                onButtonQuickTap = viewModel::onMouseButtonQuickTap,
                onButtonHoldLock = viewModel::onMouseButtonHoldLock,
                onReleaseLockedButtonTap = viewModel::onTrackpadReleaseLockedButtonTap,
                onScrollStart = viewModel::onTrackpadScrollStart,
                onVerticalScroll = viewModel::onTrackpadVerticalScroll,
                onScrollStep = viewModel::onTrackpadScrollStep,
                onScrollEnd = viewModel::onTrackpadScrollEnd,
                onScrollArrowRepeatStart = viewModel::onTrackpadScrollArrowRepeatStart,
                onScrollArrowRepeatTick = viewModel::onTrackpadScrollArrowRepeatTick,
                onScrollArrowRepeatEnd = viewModel::onTrackpadScrollArrowRepeatEnd,
                onNavigateBack = viewModel::onNavigateBack,
                onNavigateForward = viewModel::onNavigateForward,
                onProductivityAction = viewModel::onProductivityAction,
                voiceDictationState = voiceDictationState,
                voiceMicrophonePosition = voiceMicrophonePosition,
                onMicrophoneClick = {
                    if (voiceDictationState.isListening || voiceDictationState.isProcessing) {
                        viewModel.onMicrophoneButtonTapped(hasAudioPermission())
                    } else if (hasAudioPermission()) {
                        viewModel.onMicrophoneButtonTapped(true)
                    } else {
                        onRequestAudioPermission { granted ->
                            viewModel.onAudioPermissionResult(granted)
                        }
                    }
                },
                onCancelVoiceDictation = viewModel::cancelVoiceDictation,
                spacebarCaretConfig = spacebarCaretConfig,
                onSpacebarCaretStep = viewModel::onSpacebarCaretStep,
                onOpenSettingsTab = {
                    // Preserva siempre la última pestaña de Ajustes seleccionada (Etapa C5.2-C20)
                    activeScreen = AppScreen.SETTINGS
                },
                onOpenConnectionTab = {
                    viewModel.updateLastSettingsTab(SettingsTabId.CONNECTION)
                    activeScreen = AppScreen.SETTINGS
                },
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        AppScreen.SETTINGS -> {
            DedicatedSettingsScreen(
                viewModel = viewModel,
                connectionState = connectionState,
                selectedSection = activeSettingsSection,
                onSelectSection = { viewModel.updateLastSettingsTab(it.tabId) },
                onBackToWorkspace = { activeScreen = AppScreen.WORKSPACE },
                onRequestBluetoothPermissions = onRequestBluetoothPermissions,
                onRequestBluetoothDiscoverable = onRequestBluetoothDiscoverable,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // Fase D.4.3 Checkpoint B: superposición educativa / guardar palabra desconocida (jamás redimensiona el trackpad)
    when (val dialog = wordInspectionDialog) {
        is WordInspectionDialogState.EducationalExplanation -> {
            val entry = dialog.entry
            androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::dismissWordInspectionDialog,
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = entry?.headword ?: dialog.word,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (entry != null && entry.partOfSpeech.isNotBlank()) {
                            Text(
                                text = entry.partOfSpeech,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry == null) {
                            Text(
                                text = stringResource(R.string.kb_edu_unavailable),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            Text(
                                text = entry.shortMeaning,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            if (entry.usageExplanation.isNotBlank()) {
                                Text(
                                    text = entry.usageExplanation,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (entry.examples.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.kb_edu_examples_title),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    entry.examples.take(2).forEach { ex ->
                                        Text(
                                            text = "• $ex",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                            entry.writingTip?.let { tip ->
                                Text(
                                    text = "${stringResource(R.string.kb_edu_tip_prefix)} $tip",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            entry.confusedWith?.let { conf ->
                                Text(
                                    text = "${stringResource(R.string.kb_edu_contrast_prefix)} $conf",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (entry.synonyms.isNotEmpty()) {
                                Text(
                                    text = "${stringResource(R.string.kb_edu_synonyms_prefix)} ${entry.synonyms.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = viewModel::dismissWordInspectionDialog) {
                        Text(stringResource(R.string.kb_edu_close))
                    }
                }
            )
        }
        is WordInspectionDialogState.ConfirmAddUnknownWord -> {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::dismissWordInspectionDialog,
                title = {
                    Text(
                        text = stringResource(R.string.kb_edu_add_unknown_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.kb_edu_add_unknown_body, dialog.word),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    androidx.compose.material3.Button(
                        onClick = { viewModel.confirmAddInspectedWordToPersonal(dialog.word) }
                    ) {
                        Text(stringResource(R.string.kb_pred_personal_add))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = viewModel::dismissWordInspectionDialog) {
                        Text(stringResource(R.string.kb_edu_close))
                    }
                }
            )
        }
        null -> Unit
    }

    // Fase D.4.6: superposición accesible de dictado por voz (nunca redimensiona el trackpad)
    VoiceDictationOverlayHost(
        state = voiceDictationState,
        isConnected = isConnected,
        activeChannel = selectedChannel,
        onStopListening = viewModel::stopVoiceListening,
        onCancel = viewModel::cancelVoiceDictation,
        onAllowNetworkAndStart = {
            if (hasAudioPermission()) {
                viewModel.allowNetworkRecognitionAndStart(true)
            } else {
                onRequestAudioPermission { granted ->
                    if (granted) {
                        viewModel.allowNetworkRecognitionAndStart(true)
                    } else {
                        viewModel.onAudioPermissionResult(false)
                    }
                }
            }
        },
        onEditDraft = viewModel::updateVoiceDraftTranscript,
        onRetry = {
            if (hasAudioPermission()) {
                viewModel.retryVoiceDictation(true)
            } else {
                onRequestAudioPermission { granted ->
                    viewModel.onAudioPermissionResult(granted)
                }
            }
        },
        onSendToWindows = viewModel::sendDictatedTextToWindows,
        onRemoveUnsupportedBluetoothChars = viewModel::removeUnsupportedBluetoothCharsFromDraft
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DedicatedSettingsScreen(
    viewModel: ConnectionViewModel,
    connectionState: ConnectionState,
    selectedSection: SettingsSection,
    onSelectSection: (SettingsSection) -> Unit,
    onBackToWorkspace: () -> Unit,
    onRequestBluetoothPermissions: ((Boolean) -> Unit) -> Unit = { it(false) },
    onRequestBluetoothDiscoverable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val sections = SettingsSection.entries
    val initialPage = sections.indexOf(selectedSection).coerceAtLeast(0)
    val pagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { sections.size }
    )
    val coroutineScope = rememberCoroutineScope()
    var isSliderInteracting by remember { mutableStateOf(false) }

    // Sincronizar cambios por deslizamiento horizontal del pager hacia selectedSection
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                val section = sections.getOrNull(page) ?: return@collect
                onSelectSection(section)
            }
    }

    // Sincronizar cambios programáticos externos de selectedSection hacia el pager
    LaunchedEffect(selectedSection) {
        val targetPage = sections.indexOf(selectedSection)
        if (targetPage >= 0 && targetPage != pagerState.currentPage && !pagerState.isScrollInProgress) {
            pagerState.animateScrollToPage(targetPage)
        }
    }

    val extColors = AndroidRemoteThemeTokens.colors
    val (dotColor, statusBadge) = when (connectionState) {
        is ConnectionState.Connected -> extColors.statusConnected to stringResource(R.string.status_connected)
        is ConnectionState.Connecting -> extColors.statusWarning to stringResource(R.string.status_connecting)
        is ConnectionState.Error -> extColors.statusError to stringResource(R.string.status_error)
        is ConnectionState.Disconnected -> extColors.statusDisconnected to stringResource(R.string.status_disconnected)
    }

    Column(
        modifier = modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Cabecera accesible con botón de retorno grande (<) y título "Ajustes"
        val backDesc = stringResource(R.string.settings_back_cd)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                onClick = onBackToWorkspace,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = backDesc },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                )
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "‹",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_title),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = statusBadge,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Selector accesible de las 5 secciones dedicadas (Conexión, Mouse, Teclado, Tema, Acerca de)
        val tabBarScrollState = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(tabBarScrollState),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            sections.forEachIndexed { index, section ->
                val isSelected = pagerState.currentPage == index
                Button(
                    onClick = {
                        onSelectSection(section)
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(index)
                        }
                    },
                    modifier = Modifier.height(46.dp),
                    shape = RoundedCornerShape(12.dp),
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
                        text = stringResource(section.labelRes),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // Navegación accesible por deslizamiento horizontal entre pestañas (Etapa C5.2-C17).
        // beyondBoundsPageCount = sections.size - 1 preserva el estado de scroll vertical de cada pestaña.
        // userScrollEnabled se bloquea localmente solo mientras el dedo arrastra un Slider habilitado.
        CompositionLocalProvider(
            LocalSettingsSliderInteraction provides { interacting ->
                isSliderInteracting = interacting
            }
        ) {
            HorizontalPager(
                state = pagerState,
                beyondBoundsPageCount = sections.size - 1,
                userScrollEnabled = !isSliderInteracting,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { page ->
                when (sections[page]) {
                    SettingsSection.CONNECTION -> {
                        WifiConnectionScreen(
                            viewModel = viewModel,
                            onRequestBluetoothPermissions = onRequestBluetoothPermissions,
                            onRequestBluetoothDiscoverable = onRequestBluetoothDiscoverable,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    SettingsSection.MOUSE -> {
                        MouseTrackpadSettingsSection(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    SettingsSection.KEYBOARD -> {
                        KeyboardSettingsSection(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    SettingsSection.APPEARANCE -> {
                        AppearanceSettingsSection(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    SettingsSection.ABOUT -> {
                        val devPingState by viewModel.pingState.collectAsState()
                        val devIsConnected = connectionState is ConnectionState.Connected
                        AboutAndDeveloperToolsSection(
                            viewModel = viewModel,
                            pingSection = {
                                PingTestSection(
                                    isConnected = devIsConnected,
                                    pingState = devPingState,
                                    onSendPing = viewModel::sendPingTest
                                )
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackpadWorkspaceView(
    connectionState: ConnectionState,
    activeChannel: ConnectionChannel,
    remoteInputStatus: RemoteInputStatus,
    keyboardMode: KeyboardMode,
    specialKeysPosition: SpecialKeysPosition,
    toolbarPosition: ToolbarPosition,
    keyboardSize: KeyboardSize,
    hapticConfig: HapticFeedbackConfig,
    hapticDiagTestMode: HapticDiagTestMode,
    backspaceRepeatConfig: BackspaceRepeatConfig,
    functionKeysConfig: FunctionKeysConfig,
    wordSuggestions: List<WordSuggestion>,
    onSelectWordSuggestion: (WordSuggestion) -> Unit,
    onLongPressWordSuggestion: (WordSuggestion) -> Unit,
    onShiftModeChanged: (KeyboardShiftMode) -> Unit,
    onAlphabeticTouchObserved: (KeyTouchSample) -> Unit,
    onKeyboardBackgrounded: () -> Unit,
    isWorkspaceSwapped: Boolean,
    onToggleWorkspaceSwap: () -> Unit,
    onToggleKeyboardMode: () -> Unit,
    onKeyboardTextInput: (String) -> Unit,
    onKeyboardVirtualKey: (String, Int) -> Unit,
    onKeyboardHeldModifiersChanged: (Int) -> Unit = {},
    sessionHeldModifierMask: Int = 0,
    keepModifiersOnAppSwitch: Boolean = true,
    onTouchStart: () -> Unit,
    onFingerMove: (Float, Float) -> Unit,
    onTouchEnd: () -> Unit,
    mouseHoldState: MouseHoldState,
    buttonHoldDurationMs: Long,
    tapToClickEnabled: Boolean,
    trackpadTapReleasesButtonsEnabled: Boolean,
    dragActivationMode: PersistentDragActivationMode,
    doubleTapProtectionIntervalMs: Long,
    singleTouchHoldActivationMs: Long,
    navigationButtonsPosition: NavigationButtonsPosition,
    leftHandedMode: Boolean,
    onNormalSingleTap: () -> Unit,
    onPersistentDragLock: () -> Unit,
    onButtonQuickTap: (MouseButton) -> Unit,
    onButtonHoldLock: (MouseButton) -> Unit,
    onReleaseLockedButtonTap: () -> Unit,
    onScrollStart: () -> Unit,
    onVerticalScroll: (Float) -> Unit,
    onScrollStep: (Boolean) -> Unit,
    onScrollEnd: () -> Unit,
    onScrollArrowRepeatStart: () -> Unit,
    onScrollArrowRepeatTick: (Boolean) -> Unit,
    onScrollArrowRepeatEnd: () -> Unit,
    onNavigateBack: () -> Unit,
    onNavigateForward: () -> Unit,
    onProductivityAction: (ProductivityAction) -> Unit,
    voiceDictationState: VoiceDictationUiState = VoiceDictationUiState(),
    voiceMicrophonePosition: VoiceMicrophonePosition = VoiceMicrophonePosition.DEFAULT,
    onMicrophoneClick: () -> Unit = {},
    onCancelVoiceDictation: () -> Unit = {},
    spacebarCaretConfig: SpacebarCaretConfig = SpacebarCaretConfig(),
    onSpacebarCaretStep: (Boolean) -> Unit = {},
    onOpenSettingsTab: () -> Unit,
    onOpenConnectionTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isConnected = connectionState is ConnectionState.Connected
    var isTrackpadTouching by remember { mutableStateOf(false) }
    var isKeyboardTouching by remember { mutableStateOf(false) }
    val swapEnabled = !isTrackpadTouching && !isKeyboardTouching

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!isConnected) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenConnectionTab() },
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Text(
                    text = stringResource(R.string.banner_disconnected),
                    fontSize = 13.sp,
                    color = AndroidRemoteThemeTokens.colors.statusWarning,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        // Layout personalizado con identidad de composición fija (4 hijos):
        // [0] Teclado, [1] Barra intermedia, [2] Trackpad+Scroll, [3] Botones de mouse.
        // Trackpad y MouseButtonBar se mueven juntos como un único grupo visual al pulsar SWAP,
        // sin destruir ni recrear ningún composable.
        SwappableKeyboardTrackpadLayout(
            isSwapped = isWorkspaceSwapped,
            toolbarPosition = toolbarPosition,
            spacing = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            // Hijo 0: Teclado español alfanumérico / numérico-navegación
            RemoteKeyboardPanel(
                isConnected = isConnected,
                keyboardMode = keyboardMode,
                specialKeysPosition = specialKeysPosition,
                keyboardSize = keyboardSize,
                hapticConfig = hapticConfig,
                isWorkspaceSwapped = isWorkspaceSwapped,
                hapticDiagTestMode = hapticDiagTestMode,
                backspaceRepeatConfig = backspaceRepeatConfig,
                functionKeysConfig = functionKeysConfig,
                wordSuggestions = wordSuggestions,
                onSelectSuggestion = onSelectWordSuggestion,
                onLongPressSuggestion = onLongPressWordSuggestion,
                onShiftModeChanged = onShiftModeChanged,
                onAlphabeticTouchObserved = onAlphabeticTouchObserved,
                voiceDictationState = voiceDictationState,
                showTopMicrophoneButton = voiceMicrophonePosition.showInTopStrip,
                onMicrophoneClick = onMicrophoneClick,
                onCancelVoiceDictation = onCancelVoiceDictation,
                spacebarCaretConfig = spacebarCaretConfig,
                onSpacebarCaretStep = onSpacebarCaretStep,
                onKeyboardBackgrounded = onKeyboardBackgrounded,
                onTextInput = onKeyboardTextInput,
                onVirtualKey = onKeyboardVirtualKey,
                onHeldModifiersChanged = onKeyboardHeldModifiersChanged,
                sessionHeldModifierMask = sessionHeldModifierMask,
                keepModifiersOnAppSwitch = keepModifiersOnAppSwitch,
                onActiveTouchChanged = { isKeyboardTouching = it }
            )

            // Hijo 1: Barra intermedia siempre entre el grupo de teclado y el grupo de mouse
            WorkspaceToolbar(
                isConnected = isConnected,
                keyboardMode = keyboardMode,
                isWorkspaceSwapped = isWorkspaceSwapped,
                swapEnabled = swapEnabled,
                showMicrophoneButton = voiceMicrophonePosition.showInBottomToolbar,
                voiceDictationPhase = voiceDictationState.phase,
                onOpenSettings = onOpenSettingsTab,
                onProductivityAction = onProductivityAction,
                onToggleWorkspaceSwap = onToggleWorkspaceSwap,
                onMicrophoneClick = onMicrophoneClick,
                onToggleKeyboardMode = onToggleKeyboardMode
            )

            // Hijo 2: Trackpad + navegación Atrás/Adelante + franja vertical de scroll (con indicador flotante)
            TrackpadSurface(
                connectionState = connectionState,
                activeChannel = activeChannel,
                onTouchStart = onTouchStart,
                onFingerMove = onFingerMove,
                onTouchEnd = onTouchEnd,
                mouseHoldState = mouseHoldState,
                remoteInputStatus = remoteInputStatus,
                hapticConfig = hapticConfig,
                tapToClickEnabled = tapToClickEnabled,
                trackpadTapReleasesButtonsEnabled = trackpadTapReleasesButtonsEnabled,
                dragActivationMode = dragActivationMode,
                doubleTapProtectionIntervalMs = doubleTapProtectionIntervalMs,
                singleTouchHoldActivationMs = singleTouchHoldActivationMs,
                onNormalSingleTap = onNormalSingleTap,
                onPersistentDragLock = onPersistentDragLock,
                onReleaseLockedButtonTap = onReleaseLockedButtonTap,
                onScrollStart = onScrollStart,
                onVerticalScroll = onVerticalScroll,
                onScrollStep = onScrollStep,
                onScrollEnd = onScrollEnd,
                scrollArrowCancelKey = Triple(isWorkspaceSwapped, toolbarPosition, keyboardSize),
                navigationButtonsPosition = navigationButtonsPosition,
                leftHandedMode = leftHandedMode,
                onScrollArrowRepeatStart = onScrollArrowRepeatStart,
                onScrollArrowRepeatTick = onScrollArrowRepeatTick,
                onScrollArrowRepeatEnd = onScrollArrowRepeatEnd,
                onNavigateBack = onNavigateBack,
                onNavigateForward = onNavigateForward,
                onActiveTouchChanged = { isTrackpadTouching = it }
            )

            // Hijo 3: Botones LEFT / MIDDLE / RIGHT (se mueven siempre junto al trackpad)
            MouseButtonBar(
                isConnected = isConnected,
                mouseHoldState = mouseHoldState,
                holdDurationMs = buttonHoldDurationMs,
                onButtonQuickTap = onButtonQuickTap,
                onButtonHoldLock = onButtonHoldLock,
                hapticConfig = hapticConfig,
                leftHandedMode = leftHandedMode
            )
        }
    }
}

/**
 * Layout personalizado de 4 hijos en orden de composición fijo:
 * - [0]: Teclado (altura natural; compatible con escalado futuro en Etapa C5.2-C16)
 * - [1]: Barra de herramientas (altura natural)
 * - [2]: Trackpad + Scroll (ocupa exactamente el espacio vertical restante)
 * - [3]: Botones del mouse (altura natural; forma un único grupo visual con el trackpad)
 *
 * CENTER + Normal:  [0] Teclado -> [1] Barra -> [2] Trackpad -> [3] Botones
 * CENTER + Swapped: [2] Trackpad -> [3] Botones -> [1] Barra -> [0] Teclado
 * BOTTOM + Normal:  [0] Teclado -> [2] Trackpad -> [3] Botones -> [1] Barra
 * BOTTOM + Swapped: [2] Trackpad -> [3] Botones -> [0] Teclado -> [1] Barra
 */
@Composable
private fun SwappableKeyboardTrackpadLayout(
    isSwapped: Boolean,
    toolbarPosition: ToolbarPosition,
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
    ) { measurables, constraints ->
        require(measurables.size == 4) {
            "SwappableKeyboardTrackpadLayout expects exactly 4 children (Keyboard, Toolbar, Trackpad, MouseButtonBar)."
        }

        val spacingPx = spacing.roundToPx()
        val width = constraints.maxWidth
        val maxHeight = constraints.maxHeight

        val looseChildConstraints = constraints.copy(
            minWidth = width,
            maxWidth = width,
            minHeight = 0
        )

        val toolbarPlaceable = measurables[1].measure(looseChildConstraints)
        val mouseButtonsPlaceable = measurables[3].measure(looseChildConstraints)

        val totalSpacing = spacingPx * 3
        val minTrackpadHeightPx = 140.dp.roundToPx()
        val maxKeyboardHeightPx = if (constraints.hasBoundedHeight) {
            (maxHeight - toolbarPlaceable.height - mouseButtonsPlaceable.height - totalSpacing - minTrackpadHeightPx)
                .coerceAtLeast(0)
        } else {
            constraints.maxHeight
        }
        val keyboardConstraints = looseChildConstraints.copy(
            maxHeight = maxKeyboardHeightPx
        )
        val keyboardPlaceable = measurables[0].measure(keyboardConstraints)

        val remainingForTrackpad = (
            maxHeight -
                keyboardPlaceable.height -
                toolbarPlaceable.height -
                mouseButtonsPlaceable.height -
                totalSpacing
            ).coerceAtLeast(0)
        val trackpadConstraints = constraints.copy(
            minWidth = width,
            maxWidth = width,
            minHeight = remainingForTrackpad,
            maxHeight = remainingForTrackpad
        )
        val trackpadPlaceable = measurables[2].measure(trackpadConstraints)

        val layoutHeight = if (constraints.hasBoundedHeight) {
            maxHeight
        } else {
            keyboardPlaceable.height +
                toolbarPlaceable.height +
                trackpadPlaceable.height +
                mouseButtonsPlaceable.height +
                totalSpacing
        }

        layout(width, layoutHeight) {
            val ordered = when (toolbarPosition) {
                ToolbarPosition.CENTER -> if (!isSwapped) {
                    listOf(keyboardPlaceable, toolbarPlaceable, trackpadPlaceable, mouseButtonsPlaceable)
                } else {
                    listOf(trackpadPlaceable, mouseButtonsPlaceable, toolbarPlaceable, keyboardPlaceable)
                }

                ToolbarPosition.BOTTOM -> if (!isSwapped) {
                    listOf(keyboardPlaceable, trackpadPlaceable, mouseButtonsPlaceable, toolbarPlaceable)
                } else {
                    listOf(trackpadPlaceable, mouseButtonsPlaceable, keyboardPlaceable, toolbarPlaceable)
                }
            }

            var y = 0
            ordered.forEach { placeable ->
                placeable.placeRelative(0, y)
                y += placeable.height + spacingPx
            }
        }
    }
}

@Composable
private fun WifiConnectionScreen(
    viewModel: ConnectionViewModel,
    onRequestBluetoothPermissions: ((Boolean) -> Unit) -> Unit = { it(false) },
    onRequestBluetoothDiscoverable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val selectedChannel by viewModel.selectedChannel.collectAsState()
    val ipAddress by viewModel.ipAddress.collectAsState()
    val portText by viewModel.portText.collectAsState()
    val autoReconnect by viewModel.autoReconnect.collectAsState()
    val autoConnectSettings by viewModel.autoConnectSettings.collectAsState()
    val savedComputerProfile by viewModel.savedComputerProfile.collectAsState()
    val autoConnectStatus by viewModel.autoConnectStatus.collectAsState()
    val pairingDialogState by viewModel.pairingDialogState.collectAsState()
    val trustedReceivers by viewModel.trustedReceivers.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val discoveryState by viewModel.discoveryState.collectAsState()

    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.CONNECTION, viewModel)
    val connDestination by viewModel.connectionSettingsDestination.collectAsState()

    BackHandler(enabled = connDestination != ConnectionSettingsDestination.OVERVIEW) {
        viewModel.backToConnectionsOverview()
    }

    Column(
        modifier = modifier
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        pairingDialogState?.let { dialogState ->
            ThreeDigitPairingDialog(
                state = dialogState,
                onDigitTap = viewModel::onPairingDigitTap,
                onBackspace = viewModel::onPairingBackspace,
                onCancel = viewModel::cancelPairingDialog
            )
        }

        when (connDestination) {
            ConnectionSettingsDestination.OVERVIEW -> {
                ConnectionsOverviewScreen(
                    activeChannel = selectedChannel,
                    connectionState = connectionState,
                    onConfigureMethod = viewModel::openConnectionConfig,
                    onActivateMethod = viewModel::selectConnectionChannel
                )
            }

            ConnectionSettingsDestination.CONFIGURE_ESP32_USB -> {
                ConnectionDetailBackBar(
                    title = stringResource(R.string.channel_usb_esp32_hid),
                    onBack = viewModel::backToConnectionsOverview
                )
                UsbEsp32HidSettingsSection(viewModel = viewModel)
                BackgroundExecutionCard()
            }

            ConnectionSettingsDestination.CONFIGURE_USB_TETHERING -> {
                ConnectionDetailBackBar(
                    title = stringResource(R.string.channel_usb_windows_receiver),
                    onBack = viewModel::backToConnectionsOverview
                )
                UsbConnectionSettingsSection(viewModel = viewModel)
                BackgroundExecutionCard()
            }

            ConnectionSettingsDestination.CONFIGURE_BLUETOOTH -> {
                ConnectionDetailBackBar(
                    title = stringResource(R.string.channel_bluetooth),
                    onBack = viewModel::backToConnectionsOverview
                )
                BluetoothConnectionSettingsSection(
                    viewModel = viewModel,
                    onRequestBluetoothPermissions = onRequestBluetoothPermissions,
                    onRequestBluetoothDiscoverable = onRequestBluetoothDiscoverable
                )
                BackgroundExecutionCard()
            }

            ConnectionSettingsDestination.CONFIGURE_WIFI -> {
                val wifiConnectionState = WifiLiveStatusFilter.resolveLiveWifiState(selectedChannel, connectionState)
                val wifiAutoConnectStatus = WifiLiveStatusFilter.resolveLiveWifiAutoConnectStatus(selectedChannel, autoConnectStatus)
                val isWifiConnected = WifiLiveStatusFilter.isWifiLiveConnected(selectedChannel, connectionState)
                val isWifiBusyOrRetrying = WifiLiveStatusFilter.isWifiBusyOrRetrying(
                    selectedChannel,
                    connectionState,
                    autoConnectStatus
                )

                ConnectionDetailBackBar(
                    title = stringResource(R.string.channel_wifi),
                    onBack = viewModel::backToConnectionsOverview
                )

                // Aviso claro cuando otro transporte (p. ej. ESP32-S3 USB HID o Bluetooth) es el activo
                if (!WifiLiveStatusFilter.isWifiActive(selectedChannel)) {
                    val activeLabel = stringResource(
                        when (selectedChannel) {
                            ConnectionChannel.USB_ESP32_HID -> R.string.channel_usb_esp32_hid
                            ConnectionChannel.USB_WINDOWS_RECEIVER -> R.string.channel_usb_windows_receiver
                            ConnectionChannel.BLUETOOTH -> R.string.channel_bluetooth
                            ConnectionChannel.USB_ROOT_HID -> R.string.channel_usb_root_hid
                            ConnectionChannel.WIFI -> R.string.channel_wifi
                        }
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.wifi_hist_not_connected),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.wifi_hist_other_active, activeLabel),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Tarjeta de estado en vivo filtrado exclusivamente para Wi-Fi
                ConnectionStatusCard(
                    connectionState = wifiConnectionState,
                    autoConnectStatus = wifiAutoConnectStatus
                )

                // Sección de conexión automática y último computador guardado (claramente histórico cuando Wi-Fi no está conectado)
                val savedIsTrusted = savedComputerProfile?.receiverId?.takeIf { it.isNotBlank() }?.let { rid ->
                    trustedReceivers.any { it.receiverId.equals(rid, ignoreCase = true) }
                } == true
                AutomaticConnectionSection(
                    settings = autoConnectSettings,
                    savedProfile = savedComputerProfile,
                    savedIsTrusted = savedIsTrusted,
                    isWifiLiveConnected = isWifiConnected,
                    onToggleRemember = viewModel::updateRememberLastComputer,
                    onToggleAutoConnectOnLaunch = viewModel::updateAutoConnectOnLaunch,
                    onForgetSavedComputer = viewModel::forgetSavedComputer,
                    onRemoveTrustedComputer = { rid -> viewModel.removeTrustedComputer(rid) }
                )

                // Sección de descubrimiento automático en la red local ("BUSCAR PC")
                PcDiscoverySection(
                    discoveryState = discoveryState,
                    isConnected = isWifiConnected,
                    onSearchClick = viewModel::searchPcsInNetwork,
                    onSelectPc = viewModel::selectAndConnectPc
                )

                // Configuración Manual de IP y Puerto del PC (conservada como alternativa)
                Card(
                    modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.conn_manual_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                OutlinedTextField(
                    value = ipAddress,
                    onValueChange = viewModel::updateIpAddress,
                    enabled = !isWifiConnected && !isWifiBusyOrRetrying,
                    label = { Text(stringResource(R.string.conn_manual_ip_label), fontSize = 15.sp) },
                    placeholder = { Text(stringResource(R.string.conn_manual_ip_placeholder)) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = portText,
                    onValueChange = viewModel::updatePortText,
                    enabled = !isWifiConnected && !isWifiBusyOrRetrying,
                    label = { Text(stringResource(R.string.conn_manual_port_label), fontSize = 15.sp) },
                    placeholder = { Text("45678") },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.conn_manual_auto_reconnect_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.conn_manual_auto_reconnect_desc),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = autoReconnect,
                        onCheckedChange = viewModel::updateAutoReconnect
                    )
                }
            }
        }

        BackgroundExecutionCard()

        Spacer(modifier = Modifier.weight(1f, fill = false))

        if (!isWifiConnected && !isWifiBusyOrRetrying) {
            Button(
                onClick = viewModel::connectWifi,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text(
                    text = stringResource(R.string.conn_btn_connect_wifi),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        } else {
            OutlinedButton(
                onClick = viewModel::disconnectWifi,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = AndroidRemoteThemeTokens.colors.statusError
                )
            ) {
                Text(
                    text = stringResource(if (isWifiConnected) R.string.conn_btn_disconnect else R.string.conn_btn_cancel),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
            }
        }
    }
}

@Composable
private fun ConnectionModalityOverviewCard(
    selectedChannel: ConnectionChannel
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.conn_modality_title),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.conn_modality_active, stringResource(selectedChannel.labelRes())),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PcDiscoverySection(
    discoveryState: PcDiscoveryState,
    isConnected: Boolean,
    onSearchClick: () -> Unit,
    onSelectPc: (DiscoveredPc) -> Unit
) {
    val isSearching = discoveryState is PcDiscoveryState.Searching

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.conn_discovery_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Button(
                onClick = onSearchClick,
                enabled = !isSearching,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            ) {
                if (isSearching) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.conn_discovery_searching_btn),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    val buttonLabel = stringResource(
                        when (discoveryState) {
                            is PcDiscoveryState.Empty,
                            is PcDiscoveryState.Error,
                            is PcDiscoveryState.Results -> R.string.conn_discovery_search_again_btn
                            is PcDiscoveryState.Idle,
                            is PcDiscoveryState.Searching -> R.string.conn_discovery_search_btn
                        }
                    )
                    Text(
                        text = buttonLabel,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            when (discoveryState) {
                is PcDiscoveryState.Idle -> {
                    Text(
                        text = stringResource(R.string.conn_discovery_idle_desc),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is PcDiscoveryState.Searching -> {
                    Text(
                        text = stringResource(R.string.conn_discovery_searching_desc),
                        fontSize = 15.sp,
                        color = AndroidRemoteThemeTokens.colors.statusWarning,
                        fontWeight = FontWeight.Medium
                    )
                    if (discoveryState.partialResults.isNotEmpty()) {
                        DiscoveredPcList(
                            devices = discoveryState.partialResults,
                            isConnected = isConnected,
                            onSelectPc = onSelectPc
                        )
                    }
                }

                is PcDiscoveryState.Results -> {
                    Text(
                        text = stringResource(R.string.conn_discovery_results_title, discoveryState.devices.size),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = AndroidRemoteThemeTokens.colors.statusConnected
                    )
                    DiscoveredPcList(
                        devices = discoveryState.devices,
                        isConnected = isConnected,
                        onSelectPc = onSelectPc
                    )
                }

                is PcDiscoveryState.Empty -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.conn_discovery_empty_title),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = AndroidRemoteThemeTokens.colors.statusWarning
                            )
                            Text(
                                text = stringResource(R.string.conn_discovery_empty_desc),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                is PcDiscoveryState.Error -> {
                    Text(
                        text = discoveryState.message,
                        fontSize = 15.sp,
                        color = AndroidRemoteThemeTokens.colors.statusError
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveredPcList(
    devices: List<DiscoveredPc>,
    isConnected: Boolean,
    onSelectPc: (DiscoveredPc) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (pc in devices) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelectPc(pc) },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = pc.pcName,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.conn_discovery_pc_meta, pc.ipAddress, pc.tcpPort),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = stringResource(if (isConnected) R.string.conn_discovery_action_switch else R.string.conn_discovery_action_connect),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun AutomaticConnectionSection(
    settings: AutoConnectSettings,
    savedProfile: SavedComputerProfile?,
    savedIsTrusted: Boolean,
    isWifiLiveConnected: Boolean = false,
    onToggleRemember: (Boolean) -> Unit,
    onToggleAutoConnectOnLaunch: (Boolean) -> Unit,
    onForgetSavedComputer: () -> Unit,
    onRemoveTrustedComputer: (String) -> Unit
) {
    var showForgetConfirmDialog by remember { mutableStateOf(false) }
    var showRemoveTrustConfirmDialog by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.conn_auto_section_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Ajuste 1: Recordar último computador
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.conn_auto_remember_title),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.conn_auto_remember_desc),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.rememberLastComputer,
                    onCheckedChange = onToggleRemember
                )
            }

            // Ajuste 2: Conectar automáticamente al abrir (deshabilitado si Recordar está desactivado)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (settings.rememberLastComputer) 1f else 0.45f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.conn_auto_launch_title),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.conn_auto_launch_desc),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.rememberLastComputer && settings.autoConnectOnLaunch,
                    enabled = settings.rememberLastComputer,
                    onCheckedChange = onToggleAutoConnectOnLaunch
                )
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
            )

            // Información compacta del último computador guardado (etiquetado claramente como historial si Wi-Fi no está conectado)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(
                        if (isWifiLiveConnected) R.string.conn_saved_pc_title else R.string.wifi_hist_last_computer_title
                    ),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (savedProfile == null) {
                    Text(
                        text = stringResource(R.string.conn_saved_pc_empty),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val channelLabel = stringResource(
                        when (savedProfile.connectionType.uppercase()) {
                            ConnectionChannel.BLUETOOTH.name -> R.string.channel_bluetooth
                            ConnectionChannel.USB_ROOT_HID.name -> R.string.channel_usb_root_hid
                            ConnectionChannel.USB_WINDOWS_RECEIVER.name -> R.string.channel_usb_windows_receiver
                            else -> R.string.channel_wifi
                        }
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = savedProfile.displayName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(
                                    R.string.conn_saved_pc_meta,
                                    savedProfile.ipAddress,
                                    savedProfile.tcpPort,
                                    channelLabel
                                ),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { showForgetConfirmDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(top = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = AndroidRemoteThemeTokens.colors.statusError
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.conn_saved_pc_forget_btn),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (savedIsTrusted && savedProfile.receiverId.isNotBlank()) {
                        OutlinedButton(
                            onClick = { showRemoveTrustConfirmDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .padding(top = 4.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = AndroidRemoteThemeTokens.colors.statusWarning
                            )
                        ) {
                            Text(
                                text = stringResource(R.string.conn_remove_trust_btn),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    if (showForgetConfirmDialog && savedProfile != null) {
        AlertDialog(
            onDismissRequest = { showForgetConfirmDialog = false },
            title = {
                Text(text = stringResource(R.string.conn_saved_pc_forget_dialog_title))
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.conn_saved_pc_forget_dialog_msg,
                        savedProfile.displayName
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForgetConfirmDialog = false
                        onForgetSavedComputer()
                    }
                ) {
                    Text(
                        text = stringResource(R.string.conn_saved_pc_forget_confirm),
                        color = AndroidRemoteThemeTokens.colors.statusError,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showForgetConfirmDialog = false }) {
                    Text(text = stringResource(R.string.conn_saved_pc_forget_cancel))
                }
            }
        )
    }

    if (showRemoveTrustConfirmDialog && savedProfile != null && savedProfile.receiverId.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { showRemoveTrustConfirmDialog = false },
            title = { Text(text = stringResource(R.string.conn_remove_trust_dialog_title)) },
            text = {
                Text(text = stringResource(R.string.conn_remove_trust_dialog_msg, savedProfile.displayName))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveTrustConfirmDialog = false
                        onRemoveTrustedComputer(savedProfile.receiverId)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.conn_remove_trust_confirm),
                        color = AndroidRemoteThemeTokens.colors.statusError,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveTrustConfirmDialog = false }) {
                    Text(text = stringResource(R.string.conn_saved_pc_forget_cancel))
                }
            }
        )
    }
}

@Composable
private fun ConnectionStatusCard(
    connectionState: ConnectionState,
    autoConnectStatus: AutoConnectStatus = AutoConnectStatus.Idle
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val (indicatorColor, titleText, detailText) = when {
        autoConnectStatus is AutoConnectStatus.SearchingSaved && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_reconnecting_title),
            stringResource(R.string.conn_auto_status_searching)
        )
        autoConnectStatus is AutoConnectStatus.Reconnecting && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_reconnecting_title),
            stringResource(R.string.conn_auto_status_reconnecting)
        )
        autoConnectStatus is AutoConnectStatus.WaitingForComputer && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_waiting_computer_title),
            stringResource(R.string.conn_auto_status_waiting_computer)
        )
        autoConnectStatus is AutoConnectStatus.WaitingForWifi && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_waiting_wifi_title),
            stringResource(R.string.conn_auto_status_waiting_wifi)
        )
        autoConnectStatus is AutoConnectStatus.ManuallyDisconnected && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusDisconnected,
            stringResource(R.string.conn_status_manual_disconnect_title),
            stringResource(R.string.conn_auto_status_manual_disconnect)
        )
        autoConnectStatus is AutoConnectStatus.ConnectingLast && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.status_connecting),
            stringResource(R.string.conn_auto_status_connecting)
        )
        connectionState is ConnectionState.Connected -> Triple(
            extColors.statusConnected,
            stringResource(R.string.conn_status_connected_title),
            if (autoConnectStatus is AutoConnectStatus.ConnectedTo) {
                stringResource(R.string.conn_auto_status_connected, autoConnectStatus.computerName)
            } else {
                stringResource(R.string.conn_status_connected_detail, connectionState.target, connectionState.serverInfo)
            }
        )
        connectionState is ConnectionState.Error && connectionState.isCertificateMismatch -> Triple(
            extColors.statusError,
            stringResource(R.string.conn_status_cert_mismatch_title),
            stringResource(R.string.conn_status_cert_mismatch_detail)
        )
        autoConnectStatus is AutoConnectStatus.IdentityMismatch && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusError,
            stringResource(R.string.conn_status_cert_mismatch_title),
            stringResource(R.string.conn_status_cert_mismatch_detail)
        )
        connectionState is ConnectionState.Error && connectionState.isAuthRequired -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_pairing_required_title),
            stringResource(R.string.conn_status_pairing_required_detail)
        )
        autoConnectStatus is AutoConnectStatus.PairingRequired && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_pairing_required_title),
            stringResource(R.string.conn_status_pairing_required_detail)
        )
        connectionState is ConnectionState.Error && connectionState.isServerBusy -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_busy_title),
            stringResource(R.string.conn_status_server_busy)
        )
        autoConnectStatus is AutoConnectStatus.ServerBusy && connectionState !is ConnectionState.Connected -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_busy_title),
            stringResource(R.string.conn_status_server_busy)
        )
        autoConnectStatus is AutoConnectStatus.Unavailable && connectionState !is ConnectionState.Connecting -> Triple(
            extColors.statusDisconnected,
            stringResource(R.string.conn_status_disconnected_title),
            stringResource(R.string.conn_auto_status_unavailable)
        )
        connectionState is ConnectionState.Disconnected -> Triple(
            extColors.statusDisconnected,
            stringResource(R.string.conn_status_disconnected_title),
            stringResource(R.string.conn_status_disconnected_detail)
        )
        connectionState is ConnectionState.Connecting -> Triple(
            extColors.statusWarning,
            stringResource(R.string.conn_status_connecting_title, connectionState.attempt),
            stringResource(R.string.conn_status_connecting_detail, connectionState.target)
        )
        connectionState is ConnectionState.Error -> Triple(
            extColors.statusError,
            stringResource(if (connectionState.isRetrying) R.string.conn_status_error_retrying_title else R.string.conn_status_error_title),
            connectionState.message
        )
        else -> Triple(
            extColors.statusDisconnected,
            stringResource(R.string.conn_status_disconnected_title),
            stringResource(R.string.conn_status_disconnected_detail)
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(indicatorColor)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = titleText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = indicatorColor
                )
                Text(
                    text = detailText,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun PingTestSection(
    isConnected: Boolean,
    pingState: PingState,
    onSendPing: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val statusLine = when (pingState) {
                is PingState.Idle -> stringResource(R.string.conn_ping_idle)
                is PingState.Sending -> stringResource(R.string.conn_ping_sending)
                is PingState.PongReceived ->
                    stringResource(R.string.conn_ping_pong, pingState.latencyMs, pingState.timeFormatted, pingState.totalPongs)
                is PingState.Failed -> stringResource(R.string.conn_ping_failed, pingState.reason)
            }

            Text(
                text = stringResource(R.string.conn_ping_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = statusLine,
                fontSize = 15.sp,
                color = when (pingState) {
                    is PingState.PongReceived -> AndroidRemoteThemeTokens.colors.statusConnected
                    is PingState.Failed -> AndroidRemoteThemeTokens.colors.statusError
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            Button(
                onClick = onSendPing,
                enabled = isConnected && pingState !is PingState.Sending,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
            ) {
                Text(
                    text = stringResource(R.string.conn_ping_btn),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
