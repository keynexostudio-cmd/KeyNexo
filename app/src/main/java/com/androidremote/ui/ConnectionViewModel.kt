package com.androidremote.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbDevice
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.androidremote.R
import com.androidremote.data.security.DeviceKeystoreManager
import com.androidremote.data.security.PairingCryptoClient
import com.androidremote.data.security.PairingResult
import com.androidremote.data.security.TrustedBluetoothHostStore
import com.androidremote.data.security.TrustedReceiverRecord
import com.androidremote.data.security.TrustedReceiverStore
import com.androidremote.data.transport.ActiveTransportRouter
import com.androidremote.data.transport.BluetoothHidTransport
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.DiscoveredPc
import com.androidremote.data.transport.LanPcDiscovery
import com.androidremote.data.transport.PcDiscoveryState
import com.androidremote.data.transport.PingState
import com.androidremote.data.transport.RemoteInputStatus
import com.androidremote.data.transport.RemoteTransport
import com.androidremote.data.transport.UsbAutoReconnectController
import com.androidremote.data.transport.UsbEsp32HidTransport
import com.androidremote.data.transport.UsbEsp32TransportStats
import com.androidremote.data.usb.AndroidUsbCh343Manager
import com.androidremote.data.usb.UsbEsp32AutoConnectCoordinator
import com.androidremote.data.usb.UsbEsp32AutoConnectStatus
import com.androidremote.data.usb.UsbEsp32Protocol
import com.androidremote.data.usb.UsbHostCh343UiSnapshot
import com.androidremote.data.transport.UsbAutoReconnectStatus
import com.androidremote.data.transport.UsbInterfaceSnapshot
import com.androidremote.data.transport.UsbNetworkDetector
import com.androidremote.data.transport.UsbPcDiscovery
import com.androidremote.data.transport.WifiTcpTransport
import com.androidremote.data.voice.AndroidSpeechRecognizerController
import com.androidremote.data.voice.ResolvedSpeechEnginePlan
import com.androidremote.domain.connection.AutoReconnectCoordinator
import com.androidremote.domain.connection.ReconnectDecision
import com.androidremote.domain.connection.ReconnectFailureKind
import com.androidremote.domain.connection.ReconnectUiState
import com.androidremote.domain.hid.BluetoothHidDiagnosticsState
import com.androidremote.domain.hid.BondedBluetoothHost
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidQosMode
import com.androidremote.domain.hid.HidReportFrequency
import com.androidremote.domain.hid.HidSchedulingMode
import com.androidremote.domain.hid.SavedBluetoothProfile
import com.androidremote.domain.hid.ScrollPipelineTelemetry
import com.androidremote.domain.hid.SpeedBreakdownSnapshot
import com.androidremote.domain.hid.SpeedBucketSnapshot
import com.androidremote.domain.hid.SpeedBucketedTelemetry
import com.androidremote.domain.hid.TouchAndProcessorTelemetry
import com.androidremote.domain.input.ConstantSpeedMotionGenerator
import com.androidremote.domain.input.ConstantSpeedTestConfig
import com.androidremote.domain.input.FunctionKeysController
import com.androidremote.domain.input.MovementSuppressionReason
import com.androidremote.domain.input.PointerMovementProcessor
import com.androidremote.domain.input.LeftHandedModePolicy
import com.androidremote.domain.input.TrackpadTapGestureController
import com.androidremote.domain.keyboard.AdaptiveTouchConfig
import com.androidremote.domain.keyboard.AdaptiveTouchOffsetModel
import com.androidremote.domain.keyboard.EducationalDictionaryEntry
import com.androidremote.domain.keyboard.EducationalDictionaryRepository
import com.androidremote.domain.keyboard.HybridVocabularyLearner
import com.androidremote.domain.keyboard.KeyTouchSample
import com.androidremote.domain.keyboard.KeyboardPredictionConfig
import com.androidremote.domain.keyboard.KeyboardPredictionCoordinator
import com.androidremote.domain.keyboard.KeyboardShiftMode
import com.androidremote.domain.keyboard.LocalPersonalDictionary
import com.androidremote.domain.keyboard.ModifierStateModel
import com.androidremote.domain.keyboard.OfflineBilingualPredictionEngine
import com.androidremote.domain.keyboard.PersonalWordEntry
import com.androidremote.domain.keyboard.PredictionLanguage
import com.androidremote.domain.keyboard.RemoteTypingContextTracker
import com.androidremote.domain.keyboard.SpacebarCaretConfig
import com.androidremote.domain.keyboard.SpacebarCaretSensitivity
import com.androidremote.domain.keyboard.SuggestionLifecycleDiagnostic
import com.androidremote.domain.keyboard.TouchCorrectionStrength
import com.androidremote.domain.keyboard.WordSuggestion
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import com.androidremote.domain.voice.DictationInsertionStatus
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.SpeechErrorDetail
import com.androidremote.domain.voice.SpeechRecoveryAction
import com.androidremote.domain.voice.VoiceDictationError
import com.androidremote.domain.voice.VoiceDictationInserter
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationStateMachine
import com.androidremote.domain.voice.VoiceDictationUiState
import com.androidremote.domain.voice.VoiceRecognitionCapability
import com.androidremote.domain.voice.VoiceSegmentCommitCoordinator
import com.androidremote.domain.model.FunctionKeysConfig
import kotlin.random.Random
import com.androidremote.domain.model.AppAccentTheme
import com.androidremote.domain.model.AppAppearanceMode
import com.androidremote.domain.model.AppLanguage
import com.androidremote.domain.model.AutoConnectSettings
import com.androidremote.domain.model.AutoConnectStatus
import com.androidremote.domain.model.BackspaceRepeatConfig
import com.androidremote.domain.model.DragReleaseMethod
import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.HapticDiagTestMode
import com.androidremote.domain.model.HapticEngine
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.HapticIntensity
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.legal.EulaAcceptanceManager
import com.androidremote.domain.legal.EulaAcceptanceState
import com.androidremote.domain.model.HapticScope
import com.androidremote.domain.model.KeyboardHapticTriggerMode
import com.androidremote.domain.model.KeyboardMode
import com.androidremote.domain.model.KeyboardSize
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.MouseHoldState
import com.androidremote.domain.model.NavigationButtonsPosition
import com.androidremote.service.RemoteConnectionService
import com.androidremote.domain.model.PointerInertiaConfig
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.domain.model.ProductivityAction
import com.androidremote.domain.model.SavedComputerProfile
import com.androidremote.domain.model.SettingsTabId
import com.androidremote.domain.model.SpecialKeysPosition
import com.androidremote.domain.model.ToolbarPosition
import com.androidremote.domain.model.VoiceMicrophonePosition
import com.androidremote.domain.model.TransportPointerCalibration
import com.androidremote.domain.model.IndependentTransportCalibrationManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Dialog state for long-pressed suggestion inspection (Phase D.4.3 Checkpoint B).
 * Always rendered as an overlay dialog so the trackpad and keyboard geometry never change.
 */
sealed class WordInspectionDialogState {
    data class EducationalExplanation(
        val word: String,
        val entry: EducationalDictionaryEntry?
    ) : WordInspectionDialogState()

    data class ConfirmAddUnknownWord(
        val word: String
    ) : WordInspectionDialogState()
}

class ConnectionViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    // --- Puente hacia el servicio en primer plano (propietario real de la conexión TCP) ---
    private val appContext: Application = application
    private val transportRef = MutableStateFlow<RemoteTransport?>(null)
    private val routerRef = MutableStateFlow<ActiveTransportRouter?>(null)
    private val wifiTransportRef = MutableStateFlow<WifiTcpTransport?>(null)
    private val usbTransportRef = MutableStateFlow<WifiTcpTransport?>(null)
    private val bluetoothTransportRef = MutableStateFlow<BluetoothHidTransport?>(null)
    private val usbEsp32HidTransportRef = MutableStateFlow<UsbEsp32HidTransport?>(null)
    private val _usbEsp32TransportStats = MutableStateFlow(UsbEsp32TransportStats())
    val usbEsp32TransportStats: StateFlow<UsbEsp32TransportStats> = _usbEsp32TransportStats.asStateFlow()

    private val _usbEsp32AutoConnect = MutableStateFlow(
        prefs.getBoolean(KEY_USB_ESP32_AUTO_CONNECT, true)
    )
    val usbEsp32AutoConnect: StateFlow<Boolean> = _usbEsp32AutoConnect.asStateFlow()

    private val _connectionSettingsDestination = MutableStateFlow(
        ConnectionSettingsDestination.fromPrefValue(prefs.getString(KEY_CONNECTION_SETTINGS_DEST, null))
    )
    val connectionSettingsDestination: StateFlow<ConnectionSettingsDestination> =
        _connectionSettingsDestination.asStateFlow()

    private val _voiceMicrophonePosition = MutableStateFlow(
        VoiceMicrophonePosition.fromPrefValue(prefs.getString(KEY_VOICE_MIC_POSITION, null))
    )
    val voiceMicrophonePosition: StateFlow<VoiceMicrophonePosition> =
        _voiceMicrophonePosition.asStateFlow()

    private val _developerToolsEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_DEVELOPER_TOOLS_ENABLED, false)
    )
    val developerToolsEnabled: StateFlow<Boolean> = _developerToolsEnabled.asStateFlow()

    private val eulaAcceptanceManager = EulaAcceptanceManager(
        initialAcceptedVersion = prefs.getInt(KEY_EULA_ACCEPTED_VERSION, 0),
        persistAcceptedVersion = { version ->
            prefs.edit().putInt(KEY_EULA_ACCEPTED_VERSION, version).apply()
        }
    )
    private val _eulaState = MutableStateFlow(eulaAcceptanceManager.currentState)
    val eulaState: StateFlow<EulaAcceptanceState> = _eulaState.asStateFlow()

    fun acceptEula() {
        _eulaState.value = eulaAcceptanceManager.acceptCurrentTerms()
        onAppResumed()
    }

    fun declineEula() {
        _eulaState.value = eulaAcceptanceManager.declineCurrentTerms()
    }

    private val usbEsp32Ch343Manager = AndroidUsbCh343Manager(application)
    val usbEsp32Ch343Snapshot: StateFlow<UsbHostCh343UiSnapshot> = usbEsp32Ch343Manager.snapshot
    private val usbEsp32AutoConnectCoordinator = UsbEsp32AutoConnectCoordinator(
        isUsbHostSupported = { usbEsp32Ch343Manager.snapshot.value.usbHostSupported },
        findCh343Device = { usbEsp32Ch343Manager.refreshDetectedDevice() },
        requestPermissionAction = { usbEsp32Ch343Manager.requestPermissionForDetectedDevice() },
        connectAction = { startUsbEsp32HidForegroundService() },
        currentConnectionState = { _connectionState.value }
    )
    val usbEsp32AutoConnectStatus: StateFlow<UsbEsp32AutoConnectStatus> = usbEsp32AutoConnectCoordinator.status
    private var usbEsp32DiagJob: Job? = null
    private val touchProcTelemetry = TouchAndProcessorTelemetry()
    private val scrollGestureTelemetry = ScrollPipelineTelemetry()
    private val speedStageABTelemetry = SpeedBucketedTelemetry()
    private val _bluetoothDiagnostics = MutableStateFlow(BluetoothHidDiagnosticsState())
    val bluetoothDiagnostics: StateFlow<BluetoothHidDiagnosticsState> = _bluetoothDiagnostics.asStateFlow()
    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    private val _pingState = MutableStateFlow<PingState>(PingState.Idle)
    private val _remoteInputStatus = MutableStateFlow(RemoteInputStatus.NORMAL)
    val remoteInputStatus: StateFlow<RemoteInputStatus> = _remoteInputStatus.asStateFlow()

    // Estado de botones retenidos (LMB, MMB, RMB). Se reinicia siempre que se pierde la conexión.
    private val _mouseHoldState = MutableStateFlow(MouseHoldState())
    val mouseHoldState: StateFlow<MouseHoldState> = _mouseHoldState.asStateFlow()
    private var lastButtonToggleMs = 0L
    private var lastProductivityActionMs = 0L
    private var lastWorkspaceSwapMs = 0L

    // Marcas de tiempo (elapsedRealtime) independientes del primer toque de liberación
    // para LEFT y RIGHT en modo Double Tap; 0L significa que no hay primer toque pendiente.
    private var pendingLeftReleaseFirstTapMs = 0L
    private var pendingRightReleaseFirstTapMs = 0L

    // Acumulador decimal de unidades de rueda (WHEEL_DELTA) para scroll continuo y suave.
    private var scrollResidualWheelUnits = 0f
    private var arrowScrollResidualWheelUnits = 0f
    private var lastNavigationActionTimeMs = 0L

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? RemoteConnectionService.LocalBinder
            val router = binder?.router
            val bt = binder?.bluetoothTransport
            routerRef.value = router
            wifiTransportRef.value = binder?.wifiTransport
            usbTransportRef.value = binder?.usbTransport
            bluetoothTransportRef.value = bt
            val esp32 = binder?.usbEsp32HidTransport
            esp32?.keyboardLayout = _hidKeyboardLayout.value
            usbEsp32HidTransportRef.value = esp32
            router?.switchChannelSafely(_selectedChannel.value)
            bt?.refreshDiagnostics()
            transportRef.value = binder?.transport
            usbEsp32AutoConnectCoordinator.onAppOrServiceReady()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            routerRef.value = null
            usbTransportRef.value = null
            bluetoothTransportRef.value = null
            usbEsp32HidTransportRef.value = null
            transportRef.value = null
        }
    }
    private var isServiceBound = false
    private val lanDiscovery = LanPcDiscovery(application.applicationContext, viewModelScope)
    private val _usbIpAddress = MutableStateFlow(prefs.getString(KEY_USB_IP, "").orEmpty())
    val usbIpAddress: StateFlow<String> = _usbIpAddress.asStateFlow()
    private val _usbPortText = MutableStateFlow(prefs.getString(KEY_USB_PORT, DEFAULT_PORT).orEmpty())
    val usbPortText: StateFlow<String> = _usbPortText.asStateFlow()
    private val usbDiscovery = UsbPcDiscovery(
        scope = viewModelScope,
        cachedUsbIpProvider = { _usbIpAddress.value.trim().takeIf { it.isNotEmpty() } }
    )
    val usbDiscoveryState: StateFlow<PcDiscoveryState> = usbDiscovery.discoveryState
    val usbInterfaceSnapshot: StateFlow<UsbInterfaceSnapshot> = usbDiscovery.usbInterface
    private val _usbAutoReconnect = MutableStateFlow(prefs.getBoolean(KEY_USB_AUTO_RECONNECT, true))
    val usbAutoReconnect: StateFlow<Boolean> = _usbAutoReconnect.asStateFlow()
    private val usbAutoReconnectController = UsbAutoReconnectController(
        scope = viewModelScope,
        interfaceDetector = { usbDiscovery.refreshUsbInterface() },
        discoverReceiver = { expectedId -> usbDiscovery.findUsbReceiver(expectedReceiverId = expectedId) },
        expectedReceiverIdProvider = {
            trustStore.getAllTrustedReceivers().singleOrNull()?.receiverId
        },
        connectAction = { pc -> selectAndConnectUsbPc(pc) },
        isConnected = {
            _selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER &&
                _connectionState.value is ConnectionState.Connected
        },
        isConnecting = {
            _selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER &&
                _connectionState.value is ConnectionState.Connecting
        }
    )
    val usbAutoReconnectStatus: StateFlow<UsbAutoReconnectStatus> = usbAutoReconnectController.status
    private var usbSystemReceiver: android.content.BroadcastReceiver? = null

    private val initialPointerConfig = loadPointerConfigFromPrefs()
    private val pointerProcessor = PointerMovementProcessor(initialPointerConfig)

    private val _pointerConfig = MutableStateFlow(initialPointerConfig)
    val pointerConfig: StateFlow<PointerMovementConfig> = _pointerConfig.asStateFlow()

    private val _accentTheme = MutableStateFlow(loadAccentThemeFromPrefs())
    val accentTheme: StateFlow<AppAccentTheme> = _accentTheme.asStateFlow()

    private val _appearanceMode = MutableStateFlow(loadAppearanceModeFromPrefs())
    val appearanceMode: StateFlow<AppAppearanceMode> = _appearanceMode.asStateFlow()

    private val _appLanguage = MutableStateFlow(loadAppLanguageFromPrefs())
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _keyboardMode = MutableStateFlow(KeyboardMode.ALPHANUMERIC)
    val keyboardMode: StateFlow<KeyboardMode> = _keyboardMode.asStateFlow()

    private val _isWorkspaceSwapped = MutableStateFlow(loadWorkspaceSwappedFromPrefs())
    val isWorkspaceSwapped: StateFlow<Boolean> = _isWorkspaceSwapped.asStateFlow()

    private val _specialKeysPosition = MutableStateFlow(loadSpecialKeysPositionFromPrefs())
    val specialKeysPosition: StateFlow<SpecialKeysPosition> = _specialKeysPosition.asStateFlow()

    private val _toolbarPosition = MutableStateFlow(loadToolbarPositionFromPrefs())
    val toolbarPosition: StateFlow<ToolbarPosition> = _toolbarPosition.asStateFlow()

    private val _keyboardSize = MutableStateFlow(loadKeyboardSizeFromPrefs())
    val keyboardSize: StateFlow<KeyboardSize> = _keyboardSize.asStateFlow()

    private val _lastSettingsTab = MutableStateFlow(loadLastSettingsTabFromPrefs())
    val lastSettingsTab: StateFlow<SettingsTabId> = _lastSettingsTab.asStateFlow()

    private val settingsScrollPositions: MutableMap<SettingsTabId, Int> = mutableMapOf(
        SettingsTabId.CONNECTION to prefs.getInt(KEY_SCROLL_CONNECTION, 0).coerceAtLeast(0),
        SettingsTabId.MOUSE to prefs.getInt(KEY_SCROLL_MOUSE, 0).coerceAtLeast(0),
        SettingsTabId.KEYBOARD to prefs.getInt(KEY_SCROLL_KEYBOARD, 0).coerceAtLeast(0),
        SettingsTabId.APPEARANCE to prefs.getInt(KEY_SCROLL_APPEARANCE, 0).coerceAtLeast(0),
        SettingsTabId.ABOUT to prefs.getInt(KEY_SCROLL_ABOUT, 0).coerceAtLeast(0)
    )

    private val _hapticConfig = MutableStateFlow(loadHapticConfigFromPrefs())
    val hapticConfig: StateFlow<HapticFeedbackConfig> = _hapticConfig.asStateFlow()

    private val _backspaceRepeatConfig = MutableStateFlow(loadBackspaceRepeatConfigFromPrefs())
    val backspaceRepeatConfig: StateFlow<BackspaceRepeatConfig> = _backspaceRepeatConfig.asStateFlow()

    private val _functionKeysConfig = MutableStateFlow(loadFunctionKeysConfigFromPrefs())
    val functionKeysConfig: StateFlow<FunctionKeysConfig> = _functionKeysConfig.asStateFlow()

    private val _keyboardPredictionConfig = MutableStateFlow(loadKeyboardPredictionConfigFromPrefs())
    val keyboardPredictionConfig: StateFlow<KeyboardPredictionConfig> = _keyboardPredictionConfig.asStateFlow()
    private val _adaptiveTouchConfig = MutableStateFlow(loadAdaptiveTouchConfigFromPrefs())
    val adaptiveTouchConfig: StateFlow<AdaptiveTouchConfig> = _adaptiveTouchConfig.asStateFlow()
    private val _spacebarCaretConfig = MutableStateFlow(loadSpacebarCaretConfigFromPrefs())
    val spacebarCaretConfig: StateFlow<SpacebarCaretConfig> = _spacebarCaretConfig.asStateFlow()

    private val _keepModifiersOnAppSwitch = MutableStateFlow(
        prefs.getBoolean(KEY_KEEP_MODIFIERS_ON_APP_SWITCH, true)
    )
    val keepModifiersOnAppSwitch: StateFlow<Boolean> = _keepModifiersOnAppSwitch.asStateFlow()

    private val _activeHeldModifierMask = MutableStateFlow(0)
    val activeHeldModifierMask: StateFlow<Int> = _activeHeldModifierMask.asStateFlow()
    private val adaptiveTouchOffsetModel = AdaptiveTouchOffsetModel(
        initialSerialized = prefs.getString(KEY_ADAPTIVE_TOUCH_OFFSETS, "").orEmpty(),
        onPersist = { serialized ->
            prefs.edit().putString(KEY_ADAPTIVE_TOUCH_OFFSETS, serialized).apply()
        }
    )
    private val _adaptiveTouchSampleCount = MutableStateFlow(adaptiveTouchOffsetModel.sampleCount)
    val adaptiveTouchSampleCount: StateFlow<Int> = _adaptiveTouchSampleCount.asStateFlow()
    private val predictionEngine = OfflineBilingualPredictionEngine()
    private val personalDictionary = LocalPersonalDictionary(
        initialEnabled = prefs.getBoolean(KEY_PERSONAL_DICT_ENABLED, false),
        initialSerialized = prefs.getString(KEY_PERSONAL_DICT_WORDS, "").orEmpty(),
        isOrdinaryBaseWord = { word ->
            predictionEngine.isKnownWord(word, PredictionLanguage.SPANISH_FIRST)
        },
        onPersist = { serialized ->
            prefs.edit().putString(KEY_PERSONAL_DICT_WORDS, serialized).apply()
        }
    ).also { dict ->
        predictionEngine.setPersonalizedProvider(dict)
    }
    private val _personalDictionaryEnabled = MutableStateFlow(personalDictionary.isEnabled)
    val personalDictionaryEnabled: StateFlow<Boolean> = _personalDictionaryEnabled.asStateFlow()
    private val _autoLearningEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_LEARNING_ENABLED, false))
    val autoLearningEnabled: StateFlow<Boolean> = _autoLearningEnabled.asStateFlow()
    private val _personalDictionaryWords = MutableStateFlow(personalDictionary.allWords())
    val personalDictionaryWords: StateFlow<List<PersonalWordEntry>> = _personalDictionaryWords.asStateFlow()

    private val hybridLearner = HybridVocabularyLearner(
        personalDictionary = personalDictionary,
        isKnownInBaseLexicon = { word ->
            predictionEngine.isKnownWord(word, _keyboardPredictionConfig.value.language)
        }
    ).apply {
        setAutoLearningEnabled(_autoLearningEnabled.value)
    }
    private val educationalDictionary = EducationalDictionaryRepository()
    private val predictionCoordinator = KeyboardPredictionCoordinator(
        RemoteTypingContextTracker(predictionEngine)
    ).apply {
        updateConfig(_keyboardPredictionConfig.value)
        val touchCfg = _adaptiveTouchConfig.value
        val useOffsets = touchCfg.enabled && touchCfg.personalizedLearningEnabled
        updateAdaptiveTouchState(
            adaptiveConfig = touchCfg,
            offsetX = if (useOffsets) adaptiveTouchOffsetModel.meanOffsetX else 0f,
            offsetY = if (useOffsets) adaptiveTouchOffsetModel.meanOffsetY else 0f
        )
    }
    private val _wordSuggestions = MutableStateFlow<List<WordSuggestion>>(emptyList())
    val wordSuggestions: StateFlow<List<WordSuggestion>> = _wordSuggestions.asStateFlow()

    private val _keyboardDictionaryStatus = MutableStateFlow("Cargando diccionarios offline...")
    val keyboardDictionaryStatus: StateFlow<String> = _keyboardDictionaryStatus.asStateFlow()
    private val _lastPredictionDiagnostic = MutableStateFlow<SuggestionLifecycleDiagnostic?>(null)
    val lastPredictionDiagnostic: StateFlow<SuggestionLifecycleDiagnostic?> = _lastPredictionDiagnostic.asStateFlow()
    private val _wordInspectionDialog = MutableStateFlow<WordInspectionDialogState?>(null)
    val wordInspectionDialog: StateFlow<WordInspectionDialogState?> = _wordInspectionDialog.asStateFlow()

    // Fase D.4.6: dictado por voz accesible (nunca guarda audio ni historial de transcripciones)
    private val speechRecognizerController = AndroidSpeechRecognizerController(application.applicationContext)
    private val voiceDictationStateMachine = VoiceDictationStateMachine(
        initialCapability = speechRecognizerController.detectCapability(),
        initialLanguageMode = DictationLanguageMode.fromPrefValue(
            prefs.getString(KEY_DICTATION_LANGUAGE, DictationLanguageMode.DEFAULT.prefValue)
        ),
        initialNetworkConsent = prefs.getBoolean(KEY_DICTATION_NETWORK_CONSENT, false)
    ).apply {
        updatePunctuationCommandsEnabled(prefs.getBoolean(KEY_DICTATION_PUNCTUATION, true))
    }
    private val _voiceDictationState = MutableStateFlow(voiceDictationStateMachine.state)
    val voiceDictationState: StateFlow<VoiceDictationUiState> = _voiceDictationState.asStateFlow()
    private val voiceSegmentCommitCoordinator = VoiceSegmentCommitCoordinator()
    private val voiceTransmitGeneration = AtomicLong(0L)
    private val voiceQueuedCount = java.util.concurrent.atomic.AtomicInteger(0)
    private data class QueuedVoiceTransmission(
        val generation: Long,
        val rawSegment: String,
        val keepListening: Boolean,
        val channel: ConnectionChannel,
        val bluetoothLayout: HidKeyboardLayout
    )
    private val voiceTransmitQueue = kotlinx.coroutines.channels.Channel<QueuedVoiceTransmission>(capacity = 32)
    private var voiceInsertionJob: Job? = null

    init {
        // Fases D.4.2 / D.4.3: carga asíncrona en hilo IO de diccionarios offline (48k palabras + educativo)
        // sin bloquear el hilo principal de Compose; mientras termina, operan los léxicos base inmediatos.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val loadedDicts = predictionEngine.loadExpandedDictionariesFromAssets(appContext.assets)
            val loadedCtx = predictionEngine.loadExpandedContextFromAssets(appContext.assets)
            val loadedEdu = educationalDictionary.loadFromAssets(appContext.assets)
            _keyboardDictionaryStatus.value =
                "loaded=$loadedDicts (ctx=$loadedCtx, edu=$loadedEdu) | " +
                    "ES=${predictionEngine.spanishVocabularySize} | " +
                    "EN=${predictionEngine.englishVocabularySize} | " +
                    "Names=${predictionEngine.namesVocabularySize}"
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (predictionCoordinator.currentWordSnapshot().isNotEmpty()) {
                    publishPredictionState(predictionCoordinator.refreshSuggestions())
                }
            }
        }
        // Fase D.4.6.2 Checkpoint C: consumidor FIFO fuera del hilo UI para segmentos de voz finalizados.
        // Nunca cancela un segmento en curso cuando llega el siguiente (evita pérdida de palabras cortas como "y").
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            for (item in voiceTransmitQueue) {
                val remaining = voiceQueuedCount.decrementAndGet().coerceAtLeast(0)
                if (item.generation != voiceTransmitGeneration.get()) continue
                val transport = transportRef.value ?: continue
                val payload = voiceSegmentCommitCoordinator.prepareSegmentForInsertion(item.rawSegment)
                if (payload.isEmpty()) continue
                val result = VoiceDictationInserter.insertConfirmedTranscript(
                    rawText = payload,
                    channel = item.channel,
                    bluetoothLayout = item.bluetoothLayout,
                    isStillConnectedAndSameTransport = {
                        item.generation == voiceTransmitGeneration.get() &&
                            _connectionState.value is ConnectionState.Connected &&
                            _selectedChannel.value == item.channel
                    },
                    sendUnicodeText = { chunk -> transport.sendUnicodeText(chunk) },
                    sendVirtualKey = { key, mask -> transport.sendVirtualKey(key, mask) },
                    onProgress = { transmitted, total ->
                        if (transmitted == total || transmitted % 32 == 0) {
                            publishVoiceState(voiceDictationStateMachine.onInsertionProgress(transmitted, total))
                        }
                    }
                )
                voiceDictationStateMachine.recordQueueAndTransmitMetrics(
                    transmittedCharsDelta = result.transmittedChars,
                    queueDepth = remaining,
                    transmissionDurationMs = result.durationMs,
                    incrementError = result.error != null
                )
                if (result.status == DictationInsertionStatus.TRANSMITTED) {
                    voiceSegmentCommitCoordinator.onSegmentTransmitted(payload)
                    publishPredictionState(predictionCoordinator.onTextCommitted(payload))
                    if (remaining == 0) {
                        publishVoiceState(
                            voiceDictationStateMachine.onInsertionCompleted(
                                transmitted = result.transmittedChars,
                                total = result.totalChars,
                                keepListening = item.keepListening
                            )
                        )
                    }
                } else {
                    voiceSegmentCommitCoordinator.onExternalInvalidation()
                    publishVoiceState(
                        voiceDictationStateMachine.onInsertionFailed(
                            transmitted = result.transmittedChars,
                            total = result.totalChars,
                            error = result.error ?: VoiceDictationError.PARTIAL_INSERTION_FAILED
                        )
                    )
                }
            }
        }
    }

    // Modo temporal de diagnóstico háptico en memoria (Etapa C5.2-C7, siempre inicia desactivado)
    private val _hapticDiagTestMode = MutableStateFlow(HapticDiagTestMode.OFF)
    val hapticDiagTestMode: StateFlow<HapticDiagTestMode> = _hapticDiagTestMode.asStateFlow()

    private var inertiaJob: Job? = null
    private var constantSpeedJob: Job? = null

    private val _constantSpeedRunning = MutableStateFlow(false)
    val constantSpeedRunning: StateFlow<Boolean> = _constantSpeedRunning.asStateFlow()

    private val _constantSpeedSummary = MutableStateFlow("")
    val constantSpeedSummary: StateFlow<String> = _constantSpeedSummary.asStateFlow()

    private val _selectedChannel = MutableStateFlow(loadSelectedChannelFromPrefs())
    val selectedChannel: StateFlow<ConnectionChannel> = _selectedChannel.asStateFlow()

    private val btTrustStore = TrustedBluetoothHostStore(application.applicationContext)
    private val _savedBluetoothProfile = MutableStateFlow(btTrustStore.getAuthorizedProfile())
    val savedBluetoothProfile: StateFlow<SavedBluetoothProfile?> = _savedBluetoothProfile.asStateFlow()

    private val _hidKeyboardLayout = MutableStateFlow(btTrustStore.getKeyboardLayout())
    val hidKeyboardLayout: StateFlow<HidKeyboardLayout> = _hidKeyboardLayout.asStateFlow()

    private val _hidReportFrequency = MutableStateFlow(btTrustStore.getReportFrequency())
    val hidReportFrequency: StateFlow<HidReportFrequency> = _hidReportFrequency.asStateFlow()

    private val _hidSchedulingMode = MutableStateFlow(btTrustStore.getSchedulingMode())
    val hidSchedulingMode: StateFlow<HidSchedulingMode> = _hidSchedulingMode.asStateFlow()

    private val _hidQosMode = MutableStateFlow(btTrustStore.getQosMode())
    val hidQosMode: StateFlow<HidQosMode> = _hidQosMode.asStateFlow()

    private val calibrationManager: IndependentTransportCalibrationManager = run {
        val wifiCal = TransportPointerCalibration.fromConfig(initialPointerConfig)
        val btCal = loadBluetoothCalibrationWithMigration(wifiCal)
        IndependentTransportCalibrationManager(initialWifi = wifiCal, initialBluetooth = btCal)
    }.also { mgr ->
        val activeConfig = mgr.applyToConfig(_selectedChannel.value, initialPointerConfig)
        _pointerConfig.value = activeConfig
        pointerProcessor.config = activeConfig
    }

    private val _ipAddress = MutableStateFlow(prefs.getString(KEY_IP, DEFAULT_IP) ?: DEFAULT_IP)
    val ipAddress: StateFlow<String> = _ipAddress.asStateFlow()

    private val _portText = MutableStateFlow(prefs.getString(KEY_PORT, DEFAULT_PORT) ?: DEFAULT_PORT)
    val portText: StateFlow<String> = _portText.asStateFlow()

    private val _autoReconnect = MutableStateFlow(prefs.getBoolean(KEY_AUTO_RECONNECT, true))
    val autoReconnect: StateFlow<Boolean> = _autoReconnect.asStateFlow()

    private val keystoreManager = DeviceKeystoreManager()
    private val trustStore = TrustedReceiverStore(application.applicationContext, keystoreManager)

    private val _autoConnectSettings = MutableStateFlow(loadAutoConnectSettingsFromPrefs())
    val autoConnectSettings: StateFlow<AutoConnectSettings> = _autoConnectSettings.asStateFlow()

    private val _savedComputerProfile = MutableStateFlow(loadSavedComputerProfileFromPrefs())
    val savedComputerProfile: StateFlow<SavedComputerProfile?> = _savedComputerProfile.asStateFlow()

    private val _autoConnectStatus = MutableStateFlow<AutoConnectStatus>(AutoConnectStatus.Idle)
    val autoConnectStatus: StateFlow<AutoConnectStatus> = _autoConnectStatus.asStateFlow()

    private val _pairingDialogState = MutableStateFlow<PairingDialogState?>(null)
    val pairingDialogState: StateFlow<PairingDialogState?> = _pairingDialogState.asStateFlow()

    private val _trustedReceivers = MutableStateFlow(trustStore.getAllTrustedReceivers())
    val trustedReceivers: StateFlow<List<TrustedReceiverRecord>> = _trustedReceivers.asStateFlow()

    private var pairingJob: Job? = null
    private var lastAttemptedHost: String? = null
    private var lastAttemptedPort: Int = 0
    private var lastAttemptedName: String? = null
    private var lastAttemptWasAutoConnect: Boolean = false

    private var autoConnectJob: Job? = null
    private val autoConnectGeneration = AtomicLong(0L)
    private var pendingTargetDisplayName: String? = null
    private var suppressNextPersistForActiveSession: Boolean = false

    private val reconnectCoordinator = AutoReconnectCoordinator(
        jitterProvider = { Random.nextDouble(-1.0, 1.0) }
    )
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()
    val pingState: StateFlow<PingState> = _pingState.asStateFlow()
    val discoveryState: StateFlow<PcDiscoveryState> = lanDiscovery.discoveryState

    // Inicializado AL FINAL tras declarar todas las propiedades para evitar cualquier NullPointerException
    // por orden de inicialización de propiedades en Kotlin (Fase D.3.4.1).
    init {
        viewModelScope.launch {
            transportRef.collectLatest { transport ->
                if (transport == null) {
                    val last = _connectionState.value
                    if (last is ConnectionState.Connected || last is ConnectionState.Connecting) {
                        _connectionState.value = ConnectionState.Disconnected
                    }
                    _pingState.value = PingState.Idle
                    _remoteInputStatus.value = RemoteInputStatus.NORMAL
                    scrollResidualWheelUnits = 0f
                    arrowScrollResidualWheelUnits = 0f
                    clearAllPendingReleaseStates()
                    _mouseHoldState.value = MouseHoldState()
                } else {
                    coroutineScope {
                        launch {
                            transport.remoteInputStatus.collect { status ->
                                _remoteInputStatus.value = if (_connectionState.value is ConnectionState.Connected) {
                                    status
                                } else {
                                    RemoteInputStatus.NORMAL
                                }
                            }
                        }
                        launch {
                            var wasConnectedInObserver = false
                            transport.connectionState.collect { state ->
                                _connectionState.value = state
                                usbEsp32AutoConnectCoordinator.onTransportConnectionStateChanged(state)
                                if (state !is ConnectionState.Connected) {
                                    val droppedFromConnected = wasConnectedInObserver
                                    wasConnectedInObserver = false
                                    cancelActiveInertia()
                                    _remoteInputStatus.value = RemoteInputStatus.NORMAL
                                    scrollResidualWheelUnits = 0f
                                    arrowScrollResidualWheelUnits = 0f
                                    clearAllPendingReleaseStates()
                                    _mouseHoldState.value = MouseHoldState()
                                    if (state is ConnectionState.Error) {
                                        when {
                                            state.isServerBusy -> {
                                                _autoConnectStatus.value = AutoConnectStatus.ServerBusy
                                                if (autoConnectJob?.isActive != true) {
                                                    startReconnectSupervisorIfEligible(
                                                        transport = transport,
                                                        initialFailure = ReconnectFailureKind.SERVER_BUSY
                                                    )
                                                }
                                            }
                                            state.isCertificateMismatch || state.isIdentityMismatch -> {
                                                cancelPendingAutoConnect()
                                                usbAutoReconnectController.onManualDisconnect()
                                                _autoConnectStatus.value = AutoConnectStatus.IdentityMismatch
                                            }
                                            state.isAuthRequired -> {
                                                cancelPendingAutoConnect()
                                                usbAutoReconnectController.onManualDisconnect()
                                                val pendingRid = _savedComputerProfile.value?.receiverId?.trim().orEmpty()
                                                if (pendingRid.isNotEmpty() && trustStore.getTrustedReceiver(pendingRid)?.isPendingCommit == true) {
                                                    trustStore.removeTrustedReceiver(pendingRid)
                                                    _trustedReceivers.value = trustStore.getAllTrustedReceivers()
                                                }
                                                _autoConnectStatus.value = AutoConnectStatus.PairingRequired
                                                val host = lastAttemptedHost
                                                val port = lastAttemptedPort
                                                if (!lastAttemptWasAutoConnect && !host.isNullOrBlank() && port in 1..65535 && _pairingDialogState.value == null) {
                                                    openPairingDialog(host, port, lastAttemptedName ?: host)
                                                }
                                            }
                                            state.isRetrying -> {
                                                _autoConnectStatus.value = AutoConnectStatus.Reconnecting
                                            }
                                            else -> {
                                                if (_selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER) {
                                                    usbAutoReconnectController.onUnexpectedDisconnect()
                                                } else if (_selectedChannel.value != ConnectionChannel.USB_ESP32_HID &&
                                                    (droppedFromConnected || (autoConnectJob?.isActive != true && !lastAttemptWasAutoConnect))
                                                ) {
                                                    startReconnectSupervisorIfEligible(
                                                        transport = transport,
                                                        initialFailure = ReconnectFailureKind.GRACEFUL_SHUTDOWN
                                                    )
                                                }
                                            }
                                        }
                                    } else if (state is ConnectionState.Disconnected && droppedFromConnected) {
                                        if (_selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER) {
                                            usbAutoReconnectController.onUnexpectedDisconnect()
                                        } else if (_selectedChannel.value != ConnectionChannel.USB_ESP32_HID) {
                                            startReconnectSupervisorIfEligible(
                                                transport = transport,
                                                initialFailure = ReconnectFailureKind.GRACEFUL_SHUTDOWN
                                            )
                                        }
                                    }
                                } else {
                                    wasConnectedInObserver = true
                                    onHandshakeConnected(state)
                                }
                            }
                        }
                        launch { transport.pingState.collect { _pingState.value = it } }
                        launch {
                            transport.lastDisconnectWasManual.collect { wasManual ->
                                if (wasManual) {
                                    onManualDisconnectObserved()
                                }
                            }
                        }
                        launch {
                            triggerLaunchAutoConnectIfNeeded(transport)
                        }
                        launch {
                            bluetoothTransportRef.collectLatest { bt ->
                                bt?.diagnostics?.collect { _bluetoothDiagnostics.value = it }
                            }
                        }
                        launch {
                            routerRef.collectLatest { router ->
                                router?.heldModifierMask?.collect { mask ->
                                    _activeHeldModifierMask.value = mask
                                    modifierStateModel.syncFromMask(mask)
                                }
                            }
                        }
                    }
                }
            }
        }
        isServiceBound = try {
            appContext.bindService(
                Intent(appContext, RemoteConnectionService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error enlazando RemoteConnectionService al iniciar", e)
            false
        }
        registerNetworkCallback()
        viewModelScope.launch {
            usbEsp32HidTransportRef.collectLatest { esp32 ->
                if (esp32 != null) {
                    esp32.stats.collect { st ->
                        _usbEsp32TransportStats.value = st
                    }
                }
            }
        }

        registerUsbSystemReceiver()
        usbEsp32Ch343Manager.onDeviceAttached = { info ->
            usbEsp32AutoConnectCoordinator.onUsbDeviceAttached(info.vendorId, info.productId, info.deviceName)
        }
        usbEsp32Ch343Manager.onDeviceDetached = { devName ->
            usbEsp32AutoConnectCoordinator.onUsbDeviceDetached(
                UsbEsp32Protocol.CH343_VENDOR_ID,
                UsbEsp32Protocol.CH343_PRODUCT_ID,
                devName
            )
        }
        usbEsp32Ch343Manager.onPermissionResult = { devName, granted ->
            usbEsp32AutoConnectCoordinator.onPermissionResult(devName, granted)
        }
        if (_selectedChannel.value == ConnectionChannel.USB_ESP32_HID) {
            usbEsp32Ch343Manager.startListening()
        }
        usbEsp32AutoConnectCoordinator.setChannelAndPreference(
            channel = _selectedChannel.value,
            enabled = _usbEsp32AutoConnect.value
        )
        usbAutoReconnectController.setChannelAndAutoReconnect(
            isUsbActive = _selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER,
            autoReconnectEnabled = _usbAutoReconnect.value
        )
    }

    private fun registerUsbSystemReceiver() {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshUsbInterfaceStatus()
                if (_selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER) {
                    usbAutoReconnectController.onNetworkSignal()
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction("android.hardware.usb.action.USB_STATE")
            addAction("android.net.conn.TETHER_STATE_CHANGED")
        }
        try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            usbSystemReceiver = receiver
        } catch (_: Exception) {
            usbSystemReceiver = null
        }
    }

    private fun loadSelectedChannelFromPrefs(): ConnectionChannel {
        val raw = try {
            prefs.getString(KEY_SELECTED_CHANNEL, ConnectionChannel.WIFI.name)
        } catch (_: Exception) {
            null
        }
        return parsePersistedChannel(raw)
    }

    /**
     * Manual transport selection strictly from Connection Settings (Phase D.3.4).
     * Never performs automatic transport switching. Safely releases held inputs, cancels
     * pending batches/reconnection, disconnects outgoing transport, and persists selection.
     */
    fun selectConnectionChannel(channel: ConnectionChannel) {
        if (channel != ConnectionChannel.WIFI &&
            channel != ConnectionChannel.BLUETOOTH &&
            channel != ConnectionChannel.USB_WINDOWS_RECEIVER &&
            channel != ConnectionChannel.USB_ESP32_HID
        ) return
        if (_selectedChannel.value == channel) return

        cancelActiveInertia()
        stopConstantSpeedMotionTest()
        invalidateTypingPredictionContext()
        cancelPendingAutoConnect()
        scrollResidualWheelUnits = 0f
        arrowScrollResidualWheelUnits = 0f
        clearAllPendingReleaseStates()
        modifierStateModel.resetOnDisconnect()
        _mouseHoldState.value = MouseHoldState()
        _autoConnectStatus.value = AutoConnectStatus.Idle

        routerRef.value?.switchChannelSafely(channel)
        _selectedChannel.value = channel
        prefs.edit().putString(KEY_SELECTED_CHANNEL, channel.name).apply()

        // Aplicar inmediatamente la calibración independiente del transporte seleccionado
        val calibratedConfig = calibrationManager.applyToConfig(channel, _pointerConfig.value)
        _pointerConfig.value = calibratedConfig
        pointerProcessor.config = calibratedConfig

        if (channel == ConnectionChannel.BLUETOOTH) {
            bluetoothTransportRef.value?.refreshDiagnostics()
            _savedBluetoothProfile.value = btTrustStore.getAuthorizedProfile()
        }
        usbAutoReconnectController.setChannelAndAutoReconnect(
            isUsbActive = channel == ConnectionChannel.USB_WINDOWS_RECEIVER,
            autoReconnectEnabled = _usbAutoReconnect.value
        )
        if (channel == ConnectionChannel.USB_WINDOWS_RECEIVER) {
            refreshUsbInterfaceStatus()
            usbAutoReconnectController.onNetworkSignal()
        }
        if (channel == ConnectionChannel.USB_ESP32_HID) {
            startUsbEsp32Ch343Detection()
            usbEsp32HidTransportRef.value?.refreshDeviceInfo()
        }
        usbEsp32AutoConnectCoordinator.setChannelAndPreference(
            channel = channel,
            enabled = _usbEsp32AutoConnect.value
        )
    }

    fun refreshBluetoothDiagnostics() {
        bluetoothTransportRef.value?.refreshDiagnostics()
        _savedBluetoothProfile.value = btTrustStore.getAuthorizedProfile()
    }

    fun prepareBluetoothHidProfile() {
        try {
            ContextCompat.startForegroundService(
                appContext,
                RemoteConnectionService.prepareBluetoothIntent(appContext)
            )
        } catch (_: Exception) {
        }
        bluetoothTransportRef.value?.initializeProfileWithRetries()
    }

    fun selectAndAuthorizeBluetoothHost(host: BondedBluetoothHost) {
        bluetoothTransportRef.value?.selectAndAuthorizeHost(host)
            ?: btTrustStore.saveAuthorizedProfile(host.address, host.name)
        _savedBluetoothProfile.value = btTrustStore.getAuthorizedProfile()
        bluetoothTransportRef.value?.refreshDiagnostics()
    }

    fun revokeAuthorizedBluetoothHost() {
        bluetoothTransportRef.value?.revokeAuthorizedHost()
            ?: btTrustStore.clearAuthorizedProfile()
        _savedBluetoothProfile.value = btTrustStore.getAuthorizedProfile()
        bluetoothTransportRef.value?.refreshDiagnostics()
    }

    fun updateHidKeyboardLayout(layout: HidKeyboardLayout) {
        _hidKeyboardLayout.value = layout
        btTrustStore.setKeyboardLayout(layout)
        bluetoothTransportRef.value?.setKeyboardLayout(layout)
        usbEsp32HidTransportRef.value?.keyboardLayout = layout
        _savedBluetoothProfile.value = btTrustStore.getAuthorizedProfile()
    }

    fun setUsbEsp32AutoConnect(enabled: Boolean) {
        _usbEsp32AutoConnect.value = enabled
        prefs.edit().putBoolean(KEY_USB_ESP32_AUTO_CONNECT, enabled).apply()
        usbEsp32AutoConnectCoordinator.setChannelAndPreference(
            channel = _selectedChannel.value,
            enabled = enabled
        )
    }

    /**
     * Opens an individual connection configuration screen WITHOUT changing or disconnecting
     * the currently active transport (Phase D.5.3.5 critical interaction rule).
     */
    fun openConnectionConfig(destination: ConnectionSettingsDestination) {
        _connectionSettingsDestination.value = destination
        prefs.edit().putString(KEY_CONNECTION_SETTINGS_DEST, destination.prefValue).apply()
        if (destination == ConnectionSettingsDestination.CONFIGURE_ESP32_USB) {
            startUsbEsp32Ch343Detection()
        } else if (destination == ConnectionSettingsDestination.CONFIGURE_USB_TETHERING) {
            refreshUsbInterfaceStatus()
        } else if (destination == ConnectionSettingsDestination.CONFIGURE_BLUETOOTH) {
            refreshBluetoothDiagnostics()
        }
    }

    fun backToConnectionsOverview() {
        _connectionSettingsDestination.value = ConnectionSettingsDestination.OVERVIEW
        prefs.edit().putString(KEY_CONNECTION_SETTINGS_DEST, ConnectionSettingsDestination.OVERVIEW.prefValue).apply()
    }

    fun updateVoiceMicrophonePosition(position: VoiceMicrophonePosition) {
        _voiceMicrophonePosition.value = position
        prefs.edit().putString(KEY_VOICE_MIC_POSITION, position.prefValue).apply()
    }

    fun handleUsbDeviceAttachedIntent(device: UsbDevice) {
        if (!usbEsp32AutoConnectCoordinator.isMatchingCh343(device.vendorId, device.productId)) return
        usbEsp32Ch343Manager.startListening()
        usbEsp32AutoConnectCoordinator.onUsbDeviceAttached(device.vendorId, device.productId, device.deviceName)
    }

    fun onAppResumed() {
        if (_selectedChannel.value == ConnectionChannel.USB_ESP32_HID) {
            usbEsp32Ch343Manager.startListening()
            usbEsp32AutoConnectCoordinator.onAppOrServiceReady()
        }
    }

    fun connectUsbEsp32Hid() {
        usbEsp32AutoConnectCoordinator.onManualConnectRequested()
        if (_selectedChannel.value != ConnectionChannel.USB_ESP32_HID) {
            selectConnectionChannel(ConnectionChannel.USB_ESP32_HID)
        }
        startUsbEsp32HidForegroundService()
    }

    private fun startUsbEsp32HidForegroundService() {
        usbEsp32Ch343Manager.startListening()
        val intent = RemoteConnectionService.connectUsbEsp32Intent(appContext)
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun disconnectUsbEsp32Hid() {
        usbEsp32AutoConnectCoordinator.onManualDisconnect()
        usbEsp32HidTransportRef.value?.disconnect(isUserInitiated = true)
            ?: transportRef.value?.disconnect(isUserInitiated = true)
    }

    fun refreshUsbEsp32HidStatus() {
        usbEsp32HidTransportRef.value?.requestStatusRefresh()
    }

    fun sendUsbEsp32HidPing() {
        usbEsp32HidTransportRef.value?.sendPing()
    }

    fun updateHidReportFrequency(frequency: HidReportFrequency) {
        _hidReportFrequency.value = frequency
        btTrustStore.setReportFrequency(frequency)
        bluetoothTransportRef.value?.setReportFrequency(frequency)
    }

    fun updateHidSchedulingMode(mode: HidSchedulingMode) {
        _hidSchedulingMode.value = mode
        btTrustStore.setSchedulingMode(mode)
        bluetoothTransportRef.value?.setSchedulingMode(mode)
    }

    fun updateHidQosMode(mode: HidQosMode) {
        _hidQosMode.value = mode
        btTrustStore.setQosMode(mode)
        bluetoothTransportRef.value?.setQosMode(mode)
        // Sync back in case immediate rejection triggered automatic rollback to SYSTEM_DEFAULT
        val effective = bluetoothTransportRef.value?.getQosMode() ?: btTrustStore.getQosMode()
        _hidQosMode.value = effective
    }

    fun startNewDiagnosticSession() {
        stopConstantSpeedMotionTest()
        _constantSpeedSummary.value = ""
        touchProcTelemetry.resetSession()
        scrollGestureTelemetry.reset()
        speedStageABTelemetry.reset()
        bluetoothTransportRef.value?.startNewMeasurementSession()
        wifiTransportRef.value?.resetTelemetrySession()
    }

    /**
     * Runs a short, bounded, reproducible constant-speed relative movement sequence (3.2 s, ±400 px,
     * 125 Hz monotonic cadence, 0.50 px/ms, net displacement 0 px) for diagnostic comparison across
     * Wi-Fi and Bluetooth QoS modes. Strictly opt-in, immediately cancellable, and never runs on startup.
     */
    fun startConstantSpeedMotionTest(config: ConstantSpeedTestConfig = ConstantSpeedTestConfig()) {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        cancelActiveInertia()
        stopConstantSpeedMotionTest()

        val channel = _selectedChannel.value
        val label = if (channel == ConnectionChannel.BLUETOOTH) {
            "BT_${bluetoothTransportRef.value?.getQosMode()?.name ?: _hidQosMode.value.name}"
        } else {
            "WIFI"
        }

        val generator = ConstantSpeedMotionGenerator(config)
        _constantSpeedRunning.value = true
        constantSpeedJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var cancelled = false
            try {
                val startNs = System.nanoTime()
                val intervalNs = config.tickIntervalMs * 1_000_000L
                var tickIndex = 0L
                while (isActive && !generator.isFinished) {
                    if (_connectionState.value !is ConnectionState.Connected || _selectedChannel.value != channel) {
                        cancelled = true
                        break
                    }
                    val nowNs = System.nanoTime()
                    val step = generator.nextTick(nowNs) ?: break
                    if (step.first != 0 || step.second != 0) {
                        transport.sendPointerDelta(step.first, step.second)
                    }
                    tickIndex++
                    val nextDeadlineNs = startNs + (tickIndex * intervalNs)
                    val remainingNs = nextDeadlineNs - System.nanoTime()
                    if (remainingNs > 500_000L) {
                        delay((remainingNs + 500_000L) / 1_000_000L)
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                cancelled = true
            } finally {
                _constantSpeedSummary.value = generator.buildSummary(label, cancelled).formatCompact()
                _constantSpeedRunning.value = false
            }
        }
    }

    fun stopConstantSpeedMotionTest() {
        constantSpeedJob?.cancel()
        constantSpeedJob = null
        _constantSpeedRunning.value = false
    }

    fun connectBluetoothHid() {
        val profile = btTrustStore.getAuthorizedProfile() ?: return
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(false)
        _autoConnectStatus.value = AutoConnectStatus.Idle
        try {
            ContextCompat.startForegroundService(
                appContext,
                RemoteConnectionService.connectBluetoothIntent(
                    context = appContext,
                    address = profile.address,
                    pcName = profile.displayName
                )
            )
        } catch (_: Exception) {
            bluetoothTransportRef.value?.connect(host = profile.address, port = 0)
        }
    }

    fun disconnectBluetoothHid() {
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(true)
        cancelActiveInertia()
        clearAllPendingReleaseStates()
        modifierStateModel.resetOnDisconnect()
        _mouseHoldState.value = MouseHoldState()
        bluetoothTransportRef.value?.disconnect(isUserInitiated = true)
    }

    fun buildBluetoothDiagnosticsSummary(): String {
        val deviceInfo = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
        val gestureScroll = scrollGestureTelemetry.snapshot()
        val transportScroll = bluetoothTransportRef.value?.getScrollDiagnosticsSnapshot()
            ?: _bluetoothDiagnostics.value.scrollSnapshot
        val combinedScroll = transportScroll.copy(
            touchGesturesDetected = gestureScroll.touchGesturesDetected,
            touchRawDisplacementPx = gestureScroll.touchRawDisplacementPx
        )
        val abSpeed = speedStageABTelemetry.snapshot()
        val cdSpeed = bluetoothTransportRef.value?.getSpeedBreakdownSnapshot()
            ?: _bluetoothDiagnostics.value.speedBreakdown
        fun mergeBucket(ab: SpeedBucketSnapshot, cd: SpeedBucketSnapshot): SpeedBucketSnapshot = ab.copy(
            hidReportsAccepted = cd.hidReportsAccepted,
            hidReportsRejected = cd.hidReportsRejected,
            hidSplitCount = cd.hidSplitCount,
            hidMag = cd.hidMag,
            btIntervalMs = cd.btIntervalMs,
            pendingAgeMs = cd.pendingAgeMs,
            submitDurationMs = cd.submitDurationMs,
            mergedSamplesAvg = cd.mergedSamplesAvg
        )
        val combinedSpeed = SpeedBreakdownSnapshot(
            slow = mergeBucket(abSpeed.slow, cdSpeed.slow),
            medium = mergeBucket(abSpeed.medium, cdSpeed.medium),
            fast = mergeBucket(abSpeed.fast, cdSpeed.fast)
        )
        return _bluetoothDiagnostics.value.toCopyableSummary(
            deviceSummary = deviceInfo,
            stageAB = touchProcTelemetry.snapshot(),
            wifiStageCD = wifiTransportRef.value?.getStageCDSnapshot(),
            scrollOverride = combinedScroll,
            speedOverride = combinedSpeed,
            constantSpeedLine = _constantSpeedSummary.value
        )
    }

    fun updateIpAddress(value: String) {
        _ipAddress.value = value
        prefs.edit().putString(KEY_IP, value.trim()).apply()
    }

    fun updatePortText(value: String) {
        val filtered = value.filter { it.isDigit() }.take(5)
        _portText.value = filtered
        prefs.edit().putString(KEY_PORT, filtered).apply()
    }

    // --- Conexión por cable USB (Anclaje USB RNDIS/NCM, Fase D.5.0 / D.5.1.1) ---

    fun refreshUsbInterfaceStatus() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val snap = usbDiscovery.refreshUsbInterface()
            if (snap.isDetected && _selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER) {
                usbAutoReconnectController.onNetworkSignal()
            }
        }
    }

    fun updateUsbAutoReconnect(enabled: Boolean) {
        _usbAutoReconnect.value = enabled
        prefs.edit().putBoolean(KEY_USB_AUTO_RECONNECT, enabled).apply()
        if (enabled) {
            usbAutoReconnectController.clearManualDisconnectAndResume()
        }
        usbAutoReconnectController.setChannelAndAutoReconnect(
            isUsbActive = _selectedChannel.value == ConnectionChannel.USB_WINDOWS_RECEIVER,
            autoReconnectEnabled = enabled
        )
    }

    fun searchPcsOverUsb() {
        usbAutoReconnectController.clearManualDisconnectAndResume()
        usbDiscovery.startSearch()
    }

    fun updateUsbIpAddress(value: String) {
        _usbIpAddress.value = value
        prefs.edit().putString(KEY_USB_IP, value.trim()).apply()
    }

    fun updateUsbPortText(value: String) {
        val filtered = value.filter { it.isDigit() }.take(5)
        _usbPortText.value = filtered
        prefs.edit().putString(KEY_USB_PORT, filtered).apply()
    }

    fun selectAndConnectUsbPc(pc: DiscoveredPc) {
        usbDiscovery.stopSearch()
        usbAutoReconnectController.clearManualDisconnectAndResume()
        updateUsbIpAddress(pc.ipAddress)
        updateUsbPortText(pc.tcpPort.toString())
        val expectedId = pc.receiverId.takeIf { it.isNotBlank() }
        val pinnedSpki = expectedId?.let { id ->
            trustStore.getAllTrustedReceivers()
                .firstOrNull { it.receiverId.equals(id, ignoreCase = true) }
                ?.pinnedServerSpkiSha256
        }
        connectUsbInternal(
            host = pc.ipAddress,
            port = pc.tcpPort,
            pcName = pc.pcName,
            expectedReceiverId = expectedId,
            pinnedServerSpkiSha256 = pinnedSpki
        )
    }

    fun connectUsb() {
        val host = _usbIpAddress.value.trim()
        val port = _usbPortText.value.toIntOrNull() ?: DEFAULT_PORT.toInt()
        if (host.isEmpty()) return
        usbAutoReconnectController.clearManualDisconnectAndResume()
        val singleTrusted = trustStore.getAllTrustedReceivers().singleOrNull()
        connectUsbInternal(
            host = host,
            port = port,
            pcName = singleTrusted?.displayName,
            expectedReceiverId = singleTrusted?.receiverId,
            pinnedServerSpkiSha256 = singleTrusted?.pinnedServerSpkiSha256
        )
    }

    private fun connectUsbInternal(
        host: String,
        port: Int,
        pcName: String? = null,
        expectedReceiverId: String?,
        pinnedServerSpkiSha256: String?
    ) {
        if (_selectedChannel.value != ConnectionChannel.USB_WINDOWS_RECEIVER) {
            selectConnectionChannel(ConnectionChannel.USB_WINDOWS_RECEIVER)
        }
        val intent = RemoteConnectionService.connectUsbIntent(
            context = appContext,
            host = host,
            port = port,
            autoReconnect = _usbAutoReconnect.value,
            pcName = pcName,
            expectedReceiverId = expectedReceiverId,
            maxInitialAttempts = 2,
            connectTimeoutMs = MANUAL_CONNECT_SOCKET_TIMEOUT_MS,
            pinnedServerSpkiSha256 = pinnedServerSpkiSha256
        )
        try {
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Exception) {
            val usb = usbTransportRef.value ?: routerRef.value ?: return
            usb.connect(
                host = host,
                port = port,
                autoReconnect = _usbAutoReconnect.value,
                expectedReceiverId = expectedReceiverId,
                maxInitialAttempts = 2,
                connectTimeoutMs = MANUAL_CONNECT_SOCKET_TIMEOUT_MS,
                pinnedServerSpkiSha256 = pinnedServerSpkiSha256
            )
        }
    }

    fun disconnectUsb() {
        usbAutoReconnectController.onManualDisconnect()
        usbDiscovery.stopSearch()
        cancelActiveInertia()
        invalidateTypingPredictionContext("usb_disconnect")
        _mouseHoldState.value = MouseHoldState()
        usbTransportRef.value?.disconnect(isUserInitiated = true)
            ?: routerRef.value?.disconnect(isUserInitiated = true)
    }

    fun updateAutoReconnect(enabled: Boolean) {
        _autoReconnect.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun updateAccentTheme(theme: AppAccentTheme) {
        _accentTheme.value = theme
        prefs.edit().putString(KEY_ACCENT_THEME, theme.prefValue).apply()
    }

    fun updateAppearanceSettings(
        appearanceMode: AppAppearanceMode,
        accentTheme: AppAccentTheme
    ) {
        _appearanceMode.value = appearanceMode
        _accentTheme.value = accentTheme
        prefs.edit()
            .putString(KEY_APPEARANCE_MODE, appearanceMode.prefValue)
            .putString(KEY_ACCENT_THEME, accentTheme.prefValue)
            .apply()
    }

    private fun loadAccentThemeFromPrefs(): AppAccentTheme =
        AppAccentTheme.fromPrefValue(
            prefs.getString(KEY_ACCENT_THEME, AppAccentTheme.DEFAULT.prefValue)
        )

    private fun loadAppearanceModeFromPrefs(): AppAppearanceMode =
        AppAppearanceMode.fromPrefValue(
            prefs.getString(KEY_APPEARANCE_MODE, AppAppearanceMode.DEFAULT.prefValue)
        )

    private fun loadAppLanguageFromPrefs(): AppLanguage =
        AppLanguage.fromPrefValue(
            prefs.getString(KEY_APP_LANGUAGE, AppLanguage.DEFAULT.prefValue)
        )

    fun updateAppLanguage(language: AppLanguage) {
        _appLanguage.value = language
        prefs.edit().putString(KEY_APP_LANGUAGE, language.prefValue).apply()
        if (_connectionState.value is ConnectionState.Connected || _connectionState.value is ConnectionState.Connecting) {
            try {
                appContext.startService(RemoteConnectionService.refreshLocaleIntent(appContext))
            } catch (_: Exception) {
            }
        }
    }

    private fun loadWorkspaceSwappedFromPrefs(): Boolean =
        prefs.getBoolean(KEY_WORKSPACE_SWAPPED, false)

    private fun loadSpecialKeysPositionFromPrefs(): SpecialKeysPosition =
        SpecialKeysPosition.fromPrefValue(
            prefs.getString(KEY_SPECIAL_KEYS_POSITION, SpecialKeysPosition.DEFAULT.prefValue)
        )

    fun updateSpecialKeysPosition(position: SpecialKeysPosition) {
        _specialKeysPosition.value = position
        prefs.edit().putString(KEY_SPECIAL_KEYS_POSITION, position.prefValue).apply()
    }

    private fun loadToolbarPositionFromPrefs(): ToolbarPosition =
        ToolbarPosition.fromPrefValue(
            prefs.getString(KEY_TOOLBAR_POSITION, ToolbarPosition.DEFAULT.prefValue)
        )

    fun updateToolbarPosition(position: ToolbarPosition) {
        _toolbarPosition.value = position
        prefs.edit().putString(KEY_TOOLBAR_POSITION, position.prefValue).apply()
    }

    private fun loadKeyboardSizeFromPrefs(): KeyboardSize =
        KeyboardSize.fromPrefValue(
            prefs.getString(KEY_KEYBOARD_SIZE, KeyboardSize.DEFAULT.prefValue)
        )

    fun updateKeyboardSize(size: KeyboardSize) {
        _keyboardSize.value = size
        prefs.edit().putString(KEY_KEYBOARD_SIZE, size.prefValue).apply()
    }

    private fun loadLastSettingsTabFromPrefs(): SettingsTabId =
        SettingsTabId.fromPrefValue(
            prefs.getString(KEY_LAST_SETTINGS_TAB, SettingsTabId.DEFAULT.prefValue)
        )

    fun updateLastSettingsTab(tab: SettingsTabId) {
        if (_lastSettingsTab.value == tab) return
        _lastSettingsTab.value = tab
        prefs.edit().putString(KEY_LAST_SETTINGS_TAB, tab.prefValue).apply()
    }

    fun getSavedSettingsScroll(tab: SettingsTabId): Int =
        settingsScrollPositions[tab] ?: 0

    fun saveSettingsScroll(tab: SettingsTabId, scrollPx: Int) {
        val safePx = scrollPx.coerceAtLeast(0)
        if (settingsScrollPositions[tab] == safePx) return
        settingsScrollPositions[tab] = safePx
        val prefKey = when (tab) {
            SettingsTabId.CONNECTION -> KEY_SCROLL_CONNECTION
            SettingsTabId.MOUSE -> KEY_SCROLL_MOUSE
            SettingsTabId.KEYBOARD -> KEY_SCROLL_KEYBOARD
            SettingsTabId.APPEARANCE -> KEY_SCROLL_APPEARANCE
            SettingsTabId.ABOUT -> KEY_SCROLL_ABOUT
        }
        prefs.edit().putInt(prefKey, safePx).apply()
    }

    fun updateDeveloperToolsEnabled(enabled: Boolean) {
        if (!enabled) {
            stopConstantSpeedMotionTest()
        }
        _developerToolsEnabled.value = enabled
        prefs.edit().putBoolean(KEY_DEVELOPER_TOOLS_ENABLED, enabled).apply()
    }

    private fun loadHapticConfigFromPrefs(): HapticFeedbackConfig = HapticFeedbackConfig(
        enabled = prefs.getBoolean(KEY_HAPTIC_ENABLED, true),
        intensity = HapticIntensity.fromPrefValue(
            prefs.getString(KEY_HAPTIC_INTENSITY, HapticIntensity.DEFAULT.prefValue)
        ),
        scope = HapticScope.fromPrefValue(
            prefs.getString(KEY_HAPTIC_SCOPE, HapticScope.DEFAULT.prefValue)
        ),
        engine = HapticEngine.fromPrefValue(
            prefs.getString(KEY_HAPTIC_ENGINE, HapticEngine.DEFAULT.prefValue)
        ),
        triggerMode = KeyboardHapticTriggerMode.fromPrefValue(
            prefs.getString(KEY_HAPTIC_TRIGGER_MODE, KeyboardHapticTriggerMode.DEFAULT.prefValue)
        )
    )

    fun updateHapticEnabled(enabled: Boolean) {
        val updated = _hapticConfig.value.copy(enabled = enabled)
        _hapticConfig.value = updated
        prefs.edit().putBoolean(KEY_HAPTIC_ENABLED, enabled).apply()
    }

    fun updateHapticIntensity(intensity: HapticIntensity) {
        val updated = _hapticConfig.value.copy(intensity = intensity)
        _hapticConfig.value = updated
        prefs.edit().putString(KEY_HAPTIC_INTENSITY, intensity.prefValue).apply()
    }

    fun updateHapticScope(scope: HapticScope) {
        val updated = _hapticConfig.value.copy(scope = scope)
        _hapticConfig.value = updated
        prefs.edit().putString(KEY_HAPTIC_SCOPE, scope.prefValue).apply()
    }

    fun updateHapticEngine(engine: HapticEngine) {
        val updated = _hapticConfig.value.copy(engine = engine)
        _hapticConfig.value = updated
        prefs.edit().putString(KEY_HAPTIC_ENGINE, engine.prefValue).apply()
    }

    fun updateHapticTriggerMode(mode: KeyboardHapticTriggerMode) {
        val updated = _hapticConfig.value.copy(triggerMode = mode)
        _hapticConfig.value = updated
        prefs.edit().putString(KEY_HAPTIC_TRIGGER_MODE, mode.prefValue).apply()
    }

    fun updateHapticDiagTestMode(mode: HapticDiagTestMode) {
        _hapticDiagTestMode.value = mode
    }

    private fun loadBackspaceRepeatConfigFromPrefs(): BackspaceRepeatConfig = BackspaceRepeatConfig(
        enabled = prefs.getBoolean(KEY_BACKSPACE_REPEAT_ENABLED, BackspaceRepeatConfig.DEFAULT_ENABLED),
        initialDelayMs = prefs.getLong(KEY_BACKSPACE_INITIAL_DELAY_MS, BackspaceRepeatConfig.DEFAULT_INITIAL_DELAY_MS)
            .toFloat()
            .coerceIn(BackspaceRepeatConfig.INITIAL_DELAY_MS_RANGE)
            .toLong(),
        repeatIntervalMs = prefs.getLong(KEY_BACKSPACE_REPEAT_INTERVAL_MS, BackspaceRepeatConfig.DEFAULT_REPEAT_INTERVAL_MS)
            .toFloat()
            .coerceIn(BackspaceRepeatConfig.REPEAT_INTERVAL_MS_RANGE)
            .toLong()
    )

    fun updateBackspaceRepeatEnabled(enabled: Boolean) {
        val updated = _backspaceRepeatConfig.value.copy(enabled = enabled)
        _backspaceRepeatConfig.value = updated
        prefs.edit().putBoolean(KEY_BACKSPACE_REPEAT_ENABLED, enabled).apply()
    }

    fun updateBackspaceInitialDelayMs(delayMs: Long) {
        val clamped = delayMs.toFloat()
            .coerceIn(BackspaceRepeatConfig.INITIAL_DELAY_MS_RANGE)
            .toLong()
        val updated = _backspaceRepeatConfig.value.copy(initialDelayMs = clamped)
        _backspaceRepeatConfig.value = updated
        prefs.edit().putLong(KEY_BACKSPACE_INITIAL_DELAY_MS, clamped).apply()
    }

    fun updateBackspaceRepeatIntervalMs(intervalMs: Long) {
        val clamped = intervalMs.toFloat()
            .coerceIn(BackspaceRepeatConfig.REPEAT_INTERVAL_MS_RANGE)
            .toLong()
        val updated = _backspaceRepeatConfig.value.copy(repeatIntervalMs = clamped)
        _backspaceRepeatConfig.value = updated
        prefs.edit().putLong(KEY_BACKSPACE_REPEAT_INTERVAL_MS, clamped).apply()
    }

    private fun loadFunctionKeysConfigFromPrefs(): FunctionKeysConfig = FunctionKeysConfig(
        longPressEnabled = prefs.getBoolean(
            KEY_FN_LONG_PRESS_ENABLED,
            FunctionKeysConfig.DEFAULT_LONG_PRESS_ENABLED
        ),
        activationDurationMs = FunctionKeysController.clampActivationDurationMs(
            prefs.getLong(
                KEY_FN_ACTIVATION_DURATION_MS,
                FunctionKeysConfig.DEFAULT_ACTIVATION_DURATION_MS
            )
        ),
        showSecondaryLabels = prefs.getBoolean(
            KEY_FN_SHOW_SECONDARY_LABELS,
            FunctionKeysConfig.DEFAULT_SHOW_SECONDARY_LABELS
        ),
        allowFnLock = prefs.getBoolean(
            KEY_FN_ALLOW_LOCK,
            FunctionKeysConfig.DEFAULT_ALLOW_FN_LOCK
        )
    )

    fun updateFunctionKeysLongPressEnabled(enabled: Boolean) {
        val updated = _functionKeysConfig.value.copy(longPressEnabled = enabled)
        _functionKeysConfig.value = updated
        prefs.edit().putBoolean(KEY_FN_LONG_PRESS_ENABLED, enabled).apply()
    }

    fun updateFunctionKeysActivationDurationMs(durationMs: Long) {
        val clamped = FunctionKeysController.clampActivationDurationMs(durationMs)
        val updated = _functionKeysConfig.value.copy(activationDurationMs = clamped)
        _functionKeysConfig.value = updated
        prefs.edit().putLong(KEY_FN_ACTIVATION_DURATION_MS, clamped).apply()
    }

    fun restoreDefaultFunctionKeysActivationDuration() {
        updateFunctionKeysActivationDurationMs(FunctionKeysConfig.DEFAULT_ACTIVATION_DURATION_MS)
    }

    fun updateFunctionKeysShowSecondaryLabels(show: Boolean) {
        val updated = _functionKeysConfig.value.copy(showSecondaryLabels = show)
        _functionKeysConfig.value = updated
        prefs.edit().putBoolean(KEY_FN_SHOW_SECONDARY_LABELS, show).apply()
    }

    fun updateFunctionKeysAllowFnLock(allow: Boolean) {
        val updated = _functionKeysConfig.value.copy(allowFnLock = allow)
        _functionKeysConfig.value = updated
        prefs.edit().putBoolean(KEY_FN_ALLOW_LOCK, allow).apply()
    }

    private fun loadKeyboardPredictionConfigFromPrefs(): KeyboardPredictionConfig = KeyboardPredictionConfig(
        enabled = prefs.getBoolean(KEY_KEYBOARD_PREDICTION_ENABLED, KeyboardPredictionConfig.DEFAULT_ENABLED),
        language = PredictionLanguage.fromPrefValue(
            prefs.getString(KEY_KEYBOARD_PREDICTION_LANGUAGE, PredictionLanguage.DEFAULT.prefValue)
        ),
        nextWordEnabled = prefs.getBoolean(
            KEY_KEYBOARD_PREDICTION_NEXT_WORD,
            KeyboardPredictionConfig.DEFAULT_NEXT_WORD_ENABLED
        ),
        spellingCorrectionEnabled = prefs.getBoolean(
            KEY_KEYBOARD_PREDICTION_SPELLING,
            KeyboardPredictionConfig.DEFAULT_SPELLING_CORRECTION_ENABLED
        )
    )

    fun updateKeyboardPredictionEnabled(enabled: Boolean) {
        val updated = _keyboardPredictionConfig.value.copy(enabled = enabled)
        _keyboardPredictionConfig.value = updated
        prefs.edit().putBoolean(KEY_KEYBOARD_PREDICTION_ENABLED, enabled).apply()
        publishPredictionState(predictionCoordinator.updateConfig(updated))
    }

    fun updateKeyboardPredictionLanguage(language: PredictionLanguage) {
        val updated = _keyboardPredictionConfig.value.copy(language = language)
        _keyboardPredictionConfig.value = updated
        prefs.edit().putString(KEY_KEYBOARD_PREDICTION_LANGUAGE, language.prefValue).apply()
        publishPredictionState(predictionCoordinator.updateConfig(updated))
    }

    fun updateKeyboardPredictionNextWordEnabled(enabled: Boolean) {
        val updated = _keyboardPredictionConfig.value.copy(nextWordEnabled = enabled)
        _keyboardPredictionConfig.value = updated
        prefs.edit().putBoolean(KEY_KEYBOARD_PREDICTION_NEXT_WORD, enabled).apply()
        publishPredictionState(predictionCoordinator.updateConfig(updated))
    }

    fun updateKeyboardPredictionSpellingEnabled(enabled: Boolean) {
        val updated = _keyboardPredictionConfig.value.copy(spellingCorrectionEnabled = enabled)
        _keyboardPredictionConfig.value = updated
        prefs.edit().putBoolean(KEY_KEYBOARD_PREDICTION_SPELLING, enabled).apply()
        publishPredictionState(predictionCoordinator.updateConfig(updated))
    }

    private fun loadAdaptiveTouchConfigFromPrefs(): AdaptiveTouchConfig = AdaptiveTouchConfig(
        enabled = prefs.getBoolean(KEY_ADAPTIVE_TOUCH_ENABLED, AdaptiveTouchConfig.DEFAULT_ENABLED),
        strength = TouchCorrectionStrength.fromPrefValue(
            prefs.getString(KEY_ADAPTIVE_TOUCH_STRENGTH, TouchCorrectionStrength.DEFAULT.prefValue)
        ),
        personalizedLearningEnabled = prefs.getBoolean(
            KEY_ADAPTIVE_TOUCH_LEARNING,
            AdaptiveTouchConfig.DEFAULT_PERSONALIZED_LEARNING_ENABLED
        )
    )

    private fun syncAdaptiveTouchState() {
        val cfg = _adaptiveTouchConfig.value
        val useOffsets = cfg.enabled && cfg.personalizedLearningEnabled
        publishPredictionState(
            predictionCoordinator.updateAdaptiveTouchState(
                adaptiveConfig = cfg,
                offsetX = if (useOffsets) adaptiveTouchOffsetModel.meanOffsetX else 0f,
                offsetY = if (useOffsets) adaptiveTouchOffsetModel.meanOffsetY else 0f
            )
        )
    }

    fun updateAdaptiveTouchEnabled(enabled: Boolean) {
        val updated = _adaptiveTouchConfig.value.copy(enabled = enabled)
        _adaptiveTouchConfig.value = updated
        prefs.edit().putBoolean(KEY_ADAPTIVE_TOUCH_ENABLED, enabled).apply()
        syncAdaptiveTouchState()
    }

    fun updateAdaptiveTouchStrength(strength: TouchCorrectionStrength) {
        val updated = _adaptiveTouchConfig.value.copy(strength = strength)
        _adaptiveTouchConfig.value = updated
        prefs.edit().putString(KEY_ADAPTIVE_TOUCH_STRENGTH, strength.prefValue).apply()
        syncAdaptiveTouchState()
    }

    fun updateAdaptiveTouchLearningEnabled(enabled: Boolean) {
        val updated = _adaptiveTouchConfig.value.copy(personalizedLearningEnabled = enabled)
        _adaptiveTouchConfig.value = updated
        prefs.edit().putBoolean(KEY_ADAPTIVE_TOUCH_LEARNING, enabled).apply()
        syncAdaptiveTouchState()
    }

    fun resetAdaptiveTouchLearning() {
        adaptiveTouchOffsetModel.reset()
        _adaptiveTouchSampleCount.value = 0
        syncAdaptiveTouchState()
    }

    private fun loadSpacebarCaretConfigFromPrefs(): SpacebarCaretConfig = SpacebarCaretConfig(
        enabled = prefs.getBoolean(KEY_SPACEBAR_CARET_ENABLED, SpacebarCaretConfig.DEFAULT_ENABLED),
        sensitivity = SpacebarCaretSensitivity.fromPrefValue(
            prefs.getString(KEY_SPACEBAR_CARET_SENSITIVITY, SpacebarCaretSensitivity.DEFAULT.prefValue)
        )
    )

    fun updateSpacebarCaretEnabled(enabled: Boolean) {
        val updated = _spacebarCaretConfig.value.copy(enabled = enabled)
        _spacebarCaretConfig.value = updated
        prefs.edit().putBoolean(KEY_SPACEBAR_CARET_ENABLED, enabled).apply()
    }

    fun updateSpacebarCaretSensitivity(sensitivity: SpacebarCaretSensitivity) {
        val updated = _spacebarCaretConfig.value.copy(sensitivity = sensitivity)
        _spacebarCaretConfig.value = updated
        prefs.edit().putString(KEY_SPACEBAR_CARET_SENSITIVITY, sensitivity.prefValue).apply()
    }

    /**
     * Moves the Windows text insertion caret left or right via atomic LEFT/RIGHT virtual keys
     * (never mouse movement) and immediately invalidates local prediction and voice context
     * so stale word-replacement assumptions can never corrupt existing Windows text.
     */
    fun onSpacebarCaretStep(moveRight: Boolean) {
        if (predictionCoordinator.isContextSynchronized || voiceSegmentCommitCoordinator.isOwnershipSynchronized) {
            invalidateTypingPredictionContext("spacebar_caret_navigation")
        }
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val keyCode = if (moveRight) "RIGHT" else "LEFT"
        transport.sendVirtualKey(keyCode, KeyboardModifierMask.NONE)
    }

    // --- Dictado por voz accesible (Fase D.4.6) ---

    private fun publishVoiceState(next: VoiceDictationUiState) {
        val withUnsupported = if (_selectedChannel.value == ConnectionChannel.BLUETOOTH && next.draftTranscript.isNotEmpty()) {
            val unsupported = VoiceDictationInserter.findUnsupportedBluetoothChars(
                text = next.draftTranscript,
                layout = _hidKeyboardLayout.value
            )
            voiceDictationStateMachine.updateUnsupportedBluetoothChars(unsupported)
        } else {
            if (next.unsupportedBluetoothChars.isNotEmpty()) {
                voiceDictationStateMachine.updateUnsupportedBluetoothChars(emptyList())
            } else {
                next
            }
        }
        _voiceDictationState.value = withUnsupported
    }

    private fun refreshVoiceCapability() {
        val cap = speechRecognizerController.detectCapability()
        publishVoiceState(voiceDictationStateMachine.updateCapability(cap))
    }

    fun updateDictationLanguageMode(mode: DictationLanguageMode) {
        prefs.edit().putString(KEY_DICTATION_LANGUAGE, mode.prefValue).apply()
        publishVoiceState(voiceDictationStateMachine.updateLanguageMode(mode))
    }

    fun updateDictationPunctuationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DICTATION_PUNCTUATION, enabled).apply()
        publishVoiceState(voiceDictationStateMachine.updatePunctuationCommandsEnabled(enabled))
    }

    fun onMicrophoneButtonTapped(hasAudioPermission: Boolean) {
        val currentPhase = voiceDictationStateMachine.state.phase
        if (currentPhase == VoiceDictationPhase.LISTENING ||
            currentPhase == VoiceDictationPhase.STREAMING ||
            currentPhase == VoiceDictationPhase.PROCESSING
        ) {
            val action = voiceDictationStateMachine.onMicrophoneButtonTapped(hasAudioPermission)
            publishVoiceState(voiceDictationStateMachine.state)
            if (action == 0L) {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    speechRecognizerController.stopListening()
                }
            } else {
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    speechRecognizerController.cancelAndDestroy()
                }
            }
            return
        }
        if (!hasAudioPermission) {
            voiceDictationStateMachine.requestStartRecognition(hasAudioPermission = false)
            publishVoiceState(voiceDictationStateMachine.state)
            return
        }
        resolveAndStartSpeechSession(
            hasAudioPermission = true,
            forceStandardSystem = voiceDictationStateMachine.state.usingStandardSystemFallback
        )
    }

    fun onAudioPermissionResult(granted: Boolean) {
        if (!granted) {
            publishVoiceState(voiceDictationStateMachine.onPermissionRevoked())
            if (_voiceDictationState.value.phase == VoiceDictationPhase.IDLE) {
                voiceDictationStateMachine.requestStartRecognition(hasAudioPermission = false)
                publishVoiceState(voiceDictationStateMachine.state)
            }
            return
        }
        onMicrophoneButtonTapped(hasAudioPermission = true)
    }

    fun allowNetworkRecognitionAndStart(hasAudioPermission: Boolean) {
        prefs.edit().putBoolean(KEY_DICTATION_NETWORK_CONSENT, true).apply()
        voiceDictationStateMachine.grantNetworkConsent()
        publishVoiceState(voiceDictationStateMachine.state)
        resolveAndStartSpeechSession(hasAudioPermission = hasAudioPermission, forceStandardSystem = true)
    }

    fun stopVoiceListening() {
        val phase = voiceDictationStateMachine.state.phase
        if (phase == VoiceDictationPhase.LISTENING || phase == VoiceDictationPhase.STREAMING) {
            val activeId = voiceDictationStateMachine.state.activeSessionId
            voiceDictationStateMachine.markUserStopRequested(activeId)
            voiceDictationStateMachine.onEndOfSpeech(activeId)
            publishVoiceState(voiceDictationStateMachine.state)
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                speechRecognizerController.stopListening()
            }
        }
    }

    fun cancelVoiceDictation() {
        voiceTransmitGeneration.incrementAndGet()
        while (voiceTransmitQueue.tryReceive().isSuccess) {
            voiceQueuedCount.decrementAndGet().coerceAtLeast(0)
        }
        voiceInsertionJob?.cancel()
        voiceInsertionJob = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            speechRecognizerController.cancelAndDestroy()
        }
        publishVoiceState(voiceDictationStateMachine.discardAndClose())
    }

    fun retryVoiceDictation(hasAudioPermission: Boolean) {
        resolveAndStartSpeechSession(
            hasAudioPermission = hasAudioPermission,
            forceStandardSystem = voiceDictationStateMachine.state.usingStandardSystemFallback
        )
    }

    private fun resolveAndStartSpeechSession(
        hasAudioPermission: Boolean,
        forceStandardSystem: Boolean,
        disableSegmentedSession: Boolean = false,
        isAutomaticRecovery: Boolean = false,
        settleDelayMs: Long = 0L
    ) {
        val mode = voiceDictationStateMachine.state.languageMode
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            if (settleDelayMs > 0L) {
                delay(settleDelayMs)
            }
            speechRecognizerController.resolveEnginePlan(
                languageMode = mode,
                forceStandardSystem = forceStandardSystem,
                disableSegmentedSession = disableSegmentedSession
            ) { plan ->
                voiceDictationStateMachine.updateCapability(plan.capability)
                val sessionId = voiceDictationStateMachine.requestStartRecognition(
                    hasAudioPermission = hasAudioPermission,
                    resolvedLocaleTag = plan.localeTag,
                    segmentedSessionActive = plan.supportsSegmentedSession,
                    isAutomaticRecovery = isAutomaticRecovery
                )
                publishVoiceState(voiceDictationStateMachine.state)
                if (sessionId > 0L) {
                    launchSpeechSession(sessionId, plan)
                }
            }
        }
    }

    fun updateVoiceDraftTranscript(editedText: String) {
        publishVoiceState(voiceDictationStateMachine.updateDraftTranscript(editedText))
    }

    fun removeUnsupportedBluetoothCharsFromDraft() {
        val current = voiceDictationStateMachine.state.draftTranscript
        val unsupported = voiceDictationStateMachine.state.unsupportedBluetoothChars.toSet()
        if (unsupported.isEmpty()) return
        val cleaned = current.filterNot { it in unsupported }
        publishVoiceState(voiceDictationStateMachine.updateDraftTranscript(cleaned))
    }

    fun onAppBackgroundedForVoice() {
        val phase = voiceDictationStateMachine.state.phase
        if (phase == VoiceDictationPhase.LISTENING ||
            phase == VoiceDictationPhase.STREAMING ||
            phase == VoiceDictationPhase.PROCESSING
        ) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                speechRecognizerController.cancelAndDestroy()
            }
            publishVoiceState(voiceDictationStateMachine.onAppBackgrounded())
        }
    }

    private fun launchSpeechSession(sessionId: Long, plan: ResolvedSpeechEnginePlan) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            speechRecognizerController.startListening(
                sessionId = sessionId,
                plan = plan,
                listener = object : AndroidSpeechRecognizerController.Listener {
                    override fun onPartialTranscript(sessionId: Long, text: String) {
                        publishVoiceState(voiceDictationStateMachine.onPartialResult(sessionId, text))
                    }

                    override fun onSegmentFinalized(sessionId: Long, text: String) {
                        val finalized = voiceDictationStateMachine.onSegmentFinalized(sessionId, text)
                        publishVoiceState(voiceDictationStateMachine.state)
                        if (finalized != null) {
                            onFinalizedVoiceSegmentReady(finalized, keepListening = true)
                        }
                    }

                    override fun onEndOfSpeech(sessionId: Long) {
                        publishVoiceState(voiceDictationStateMachine.onEndOfSpeech(sessionId))
                    }

                    override fun onFinalTranscript(sessionId: Long, text: String) {
                        val next = voiceDictationStateMachine.onFinalResult(sessionId, text)
                        publishVoiceState(next)
                        val finalized = next.draftTranscript.trim()
                        if (next.phase == VoiceDictationPhase.REVIEW && finalized.isNotEmpty()) {
                            onFinalizedVoiceSegmentReady(finalized, keepListening = false)
                        }
                    }

                    override fun onSegmentedSessionEnded(sessionId: Long) {
                        publishVoiceState(voiceDictationStateMachine.onSegmentedSessionEnded(sessionId))
                    }

                    override fun onRecognitionError(
                        sessionId: Long,
                        detail: SpeechErrorDetail,
                        wasOnDeviceAttempt: Boolean
                    ) {
                        val stdAvailable = speechRecognizerController.isStandardSystemRecognizerAvailable()
                        val next = voiceDictationStateMachine.onRecognitionErrorDetail(
                            sessionId = sessionId,
                            detail = detail,
                            wasOnDeviceAttempt = wasOnDeviceAttempt,
                            standardRecognizerAvailable = stdAvailable
                        )
                        publishVoiceState(next)
                        when (voiceDictationStateMachine.pendingRecoveryAction) {
                            SpeechRecoveryAction.RETRY_ONCE_CONSENTED_STANDARD_RECOGNIZER -> {
                                speechRecognizerController.clearCachedSupportPlans()
                                resolveAndStartSpeechSession(
                                    hasAudioPermission = true,
                                    forceStandardSystem = true,
                                    disableSegmentedSession = false,
                                    isAutomaticRecovery = true,
                                    settleDelayMs = 120L
                                )
                            }
                            SpeechRecoveryAction.RETRY_ONCE_RECREATED_FRESH_NO_SEGMENTED -> {
                                speechRecognizerController.clearCachedSupportPlans()
                                resolveAndStartSpeechSession(
                                    hasAudioPermission = true,
                                    forceStandardSystem = true,
                                    disableSegmentedSession = true,
                                    isAutomaticRecovery = true,
                                    settleDelayMs = 120L
                                )
                            }
                            else -> Unit
                        }
                    }
                }
            )
        }
    }

    private fun onFinalizedVoiceSegmentReady(segment: String, keepListening: Boolean) {
        val clean = segment.trim()
        if (clean.isEmpty()) return
        val transport = transportRef.value
        val connected = _connectionState.value is ConnectionState.Connected
        val channelAtStart = _selectedChannel.value
        val layoutAtStart = _hidKeyboardLayout.value

        // If disconnected, keep text in REVIEW so the user never loses it
        if (!connected || transport == null) {
            voiceDictationStateMachine.updateDraftTranscript(clean)
            publishVoiceState(voiceDictationStateMachine.state)
            return
        }

        // In Bluetooth HID mode, NEVER silently omit unsupported characters: open REVIEW with explicit warning
        if (channelAtStart == ConnectionChannel.BLUETOOTH) {
            val unsupported = VoiceDictationInserter.findUnsupportedBluetoothChars(clean, layoutAtStart)
            if (unsupported.isNotEmpty()) {
                voiceDictationStateMachine.updateDraftTranscript(clean)
                voiceDictationStateMachine.updateUnsupportedBluetoothChars(unsupported, blockedText = clean)
                publishVoiceState(voiceDictationStateMachine.state)
                return
            }
        }

        // Safe FIFO off-UI insertion into Windows (never cancels an in-flight previous segment!)
        val depth = voiceQueuedCount.incrementAndGet()
        voiceDictationStateMachine.recordQueueAndTransmitMetrics(
            queuedCharsDelta = clean.length,
            queueDepth = depth
        )
        val enqueued = voiceTransmitQueue.trySend(
            QueuedVoiceTransmission(
                generation = voiceTransmitGeneration.get(),
                rawSegment = clean,
                keepListening = keepListening,
                channel = channelAtStart,
                bluetoothLayout = layoutAtStart
            )
        )
        if (!enqueued.isSuccess) {
            voiceQueuedCount.decrementAndGet().coerceAtLeast(0)
            voiceDictationStateMachine.updateDraftTranscript(clean)
            publishVoiceState(voiceDictationStateMachine.state)
        }
    }

    fun sendDictatedTextToWindows() {
        val transport = transportRef.value ?: run {
            publishVoiceState(voiceDictationStateMachine.onInsertionFailed(0, 0, VoiceDictationError.DISCONNECTED))
            return
        }
        val connected = _connectionState.value is ConnectionState.Connected
        if (!voiceDictationStateMachine.beginInsertion(isConnected = connected)) {
            publishVoiceState(voiceDictationStateMachine.state)
            return
        }
        publishVoiceState(voiceDictationStateMachine.state)
        val textToSend = voiceDictationStateMachine.state.draftTranscript
        val channelAtStart = _selectedChannel.value
        val layoutAtStart = _hidKeyboardLayout.value
        invalidateTypingPredictionContext()
        voiceInsertionJob?.cancel()
        voiceInsertionJob = viewModelScope.launch {
            val result = VoiceDictationInserter.insertConfirmedTranscript(
                rawText = textToSend,
                channel = channelAtStart,
                bluetoothLayout = layoutAtStart,
                isStillConnectedAndSameTransport = {
                    _connectionState.value is ConnectionState.Connected &&
                        _selectedChannel.value == channelAtStart
                },
                sendUnicodeText = { chunk -> transport.sendUnicodeText(chunk) },
                sendVirtualKey = { key, mask -> transport.sendVirtualKey(key, mask) },
                onProgress = { transmitted, total ->
                    publishVoiceState(voiceDictationStateMachine.onInsertionProgress(transmitted, total))
                }
            )
            if (result.status == DictationInsertionStatus.TRANSMITTED) {
                publishVoiceState(
                    voiceDictationStateMachine.onInsertionCompleted(
                        transmitted = result.transmittedChars,
                        total = result.totalChars
                    )
                )
            } else {
                publishVoiceState(
                    voiceDictationStateMachine.onInsertionFailed(
                        transmitted = result.transmittedChars,
                        total = result.totalChars,
                        error = result.error ?: VoiceDictationError.PARTIAL_INSERTION_FAILED
                    )
                )
            }
        }
    }

    fun updatePersonalDictionaryEnabled(enabled: Boolean) {
        personalDictionary.setEnabled(enabled)
        _personalDictionaryEnabled.value = enabled
        prefs.edit().putBoolean(KEY_PERSONAL_DICT_ENABLED, enabled).apply()
        if (!enabled && _autoLearningEnabled.value) {
            updateAutoLearningEnabled(false)
        }
        publishPredictionState(predictionCoordinator.refreshSuggestions())
    }

    fun updateAutoLearningEnabled(enabled: Boolean) {
        _autoLearningEnabled.value = enabled
        hybridLearner.setAutoLearningEnabled(enabled)
        prefs.edit().putBoolean(KEY_AUTO_LEARNING_ENABLED, enabled).apply()
    }

    fun addPersonalDictionaryWord(word: String): Boolean {
        val lang = when (_keyboardPredictionConfig.value.language) {
            PredictionLanguage.ENGLISH_FIRST, PredictionLanguage.ENGLISH_ONLY -> "en"
            else -> "es"
        }
        val added = personalDictionary.addWord(word, lang)
        if (added) {
            _personalDictionaryWords.value = personalDictionary.allWords()
            publishPredictionState(predictionCoordinator.refreshSuggestions())
        }
        return added
    }

    fun removePersonalDictionaryWord(word: String) {
        if (personalDictionary.removeWord(word)) {
            _personalDictionaryWords.value = personalDictionary.allWords()
            publishPredictionState(predictionCoordinator.refreshSuggestions())
        }
    }

    fun clearPersonalDictionary() {
        personalDictionary.clearAll()
        hybridLearner.clearObservations()
        _personalDictionaryWords.value = emptyList()
        publishPredictionState(predictionCoordinator.refreshSuggestions())
    }

    /**
     * Long-press on a suggestion chip (Phase D.4.3 Checkpoint B):
     * - Unknown typed word -> opens explicit "Add to personal dictionary" confirmation dialog.
     * - Known word -> opens compact educational dictionary explanation popup (never inserts text).
     */
    fun onLongPressWordSuggestion(suggestion: WordSuggestion) {
        val word = suggestion.text.trim()
        if (!com.androidremote.domain.keyboard.SingleWordValidator.isSingleWord(word)) return
        if (suggestion.isUnknownTypedWord) {
            _wordInspectionDialog.value = WordInspectionDialogState.ConfirmAddUnknownWord(word = word)
        } else {
            val entry = educationalDictionary.lookup(word, _keyboardPredictionConfig.value.language)
            _wordInspectionDialog.value = WordInspectionDialogState.EducationalExplanation(
                word = word,
                entry = entry
            )
        }
    }

    fun dismissWordInspectionDialog() {
        _wordInspectionDialog.value = null
    }

    fun confirmAddInspectedWordToPersonal(word: String) {
        if (!_personalDictionaryEnabled.value) {
            updatePersonalDictionaryEnabled(true)
        }
        addPersonalDictionaryWord(word)
        _wordInspectionDialog.value = null
    }

    fun invalidateTypingPredictionContext() {
        invalidateTypingPredictionContext("external_invalidation")
    }

    fun invalidateTypingPredictionContext(reason: String) {
        voiceSegmentCommitCoordinator.onExternalInvalidation()
        publishPredictionState(predictionCoordinator.invalidateContext(reason))
    }

    private fun publishPredictionState(nextSuggestions: List<WordSuggestion>) {
        _wordSuggestions.value = nextSuggestions
        _lastPredictionDiagnostic.value = predictionCoordinator.currentDiagnostic
    }

    /**
     * Alterna la posición vertical entre teclado y trackpad con debounce de 250 ms y persistencia.
     * No modifica la conexión TCP, el modo de teclado ni ningún botón de mouse bloqueado.
     */
    fun toggleWorkspaceSwap() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWorkspaceSwapMs < WORKSPACE_SWAP_DEBOUNCE_MS) {
            return
        }
        lastWorkspaceSwapMs = now
        val updated = !_isWorkspaceSwapped.value
        _isWorkspaceSwapped.value = updated
        prefs.edit().putBoolean(KEY_WORKSPACE_SWAPPED, updated).apply()
    }

    fun searchPcsInNetwork() {
        lanDiscovery.startSearch()
    }

    fun updateRememberLastComputer(enabled: Boolean) {
        val current = _autoConnectSettings.value
        val updated = current.copy(rememberLastComputer = enabled)
        _autoConnectSettings.value = updated
        prefs.edit().putBoolean(KEY_REMEMBER_LAST_COMPUTER, enabled).apply()
        if (!enabled) {
            cancelPendingAutoConnect()
            clearSavedComputerProfile()
            suppressNextPersistForActiveSession = true
            _autoConnectStatus.value = AutoConnectStatus.Idle
        }
    }

    fun updateAutoConnectOnLaunch(enabled: Boolean) {
        val updated = _autoConnectSettings.value.copy(autoConnectOnLaunch = enabled)
        _autoConnectSettings.value = updated
        prefs.edit().putBoolean(KEY_AUTO_CONNECT_ON_LAUNCH, enabled).apply()
        if (!enabled) {
            cancelPendingAutoConnect()
            _autoConnectStatus.value = AutoConnectStatus.Idle
        }
    }

    fun forgetSavedComputer() {
        cancelPendingAutoConnect()
        clearSavedComputerProfile()
        // Evita recrear el perfil inmediatamente si ya existe una sesión activa sin desconectarla.
        // Conserva la confianza criptográfica local (removeTrustedComputer es una acción separada).
        suppressNextPersistForActiveSession = true
        _autoConnectStatus.value = AutoConnectStatus.Idle
    }

    fun removeTrustedComputer(receiverId: String) {
        if (trustStore.removeTrustedReceiver(receiverId)) {
            _trustedReceivers.value = trustStore.getAllTrustedReceivers()
        }
    }

    fun isSavedComputerTrusted(): Boolean {
        val rid = _savedComputerProfile.value?.receiverId?.trim().orEmpty()
        return rid.isNotEmpty() && trustStore.getTrustedReceiver(rid) != null
    }

    fun openPairingDialog(host: String, port: Int, pcName: String) {
        pairingJob?.cancel()
        _pairingDialogState.value = PairingDialogState(
            host = host.trim(),
            port = port,
            pcName = pcName.ifBlank { host.trim() }
        )
    }

    fun onPairingDigitTap(digit: Char) {
        val current = _pairingDialogState.value ?: return
        if (!digit.isDigit() || current.digits.length >= 3) return
        if (current.step == PairingDialogStep.VERIFYING || current.step == PairingDialogStep.WAITING_WINDOWS_APPROVAL) return

        val nextDigits = current.digits + digit
        val updated = current.copy(
            digits = nextDigits,
            step = PairingDialogStep.ENTER_CODE,
            errorMessage = null
        )
        _pairingDialogState.value = updated

        // Envío automático inmediato al introducir el 3.º dígito (preservando ceros iniciales como 007 / 073)
        if (nextDigits.length == 3) {
            submitThreeDigitPairing(updated)
        }
    }

    fun onPairingBackspace() {
        val current = _pairingDialogState.value ?: return
        if (current.step == PairingDialogStep.VERIFYING || current.step == PairingDialogStep.WAITING_WINDOWS_APPROVAL) return
        if (current.digits.isEmpty()) return
        _pairingDialogState.value = current.copy(digits = current.digits.dropLast(1))
    }

    fun cancelPairingDialog() {
        pairingJob?.cancel()
        pairingJob = null
        _pairingDialogState.value = null
    }

    private fun submitThreeDigitPairing(state: PairingDialogState) {
        val locCtx = AppLocaleHelper.localizedContext(appContext, _appLanguage.value)
        if (state.attemptsUsedOnAndroid >= 3) {
            _pairingDialogState.value = state.copy(
                digits = "",
                step = PairingDialogStep.ERROR,
                errorMessage = locCtx.getString(R.string.pair_err_exhausted)
            )
            return
        }

        pairingJob?.cancel()
        _pairingDialogState.value = state.copy(
            step = PairingDialogStep.VERIFYING,
            errorMessage = null,
            attemptsUsedOnAndroid = state.attemptsUsedOnAndroid + 1
        )

        pairingJob = viewModelScope.launch {
            val result = PairingCryptoClient.executePairing(
                host = state.host,
                port = state.port,
                threeDigitCode = state.digits,
                keystoreManager = keystoreManager,
                trustStore = trustStore,
                onWaitingWindowsApproval = {
                    val cur = _pairingDialogState.value
                    if (cur != null) {
                        _pairingDialogState.value = cur.copy(step = PairingDialogStep.WAITING_WINDOWS_APPROVAL)
                    }
                }
            )

            val cur = _pairingDialogState.value ?: return@launch
            when (result) {
                is PairingResult.Success -> {
                    _trustedReceivers.value = trustStore.getAllTrustedReceivers()
                    _pairingDialogState.value = null
                    _autoConnectStatus.value = AutoConnectStatus.Idle
                    pendingTargetDisplayName = result.displayName
                    updateIpAddress(state.host)
                    updatePortText(state.port.toString())
                    startConnectionInternal(
                        host = state.host,
                        port = state.port,
                        pcName = result.displayName,
                        expectedReceiverId = result.receiverId,
                        pinnedServerSpkiSha256 = result.pinnedSpkiSha256,
                        maxInitialAttempts = 0,
                        connectTimeoutMs = MANUAL_CONNECT_SOCKET_TIMEOUT_MS,
                        isAutoConnect = false
                    )
                }

                is PairingResult.InvalidCode -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ENTER_CODE,
                        errorMessage = locCtx.getString(R.string.pair_err_invalid_code, result.attemptsRemaining)
                    )
                }

                PairingResult.AttemptsExhausted -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = locCtx.getString(R.string.pair_err_exhausted)
                    )
                }

                PairingResult.Expired -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = locCtx.getString(R.string.pair_err_expired)
                    )
                }

                PairingResult.NotEnabledOnWindows -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = locCtx.getString(R.string.pair_err_not_enabled)
                    )
                }

                PairingResult.RejectedByUser -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = locCtx.getString(R.string.pair_err_rejected)
                    )
                }

                PairingResult.ChannelMismatch -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = locCtx.getString(R.string.pair_err_channel_mismatch)
                    )
                }

                is PairingResult.Failed -> {
                    _pairingDialogState.value = cur.copy(
                        digits = "",
                        step = PairingDialogStep.ERROR,
                        errorMessage = result.reason
                    )
                }
            }
        }
    }

    private fun loadAutoConnectSettingsFromPrefs(): AutoConnectSettings = AutoConnectSettings(
        rememberLastComputer = prefs.getBoolean(
            KEY_REMEMBER_LAST_COMPUTER,
            AutoConnectSettings.DEFAULT_REMEMBER_LAST_COMPUTER
        ),
        autoConnectOnLaunch = prefs.getBoolean(
            KEY_AUTO_CONNECT_ON_LAUNCH,
            AutoConnectSettings.DEFAULT_AUTO_CONNECT_ON_LAUNCH
        )
    )

    private fun loadSavedComputerProfileFromPrefs(): SavedComputerProfile? {
        val ip = prefs.getString(KEY_SAVED_PC_IP, null)?.trim().orEmpty()
        val port = prefs.getInt(KEY_SAVED_PC_PORT, 0)
        if (ip.isEmpty() || port !in 1..65535) {
            return null
        }
        val name = prefs.getString(KEY_SAVED_PC_NAME, null)?.trim().orEmpty().ifEmpty { ip }
        val connType = prefs.getString(KEY_SAVED_PC_CHANNEL, SavedComputerProfile.DEFAULT_CONNECTION_TYPE)
            ?.trim().orEmpty().ifEmpty { SavedComputerProfile.DEFAULT_CONNECTION_TYPE }
        val receiverId = prefs.getString(KEY_SAVED_PC_RECEIVER_ID, null)?.trim().orEmpty()
        val schemaVersion = prefs.getInt(KEY_SAVED_PC_SCHEMA_VERSION, SavedComputerProfile.CURRENT_SCHEMA_VERSION)
        return SavedComputerProfile(
            displayName = name,
            ipAddress = ip,
            tcpPort = port,
            connectionType = connType,
            receiverId = receiverId,
            schemaVersion = schemaVersion
        )
    }

    private fun persistSavedComputerProfile(profile: SavedComputerProfile) {
        _savedComputerProfile.value = profile
        prefs.edit()
            .putInt(KEY_SAVED_PC_SCHEMA_VERSION, profile.schemaVersion)
            .putString(KEY_SAVED_PC_NAME, profile.displayName)
            .putString(KEY_SAVED_PC_IP, profile.ipAddress)
            .putInt(KEY_SAVED_PC_PORT, profile.tcpPort)
            .putString(KEY_SAVED_PC_CHANNEL, profile.connectionType)
            .putString(KEY_SAVED_PC_RECEIVER_ID, profile.receiverId)
            .apply()
    }

    private fun clearSavedComputerProfile() {
        _savedComputerProfile.value = null
        prefs.edit()
            .remove(KEY_SAVED_PC_SCHEMA_VERSION)
            .remove(KEY_SAVED_PC_NAME)
            .remove(KEY_SAVED_PC_IP)
            .remove(KEY_SAVED_PC_PORT)
            .remove(KEY_SAVED_PC_CHANNEL)
            .remove(KEY_SAVED_PC_RECEIVER_ID)
            .apply()
    }

    private fun onHandshakeConnected(state: ConnectionState.Connected) {
        val resolvedHost = state.host.ifBlank { state.target.substringBefore(":").trim() }
        val resolvedPort = if (state.port in 1..65535) {
            state.port
        } else {
            state.target.substringAfter(":", "").toIntOrNull() ?: 45678
        }
        val resolvedName = state.pcName.trim()
            .ifEmpty { pendingTargetDisplayName?.trim().orEmpty() }
            .ifEmpty {
                val existing = _savedComputerProfile.value
                if (existing != null &&
                    (existing.receiverId.isNotBlank() && existing.receiverId.equals(state.receiverId, ignoreCase = true) ||
                        existing.ipAddress == resolvedHost)
                ) {
                    existing.displayName
                } else {
                    ""
                }
            }
            .ifEmpty { resolvedHost }

        if (state.receiverId.isNotBlank() && trustStore.getTrustedReceiver(state.receiverId)?.isPendingCommit == true) {
            // Recuperación segura del Escenario F: Windows sí guardó y ECDSA se autenticó con éxito -> promover a comprometido.
            trustStore.markCommitted(state.receiverId)
            _trustedReceivers.value = trustStore.getAllTrustedReceivers()
        }

        reconnectCoordinator.onAuthenticatedConnectionEstablished(SystemClock.elapsedRealtime())
        if (_autoConnectStatus.value is AutoConnectStatus.ConnectingLast ||
            _autoConnectStatus.value is AutoConnectStatus.SearchingSaved ||
            _autoConnectStatus.value is AutoConnectStatus.Reconnecting ||
            _autoConnectStatus.value is AutoConnectStatus.WaitingForComputer ||
            _autoConnectStatus.value is AutoConnectStatus.WaitingForWifi
        ) {
            _autoConnectStatus.value = AutoConnectStatus.ConnectedTo(resolvedName)
        }

        if (_autoConnectSettings.value.rememberLastComputer &&
            !suppressNextPersistForActiveSession &&
            resolvedHost.isNotBlank() &&
            resolvedPort in 1..65535
        ) {
            val profile = SavedComputerProfile(
                displayName = resolvedName,
                ipAddress = resolvedHost,
                tcpPort = resolvedPort,
                connectionType = state.channel.name,
                receiverId = state.receiverId.trim(),
                schemaVersion = SavedComputerProfile.CURRENT_SCHEMA_VERSION
            )
            persistSavedComputerProfile(profile)

            if (_ipAddress.value != resolvedHost) {
                updateIpAddress(resolvedHost)
            }
            if (_portText.value != resolvedPort.toString()) {
                updatePortText(resolvedPort.toString())
            }
        }
    }

    private fun onManualDisconnectObserved() {
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(true)
        reconnectCoordinator.onUserManualDisconnect()
        cancelPendingAutoConnect()
        _autoConnectStatus.value = AutoConnectStatus.ManuallyDisconnected
    }

    private fun cancelPendingAutoConnect() {
        autoConnectGeneration.incrementAndGet()
        autoConnectJob?.cancel()
        autoConnectJob = null
    }

    private fun registerNetworkCallback() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                viewModelScope.launch {
                    val hasLocal = isLocalNetworkAvailable()
                    if (!hasLocal) return@launch
                    val decision = reconnectCoordinator.onWifiAvailabilityChanged(
                        available = true,
                        nowMonotonicMs = SystemClock.elapsedRealtime()
                    )
                    if (decision is ReconnectDecision.RetryAfter) {
                        val transport = transportRef.value ?: return@launch
                        startReconnectSupervisorIfEligible(
                            transport = transport,
                            initialFailure = ReconnectFailureKind.NETWORK_LOST,
                            startImmediately = true
                        )
                    }
                }
            }

            override fun onLost(network: Network) {
                viewModelScope.launch {
                    if (!isLocalNetworkAvailable()) {
                        val decision = reconnectCoordinator.onWifiAvailabilityChanged(
                            available = false,
                            nowMonotonicMs = SystemClock.elapsedRealtime()
                        )
                        if (decision is ReconnectDecision.WaitForWifi) {
                            cancelPendingAutoConnect()
                            _autoConnectStatus.value = AutoConnectStatus.WaitingForWifi
                        }
                    }
                }
            }
        }
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        } catch (_: Exception) {
            networkCallback = null
        }
    }

    private fun isAutoReconnectIntentActive(): Boolean {
        val settings = _autoConnectSettings.value
        return (settings.rememberLastComputer && settings.autoConnectOnLaunch) || _autoReconnect.value
    }

    private fun startReconnectSupervisorIfEligible(
        transport: RemoteTransport,
        initialFailure: ReconnectFailureKind,
        startImmediately: Boolean = false
    ) {
        if (_selectedChannel.value != ConnectionChannel.WIFI) return
        if (AutoConnectSessionGate.manualDisconnectInCurrentSession.get()) {
            _autoConnectStatus.value = AutoConnectStatus.ManuallyDisconnected
            return
        }
        val profile = _savedComputerProfile.value ?: return
        val expectedId = profile.receiverId.takeIf { it.isNotBlank() } ?: return
        val trusted = trustStore.getTrustedReceiver(expectedId)
        reconnectCoordinator.configure(
            autoReconnectEnabled = isAutoReconnectIntentActive(),
            hasTrustedSavedComputer = trusted != null
        )
        if (!isAutoReconnectIntentActive()) return
        if (trusted == null) {
            _autoConnectStatus.value = AutoConnectStatus.PairingRequired
            return
        }
        val currentState = transport.connectionState.value
        if (currentState is ConnectionState.Connected) return
        if (autoConnectJob?.isActive == true && !startImmediately) return

        val myGeneration = autoConnectGeneration.incrementAndGet()
        autoConnectJob?.cancel()
        autoConnectJob = viewModelScope.launch {
            runSupervisedReconnectLoop(
                generation = myGeneration,
                transport = transport,
                initialFailure = initialFailure,
                startImmediately = startImmediately
            )
        }
    }

    private fun isLocalNetworkAvailable(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Inicia la conexión automática al último computador guardado una sola vez por sesión de proceso
     * al abrir la aplicación, siempre que esté habilitada y no exista desconexión manual ni sesión activa.
     */
    private fun triggerLaunchAutoConnectIfNeeded(transport: RemoteTransport) {
        if (AutoConnectSessionGate.manualDisconnectInCurrentSession.get()) {
            return
        }
        val settings = _autoConnectSettings.value
        if (!settings.rememberLastComputer || !settings.autoConnectOnLaunch) {
            return
        }
        val currentState = transport.connectionState.value
        if (currentState is ConnectionState.Connected || currentState is ConnectionState.Connecting) {
            AutoConnectSessionGate.hasAttemptedLaunchAutoConnect.set(true)
            return
        }

        if (_selectedChannel.value == ConnectionChannel.BLUETOOTH) {
            val bt = bluetoothTransportRef.value
            if (bt == null || !bt.isReadyForStartupAutoConnect()) {
                // Separate preferred transport from readiness: never crash or silently switch to Wi-Fi
                bt?.refreshDiagnostics()
                return
            }
            if (!AutoConnectSessionGate.hasAttemptedLaunchAutoConnect.compareAndSet(false, true)) {
                return
            }
            connectBluetoothHid()
            return
        }

        val profile = _savedComputerProfile.value ?: return

        if (!AutoConnectSessionGate.hasAttemptedLaunchAutoConnect.compareAndSet(false, true)) {
            return
        }

        startReconnectSupervisorIfEligible(
            transport = transport,
            initialFailure = ReconnectFailureKind.RECEIVER_UNAVAILABLE,
            startImmediately = true
        )
    }

    private suspend fun runSupervisedReconnectLoop(
        generation: Long,
        transport: RemoteTransport,
        initialFailure: ReconnectFailureKind,
        startImmediately: Boolean
    ) {
        fun isStale(): Boolean =
            autoConnectGeneration.get() != generation ||
                AutoConnectSessionGate.manualDisconnectInCurrentSession.get() ||
                !isAutoReconnectIntentActive()

        if (isStale()) return

        var firstPass = startImmediately
        var lastFailureKind = initialFailure

        while (!isStale()) {
            val profile = _savedComputerProfile.value ?: return
            val expectedId = profile.receiverId.takeIf { it.isNotBlank() }
            val trusted = expectedId?.let { trustStore.getTrustedReceiver(it) }
            reconnectCoordinator.configure(
                autoReconnectEnabled = isAutoReconnectIntentActive(),
                hasTrustedSavedComputer = trusted != null
            )

            if (trusted == null || expectedId == null) {
                _autoConnectStatus.value = AutoConnectStatus.PairingRequired
                return
            }

            if (!isLocalNetworkAvailable()) {
                reconnectCoordinator.onWifiAvailabilityChanged(false, SystemClock.elapsedRealtime())
                _autoConnectStatus.value = AutoConnectStatus.WaitingForWifi
                return
            } else {
                reconnectCoordinator.onWifiAvailabilityChanged(true, SystemClock.elapsedRealtime())
            }

            var shouldRediscover = false
            if (!firstPass) {
                val (decision, _) = reconnectCoordinator.onConnectionLostOrFailed(
                    failureKind = lastFailureKind,
                    nowMonotonicMs = SystemClock.elapsedRealtime()
                )
                when (decision) {
                    is ReconnectDecision.StopManuallyDisconnected -> {
                        _autoConnectStatus.value = AutoConnectStatus.ManuallyDisconnected
                        return
                    }
                    is ReconnectDecision.StopDisabled -> {
                        _autoConnectStatus.value = AutoConnectStatus.Idle
                        return
                    }
                    is ReconnectDecision.StopFailClosed -> {
                        _autoConnectStatus.value = mapUiStateToAutoConnectStatus(decision.uiState)
                        return
                    }
                    is ReconnectDecision.WaitForWifi -> {
                        _autoConnectStatus.value = AutoConnectStatus.WaitingForWifi
                        return
                    }
                    is ReconnectDecision.RetryAfter -> {
                        shouldRediscover = decision.useUdpRediscovery
                        _autoConnectStatus.value = mapUiStateToAutoConnectStatus(decision.uiState)
                        if (decision.delayMs > 0L) {
                            delay(decision.delayMs)
                        }
                        if (isStale()) return
                    }
                }
            } else {
                firstPass = false
                _autoConnectStatus.value = AutoConnectStatus.ConnectingLast
            }

            if (transport.connectionState.value is ConnectionState.Connected) {
                return
            }

            // Paso 1: intento directo a la última IP conocida con pinning TLS estricto
            pendingTargetDisplayName = profile.displayName
            suppressNextPersistForActiveSession = false

            val directStarted = startConnectionInternal(
                host = profile.ipAddress,
                port = profile.tcpPort,
                pcName = profile.displayName,
                expectedReceiverId = expectedId,
                pinnedServerSpkiSha256 = trusted.pinnedServerSpkiSha256,
                maxInitialAttempts = 1,
                connectTimeoutMs = AUTO_CONNECT_SOCKET_TIMEOUT_MS,
                isAutoConnect = true,
                managedBySupervisor = true
            )

            if (isStale()) return

            val directOutcome = if (directStarted) {
                awaitSingleConnectOutcome(transport, AUTO_CONNECT_DIRECT_WAIT_MS)
            } else {
                null
            }
            if (isStale()) return

            if (directOutcome is ConnectionState.Connected) {
                val connectedName = directOutcome.pcName.ifBlank { profile.displayName }
                _autoConnectStatus.value = AutoConnectStatus.ConnectedTo(connectedName)
                return
            }

            if (directOutcome is ConnectionState.Error && directOutcome.isAuthRequired) {
                _autoConnectStatus.value = AutoConnectStatus.PairingRequired
                return
            }

            if (directOutcome is ConnectionState.Error && directOutcome.isServerBusy) {
                lastFailureKind = ReconnectFailureKind.SERVER_BUSY
                _autoConnectStatus.value = AutoConnectStatus.ServerBusy
                continue
            }

            val hadCertMismatchAtSavedIp = directOutcome is ConnectionState.Error && directOutcome.isCertificateMismatch
            val hadIdentityMismatchAtSavedIp = directOutcome is ConnectionState.Error && directOutcome.isIdentityMismatch

            // Paso 2: redescubrimiento UDP si falló la IP guardada, cambió la IP o hubo mismatch en la IP antigua
            if (shouldRediscover || hadCertMismatchAtSavedIp || hadIdentityMismatchAtSavedIp || directOutcome == null || directOutcome is ConnectionState.Error) {
                if (!isLocalNetworkAvailable()) {
                    _autoConnectStatus.value = AutoConnectStatus.WaitingForWifi
                    return
                }
                _autoConnectStatus.value = AutoConnectStatus.SearchingSaved
                val rediscovered = lanDiscovery.findReceiverById(targetReceiverId = expectedId)
                if (isStale()) return

                if (rediscovered == null) {
                    if (hadCertMismatchAtSavedIp) {
                        _autoConnectStatus.value = AutoConnectStatus.IdentityMismatch
                        return
                    }
                    lastFailureKind = ReconnectFailureKind.RECEIVER_UNAVAILABLE
                    continue
                }

                if (hadCertMismatchAtSavedIp && rediscovered.ipAddress == profile.ipAddress) {
                    _autoConnectStatus.value = AutoConnectStatus.IdentityMismatch
                    return
                }

                // Paso 3: intentar conexión al endpoint descubierto exigiendo exactamente el mismo SPKI y ECDSA.
                // La IP guardada NO se actualiza hasta que onHandshakeConnected() confirma la autenticación.
                _autoConnectStatus.value = AutoConnectStatus.Reconnecting
                pendingTargetDisplayName = rediscovered.pcName.ifBlank { profile.displayName }
                val rediscoveredStarted = startConnectionInternal(
                    host = rediscovered.ipAddress,
                    port = rediscovered.tcpPort,
                    pcName = rediscovered.pcName.ifBlank { profile.displayName },
                    expectedReceiverId = expectedId,
                    pinnedServerSpkiSha256 = trusted.pinnedServerSpkiSha256,
                    maxInitialAttempts = 1,
                    connectTimeoutMs = AUTO_CONNECT_SOCKET_TIMEOUT_MS,
                    isAutoConnect = true,
                    managedBySupervisor = true
                )
                if (isStale()) return

                val finalOutcome = if (rediscoveredStarted) {
                    awaitSingleConnectOutcome(transport, AUTO_CONNECT_DIRECT_WAIT_MS)
                } else {
                    null
                }
                if (isStale()) return

                when {
                    finalOutcome is ConnectionState.Connected -> {
                        val connectedName = finalOutcome.pcName.ifBlank { rediscovered.pcName.ifBlank { profile.displayName } }
                        _autoConnectStatus.value = AutoConnectStatus.ConnectedTo(connectedName)
                        return
                    }
                    finalOutcome is ConnectionState.Error && finalOutcome.isCertificateMismatch -> {
                        _autoConnectStatus.value = AutoConnectStatus.IdentityMismatch
                        return
                    }
                    finalOutcome is ConnectionState.Error && finalOutcome.isIdentityMismatch -> {
                        _autoConnectStatus.value = AutoConnectStatus.IdentityMismatch
                        return
                    }
                    finalOutcome is ConnectionState.Error && finalOutcome.isAuthRequired -> {
                        _autoConnectStatus.value = AutoConnectStatus.PairingRequired
                        return
                    }
                    finalOutcome is ConnectionState.Error && finalOutcome.isServerBusy -> {
                        lastFailureKind = ReconnectFailureKind.SERVER_BUSY
                        _autoConnectStatus.value = AutoConnectStatus.ServerBusy
                    }
                    else -> {
                        lastFailureKind = ReconnectFailureKind.RECEIVER_UNAVAILABLE
                    }
                }
            } else {
                lastFailureKind = ReconnectFailureKind.RECEIVER_UNAVAILABLE
            }
        }
    }

    private fun mapUiStateToAutoConnectStatus(state: ReconnectUiState): AutoConnectStatus = when (state) {
        ReconnectUiState.IDLE -> AutoConnectStatus.Idle
        ReconnectUiState.CONNECTED -> AutoConnectStatus.Idle
        ReconnectUiState.RECONNECTING -> AutoConnectStatus.Reconnecting
        ReconnectUiState.WAITING_FOR_COMPUTER -> AutoConnectStatus.WaitingForComputer
        ReconnectUiState.WAITING_FOR_WIFI -> AutoConnectStatus.WaitingForWifi
        ReconnectUiState.MANUALLY_DISCONNECTED -> AutoConnectStatus.ManuallyDisconnected
        ReconnectUiState.VERIFY_COMPUTER_IDENTITY -> AutoConnectStatus.IdentityMismatch
        ReconnectUiState.PAIRING_REQUIRED -> AutoConnectStatus.PairingRequired
        ReconnectUiState.SERVER_BUSY -> AutoConnectStatus.ServerBusy
    }

    private suspend fun awaitSingleConnectOutcome(
        transport: RemoteTransport,
        timeoutMs: Long
    ): ConnectionState? {
        // Espera breve a que el servicio arranque el intento (Connecting) o resuelva directamente.
        return withTimeoutOrNull(timeoutMs) {
            var sawConnecting = transport.connectionState.value is ConnectionState.Connecting
            transport.connectionState.first { state ->
                when (state) {
                    is ConnectionState.Connecting -> {
                        sawConnecting = true
                        false
                    }
                    is ConnectionState.Connected -> true
                    is ConnectionState.Error -> !state.isRetrying && sawConnecting
                    is ConnectionState.Disconnected -> sawConnecting
                }
            }
        }
    }

    fun selectAndConnectPc(pc: DiscoveredPc) {
        cancelPendingAutoConnect()
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(false)
        reconnectCoordinator.onUserExplicitConnect()
        suppressNextPersistForActiveSession = false
        _autoConnectStatus.value = AutoConnectStatus.Idle
        pendingTargetDisplayName = pc.pcName
        updateIpAddress(pc.ipAddress)
        updatePortText(pc.tcpPort.toString())

        val trusted = pc.receiverId.takeIf { it.isNotBlank() }?.let { trustStore.getTrustedReceiver(it) }
        if (trusted == null) {
            openPairingDialog(pc.ipAddress, pc.tcpPort, pc.pcName)
            return
        }

        startConnectionInternal(
            host = pc.ipAddress,
            port = pc.tcpPort,
            pcName = pc.pcName,
            expectedReceiverId = pc.receiverId.takeIf { it.isNotBlank() },
            pinnedServerSpkiSha256 = trusted.pinnedServerSpkiSha256,
            maxInitialAttempts = 0,
            connectTimeoutMs = MANUAL_CONNECT_SOCKET_TIMEOUT_MS,
            isAutoConnect = false
        )
    }

    fun connectWifi() {
        cancelPendingAutoConnect()
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(false)
        reconnectCoordinator.onUserExplicitConnect()
        suppressNextPersistForActiveSession = false
        _autoConnectStatus.value = AutoConnectStatus.Idle
        pendingTargetDisplayName = null
        val host = _ipAddress.value.trim()
        val port = _portText.value.toIntOrNull() ?: 0
        if (host.isEmpty() || port !in 1..65535) {
            startConnectionInternal(host, port, null, null, null, 0, MANUAL_CONNECT_SOCKET_TIMEOUT_MS, false)
            return
        }

        val saved = _savedComputerProfile.value
        val trusted = if (saved != null && saved.ipAddress == host && saved.receiverId.isNotBlank()) {
            trustStore.getTrustedReceiver(saved.receiverId)
        } else {
            trustStore.getAllTrustedReceivers().singleOrNull()
        }

        if (trusted == null) {
            openPairingDialog(host, port, saved?.displayName ?: host)
            return
        }

        startConnectionInternal(
            host = host,
            port = port,
            pcName = trusted.displayName,
            expectedReceiverId = trusted.receiverId,
            pinnedServerSpkiSha256 = trusted.pinnedServerSpkiSha256,
            maxInitialAttempts = 0,
            connectTimeoutMs = MANUAL_CONNECT_SOCKET_TIMEOUT_MS,
            isAutoConnect = false
        )
    }

    /**
     * Pide al servicio en primer plano que abra (o reutilice) la conexión TCP segura (TLS).
     */
    private fun startConnectionInternal(
        host: String,
        port: Int,
        pcName: String?,
        expectedReceiverId: String?,
        pinnedServerSpkiSha256: String?,
        maxInitialAttempts: Int,
        connectTimeoutMs: Int,
        isAutoConnect: Boolean,
        managedBySupervisor: Boolean = false
    ): Boolean {
        val locCtx = AppLocaleHelper.localizedContext(appContext, _appLanguage.value)
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) {
            _connectionState.value = ConnectionState.Error(locCtx.getString(R.string.err_invalid_ip))
            return false
        }
        if (port !in 1..65535) {
            _connectionState.value = ConnectionState.Error(locCtx.getString(R.string.err_invalid_port))
            return false
        }
        lastAttemptedHost = cleanHost
        lastAttemptedPort = port
        lastAttemptedName = pcName
        lastAttemptWasAutoConnect = isAutoConnect

        val transportAutoReconnect = if (managedBySupervisor) false else _autoReconnect.value

        return try {
            ContextCompat.startForegroundService(
                appContext,
                RemoteConnectionService.connectIntent(
                    context = appContext,
                    host = cleanHost,
                    port = port,
                    autoReconnect = transportAutoReconnect,
                    pcName = pcName,
                    expectedReceiverId = expectedReceiverId,
                    maxInitialAttempts = maxInitialAttempts,
                    connectTimeoutMs = connectTimeoutMs,
                    pinnedServerSpkiSha256 = pinnedServerSpkiSha256
                )
            )
            true
        } catch (e: Exception) {
            val boundTransport = transportRef.value
            if (managedBySupervisor && boundTransport != null) {
                boundTransport.connect(
                    host = cleanHost,
                    port = port,
                    autoReconnect = false,
                    expectedReceiverId = expectedReceiverId,
                    maxInitialAttempts = maxInitialAttempts,
                    connectTimeoutMs = connectTimeoutMs,
                    pinnedServerSpkiSha256 = pinnedServerSpkiSha256
                )
                return true
            }
            val detail = e.message ?: locCtx.getString(R.string.err_unknown)
            _connectionState.value = ConnectionState.Error(
                locCtx.getString(R.string.err_start_service, detail)
            )
            false
        }
    }

    fun disconnectWifi() {
        AutoConnectSessionGate.manualDisconnectInCurrentSession.set(true)
        reconnectCoordinator.onUserManualDisconnect()
        cancelPendingAutoConnect()
        _autoConnectStatus.value = AutoConnectStatus.ManuallyDisconnected
        cancelActiveInertia()
        // Suelta cualquier botón retenido antes de cerrar (el receptor también lo hace por seguridad).
        releaseHeldMouseButtons()
        // El servicio observa el estado Disconnected y se detiene solo (quita la notificación).
        transportRef.value?.disconnect(isUserInitiated = true)
    }

    // --- Botones inferiores del mouse (toque rápido = clic o soltar; mantener = modo persistente) ---

    /**
     * Activa el arrastre persistente del botón izquierdo directamente desde el trackpad
     * (doble toque + mantener el segundo toque durante [DRAG_HOLD_ACTIVATION_MS]).
     * Reutiliza el estado persistente de LEFT en [_mouseHoldState] para que:
     * - Levantar y reposicionar el dedo mantenga LEFT presionado.
     * - Se muestre el indicador visual activo en el trackpad y en el botón IZQUIERDO.
     * - Pueda liberarse tanto con un toque corto en el trackpad como tocando el botón IZQUIERDO.
     */
    fun onTrackpadPersistentDragLock() {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        val current = _mouseHoldState.value
        if (current.isLeftButtonLocked) {
            return
        }

        clearAllPendingReleaseStates()

        // Exclusividad mutua: si otro botón estuviera bloqueado, liberarlo antes de presionar LEFT
        if (current.isMiddleButtonHeld || current.isRightButtonLocked) {
            releaseHeldMouseButtons()
        }

        cancelActiveInertia()
        Log.d(TAG, "[TRACKPAD_DRAG_LOCK] Activating persistent LEFT drag -> sending single BTN|L|D")
        transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        _mouseHoldState.value = MouseHoldState(isLeftButtonLocked = true)
    }

    /**
     * Toque rápido sobre un botón inferior (LEFT, MIDDLE o RIGHT):
     * - Si LEFT o RIGHT está bloqueado y se toca ese mismo botón, ejecuta la secuencia centralizada
     *   de liberación [handleLockedDragButtonReleaseTap] según el método configurado (Single Tap o Double Tap).
     * - Si MIDDLE está bloqueado y se toca MIDDLE, lo libera inmediatamente mediante [releaseHeldMouseButtons].
     * - Si OTRO botón estaba bloqueado (p. ej. LEFT bloqueado y se toca RIGHT o MIDDLE), primero
     *   libera el botón previamente bloqueado mediante [releaseHeldMouseButtons] y luego ejecuta
     *   el clic normal (CLICK) del botón tocado.
     * - Si ningún botón está bloqueado, realiza un clic normal (CLICK = presionar y soltar).
     */
    fun onMouseButtonQuickTap(visualButton: MouseButton) {
        invalidateTypingPredictionContext()
        val targetButton = LeftHandedModePolicy.mapVisualMouseButton(
            visualButton = visualButton,
            leftHandedMode = _pointerConfig.value.leftHandedMode
        )
        val current = _mouseHoldState.value
        val isTargetLocked = when (targetButton) {
            MouseButton.LEFT -> current.isLeftButtonLocked
            MouseButton.MIDDLE -> current.isMiddleButtonHeld
            MouseButton.RIGHT -> current.isRightButtonLocked
        }
        val anyButtonLocked = current.isLeftButtonLocked ||
            current.isMiddleButtonHeld ||
            current.isRightButtonLocked

        Log.d(
            TAG,
            "[QUICK_TAP] target=$targetButton currentHoldState=$current isTargetLocked=$isTargetLocked anyLocked=$anyButtonLocked"
        )

        if (isTargetLocked) {
            when (targetButton) {
                MouseButton.LEFT,
                MouseButton.RIGHT -> handleLockedDragButtonReleaseTap(
                    targetButton = targetButton,
                    source = "${targetButton.name}_BUTTON"
                )

                MouseButton.MIDDLE -> {
                    Log.d(TAG, "[RELEASE_MIDDLE_BUTTON] Releasing locked MIDDLE immediately via releaseMiddleButtonOnly()")
                    releaseMiddleButtonOnly()
                    lastButtonToggleMs = SystemClock.elapsedRealtime()
                }
            }
            return
        }

        // Si había OTRO botón bloqueado, liberarlo siempre primero usando el mismo mecanismo común
        if (anyButtonLocked) {
            Log.d(TAG, "[RELEASE_OTHER_ON_TAP] Releasing previously locked button via releaseHeldMouseButtons() before clicking $targetButton")
            releaseHeldMouseButtons()
        }

        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        if (!anyButtonLocked) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastButtonToggleMs < CLICK_DEBOUNCE_MS) {
                Log.d(TAG, "[DEBOUNCE_SKIP] Skipped rapid click on $targetButton (${now - lastButtonToggleMs} ms)")
                return
            }
            lastButtonToggleMs = now
        } else {
            lastButtonToggleMs = SystemClock.elapsedRealtime()
        }

        Log.d(TAG, "[CLICK_BUTTON] Sending CLICK for $targetButton")
        transport.sendMouseButton(targetButton, MouseButtonAction.CLICK)
    }

    /**
     * Se invoca al mantener presionado un botón inferior durante la duración configurada (1.5 s por defecto).
     * Activa el modo persistente (DOWN) garantizando exclusividad mutua: si otro botón estaba
     * bloqueado, lo libera primero mediante [releaseHeldMouseButtons] antes de bloquear el nuevo.
     */
    fun onMouseButtonHoldLock(visualButton: MouseButton) {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        val targetButton = LeftHandedModePolicy.mapVisualMouseButton(
            visualButton = visualButton,
            leftHandedMode = _pointerConfig.value.leftHandedMode
        )
        val current = _mouseHoldState.value
        val isTargetAlreadyLocked = when (targetButton) {
            MouseButton.LEFT -> current.isLeftButtonLocked
            MouseButton.MIDDLE -> current.isMiddleButtonHeld
            MouseButton.RIGHT -> current.isRightButtonLocked
        }
        Log.d(TAG, "[HOLD_LOCK] target=$targetButton currentHoldState=$current alreadyLocked=$isTargetAlreadyLocked")
        if (isTargetAlreadyLocked) return

        clearAllPendingReleaseStates()

        // Exclusividad mutua: liberar cualquier otro botón retenido usando el mecanismo común
        if (current.isLeftButtonLocked || current.isMiddleButtonHeld || current.isRightButtonLocked) {
            Log.d(TAG, "[MUTUAL_EXCLUSION] Releasing held button via releaseHeldMouseButtons() before locking $targetButton")
            releaseHeldMouseButtons()
        }

        Log.d(TAG, "[HOLD_LOCK_DOWN] Sending DOWN for $targetButton")
        transport.sendMouseButton(targetButton, MouseButtonAction.DOWN)
        _mouseHoldState.value = when (targetButton) {
            MouseButton.LEFT -> MouseHoldState(isLeftButtonLocked = true)
            MouseButton.MIDDLE -> MouseHoldState(isMiddleButtonHeld = true)
            MouseButton.RIGHT -> MouseHoldState(isRightButtonLocked = true)
        }
    }

    /**
     * Toque rápido en el área principal del trackpad (excluyendo la franja derecha de scroll)
     * cuando algún botón está bloqueado:
     * - Si el ajuste [PointerMovementConfig.trackpadTapReleasesButtonsEnabled] está desactivado,
     *   no dispara la liberación desde el trackpad.
     * - Si LEFT está bloqueado, invoca [handleLockedDragButtonReleaseTap] para LEFT.
     * - Si RIGHT está bloqueado, invoca [handleLockedDragButtonReleaseTap] para RIGHT.
     * - Si MIDDLE está bloqueado, libera inmediatamente el botón retenido.
     */
    fun onTrackpadReleaseLockedButtonTap() {
        if (!_pointerConfig.value.trackpadTapReleasesButtonsEnabled) {
            Log.d(TAG, "[TRACKPAD_RELEASE_TAP_DISABLED] Ignored because trackpadTapReleasesButtonsEnabled=false")
            return
        }
        val current = _mouseHoldState.value
        Log.d(TAG, "[TRACKPAD_RELEASE_TAP] currentHoldState=$current")
        when {
            current.isLeftButtonLocked ->
                handleLockedDragButtonReleaseTap(targetButton = MouseButton.LEFT, source = "TRACKPAD")
            current.isRightButtonLocked ->
                handleLockedDragButtonReleaseTap(targetButton = MouseButton.RIGHT, source = "TRACKPAD")
            current.isMiddleButtonHeld ->
                releaseMiddleButtonOnly()
        }
    }

    /**
     * Toque rápido normal de un dedo sobre el área principal del trackpad cuando ningún botón
     * está bloqueado: genera un clic izquierdo normal (BTN|L|C) si [PointerMovementConfig.tapToClickEnabled]
     * está activado. Dos toques consecutivos envían exactamente dos BTN|L|C para que Windows
     * reconozca el doble clic con su intervalo nativo.
     */
    fun onTrackpadNormalSingleTap() {
        invalidateTypingPredictionContext()
        if (!_pointerConfig.value.tapToClickEnabled) {
            return
        }
        val holdState = _mouseHoldState.value
        if (holdState.isLeftButtonLocked || holdState.isMiddleButtonHeld || holdState.isRightButtonLocked) {
            // Protección estricta: nunca emitir clic normal mientras exista un botón retenido.
            return
        }
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        cancelActiveInertia()
        Log.d(TAG, "[TRACKPAD_NORMAL_TAP] Sending BTN|L|C")
        transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.CLICK)
    }

    /**
     * Máquina de estados centralizada para liberar un botón de arrastre bloqueado (LEFT o RIGHT)
     * desde el botón correspondiente o desde el Trackpad.
     *
     * - En modo [DragReleaseMethod.SINGLE_TAP]:
     *   Un solo toque ejecuta la misma secuencia probada en orden estricto FIFO:
     *   1) BTN|<L|R>|U
     *   2) BTN|<L|R>|C
     *   y limpia el estado pendiente y el indicador visual únicamente tras completar la secuencia.
     *
     * - En modo [DragReleaseMethod.DOUBLE_TAP] (valor por defecto, comportamiento original intacto):
     *   1) Primer toque (o toque fuera de [doubleTapReleaseIntervalMs]):
     *      Registra la marca de tiempo pendiente del botón objetivo, envía BTN|<L|R>|U y mantiene
     *      el indicador visual bloqueado activo.
     *   2) Segundo toque dentro de [doubleTapReleaseIntervalMs]:
     *      Limpia el estado pendiente del botón objetivo, envía BTN|<L|R>|C y apaga el indicador visual.
     */
    private fun handleLockedDragButtonReleaseTap(targetButton: MouseButton, source: String) {
        if (targetButton != MouseButton.LEFT && targetButton != MouseButton.RIGHT) return

        cancelActiveInertia()
        val current = _mouseHoldState.value
        val isTargetLocked = when (targetButton) {
            MouseButton.LEFT -> current.isLeftButtonLocked
            MouseButton.RIGHT -> current.isRightButtonLocked
            MouseButton.MIDDLE -> false
        }
        if (!isTargetLocked) {
            return
        }

        val transport = transportRef.value
        if (transport == null || _connectionState.value !is ConnectionState.Connected) {
            Log.w(TAG, "[DRAG_RELEASE_NO_CONNECTION] button=$targetButton source=$source -> clearing hold state")
            clearPendingReleaseStateFor(targetButton)
            clearHoldStateFor(targetButton)
            return
        }

        val now = SystemClock.elapsedRealtime()
        val releaseMethod = _pointerConfig.value.dragReleaseMethod

        if (releaseMethod == DragReleaseMethod.SINGLE_TAP) {
            clearPendingReleaseStateFor(targetButton)
            Log.d(
                TAG,
                "[DRAG_RELEASE_SINGLE_TAP] button=$targetButton source=$source -> sending BTN|${targetButton.code}|U then BTN|${targetButton.code}|C"
            )
            transport.sendMouseButton(targetButton, MouseButtonAction.UP)
            transport.sendMouseButton(targetButton, MouseButtonAction.CLICK)
            clearHoldStateFor(targetButton)
            lastButtonToggleMs = now
            return
        }

        // Modo DOUBLE_TAP (lógica original preservada intacta, con estado pendiente aislado por botón)
        val configuredIntervalMs = _pointerConfig.value.doubleTapReleaseIntervalMs.coerceIn(300L, 1200L)
        val firstTapMs = getPendingReleaseFirstTapMs(targetButton)
        val elapsedMs = if (firstTapMs > 0L) now - firstTapMs else -1L

        if (firstTapMs > 0L && elapsedMs in 1L..configuredIntervalMs) {
            // Segundo toque dentro del intervalo configurado: completar liberación y apagar indicador visual
            clearPendingReleaseStateFor(targetButton)
            Log.d(
                TAG,
                "[DRAG_RELEASE_TAP_2_COMPLETE] button=$targetButton source=$source elapsed=${elapsedMs}ms (limit=${configuredIntervalMs}ms) -> sending BTN|${targetButton.code}|C and unlocking UI"
            )
            transport.sendMouseButton(targetButton, MouseButtonAction.CLICK)
            clearHoldStateFor(targetButton)
            lastButtonToggleMs = now
        } else {
            // Primer toque (o segundo toque fuera del intervalo configurado): iniciar nueva secuencia
            // enviando BTN|<L|R>|U y manteniendo activo el indicador visual ámbar.
            setPendingReleaseFirstTapMs(targetButton, now)
            Log.d(
                TAG,
                "[DRAG_RELEASE_TAP_1_PENDING] button=$targetButton source=$source prevElapsed=${elapsedMs}ms (limit=${configuredIntervalMs}ms) -> sending BTN|${targetButton.code}|U and keeping UI locked"
            )
            transport.sendMouseButton(targetButton, MouseButtonAction.UP)
        }
    }

    private fun getPendingReleaseFirstTapMs(button: MouseButton): Long = when (button) {
        MouseButton.LEFT -> pendingLeftReleaseFirstTapMs
        MouseButton.RIGHT -> pendingRightReleaseFirstTapMs
        MouseButton.MIDDLE -> 0L
    }

    private fun setPendingReleaseFirstTapMs(button: MouseButton, timestampMs: Long) {
        when (button) {
            MouseButton.LEFT -> pendingLeftReleaseFirstTapMs = timestampMs
            MouseButton.RIGHT -> pendingRightReleaseFirstTapMs = timestampMs
            MouseButton.MIDDLE -> Unit
        }
    }

    private fun clearPendingReleaseStateFor(button: MouseButton) {
        setPendingReleaseFirstTapMs(button, 0L)
    }

    private fun clearAllPendingReleaseStates() {
        pendingLeftReleaseFirstTapMs = 0L
        pendingRightReleaseFirstTapMs = 0L
    }

    private fun clearHoldStateFor(button: MouseButton) {
        val current = _mouseHoldState.value
        _mouseHoldState.value = when (button) {
            MouseButton.LEFT -> current.copy(isLeftButtonLocked = false)
            MouseButton.RIGHT -> current.copy(isRightButtonLocked = false)
            MouseButton.MIDDLE -> current.copy(isMiddleButtonHeld = false)
        }
    }

    /**
     * Libera exclusivamente el botón central (MIDDLE / MMB) en un único toque, sin depender
     * en ningún caso de la configuración Single Tap / Double Tap de LEFT o RIGHT ni enviar
     * eventos UP duplicados.
     */
    private fun releaseMiddleButtonOnly() {
        cancelActiveInertia()
        val state = _mouseHoldState.value
        if (!state.isMiddleButtonHeld) {
            return
        }
        val transport = transportRef.value
        if (transport != null && _connectionState.value is ConnectionState.Connected) {
            Log.d(TAG, "[RELEASE_MIDDLE_ONLY] Sending single BTN|M|U")
            transport.sendMouseButton(MouseButton.MIDDLE, MouseButtonAction.UP)
        }
        clearHoldStateFor(MouseButton.MIDDLE)
    }

    private fun releaseHeldMouseButtons() {
        cancelActiveInertia()
        clearAllPendingReleaseStates()
        val state = _mouseHoldState.value
        val transport = transportRef.value
        if (transport == null) {
            Log.w(TAG, "[RELEASE_HELD_NO_TRANSPORT] Cannot send UP: transportRef is null (state=$state)")
            _mouseHoldState.value = MouseHoldState()
            return
        }
        if (state.isLeftButtonLocked) {
            Log.d(TAG, "[RELEASE_HELD] Sending BTN|L|U")
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.UP)
        }
        if (state.isMiddleButtonHeld) {
            Log.d(TAG, "[RELEASE_HELD] Sending BTN|M|U")
            transport.sendMouseButton(MouseButton.MIDDLE, MouseButtonAction.UP)
        }
        if (state.isRightButtonLocked) {
            Log.d(TAG, "[RELEASE_HELD] Sending BTN|R|U")
            transport.sendMouseButton(MouseButton.RIGHT, MouseButtonAction.UP)
        }
        _mouseHoldState.value = MouseHoldState()
    }

    fun sendPingTest() {
        val transport = transportRef.value
        if (transport == null) {
            val locCtx = AppLocaleHelper.localizedContext(appContext, _appLanguage.value)
            _pingState.value = PingState.Failed(locCtx.getString(R.string.err_no_active_connection))
            return
        }
        transport.sendPing()
    }

    /**
     * Ejecuta una acción rápida atómica (Copiar, Pegar o Cambiar ventana) únicamente si
     * la conexión está activa, aplicando debounce para evitar repeticiones accidentales
     * y sin alterar ningún estado de arrastre persistente del mouse.
     */
    fun onProductivityAction(action: ProductivityAction) {
        invalidateTypingPredictionContext()
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) {
            Log.d(TAG, "[ACTION_SKIP_DISCONNECTED] Ignored $action while not connected")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = now - lastProductivityActionMs
        if (elapsedMs < PRODUCTIVITY_ACTION_DEBOUNCE_MS) {
            Log.d(TAG, "[ACTION_DEBOUNCE_SKIP] Ignored rapid $action (${elapsedMs}ms < ${PRODUCTIVITY_ACTION_DEBOUNCE_MS}ms)")
            return
        }
        lastProductivityActionMs = now
        Log.d(TAG, "[ACTION_TRIGGER] Sending $action")
        transport.sendProductivityAction(action)
    }

    fun toggleKeyboardMode() {
        _keyboardMode.value = when (_keyboardMode.value) {
            KeyboardMode.ALPHANUMERIC -> KeyboardMode.NUMERIC_NAV
            KeyboardMode.NUMERIC_NAV -> KeyboardMode.ALPHANUMERIC
        }
    }

    fun onAlphabeticTouchObserved(sample: KeyTouchSample) {
        predictionCoordinator.onTouchObserved(sample)
    }

    private val modifierStateModel = ModifierStateModel()

    fun onKeyboardShiftModeChanged(mode: KeyboardShiftMode) {
        publishPredictionState(predictionCoordinator.updateShiftMode(mode))
    }

    fun updateKeepModifiersOnAppSwitch(enabled: Boolean) {
        _keepModifiersOnAppSwitch.value = enabled
        prefs.edit().putBoolean(KEY_KEEP_MODIFIERS_ON_APP_SWITCH, enabled).apply()
    }

    /**
     * Synchronizes held physical modifiers (Ctrl/Shift/Alt/Win) with the active transport
     * (Phase D.5.1.2 / D.5.1.2.1). Deduplicated via [ModifierStateModel] and [ActiveTransportRouter]
     * so Activity recreation or recomposition never emits duplicate press/release events.
     */
    fun onKeyboardHeldModifiersChanged(modifierMask: Int) {
        val transport = transportRef.value ?: return
        val connected = _connectionState.value is ConnectionState.Connected
        val transition = if (connected) {
            modifierStateModel.syncFromMask(modifierMask)
        } else {
            modifierStateModel.resetOnDisconnect()
        }
        if (connected && transition.changed) {
            transport.setHeldModifiers(transition.newWireMask)
        }
    }

    fun onKeyboardTextInput(text: String) {
        if (text.isEmpty()) return
        val transport = transportRef.value ?: return
        val connected = _connectionState.value is ConnectionState.Connected
        if (!connected) return
        val next = predictionCoordinator.onTextInput(
            text = text,
            isConnected = true,
            sendBackspace = { transport.sendVirtualKey("BACKSPACE", KeyboardModifierMask.NONE) },
            sendUnicodeText = { toSend -> transport.sendUnicodeText(toSend) }
        )
        voiceSegmentCommitCoordinator.onManualKeyboardTextCommitted(text)
        publishPredictionState(next)
    }

    fun onKeyboardVirtualKey(keyCode: String, modifierMask: Int = 0) {
        if (keyCode.isBlank()) return
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        transport.sendVirtualKey(keyCode, modifierMask)
        if (keyCode.equals("BACKSPACE", ignoreCase = true) && modifierMask == 0) {
            voiceSegmentCommitCoordinator.onManualBackspace()
        } else if (keyCode.equals("SPACE", ignoreCase = true) && modifierMask == 0) {
            voiceSegmentCommitCoordinator.onManualKeyboardTextCommitted(" ")
        } else if (keyCode.equals("ENTER", ignoreCase = true) && modifierMask == 0) {
            voiceSegmentCommitCoordinator.onManualKeyboardTextCommitted("\n")
        } else {
            voiceSegmentCommitCoordinator.onExternalInvalidation()
        }
        publishPredictionState(predictionCoordinator.onVirtualKeySent(keyCode, modifierMask))
    }

    /**
     * Applies a selected offline word/phrase suggestion safely using the unified transport pipeline
     * (minimal backspaces for completions/corrections, 0 backspaces for next-word/phrase).
     *
     * Note on transport contract: [RemoteTransport.sendUnicodeText] and [RemoteTransport.sendVirtualKey]
     * are asynchronous fire-and-forget dispatch calls without remote delivery ACK; local context is
     * updated conservatively only while connected and synchronized.
     */
    fun onSelectWordSuggestion(suggestion: WordSuggestion) {
        val transport = transportRef.value ?: return
        val connected = _connectionState.value is ConnectionState.Connected
        val typedWordBefore = predictionCoordinator.currentWordSnapshot()
        val touchesBefore = predictionCoordinator.snapshotCurrentWordTouches()
        val applied = predictionCoordinator.onSelectSuggestion(
            suggestion = suggestion,
            isConnected = connected,
            sendBackspace = { transport.sendVirtualKey("BACKSPACE", KeyboardModifierMask.NONE) },
            sendUnicodeText = { text -> transport.sendUnicodeText(text) }
        )
        if (applied != null) {
            if (applied.kind == com.androidremote.domain.keyboard.SuggestionKind.SPELLING_CORRECTION) {
                hybridLearner.vetoLastObservation()
                val touchCfg = _adaptiveTouchConfig.value
                if (touchCfg.enabled && touchCfg.personalizedLearningEnabled) {
                    if (adaptiveTouchOffsetModel.recordConfirmedCorrection(
                            typedWord = typedWordBefore,
                            acceptedWord = applied.appliedWord,
                            wordTouches = touchesBefore
                        )
                    ) {
                        _adaptiveTouchSampleCount.value = adaptiveTouchOffsetModel.sampleCount
                        predictionCoordinator.updateAdaptiveTouchState(
                            adaptiveConfig = touchCfg,
                            offsetX = adaptiveTouchOffsetModel.meanOffsetX,
                            offsetY = adaptiveTouchOffsetModel.meanOffsetY
                        )
                    }
                }
            } else if (suggestion.isUnknownTypedWord) {
                val lang = when (_keyboardPredictionConfig.value.language) {
                    PredictionLanguage.ENGLISH_FIRST, PredictionLanguage.ENGLISH_ONLY -> "en"
                    else -> "es"
                }
                hybridLearner.observeCompletedWord(applied.appliedWord, lang)
            }
            personalDictionary.recordConfirmedSelectionIfSaved(applied.appliedWord)
            _personalDictionaryWords.value = personalDictionary.allWords()
        }
        publishPredictionState(predictionCoordinator.currentSuggestions)
    }

    // --- Controles de configuración del puntero e inercia (aplicación y persistencia inmediata) ---

    fun updateSensitivity(value: Float) {
        val clamped = value.coerceIn(PointerMovementConfig.SENSITIVITY_RANGE)
        applyAndSavePointerConfig(_pointerConfig.value.copy(sensitivity = clamped))
    }

    fun updateAcceleration(value: Float) {
        val clamped = value.coerceIn(PointerMovementConfig.ACCELERATION_RANGE)
        applyAndSavePointerConfig(_pointerConfig.value.copy(accelerationFactor = clamped))
    }

    fun updateSmoothing(value: Float) {
        val clamped = value.coerceIn(PointerMovementConfig.SMOOTHING_RANGE)
        applyAndSavePointerConfig(_pointerConfig.value.copy(smoothingFactor = clamped))
    }

    fun updateButtonLockHoldDurationMs(durationMs: Long) {
        val clamped = durationMs.toFloat()
            .coerceIn(PointerMovementConfig.BUTTON_LOCK_HOLD_DURATION_MS_RANGE)
            .toLong()
        applyAndSavePointerConfig(_pointerConfig.value.copy(buttonLockHoldDurationMs = clamped))
    }

    fun updateDragReleaseMethod(method: DragReleaseMethod) {
        clearAllPendingReleaseStates()
        applyAndSavePointerConfig(_pointerConfig.value.copy(dragReleaseMethod = method))
    }

    fun updateDoubleTapReleaseIntervalMs(intervalMs: Long) {
        val clamped = intervalMs.toFloat()
            .coerceIn(PointerMovementConfig.DOUBLE_TAP_RELEASE_INTERVAL_MS_RANGE)
            .toLong()
        applyAndSavePointerConfig(_pointerConfig.value.copy(doubleTapReleaseIntervalMs = clamped))
    }

    fun updateScrollSpeed(speed: Float) {
        val clamped = speed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)
        applyAndSavePointerConfig(_pointerConfig.value.copy(scrollSpeed = clamped))
    }

    fun updateNavigationButtonsPosition(position: NavigationButtonsPosition) {
        if (_pointerConfig.value.navigationButtonsPosition == position) return
        // Limpiar residuales de scroll sin liberar botones de mouse bloqueados ni interrumpir la sesión
        scrollResidualWheelUnits = 0f
        arrowScrollResidualWheelUnits = 0f
        transportRef.value?.discardPendingScrollBatch()
        applyAndSavePointerConfig(_pointerConfig.value.copy(navigationButtonsPosition = position))
    }

    fun updateLeftHandedMode(enabled: Boolean) {
        if (_pointerConfig.value.leftHandedMode == enabled) return
        // Reconciliación segura: soltar cualquier botón lógico retenido antes de cambiar el mapeo
        // para garantizar cero estados atascados en Windows / Bluetooth HID / ESP32-S3 USB HID.
        releaseHeldMouseButtons()
        transportRef.value?.discardPendingScrollBatch()
        applyAndSavePointerConfig(_pointerConfig.value.copy(leftHandedMode = enabled))
    }

    fun updateTapToClickEnabled(enabled: Boolean) {
        applyAndSavePointerConfig(_pointerConfig.value.copy(tapToClickEnabled = enabled))
    }

    fun updateTrackpadTapReleasesButtonsEnabled(enabled: Boolean) {
        applyAndSavePointerConfig(_pointerConfig.value.copy(trackpadTapReleasesButtonsEnabled = enabled))
    }

    fun updateDragActivationMode(mode: PersistentDragActivationMode) {
        // Cambiar el modo de activación nunca modifica los tiempos del otro modo ni suelta botones retenidos.
        applyAndSavePointerConfig(_pointerConfig.value.copy(dragActivationMode = mode))
    }

    fun updateDoubleTapProtectionIntervalMs(intervalMs: Long) {
        val clamped = TrackpadTapGestureController.clampDoubleTapProtectionMs(intervalMs)
        applyAndSavePointerConfig(_pointerConfig.value.copy(doubleTapProtectionIntervalMs = clamped))
    }

    fun updateSingleTouchHoldActivationMs(durationMs: Long) {
        val clamped = TrackpadTapGestureController.clampSingleTouchHoldMs(durationMs)
        applyAndSavePointerConfig(_pointerConfig.value.copy(singleTouchHoldActivationMs = clamped))
    }

    fun restoreDefaultDragActivationTimings() {
        applyAndSavePointerConfig(
            _pointerConfig.value.copy(
                doubleTapProtectionIntervalMs = PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS,
                singleTouchHoldActivationMs = PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS
            )
        )
    }

    fun updateInertiaEnabled(enabled: Boolean) {
        if (!enabled) {
            cancelActiveInertia()
        }
        val updatedInertia = _pointerConfig.value.inertia.copy(isEnabled = enabled)
        applyAndSavePointerConfig(_pointerConfig.value.copy(inertia = updatedInertia))
    }

    fun updateInertiaIntensity(value: Float) {
        val clamped = value.coerceIn(PointerInertiaConfig.IMPULSE_INTENSITY_RANGE)
        val updatedInertia = _pointerConfig.value.inertia.copy(impulseIntensity = clamped)
        applyAndSavePointerConfig(_pointerConfig.value.copy(inertia = updatedInertia))
    }

    fun updateInertiaDurationMs(durationMs: Long) {
        val clamped = durationMs.toFloat()
            .coerceIn(PointerInertiaConfig.DURATION_MS_RANGE)
            .toLong()
        val updatedInertia = _pointerConfig.value.inertia.copy(durationMs = clamped)
        applyAndSavePointerConfig(_pointerConfig.value.copy(inertia = updatedInertia))
    }

    fun updateInertiaDeceleration(value: Float) {
        val clamped = value.coerceIn(PointerInertiaConfig.DECELERATION_RANGE)
        val updatedInertia = _pointerConfig.value.inertia.copy(decelerationRate = clamped)
        applyAndSavePointerConfig(_pointerConfig.value.copy(inertia = updatedInertia))
    }

    fun resetPointerSettingsToDefault() {
        cancelActiveInertia()
        val channel = _selectedChannel.value
        calibrationManager.resetCalibrationFor(channel)
        val updated = calibrationManager.applyToConfig(channel, _pointerConfig.value)
        applyAndSavePointerConfig(updated)
    }

    private fun applyAndSavePointerConfig(newConfig: PointerMovementConfig) {
        val channel = _selectedChannel.value
        val activeCal = TransportPointerCalibration.fromConfig(newConfig)
        calibrationManager.updateCalibration(channel, activeCal)

        _pointerConfig.value = newConfig
        pointerProcessor.config = newConfig

        val editor = prefs.edit()
            .putLong(KEY_BUTTON_LOCK_HOLD_DURATION_MS, newConfig.buttonLockHoldDurationMs)
            .putString(KEY_DRAG_RELEASE_METHOD, newConfig.dragReleaseMethod.prefValue)
            .putLong(KEY_DOUBLE_TAP_RELEASE_INTERVAL_MS, newConfig.doubleTapReleaseIntervalMs)
            .putBoolean(KEY_TAP_TO_CLICK_ENABLED, newConfig.tapToClickEnabled)
            .putBoolean(KEY_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED, newConfig.trackpadTapReleasesButtonsEnabled)
            .putString(KEY_DRAG_ACTIVATION_MODE, newConfig.dragActivationMode.prefValue)
            .putLong(KEY_DOUBLE_TAP_PROTECTION_INTERVAL_MS, newConfig.doubleTapProtectionIntervalMs)
            .putLong(KEY_SINGLE_TOUCH_HOLD_ACTIVATION_MS, newConfig.singleTouchHoldActivationMs)
            .putString(KEY_NAVIGATION_BUTTONS_POSITION, newConfig.navigationButtonsPosition.prefValue)
            .putBoolean(KEY_LEFT_HANDED_MODE, newConfig.leftHandedMode)

        if (channel == ConnectionChannel.BLUETOOTH) {
            editor
                .putBoolean(KEY_BT_CALIBRATION_MIGRATED, true)
                .putFloat(KEY_BT_POINTER_SENSITIVITY, activeCal.sensitivity)
                .putFloat(KEY_BT_POINTER_ACCELERATION, activeCal.accelerationFactor)
                .putFloat(KEY_BT_POINTER_SMOOTHING, activeCal.smoothingFactor)
                .putFloat(KEY_BT_SCROLL_SPEED, activeCal.scrollSpeed)
                .putBoolean(KEY_BT_INERTIA_ENABLED, activeCal.inertia.isEnabled)
                .putFloat(KEY_BT_INERTIA_INTENSITY, activeCal.inertia.impulseIntensity)
                .putLong(KEY_BT_INERTIA_DURATION_MS, activeCal.inertia.durationMs)
                .putFloat(KEY_BT_INERTIA_DECELERATION, activeCal.inertia.decelerationRate)
        } else {
            editor
                .putFloat(KEY_POINTER_SENSITIVITY, activeCal.sensitivity)
                .putFloat(KEY_POINTER_ACCELERATION, activeCal.accelerationFactor)
                .putFloat(KEY_POINTER_SMOOTHING, activeCal.smoothingFactor)
                .putFloat(KEY_SCROLL_SPEED, activeCal.scrollSpeed)
                .putBoolean(KEY_INERTIA_ENABLED, activeCal.inertia.isEnabled)
                .putFloat(KEY_INERTIA_INTENSITY, activeCal.inertia.impulseIntensity)
                .putLong(KEY_INERTIA_DURATION_MS, activeCal.inertia.durationMs)
                .putFloat(KEY_INERTIA_DECELERATION, activeCal.inertia.decelerationRate)
        }
        editor.apply()
    }

    private fun loadBluetoothCalibrationWithMigration(wifiCal: TransportPointerCalibration): TransportPointerCalibration {
        val migrated = prefs.getBoolean(KEY_BT_CALIBRATION_MIGRATED, false)
        if (!migrated) {
            // Safe first-run migration: copy effective Wi-Fi calibration to Bluetooth so established
            // Bluetooth pointer displacement does not unexpectedly change.
            prefs.edit()
                .putBoolean(KEY_BT_CALIBRATION_MIGRATED, true)
                .putFloat(KEY_BT_POINTER_SENSITIVITY, wifiCal.sensitivity)
                .putFloat(KEY_BT_POINTER_ACCELERATION, wifiCal.accelerationFactor)
                .putFloat(KEY_BT_POINTER_SMOOTHING, wifiCal.smoothingFactor)
                .putFloat(KEY_BT_SCROLL_SPEED, wifiCal.scrollSpeed)
                .putBoolean(KEY_BT_INERTIA_ENABLED, wifiCal.inertia.isEnabled)
                .putFloat(KEY_BT_INERTIA_INTENSITY, wifiCal.inertia.impulseIntensity)
                .putLong(KEY_BT_INERTIA_DURATION_MS, wifiCal.inertia.durationMs)
                .putFloat(KEY_BT_INERTIA_DECELERATION, wifiCal.inertia.decelerationRate)
                .apply()
            return wifiCal
        }
        return TransportPointerCalibration(
            sensitivity = prefs.getFloat(KEY_BT_POINTER_SENSITIVITY, wifiCal.sensitivity),
            accelerationFactor = prefs.getFloat(KEY_BT_POINTER_ACCELERATION, wifiCal.accelerationFactor),
            smoothingFactor = prefs.getFloat(KEY_BT_POINTER_SMOOTHING, wifiCal.smoothingFactor),
            scrollSpeed = prefs.getFloat(KEY_BT_SCROLL_SPEED, wifiCal.scrollSpeed),
            inertia = PointerInertiaConfig(
                isEnabled = prefs.getBoolean(KEY_BT_INERTIA_ENABLED, wifiCal.inertia.isEnabled),
                impulseIntensity = prefs.getFloat(KEY_BT_INERTIA_INTENSITY, wifiCal.inertia.impulseIntensity),
                durationMs = prefs.getLong(KEY_BT_INERTIA_DURATION_MS, wifiCal.inertia.durationMs),
                decelerationRate = prefs.getFloat(KEY_BT_INERTIA_DECELERATION, wifiCal.inertia.decelerationRate)
            )
        ).clamped()
    }

    private fun loadPointerConfigFromPrefs(): PointerMovementConfig {
        val sensitivity = prefs.getFloat(
            KEY_POINTER_SENSITIVITY,
            PointerMovementConfig.DEFAULT_SENSITIVITY
        ).coerceIn(PointerMovementConfig.SENSITIVITY_RANGE)

        val acceleration = prefs.getFloat(
            KEY_POINTER_ACCELERATION,
            PointerMovementConfig.DEFAULT_ACCELERATION
        ).coerceIn(PointerMovementConfig.ACCELERATION_RANGE)

        val smoothing = prefs.getFloat(
            KEY_POINTER_SMOOTHING,
            PointerMovementConfig.DEFAULT_SMOOTHING
        ).coerceIn(PointerMovementConfig.SMOOTHING_RANGE)

        val buttonLockHoldDurationMs = prefs.getLong(
            KEY_BUTTON_LOCK_HOLD_DURATION_MS,
            PointerMovementConfig.DEFAULT_BUTTON_LOCK_HOLD_DURATION_MS
        ).toFloat().coerceIn(PointerMovementConfig.BUTTON_LOCK_HOLD_DURATION_MS_RANGE).toLong()

        val dragReleaseMethod = DragReleaseMethod.fromPrefValue(
            prefs.getString(
                KEY_DRAG_RELEASE_METHOD,
                PointerMovementConfig.DEFAULT_DRAG_RELEASE_METHOD.prefValue
            )
        )

        val doubleTapReleaseIntervalMs = prefs.getLong(
            KEY_DOUBLE_TAP_RELEASE_INTERVAL_MS,
            PointerMovementConfig.DEFAULT_DOUBLE_TAP_RELEASE_INTERVAL_MS
        ).toFloat().coerceIn(PointerMovementConfig.DOUBLE_TAP_RELEASE_INTERVAL_MS_RANGE).toLong()

        val scrollSpeed = prefs.getFloat(
            KEY_SCROLL_SPEED,
            PointerMovementConfig.DEFAULT_SCROLL_SPEED
        ).coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)

        val tapToClickEnabled = prefs.getBoolean(
            KEY_TAP_TO_CLICK_ENABLED,
            PointerMovementConfig.DEFAULT_TAP_TO_CLICK_ENABLED
        )

        val trackpadTapReleasesButtonsEnabled = prefs.getBoolean(
            KEY_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED,
            PointerMovementConfig.DEFAULT_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED
        )

        val hasExplicitActivationMode = prefs.contains(KEY_DRAG_ACTIVATION_MODE)
        val isExistingInstallation = prefs.contains(KEY_POINTER_SENSITIVITY) ||
            prefs.contains(KEY_TAP_TO_CLICK_ENABLED) ||
            prefs.contains(KEY_IP)
        val dragActivationMode = TrackpadTapGestureController.resolveActivationMode(
            hasExplicitPref = hasExplicitActivationMode,
            storedPrefValue = prefs.getString(KEY_DRAG_ACTIVATION_MODE, null),
            isExistingInstallation = isExistingInstallation
        )
        if (!hasExplicitActivationMode) {
            prefs.edit().putString(KEY_DRAG_ACTIVATION_MODE, dragActivationMode.prefValue).apply()
        }

        val doubleTapProtectionIntervalMs = TrackpadTapGestureController.clampDoubleTapProtectionMs(
            try {
                prefs.getLong(
                    KEY_DOUBLE_TAP_PROTECTION_INTERVAL_MS,
                    PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS
                )
            } catch (_: ClassCastException) {
                PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS
            }
        )

        val singleTouchHoldActivationMs = TrackpadTapGestureController.clampSingleTouchHoldMs(
            try {
                prefs.getLong(
                    KEY_SINGLE_TOUCH_HOLD_ACTIVATION_MS,
                    PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS
                )
            } catch (_: ClassCastException) {
                PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS
            }
        )

        val navigationButtonsPosition = NavigationButtonsPosition.fromPrefValue(
            try {
                prefs.getString(
                    KEY_NAVIGATION_BUTTONS_POSITION,
                    PointerMovementConfig.DEFAULT_NAVIGATION_BUTTONS_POSITION.prefValue
                )
            } catch (_: ClassCastException) {
                PointerMovementConfig.DEFAULT_NAVIGATION_BUTTONS_POSITION.prefValue
            }
        )

        val leftHandedMode = prefs.getBoolean(
            KEY_LEFT_HANDED_MODE,
            PointerMovementConfig.DEFAULT_LEFT_HANDED_MODE
        )

        val inertiaEnabled = prefs.getBoolean(
            KEY_INERTIA_ENABLED,
            PointerInertiaConfig.DEFAULT_INERTIA_ENABLED
        )

        val inertiaIntensity = prefs.getFloat(
            KEY_INERTIA_INTENSITY,
            PointerInertiaConfig.DEFAULT_IMPULSE_INTENSITY
        ).coerceIn(PointerInertiaConfig.IMPULSE_INTENSITY_RANGE)

        val inertiaDurationMs = prefs.getLong(
            KEY_INERTIA_DURATION_MS,
            PointerInertiaConfig.DEFAULT_DURATION_MS
        ).toFloat().coerceIn(PointerInertiaConfig.DURATION_MS_RANGE).toLong()

        val inertiaDecel = prefs.getFloat(
            KEY_INERTIA_DECELERATION,
            PointerInertiaConfig.DEFAULT_DECELERATION_RATE
        ).coerceIn(PointerInertiaConfig.DECELERATION_RANGE)

        return PointerMovementConfig(
            sensitivity = sensitivity,
            accelerationFactor = acceleration,
            smoothingFactor = smoothing,
            buttonLockHoldDurationMs = buttonLockHoldDurationMs,
            dragReleaseMethod = dragReleaseMethod,
            doubleTapReleaseIntervalMs = doubleTapReleaseIntervalMs,
            scrollSpeed = scrollSpeed,
            tapToClickEnabled = tapToClickEnabled,
            trackpadTapReleasesButtonsEnabled = trackpadTapReleasesButtonsEnabled,
            dragActivationMode = dragActivationMode,
            doubleTapProtectionIntervalMs = doubleTapProtectionIntervalMs,
            singleTouchHoldActivationMs = singleTouchHoldActivationMs,
            navigationButtonsPosition = navigationButtonsPosition,
            leftHandedMode = leftHandedMode,
            inertia = PointerInertiaConfig(
                isEnabled = inertiaEnabled,
                impulseIntensity = inertiaIntensity,
                durationMs = inertiaDurationMs,
                decelerationRate = inertiaDecel
            )
        )
    }

    // --- Eventos del Trackpad, Scroll e Inercia ---

    fun onTrackpadTouchStart() {
        cancelActiveInertia()
        stopConstantSpeedMotionTest()
        pointerProcessor.onTouchStart()
        touchProcTelemetry.onGestureStart()
        speedStageABTelemetry.onGestureStart()
    }

    fun onTrackpadScrollStart() {
        scrollGestureTelemetry.recordTouchGestureStart()
        if (_selectedChannel.value != ConnectionChannel.BLUETOOTH) {
            scrollResidualWheelUnits = 0f
        }
    }

    fun onTrackpadScrollEnd() {
        if (_selectedChannel.value != ConnectionChannel.BLUETOOTH) {
            scrollResidualWheelUnits = 0f
        }
    }

    /**
     * Navegación Atrás (Alt + Flecha Izquierda) para navegadores, Explorador de archivos y apps Windows.
     * Reutiliza el protocolo atómico existente KEY|LEFT|2 sin cambios en el receptor Windows.
     */
    fun onNavigateBack() {
        dispatchNavigationAction(keyCode = "LEFT")
    }

    /**
     * Navegación Adelante (Alt + Flecha Derecha) para navegadores, Explorador de archivos y apps Windows.
     * Reutiliza el protocolo atómico existente KEY|RIGHT|2 sin cambios en el receptor Windows.
     */
    fun onNavigateForward() {
        dispatchNavigationAction(keyCode = "RIGHT")
    }

    private fun dispatchNavigationAction(keyCode: String) {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavigationActionTimeMs < NAVIGATION_ACTION_DEBOUNCE_MS) return
        lastNavigationActionTimeMs = now
        transport.sendVirtualKey(keyCode, KeyboardModifierMask.ALT)
    }

    /**
     * Desplazamiento vertical continuo en la franja derecha del trackpad.
     * - rawDy > 0 (dedo hacia abajo) -> wheelDelta < 0 (desplaza el contenido hacia abajo).
     * - rawDy < 0 (dedo hacia arriba) -> wheelDelta > 0 (desplaza el contenido hacia arriba).
     * No mueve el cursor ni altera ningún botón bloqueado o arrastre persistente.
     */
    fun onTrackpadVerticalScroll(rawDy: Float) {
        if (kotlin.math.abs(rawDy) < SCROLL_DEAD_ZONE_PX) return
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        scrollGestureTelemetry.recordTouchRawSample(rawDy)
        val speedFactor = _pointerConfig.value.scrollSpeed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)
        val wheelUnits = -rawDy * BASE_SCROLL_WHEEL_UNITS_PER_PX * speedFactor
        if ((wheelUnits > 0f && scrollResidualWheelUnits < 0f) ||
            (wheelUnits < 0f && scrollResidualWheelUnits > 0f)
        ) {
            scrollResidualWheelUnits = 0f
        }
        scrollResidualWheelUnits += wheelUnits

        val steps = (scrollResidualWheelUnits / MIN_SCROLL_WHEEL_STEP).toInt()
        if (steps != 0) {
            val deltaToSend = steps * MIN_SCROLL_WHEEL_STEP
            scrollResidualWheelUnits -= deltaToSend
            transport.sendVerticalScroll(deltaToSend, isIntentionalTap = false, isTouchScroll = true)
        }
    }

    /**
     * Toque corto discreto en la flecha superior (scrollUp=true) o inferior (scrollUp=false):
     * respeta la velocidad de desplazamiento configurada (10%..150%) con un piso mínimo perceptible
     * de 60 unidades (0.5 muesca estándar) para garantizar respuesta visible en aplicaciones Windows.
     */
    fun onTrackpadScrollStep(scrollUp: Boolean) {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return
        scrollResidualWheelUnits = 0f
        arrowScrollResidualWheelUnits = 0f
        val speedFactor = _pointerConfig.value.scrollSpeed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)
        val quantized = ((ARROW_TAP_BASE_WHEEL_UNITS * speedFactor) / MIN_SCROLL_WHEEL_STEP).roundToInt() *
            MIN_SCROLL_WHEEL_STEP
        val magnitude = quantized.coerceAtLeast(MIN_ARROW_TAP_WHEEL_UNITS)
        val delta = if (scrollUp) magnitude else -magnitude
        transport.sendVerticalScroll(delta, isIntentionalTap = true)
    }

    fun onTrackpadScrollArrowRepeatStart() {
        arrowScrollResidualWheelUnits = 0f
    }

    /**
     * Pulso periódico de auto-repetición al mantener presionada la flecha superior o inferior.
     * Usa acumulación acotada en múltiplos de MIN_SCROLL_WHEEL_STEP (20) sin afectar la curva táctil central.
     */
    fun onTrackpadScrollArrowRepeatTick(scrollUp: Boolean) {
        val transport = transportRef.value ?: return
        if (_connectionState.value !is ConnectionState.Connected) return

        val speedFactor = _pointerConfig.value.scrollSpeed.coerceIn(PointerMovementConfig.SCROLL_SPEED_RANGE)
        val direction = if (scrollUp) 1f else -1f
        if ((direction > 0f && arrowScrollResidualWheelUnits < 0f) ||
            (direction < 0f && arrowScrollResidualWheelUnits > 0f)
        ) {
            arrowScrollResidualWheelUnits = 0f
        }

        arrowScrollResidualWheelUnits += direction * ARROW_REPEAT_BASE_WHEEL_UNITS_PER_TICK * speedFactor
        val steps = (arrowScrollResidualWheelUnits / MIN_SCROLL_WHEEL_STEP).toInt()
        if (steps != 0) {
            val deltaToSend = steps * MIN_SCROLL_WHEEL_STEP
            arrowScrollResidualWheelUnits -= deltaToSend
            transport.sendVerticalScroll(deltaToSend)
        }
    }

    /**
     * Detiene inmediatamente cualquier residuo o lote de scroll pendiente al soltar/cancelar la flecha,
     * sin descartar eventos pendientes de mouse o teclado.
     */
    fun onTrackpadScrollArrowRepeatEnd() {
        arrowScrollResidualWheelUnits = 0f
        transportRef.value?.discardPendingScrollBatch()
    }

    fun onTrackpadFingerMove(rawDx: Float, rawDy: Float) {
        val procStartNs = System.nanoTime()
        val delta = pointerProcessor.processDeltaWithMetrics(rawDx, rawDy) { rawMag, speed, accel, outDx, outDy, supp ->
            val cat = speedStageABTelemetry.recordStageAB(
                rawMagPx = rawMag,
                fingerSpeedPxPerMs = speed,
                accelGain = accel,
                outDx = outDx,
                outDy = outDy,
                isDeadZone = supp == MovementSuppressionReason.DEAD_ZONE,
                isSubpixelSuppressed = supp == MovementSuppressionReason.SUBPIXEL_REMAINDER
            )
            bluetoothTransportRef.value?.recordInputSpeedCategory(cat)
        }
        val procDurationNs = (System.nanoTime() - procStartNs).coerceAtLeast(0L)
        touchProcTelemetry.recordTouchSample(
            procDurationNs = procDurationNs,
            outDx = delta?.first,
            outDy = delta?.second
        )
        if (delta == null) return
        val transport = transportRef.value ?: return

        // Si había un primer toque de liberación pendiente para LEFT o RIGHT y el usuario reanuda el arrastre,
        // cancelar la secuencia pendiente de ese botón una sola vez y re-engancharlo con DOWN antes del movimiento.
        val holdState = _mouseHoldState.value
        if (pendingLeftReleaseFirstTapMs > 0L && holdState.isLeftButtonLocked) {
            pendingLeftReleaseFirstTapMs = 0L
            Log.d(TAG, "[CANCEL_PENDING_RELEASE_ON_DRAG] Re-engaging LEFT with BTN|L|D before resuming drag")
            transport.sendMouseButton(MouseButton.LEFT, MouseButtonAction.DOWN)
        } else if (pendingRightReleaseFirstTapMs > 0L && holdState.isRightButtonLocked) {
            pendingRightReleaseFirstTapMs = 0L
            Log.d(TAG, "[CANCEL_PENDING_RELEASE_ON_DRAG] Re-engaging RIGHT with BTN|R|D before resuming drag")
            transport.sendMouseButton(MouseButton.RIGHT, MouseButtonAction.DOWN)
        }

        transport.sendPointerDelta(delta.first, delta.second)
    }

    fun onTrackpadTouchEnd() {
        val shouldStartInertia = pointerProcessor.prepareInertiaOnTouchEnd()
        if (!shouldStartInertia) {
            return
        }

        inertiaJob?.cancel()
        // Fase D.4.6.4 Checkpoint C: ejecutar inercia fuera del hilo UI (Dispatchers.Default)
        // con cadencia monotónica por deadline a 8 ms (125 Hz) para eliminar deriva y aliasing
        // contra el worker Bluetooth HID.
        inertiaJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val startNs = SystemClock.elapsedRealtimeNanos()
            var nextDeadlineNs = startNs + INERTIA_FRAME_INTERVAL_NS
            while (isActive) {
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val remainingNs = nextDeadlineNs - nowNs
                if (remainingNs >= 1_000_000L) {
                    delay(remainingNs / 1_000_000L)
                }
                val tickNs = SystemClock.elapsedRealtimeNanos()
                nextDeadlineNs = if (tickNs - nextDeadlineNs > INERTIA_FRAME_INTERVAL_NS * 2L) {
                    tickNs + INERTIA_FRAME_INTERVAL_NS
                } else {
                    nextDeadlineNs + INERTIA_FRAME_INTERVAL_NS
                }
                val elapsedMs = ((tickNs - startNs) / 1_000_000L).coerceAtLeast(1L)
                val step = pointerProcessor.nextInertiaStep(elapsedMs) ?: break
                if (step.first != 0 || step.second != 0) {
                    transportRef.value?.sendPointerDelta(step.first, step.second)
                }
            }
        }
    }

    fun startUsbEsp32Ch343Detection() {
        usbEsp32Ch343Manager.startListening()
    }

    fun requestUsbEsp32Ch343Permission() {
        usbEsp32Ch343Manager.startListening()
        usbEsp32Ch343Manager.requestPermissionForDetectedDevice()
    }

    fun runUsbEsp32Ch343Diagnostic() {
        usbEsp32DiagJob?.cancel()
        usbEsp32Ch343Manager.startListening()
        usbEsp32DiagJob = viewModelScope.launch {
            usbEsp32Ch343Manager.runReadOnlyDiagnostic()
        }
    }

    fun cancelUsbEsp32Ch343Diagnostic() {
        usbEsp32DiagJob?.cancel()
        usbEsp32DiagJob = null
        usbEsp32Ch343Manager.refreshDetectedDevice()
    }

    private fun cancelActiveInertia() {
        inertiaJob?.cancel()
        inertiaJob = null
        pointerProcessor.stopInertia()
    }

    override fun onCleared() {
        cancelActiveInertia()
        stopConstantSpeedMotionTest()
        invalidateTypingPredictionContext()
        cancelPendingAutoConnect()
        usbEsp32DiagJob?.cancel()
        usbEsp32DiagJob = null
        usbEsp32Ch343Manager.close()
        usbAutoReconnectController.stop()
        usbSystemReceiver?.let { receiver ->
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
            usbSystemReceiver = null
        }
        networkCallback?.let { cb ->
            try {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
            networkCallback = null
        }
        // NO se desconecta: la conexión pertenece al servicio en primer plano.
        if (isServiceBound) {
            try {
                appContext.unbindService(serviceConnection)
            } catch (_: IllegalArgumentException) {
            }
            isServiceBound = false
        }
        super.onCleared()
    }

    private object AutoConnectSessionGate {
        val hasAttemptedLaunchAutoConnect = AtomicBoolean(false)
        val manualDisconnectInCurrentSession = AtomicBoolean(false)
    }

    companion object {
        private const val TAG = "ConnectionViewModel"
        private const val PREFS_NAME = "android_remote_connection_prefs"
        private const val KEY_SELECTED_CHANNEL = "connection_selected_channel"

        fun parsePersistedChannel(raw: String?): ConnectionChannel = when (raw?.trim()?.uppercase()) {
            ConnectionChannel.BLUETOOTH.name -> ConnectionChannel.BLUETOOTH
            ConnectionChannel.USB_WINDOWS_RECEIVER.name -> ConnectionChannel.USB_WINDOWS_RECEIVER
            ConnectionChannel.USB_ESP32_HID.name -> ConnectionChannel.USB_ESP32_HID
            else -> ConnectionChannel.WIFI
        }
        private const val KEY_IP = "wifi_ip"
        private const val KEY_PORT = "wifi_port"
        private const val KEY_USB_IP = "usb_ip"
        private const val KEY_USB_PORT = "usb_port"
        private const val KEY_USB_AUTO_RECONNECT = "usb_auto_reconnect"
        private const val KEY_USB_ESP32_AUTO_CONNECT = "usb_esp32_auto_connect"
        private const val KEY_CONNECTION_SETTINGS_DEST = "connection_settings_dest"
        private const val KEY_VOICE_MIC_POSITION = "voice_mic_position"
        private const val KEY_KEEP_MODIFIERS_ON_APP_SWITCH = "keep_modifiers_on_app_switch"
        private const val KEY_AUTO_RECONNECT = "wifi_auto_reconnect"
        private const val DEFAULT_IP = "192.168.1.100"
        private const val DEFAULT_PORT = "45678"

        private const val KEY_REMEMBER_LAST_COMPUTER = "auto_conn_remember_last_computer"
        private const val KEY_AUTO_CONNECT_ON_LAUNCH = "auto_conn_on_launch"
        private const val KEY_SAVED_PC_SCHEMA_VERSION = "saved_pc_schema_version"
        private const val KEY_SAVED_PC_NAME = "saved_pc_name"
        private const val KEY_SAVED_PC_IP = "saved_pc_ip"
        private const val KEY_SAVED_PC_PORT = "saved_pc_port"
        private const val KEY_SAVED_PC_CHANNEL = "saved_pc_channel"
        private const val KEY_SAVED_PC_RECEIVER_ID = "saved_pc_receiver_id"

        private const val AUTO_CONNECT_SOCKET_TIMEOUT_MS = 2500
        private const val AUTO_CONNECT_DIRECT_WAIT_MS = 5500L
        private const val MANUAL_CONNECT_SOCKET_TIMEOUT_MS = 5000

        private const val KEY_POINTER_SENSITIVITY = "pointer_sensitivity"
        private const val KEY_POINTER_ACCELERATION = "pointer_acceleration"
        private const val KEY_POINTER_SMOOTHING = "pointer_smoothing"
        private const val KEY_BUTTON_LOCK_HOLD_DURATION_MS = "pointer_button_lock_hold_duration_ms"
        private const val KEY_DRAG_RELEASE_METHOD = "pointer_drag_release_method"
        private const val KEY_DOUBLE_TAP_RELEASE_INTERVAL_MS = "pointer_double_tap_release_interval_ms"
        private const val KEY_SCROLL_SPEED = "pointer_scroll_speed"
        private const val KEY_TAP_TO_CLICK_ENABLED = "pointer_tap_to_click_enabled"
        private const val KEY_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED = "pointer_trackpad_tap_releases_buttons_enabled"
        private const val KEY_DRAG_ACTIVATION_MODE = "pointer_drag_activation_mode"
        private const val KEY_DOUBLE_TAP_PROTECTION_INTERVAL_MS = "pointer_double_tap_protection_interval_ms"
        private const val KEY_SINGLE_TOUCH_HOLD_ACTIVATION_MS = "pointer_single_touch_hold_activation_ms"
        private const val KEY_NAVIGATION_BUTTONS_POSITION = "pointer_navigation_buttons_position"
        private const val KEY_INERTIA_ENABLED = "pointer_inertia_enabled"
        private const val KEY_INERTIA_INTENSITY = "pointer_inertia_intensity"
        private const val KEY_INERTIA_DURATION_MS = "pointer_inertia_duration_ms"
        private const val KEY_INERTIA_DECELERATION = "pointer_inertia_deceleration"
        private const val KEY_BT_CALIBRATION_MIGRATED = "bt_pointer_calibration_migrated_v1"
        private const val KEY_BT_POINTER_SENSITIVITY = "bt_pointer_sensitivity"
        private const val KEY_BT_POINTER_ACCELERATION = "bt_pointer_acceleration"
        private const val KEY_BT_POINTER_SMOOTHING = "bt_pointer_smoothing"
        private const val KEY_BT_SCROLL_SPEED = "bt_pointer_scroll_speed"
        private const val KEY_BT_INERTIA_ENABLED = "bt_pointer_inertia_enabled"
        private const val KEY_BT_INERTIA_INTENSITY = "bt_pointer_inertia_intensity"
        private const val KEY_BT_INERTIA_DURATION_MS = "bt_pointer_inertia_duration_ms"
        private const val KEY_BT_INERTIA_DECELERATION = "bt_pointer_inertia_deceleration"
        private const val KEY_ACCENT_THEME = "app_accent_theme"
        private const val KEY_APPEARANCE_MODE = "app_appearance_mode"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_WORKSPACE_SWAPPED = "workspace_swapped"
        private const val KEY_SPECIAL_KEYS_POSITION = "keyboard_special_keys_position"
        private const val KEY_TOOLBAR_POSITION = "workspace_toolbar_position"
        private const val KEY_KEYBOARD_SIZE = "keyboard_size"
        private const val KEY_LAST_SETTINGS_TAB = "settings_last_tab"
        private const val KEY_SCROLL_CONNECTION = "settings_scroll_connection"
        private const val KEY_SCROLL_MOUSE = "settings_scroll_mouse"
        private const val KEY_SCROLL_KEYBOARD = "settings_scroll_keyboard"
        private const val KEY_SCROLL_APPEARANCE = "settings_scroll_appearance"
        private const val KEY_SCROLL_ABOUT = "settings_scroll_about"
        private const val KEY_DEVELOPER_TOOLS_ENABLED = "developer_tools_enabled"
        private const val KEY_EULA_ACCEPTED_VERSION = "eula_accepted_version"
        private const val KEY_HAPTIC_ENABLED = "haptic_enabled"
        private const val KEY_HAPTIC_INTENSITY = "haptic_intensity"
        private const val KEY_HAPTIC_SCOPE = "haptic_scope"
        private const val KEY_HAPTIC_ENGINE = "haptic_engine"
        private const val KEY_HAPTIC_TRIGGER_MODE = "haptic_trigger_mode"
        private const val KEY_BACKSPACE_REPEAT_ENABLED = "keyboard_backspace_repeat_enabled"
        private const val KEY_BACKSPACE_INITIAL_DELAY_MS = "keyboard_backspace_initial_delay_ms"
        private const val KEY_BACKSPACE_REPEAT_INTERVAL_MS = "keyboard_backspace_repeat_interval_ms"
        private const val KEY_FN_LONG_PRESS_ENABLED = "keyboard_fn_long_press_enabled"
        private const val KEY_FN_ACTIVATION_DURATION_MS = "keyboard_fn_activation_duration_ms"
        private const val KEY_FN_SHOW_SECONDARY_LABELS = "keyboard_fn_show_secondary_labels"
        private const val KEY_FN_ALLOW_LOCK = "keyboard_fn_allow_lock"
        private const val KEY_KEYBOARD_PREDICTION_ENABLED = "keyboard_prediction_enabled"
        private const val KEY_KEYBOARD_PREDICTION_LANGUAGE = "keyboard_prediction_language"
        private const val KEY_KEYBOARD_PREDICTION_NEXT_WORD = "keyboard_prediction_next_word"
        private const val KEY_KEYBOARD_PREDICTION_SPELLING = "keyboard_prediction_spelling"
        private const val KEY_PERSONAL_DICT_ENABLED = "keyboard_personal_dict_enabled"
        private const val KEY_PERSONAL_DICT_WORDS = "keyboard_personal_dict_words"
        private const val KEY_AUTO_LEARNING_ENABLED = "keyboard_auto_learning_enabled"
        private const val KEY_ADAPTIVE_TOUCH_ENABLED = "keyboard_adaptive_touch_enabled"
        private const val KEY_ADAPTIVE_TOUCH_STRENGTH = "keyboard_adaptive_touch_strength"
        private const val KEY_ADAPTIVE_TOUCH_LEARNING = "keyboard_adaptive_touch_learning"
        private const val KEY_ADAPTIVE_TOUCH_OFFSETS = "keyboard_adaptive_touch_offsets"
        private const val KEY_DICTATION_LANGUAGE = "voice_dictation_language"
        private const val KEY_DICTATION_PUNCTUATION = "voice_dictation_punctuation"
        private const val KEY_DICTATION_NETWORK_CONSENT = "voice_dictation_network_consent"
        private const val KEY_SPACEBAR_CARET_ENABLED = "keyboard_spacebar_caret_enabled"
        private const val KEY_SPACEBAR_CARET_SENSITIVITY = "keyboard_spacebar_caret_sensitivity"
        private const val KEY_LEFT_HANDED_MODE = "pointer_left_handed_mode"

        private const val INERTIA_FRAME_INTERVAL_MS = 8L
        private const val INERTIA_FRAME_INTERVAL_NS = 8_000_000L
        private const val CLICK_DEBOUNCE_MS = 100L
        private const val PRODUCTIVITY_ACTION_DEBOUNCE_MS = 280L
        private const val NAVIGATION_ACTION_DEBOUNCE_MS = 180L
        private const val WORKSPACE_SWAP_DEBOUNCE_MS = 250L

        private const val SCROLL_DEAD_ZONE_PX = 0.35f
        private const val BASE_SCROLL_WHEEL_UNITS_PER_PX = 1.6f
        private const val MIN_SCROLL_WHEEL_STEP = 20
        private const val STANDARD_WHEEL_NOTCH = 120
        private const val ARROW_TAP_BASE_WHEEL_UNITS = 240f
        private const val MIN_ARROW_TAP_WHEEL_UNITS = 60
        private const val ARROW_REPEAT_BASE_WHEEL_UNITS_PER_TICK = 200f
    }
}
