package com.androidremote.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.androidremote.R
import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.input.FunctionKeysController
import com.androidremote.domain.keyboard.KeyTouchSample
import com.androidremote.domain.keyboard.KeyboardShiftMode
import com.androidremote.domain.keyboard.KeyboardTopRowLayoutSpec
import com.androidremote.domain.keyboard.SpacebarCaretConfig
import com.androidremote.domain.keyboard.SpacebarCaretGestureController
import com.androidremote.domain.keyboard.TopRowBandMode
import com.androidremote.domain.keyboard.WordSuggestion
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationUiState
import com.androidremote.domain.model.BackspaceRepeatConfig
import com.androidremote.domain.model.FunctionKeysConfig
import com.androidremote.domain.model.HapticDiagTestMode
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.KeyboardHapticTriggerMode
import com.androidremote.domain.model.KeyboardMode
import com.androidremote.domain.model.KeyboardModifierMask
import com.androidremote.domain.model.KeyboardSize
import com.androidremote.domain.model.SpecialKeysPosition
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

private const val DEAD_ACCENT_LONG_PRESS_MS = 500L
private const val SHIFT_DOUBLE_TAP_WINDOW_MS = 400L

private fun charDiagTag(baseChar: String): String = when (baseChar.lowercase(Locale.ROOT)) {
    "u" -> "KEY_U"
    "i" -> "KEY_I"
    "o" -> "KEY_O"
    "p" -> "KEY_P"
    else -> "CHAR"
}

private fun virtualKeyDiagTag(keyCode: String): String {
    val upper = keyCode.uppercase(Locale.ROOT)
    return when {
        upper == "SPACE" -> "SPACE"
        upper == "ENTER" || upper == "NUMPAD_ENTER" -> "ENTER"
        upper == "BACKSPACE" -> "BACKSPACE"
        upper == "ESC" -> "ESC"
        upper == "TAB" -> "TAB"
        upper == "DELETE" -> "DELETE"
        upper.startsWith("NUMPAD") -> "NUMPAD_KEY"
        else -> "VKEY"
    }
}

/**
 * Estado determinista de Shift (3 estados) gestionado íntegramente en AndroidRemote
 * sin alterar el Caps Lock físico de Windows:
 * - OFF: minúsculas.
 * - ONE_SHOT: mayúscula para la siguiente letra o modificador físico Shift para atajos (p. ej. Blender Shift+A).
 * - LOCKED: bloqueo de mayúsculas continuo en texto Unicode (doble toque rápido <= 400 ms).
 */
private enum class ShiftState {
    OFF,
    ONE_SHOT,
    LOCKED
}

/**
 * Estado determinista de tecla muerta para tildes (´) y diéresis (¨) en español.
 * - NONE: sin acento pendiente.
 * - ACUTE: tilde aguda pendiente (pulsación corta en ´).
 * - DIAERESIS: diéresis pendiente (pulsación larga >= 500 ms en ´).
 */
private enum class PendingAccent(val standaloneSymbol: String) {
    NONE(""),
    ACUTE("´"),
    DIAERESIS("¨")
}

private fun resolveDeadAccentCombination(
    pending: PendingAccent,
    baseChar: String,
    uppercase: Boolean
): String {
    val lower = baseChar.lowercase(Locale("es", "ES"))
    val combined: String? = when (pending) {
        PendingAccent.ACUTE -> when (lower) {
            "a" -> if (uppercase) "Á" else "á"
            "e" -> if (uppercase) "É" else "é"
            "i" -> if (uppercase) "Í" else "í"
            "o" -> if (uppercase) "Ó" else "ó"
            "u" -> if (uppercase) "Ú" else "ú"
            else -> null
        }
        PendingAccent.DIAERESIS -> when (lower) {
            "u" -> if (uppercase) "Ü" else "ü"
            else -> null
        }
        PendingAccent.NONE -> null
    }
    if (combined != null) {
        return combined
    }
    // Respaldo seguro para letras o caracteres incompatibles: no perder la entrada del usuario
    val finalChar = if (uppercase) baseChar.uppercase(Locale("es", "ES")) else baseChar
    return pending.standaloneSymbol + finalChar
}

/**
 * Registro ligero de áreas geométricas de teclas alfabéticas en coordenadas del contenedor.
 * Reservado para la futura Etapa 5 (escritura por deslizamiento / gesture typing) sin consumir
 * gestos horizontales ni interferir con los toques normales de teclas en la Etapa 3A.
 */
class KeyboardKeyBoundsRegistry {
    private val _bounds = mutableStateMapOf<String, Rect>()
    val bounds: Map<String, Rect> get() = _bounds

    fun updateKeyBounds(keyId: String, rect: Rect) {
        _bounds[keyId] = rect
    }
}

/**
 * Panel de teclado remoto en español (Etapa 3A):
 * - Modo ALPHANUMERIC: QWERTY español con ñ, tira accesible de tildes en 1 toque (áéíóúü¿¡),
 *   página de símbolos (?123), fila F1–F12 desplegable con Fn y modificadores Ctrl/Alt/Win/Esc/Tab/Supr.
 * - Modo NUMERIC_NAV: Cuadrícula 7×5 de navegación y teclado numérico fiel a las capturas de referencia.
 * - El cambio de modo se realiza exclusivamente mediante el botón Normal ⇄ Num (sin gesto horizontal).
 */
@Composable
fun RemoteKeyboardPanel(
    isConnected: Boolean,
    keyboardMode: KeyboardMode,
    specialKeysPosition: SpecialKeysPosition = SpecialKeysPosition.DEFAULT,
    keyboardSize: KeyboardSize = KeyboardSize.DEFAULT,
    hapticConfig: HapticFeedbackConfig = HapticFeedbackConfig(),
    isWorkspaceSwapped: Boolean = false,
    hapticDiagTestMode: HapticDiagTestMode = HapticDiagTestMode.OFF,
    backspaceRepeatConfig: BackspaceRepeatConfig = BackspaceRepeatConfig(),
    functionKeysConfig: FunctionKeysConfig = FunctionKeysConfig(),
    wordSuggestions: List<WordSuggestion> = emptyList(),
    onSelectSuggestion: (WordSuggestion) -> Unit = {},
    onLongPressSuggestion: (WordSuggestion) -> Unit = {},
    onShiftModeChanged: (KeyboardShiftMode) -> Unit = {},
    onAlphabeticTouchObserved: (KeyTouchSample) -> Unit = {},
    voiceDictationState: VoiceDictationUiState = VoiceDictationUiState(),
    showTopMicrophoneButton: Boolean = true,
    onMicrophoneClick: () -> Unit = {},
    onCancelVoiceDictation: () -> Unit = {},
    spacebarCaretConfig: SpacebarCaretConfig = SpacebarCaretConfig(),
    onSpacebarCaretStep: (moveRight: Boolean) -> Unit = {},
    onKeyboardBackgrounded: () -> Unit = {},
    onTextInput: (String) -> Unit,
    onVirtualKey: (keyCode: String, modifierMask: Int) -> Unit,
    onHeldModifiersChanged: (modifierMask: Int) -> Unit = {},
    sessionHeldModifierMask: Int = 0,
    keepModifiersOnAppSwitch: Boolean = true,
    onActiveTouchChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyBoundsRegistry = remember { KeyboardKeyBoundsRegistry() }
    val currentOnActiveTouchChanged by rememberUpdatedState(onActiveTouchChanged)
    val currentOnHeldModifiersChanged by rememberUpdatedState(onHeldModifiersChanged)
    val currentKeepModifiersOnAppSwitch by rememberUpdatedState(keepModifiersOnAppSwitch)
    val currentIsConnected by rememberUpdatedState(isConnected)
    val currentHapticConfig by rememberUpdatedState(hapticConfig)
    val currentKbPosTag by rememberUpdatedState(if (isWorkspaceSwapped) "BOTTOM" else "TOP")

    var ctrlArmed by rememberSaveable { mutableStateOf((sessionHeldModifierMask and KeyboardModifierMask.CTRL) != 0) }
    var altArmed by rememberSaveable { mutableStateOf((sessionHeldModifierMask and KeyboardModifierMask.ALT) != 0) }
    var winArmed by rememberSaveable { mutableStateOf((sessionHeldModifierMask and KeyboardModifierMask.WIN) != 0) }
    var shiftState by rememberSaveable {
        mutableStateOf(
            if ((sessionHeldModifierMask and KeyboardModifierMask.SHIFT) != 0) ShiftState.ONE_SHOT else ShiftState.OFF
        )
    }
    var lastShiftTapElapsedMs by remember { mutableLongStateOf(0L) }
    val fnController = remember { FunctionKeysController(functionKeysConfig) }
    var fnState by remember { mutableStateOf(FnLayerState.OFF) }
    var fnGeneration by remember { mutableLongStateOf(0L) }
    var symbolsMode by rememberSaveable { mutableStateOf(false) }
    var pendingAccent by rememberSaveable { mutableStateOf(PendingAccent.NONE) }
    var touchLayoutGeneration by remember { mutableLongStateOf(1L) }

    LaunchedEffect(keyboardSize, isWorkspaceSwapped) {
        touchLayoutGeneration++
    }

    fun syncFnControllerState() {
        fnState = fnController.fnState
        fnGeneration = fnController.gestureGeneration
    }

    LaunchedEffect(functionKeysConfig) {
        fnController.updateConfig(functionKeysConfig)
        syncFnControllerState()
    }

    val isUppercaseActive = shiftState != ShiftState.OFF

    DisposableEffect(Unit) {
        onDispose {
            fnController.onLifecycleOrSessionReset()
            currentOnActiveTouchChanged(false)
        }
    }

    // Restaurar indicadores visuales si el servicio mantiene modificadores activos tras recrear la Activity (D.5.1.2.1)
    LaunchedEffect(sessionHeldModifierMask, isConnected) {
        if (isConnected && sessionHeldModifierMask != 0) {
            if ((sessionHeldModifierMask and KeyboardModifierMask.CTRL) != 0) ctrlArmed = true
            if ((sessionHeldModifierMask and KeyboardModifierMask.ALT) != 0) altArmed = true
            if ((sessionHeldModifierMask and KeyboardModifierMask.WIN) != 0) winArmed = true
            if ((sessionHeldModifierMask and KeyboardModifierMask.SHIFT) != 0 && shiftState == ShiftState.OFF) {
                shiftState = ShiftState.ONE_SHOT
            }
        }
    }

    // Limpiar acento pendiente y capa FN al pausar/enviar la app a segundo plano.
    // Con keepModifiersOnAppSwitch=true y sesión activa (D.5.1.2.1), los modificadores Ctrl/Shift/Alt/Win
    // se preservan durante cambios temporales de ventana o modo una mano de Android.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                if (!currentKeepModifiersOnAppSwitch || !currentIsConnected) {
                    ctrlArmed = false
                    altArmed = false
                    winArmed = false
                    shiftState = ShiftState.OFF
                    lastShiftTapElapsedMs = 0L
                    currentOnHeldModifiersChanged(KeyboardModifierMask.NONE)
                }
                pendingAccent = PendingAccent.NONE
                fnController.onLifecycleOrSessionReset()
                syncFnControllerState()
                onKeyboardBackgrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun currentModifierMask(includeShift: Boolean = true): Int {
        var mask = KeyboardModifierMask.NONE
        if (ctrlArmed) mask = mask or KeyboardModifierMask.CTRL
        if (altArmed) mask = mask or KeyboardModifierMask.ALT
        // Solo ONE_SHOT actúa como modificador físico Shift; LOCKED se limita a mayúsculas de texto
        if (includeShift && shiftState == ShiftState.ONE_SHOT) {
            mask = mask or KeyboardModifierMask.SHIFT
        }
        if (winArmed) mask = mask or KeyboardModifierMask.WIN
        return mask
    }

    fun syncHeldModifiersNow() {
        val targetMask = if (isConnected) currentModifierMask(includeShift = true) else KeyboardModifierMask.NONE
        currentOnHeldModifiersChanged(targetMask)
    }

    fun clearAllArmedModifiers(preserveShiftLock: Boolean = false) {
        ctrlArmed = false
        altArmed = false
        winArmed = false
        if (!preserveShiftLock || shiftState != ShiftState.LOCKED) {
            shiftState = ShiftState.OFF
        }
        lastShiftTapElapsedMs = 0L
        syncHeldModifiersNow()
    }

    fun triggerPressHaptic(keyTag: String, testLocation: String) {
        if (currentHapticConfig.triggerMode != KeyboardHapticTriggerMode.ON_PRESS) return
        HapticFeedbackHelper.performKeyboardTap(
            context = context,
            view = view,
            config = currentHapticConfig,
            keyTag = keyTag,
            kbPos = currentKbPosTag,
            testLocation = testLocation,
            pointerEvent = "DOWN"
        )
    }

    fun triggerReleaseHaptic(keyTag: String, testLocation: String, confirmation: Boolean = false) {
        if (currentHapticConfig.triggerMode != KeyboardHapticTriggerMode.ON_RELEASE) return
        if (confirmation) {
            HapticFeedbackHelper.performKeyboardConfirmation(
                context = context,
                view = view,
                config = currentHapticConfig,
                keyTag = keyTag,
                kbPos = currentKbPosTag,
                testLocation = testLocation,
                pointerEvent = "UP"
            )
        } else {
            HapticFeedbackHelper.performKeyboardTap(
                context = context,
                view = view,
                config = currentHapticConfig,
                keyTag = keyTag,
                kbPos = currentKbPosTag,
                testLocation = testLocation,
                pointerEvent = "UP"
            )
        }
    }

    fun handleShiftTap() {
        val now = SystemClock.elapsedRealtime()
        when (shiftState) {
            ShiftState.OFF -> {
                shiftState = ShiftState.ONE_SHOT
                lastShiftTapElapsedMs = now
                triggerReleaseHaptic(keyTag = "SHIFT", testLocation = "INSIDE")
            }
            ShiftState.ONE_SHOT -> {
                if (lastShiftTapElapsedMs > 0L && (now - lastShiftTapElapsedMs) <= SHIFT_DOUBLE_TAP_WINDOW_MS) {
                    shiftState = ShiftState.LOCKED
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "SHIFT_LOCK", testLocation = "INSIDE", confirmation = true)
                } else {
                    shiftState = ShiftState.OFF
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "SHIFT", testLocation = "INSIDE")
                }
            }
            ShiftState.LOCKED -> {
                shiftState = ShiftState.OFF
                lastShiftTapElapsedMs = 0L
                triggerReleaseHaptic(keyTag = "SHIFT", testLocation = "INSIDE")
            }
        }
    }

    LaunchedEffect(isConnected, ctrlArmed, altArmed, winArmed, shiftState) {
        syncHeldModifiersNow()
    }

    LaunchedEffect(shiftState) {
        val mapped = when (shiftState) {
            ShiftState.OFF -> KeyboardShiftMode.OFF
            ShiftState.ONE_SHOT -> KeyboardShiftMode.ONE_SHOT
            ShiftState.LOCKED -> KeyboardShiftMode.LOCKED
        }
        onShiftModeChanged(mapped)
    }

    LaunchedEffect(isConnected) {
        if (!isConnected) {
            clearAllArmedModifiers(preserveShiftLock = false)
            pendingAccent = PendingAccent.NONE
            fnController.onLifecycleOrSessionReset()
            syncFnControllerState()
        }
    }

    LaunchedEffect(keyboardMode) {
        if (keyboardMode != KeyboardMode.ALPHANUMERIC) {
            pendingAccent = PendingAccent.NONE
        }
        fnController.onLifecycleOrSessionReset()
        syncFnControllerState()
    }

    fun dispatchVirtualKey(keyCode: String, includeShift: Boolean = true, testLocation: String = "INSIDE") {
        if (!isConnected) return
        triggerReleaseHaptic(keyTag = virtualKeyDiagTag(keyCode), testLocation = testLocation)
        lastShiftTapElapsedMs = 0L
        // Cualquier tecla virtual de comando/navegación cancela un acento pendiente sin emitir caracteres extra
        pendingAccent = PendingAccent.NONE
        val mask = currentModifierMask(includeShift = includeShift)
        onVirtualKey(keyCode, mask)
        clearAllArmedModifiers(preserveShiftLock = true)
    }

    fun dispatchFunctionKey(fKeyCode: String, fromLongPress: Boolean = false) {
        if (!isConnected) return
        if (fromLongPress) {
            HapticFeedbackHelper.performKeyboardConfirmation(
                context = context,
                view = view,
                config = currentHapticConfig,
                keyTag = fKeyCode,
                kbPos = currentKbPosTag,
                testLocation = "INSIDE",
                pointerEvent = "LONG_PRESS"
            )
        } else {
            triggerReleaseHaptic(keyTag = fKeyCode, testLocation = "INSIDE")
        }
        lastShiftTapElapsedMs = 0L
        pendingAccent = PendingAccent.NONE
        val mask = currentModifierMask(includeShift = true)
        onVirtualKey(fKeyCode, mask)
        clearAllArmedModifiers(preserveShiftLock = true)
        if (!fromLongPress) {
            fnController.onFunctionKeyDispatched()
            syncFnControllerState()
        }
    }

    fun dispatchCharacter(baseChar: String, asciiShortcutVk: String? = null) {
        if (!isConnected) return
        // Al escribir una letra/símbolo no relacionado, cancelar ONE_SHOT (LOCKED permanece activo)
        fnController.onUnrelatedKeyTyped()
        syncFnControllerState()
        // Registrar solo identificadores de teclas de prueba (sin registrar texto libre ni contraseñas)
        triggerReleaseHaptic(keyTag = charDiagTag(baseChar), testLocation = "INSIDE")
        lastShiftTapElapsedMs = 0L

        val hasCommandModifier = ctrlArmed || altArmed || winArmed
        if (hasCommandModifier && asciiShortcutVk != null) {
            // Los atajos de comando (Ctrl/Alt/Win) siempre tienen prioridad y jamás se convierten en texto;
            // Shift LOCKED no inyecta Shift físico accidental en atajos como Ctrl+C / Ctrl+S.
            pendingAccent = PendingAccent.NONE
            val mask = currentModifierMask(includeShift = true)
            onVirtualKey(asciiShortcutVk, mask)
            clearAllArmedModifiers(preserveShiftLock = true)
            return
        }

        // Si hay una tilde o diéresis pendiente (tecla muerta), combinar en Unicode respetando ONE_SHOT y LOCKED
        if (pendingAccent != PendingAccent.NONE) {
            val combinedText = resolveDeadAccentCombination(
                pending = pendingAccent,
                baseChar = baseChar,
                uppercase = isUppercaseActive
            )
            pendingAccent = PendingAccent.NONE
            if (shiftState == ShiftState.ONE_SHOT) {
                shiftState = ShiftState.OFF
            }
            onTextInput(combinedText)
            return
        }

        val isAsciiLetter = asciiShortcutVk != null &&
            asciiShortcutVk.length == 1 &&
            asciiShortcutVk[0] in 'A'..'Z'

        if (shiftState == ShiftState.ONE_SHOT && isAsciiLetter) {
            // Preserva Shift + A..Z físico (p. ej. Shift + A en Blender) en modo ONE_SHOT
            val mask = currentModifierMask(includeShift = true)
            onVirtualKey(asciiShortcutVk!!, mask)
            clearAllArmedModifiers(preserveShiftLock = true)
            return
        }

        val textToSend = if (isUppercaseActive) {
            baseChar.uppercase(Locale("es", "ES"))
        } else {
            baseChar
        }
        onTextInput(textToSend)
        if (shiftState == ShiftState.ONE_SHOT) {
            shiftState = ShiftState.OFF
        }
    }

    // Layout de 2 hijos con identidad de composición fija:
    // [0] Grupo auxiliar reutilizable (fila Fn desplegable + barra Ctrl/Alt/Win/Esc/Tab/Supr/Fn)
    // [1] Tarjeta principal del teclado (Alfanumérico / Numérico)
    // Mover Arriba <-> Abajo solo cambia las coordenadas Y sin recrear composables ni cambiar la altura total.
    SpecialKeysPositionLayout(
        position = specialKeysPosition,
        spacing = 5.dp,
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                // Observador pasivo (no consume eventos) para bloquear SWAP mientras se pulsa una tecla
                awaitPointerEventScope {
                    var lastPressed = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val anyPressed = event.changes.any { it.pressed }
                        if (anyPressed != lastPressed) {
                            lastPressed = anyPressed
                            currentOnActiveTouchChanged(anyPressed)
                        }
                    }
                }
            }
    ) {
        // Hijo 0: Fila reutilizable de teclas especiales (sin fila extra desplegable: FN transforma 1..0 en F1..F12 sin variar altura)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            val deleteAutoRepeatAllowed = currentModifierMask(includeShift = true) == KeyboardModifierMask.NONE
            val repeatCancelKey = Triple(keyboardMode, specialKeysPosition, isWorkspaceSwapped)
            val dispatchDeleteRepeatTick: () -> Unit = {
                if (isConnected && currentModifierMask(includeShift = true) == KeyboardModifierMask.NONE) {
                    lastShiftTapElapsedMs = 0L
                    pendingAccent = PendingAccent.NONE
                    onVirtualKey("DELETE", KeyboardModifierMask.NONE)
                }
            }

            // Fase D.4.1 Checkpoint A: las sugerencias ya no se insertan aquí dinámicamente;
            // viven en la banda superior fija de la fila numérica para que el trackpad jamás cambie de tamaño.
            ModifierControlBar(
                enabled = isConnected,
                keyboardSize = keyboardSize,
                ctrlArmed = ctrlArmed,
                altArmed = altArmed,
                winArmed = winArmed,
                fnState = fnState,
                fnEnabled = keyboardMode == KeyboardMode.ALPHANUMERIC,
                allowFnLock = functionKeysConfig.allowFnLock,
                backspaceRepeatConfig = backspaceRepeatConfig,
                deleteAutoRepeatAllowed = deleteAutoRepeatAllowed,
                repeatCancelKey = repeatCancelKey,
                onPressHaptic = { keyTag -> triggerPressHaptic(keyTag = keyTag, testLocation = "OUTSIDE") },
                onDeleteRepeatStartHaptic = {
                    triggerReleaseHaptic(keyTag = "DELETE", testLocation = "OUTSIDE")
                },
                onDeleteRepeatTick = dispatchDeleteRepeatTick,
                onToggleCtrl = {
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "CTRL", testLocation = "OUTSIDE")
                    ctrlArmed = !ctrlArmed
                    fnController.onModifierToggled()
                },
                onToggleAlt = {
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "ALT", testLocation = "OUTSIDE")
                    altArmed = !altArmed
                    fnController.onModifierToggled()
                },
                onTapWin = {
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "WIN", testLocation = "OUTSIDE")
                    if (winArmed) {
                        // Segundo toque sobre Win envía la tecla Windows sola (abrir menú Inicio)
                        winArmed = false
                        if (isConnected) {
                            onVirtualKey("WIN", KeyboardModifierMask.NONE)
                        }
                    } else {
                        winArmed = true
                        fnController.onModifierToggled()
                    }
                },
                onEsc = {
                    lastShiftTapElapsedMs = 0L
                    if (pendingAccent != PendingAccent.NONE) {
                        // Escape cancela el acento pendiente sin emitir texto ni enviar ESC
                        triggerReleaseHaptic(keyTag = "ESC", testLocation = "OUTSIDE")
                        pendingAccent = PendingAccent.NONE
                    } else {
                        dispatchVirtualKey("ESC", testLocation = "OUTSIDE")
                    }
                },
                onTab = { dispatchVirtualKey("TAB", testLocation = "OUTSIDE") },
                onDelete = { dispatchVirtualKey("DELETE", testLocation = "OUTSIDE") },
                onFnShortPress = {
                    lastShiftTapElapsedMs = 0L
                    triggerReleaseHaptic(keyTag = "FN", testLocation = "OUTSIDE")
                    if (symbolsMode) symbolsMode = false
                    fnController.onFnShortPress()
                    syncFnControllerState()
                },
                onFnLongPress = {
                    lastShiftTapElapsedMs = 0L
                    HapticFeedbackHelper.performKeyboardConfirmation(
                        context = context,
                        view = view,
                        config = currentHapticConfig,
                        keyTag = "FN_LOCK",
                        kbPos = currentKbPosTag,
                        testLocation = "OUTSIDE",
                        pointerEvent = "LONG_PRESS"
                    )
                    if (symbolsMode) symbolsMode = false
                    fnController.onFnLongPress()
                    syncFnControllerState()
                }
            )

            // Control diagnóstico temporal (Etapa C5.2-C7) FUERA de AnimatedContent y Surface.
            // Altura añadida exacta = 5.dp (spacing) + 6.dp (top) + 38.dp (tecla) = 49.dp,
            // coincidiendo píxel a píxel con TEST INSIDE cuando Posición de teclas especiales = Arriba.
            if (hapticDiagTestMode == HapticDiagTestMode.TEST_OUTSIDE) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, start = 6.dp, end = 6.dp)
                ) {
                    KeyboardKeyButton(
                        label = "TEST OUTSIDE",
                        enabled = true,
                        highlighted = true,
                        height = 38.dp,
                        fontSize = 13.sp,
                        onClick = {
                            HapticFeedbackHelper.performKeyboardTap(
                                context = context,
                                view = view,
                                config = currentHapticConfig,
                                keyTag = "DIAG_TEST_OUTSIDE",
                                kbPos = currentKbPosTag,
                                testLocation = "OUTSIDE"
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Hijo 1: Contenedor redondeado del teclado principal (transición limpia controlada por ABC/123)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f)
            )
        ) {
            AnimatedContent(
                targetState = keyboardMode,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "keyboard_mode_transition"
            ) { mode ->
                val showDiagTestInside = hapticDiagTestMode == HapticDiagTestMode.TEST_INSIDE
                val showDiagDownVsUp = hapticDiagTestMode == HapticDiagTestMode.DOWN_VS_UP
                val triggerDiagTestInside: () -> Unit = {
                    HapticFeedbackHelper.performKeyboardTap(
                        context = context,
                        view = view,
                        config = currentHapticConfig,
                        keyTag = "DIAG_TEST_INSIDE",
                        kbPos = currentKbPosTag,
                        testLocation = "INSIDE"
                    )
                }
                val triggerDiagTestDown: () -> Unit = {
                    HapticFeedbackHelper.performKeyboardTap(
                        context = context,
                        view = view,
                        config = currentHapticConfig,
                        keyTag = "TEST_DOWN",
                        kbPos = currentKbPosTag,
                        testLocation = "INSIDE",
                        pointerEvent = "DOWN"
                    )
                }
                val cancelDiagTestDown: () -> Unit = {
                    HapticFeedbackHelper.logDiagnosticGestureCanceled(
                        config = currentHapticConfig,
                        keyTag = "TEST_DOWN",
                        pointerEvent = "DOWN",
                        kbPos = currentKbPosTag
                    )
                }
                val triggerDiagTestUp: () -> Unit = {
                    HapticFeedbackHelper.performKeyboardTap(
                        context = context,
                        view = view,
                        config = currentHapticConfig,
                        keyTag = "TEST_UP",
                        kbPos = currentKbPosTag,
                        testLocation = "INSIDE",
                        pointerEvent = "UP"
                    )
                }
                val cancelDiagTestUp: () -> Unit = {
                    HapticFeedbackHelper.logDiagnosticGestureCanceled(
                        config = currentHapticConfig,
                        keyTag = "TEST_UP",
                        pointerEvent = "UP",
                        kbPos = currentKbPosTag
                    )
                }
                when (mode) {
                    KeyboardMode.ALPHANUMERIC -> {
                        SpanishAlphanumericGrid(
                            enabled = isConnected,
                            keyboardSize = keyboardSize,
                            shiftState = shiftState,
                            symbolsMode = symbolsMode,
                            fnState = fnState,
                            fnGeneration = fnGeneration,
                            functionKeysConfig = functionKeysConfig,
                            pendingAccent = pendingAccent,
                            wordSuggestions = wordSuggestions,
                            onSelectSuggestion = { suggestion ->
                                pendingAccent = PendingAccent.NONE
                                triggerReleaseHaptic(keyTag = "SUGGESTION", testLocation = "INSIDE")
                                onSelectSuggestion(suggestion)
                                if (shiftState == ShiftState.ONE_SHOT) {
                                    shiftState = ShiftState.OFF
                                }
                            },
                            onLongPressSuggestion = { suggestion ->
                                HapticFeedbackHelper.performKeyboardConfirmation(
                                    context = context,
                                    view = view,
                                    config = currentHapticConfig,
                                    keyTag = "SUGGESTION_LONG_PRESS",
                                    kbPos = currentKbPosTag,
                                    testLocation = "INSIDE",
                                    pointerEvent = "LONG_PRESS"
                                )
                                onLongPressSuggestion(suggestion)
                            },
                            touchLayoutGeneration = touchLayoutGeneration,
                            onAlphabeticTouchObserved = onAlphabeticTouchObserved,
                            voiceDictationState = voiceDictationState,
                            showTopMicrophoneButton = showTopMicrophoneButton,
                            onMicrophoneClick = {
                                triggerReleaseHaptic(keyTag = "MIC", testLocation = "INSIDE")
                                onMicrophoneClick()
                            },
                            onCancelVoiceDictation = onCancelVoiceDictation,
                            spacebarCaretConfig = spacebarCaretConfig,
                            onSpacebarCaretStep = { moveRight ->
                                lastShiftTapElapsedMs = 0L
                                pendingAccent = PendingAccent.NONE
                                onSpacebarCaretStep(moveRight)
                            },
                            keyBoundsRegistry = keyBoundsRegistry,
                            showDiagTestInside = showDiagTestInside,
                            onDiagTestInside = triggerDiagTestInside,
                            showDiagDownVsUp = showDiagDownVsUp,
                            onDiagTestDown = triggerDiagTestDown,
                            onDiagTestDownCanceled = cancelDiagTestDown,
                            onDiagTestUp = triggerDiagTestUp,
                            onDiagTestUpCanceled = cancelDiagTestUp,
                            backspaceRepeatConfig = backspaceRepeatConfig,
                            onPressHaptic = { keyTag -> triggerPressHaptic(keyTag = keyTag, testLocation = "INSIDE") },
                            onBackspaceRepeatStartHaptic = {
                                // En ON_RELEASE emite un único pulso al iniciar la repetición; en ON_PRESS ya vibró en DOWN
                                triggerReleaseHaptic(keyTag = "BACKSPACE", testLocation = "INSIDE")
                            },
                            onBackspaceRepeatTick = {
                                if (isConnected) {
                                    lastShiftTapElapsedMs = 0L
                                    if (pendingAccent != PendingAccent.NONE) {
                                        pendingAccent = PendingAccent.NONE
                                    } else {
                                        // Reutiliza el despacho normal preservando modificadores activos (p. ej. Ctrl+Backspace)
                                        val mask = currentModifierMask(includeShift = true)
                                        onVirtualKey("BACKSPACE", mask)
                                    }
                                }
                            },
                            onCharTap = { ch, vk -> dispatchCharacter(ch, vk) },
                            onFunctionKeyTap = { fKey -> dispatchFunctionKey(fKey, fromLongPress = false) },
                            onFunctionKeyLongPress = { fKey -> dispatchFunctionKey(fKey, fromLongPress = true) },
                            onToggleShift = { handleShiftTap() },
                            onToggleSymbols = {
                                lastShiftTapElapsedMs = 0L
                                triggerReleaseHaptic(keyTag = "SYMBOLS", testLocation = "INSIDE")
                                symbolsMode = !symbolsMode
                                pendingAccent = PendingAccent.NONE
                                if (symbolsMode) {
                                    fnController.onLifecycleOrSessionReset()
                                    syncFnControllerState()
                                }
                            },
                            onDeadAccentShortPress = {
                                lastShiftTapElapsedMs = 0L
                                triggerReleaseHaptic(keyTag = "ACCENT_ACUTE", testLocation = "INSIDE")
                                if (symbolsMode) symbolsMode = false
                                pendingAccent = if (pendingAccent == PendingAccent.ACUTE) {
                                    PendingAccent.NONE
                                } else {
                                    PendingAccent.ACUTE
                                }
                            },
                            onDeadAccentLongPress = {
                                lastShiftTapElapsedMs = 0L
                                // La pulsación larga de diéresis mantiene siempre su confirmación táctil distintiva
                                HapticFeedbackHelper.performKeyboardConfirmation(context, view, currentHapticConfig, keyTag = "ACCENT_DIAERESIS", kbPos = currentKbPosTag, testLocation = "INSIDE", pointerEvent = "LONG_PRESS")
                                if (symbolsMode) symbolsMode = false
                                pendingAccent = if (pendingAccent == PendingAccent.DIAERESIS) {
                                    PendingAccent.NONE
                                } else {
                                    PendingAccent.DIAERESIS
                                }
                            },
                            onBackspace = {
                                lastShiftTapElapsedMs = 0L
                                if (pendingAccent != PendingAccent.NONE) {
                                    // Cancela el acento pendiente sin enviar Backspace al PC
                                    triggerReleaseHaptic(keyTag = "BACKSPACE", testLocation = "INSIDE")
                                    pendingAccent = PendingAccent.NONE
                                } else {
                                    dispatchVirtualKey("BACKSPACE", testLocation = "INSIDE")
                                }
                            },
                            onSpace = {
                                lastShiftTapElapsedMs = 0L
                                val hasCommandModifier = ctrlArmed || altArmed || winArmed
                                if (pendingAccent != PendingAccent.NONE && !hasCommandModifier) {
                                    // Espacio tras tecla muerta emite el símbolo de acento aislado (´ o ¨)
                                    triggerReleaseHaptic(keyTag = "SPACE", testLocation = "INSIDE")
                                    val symbol = pendingAccent.standaloneSymbol
                                    pendingAccent = PendingAccent.NONE
                                    onTextInput(symbol)
                                } else {
                                    dispatchVirtualKey("SPACE", testLocation = "INSIDE")
                                }
                            },
                            onEnter = { dispatchVirtualKey("ENTER", testLocation = "INSIDE") }
                        )
                    }

                    KeyboardMode.NUMERIC_NAV -> {
                        val deleteAutoRepeatAllowed = currentModifierMask(includeShift = true) == KeyboardModifierMask.NONE
                        val repeatCancelKey = Triple(keyboardMode, specialKeysPosition, isWorkspaceSwapped)
                        NumericNavigationGrid(
                            enabled = isConnected,
                            keyboardSize = keyboardSize,
                            shiftState = shiftState,
                            backspaceRepeatConfig = backspaceRepeatConfig,
                            deleteAutoRepeatAllowed = deleteAutoRepeatAllowed,
                            repeatCancelKey = repeatCancelKey,
                            showDiagTestInside = showDiagTestInside,
                            onDiagTestInside = triggerDiagTestInside,
                            showDiagDownVsUp = showDiagDownVsUp,
                            onDiagTestDown = triggerDiagTestDown,
                            onDiagTestDownCanceled = cancelDiagTestDown,
                            onDiagTestUp = triggerDiagTestUp,
                            onDiagTestUpCanceled = cancelDiagTestUp,
                            onPressHaptic = { keyTag -> triggerPressHaptic(keyTag = keyTag, testLocation = "INSIDE") },
                            onDeleteRepeatStartHaptic = {
                                triggerReleaseHaptic(keyTag = "DELETE", testLocation = "INSIDE")
                            },
                            onDeleteRepeatTick = {
                                if (isConnected && currentModifierMask(includeShift = true) == KeyboardModifierMask.NONE) {
                                    lastShiftTapElapsedMs = 0L
                                    pendingAccent = PendingAccent.NONE
                                    onVirtualKey("DELETE", KeyboardModifierMask.NONE)
                                }
                            },
                            onToggleShift = { handleShiftTap() },
                            onVirtualKey = { keyCode -> dispatchVirtualKey(keyCode, testLocation = "INSIDE") }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecialKeysPositionLayout(
    position: SpecialKeysPosition,
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
    ) { measurables, constraints ->
        require(measurables.size == 2) {
            "SpecialKeysPositionLayout expects exactly 2 children (SpecialKeysGroup, MainKeyboardCard)."
        }

        val spacingPx = spacing.roundToPx()
        val width = constraints.maxWidth
        val childConstraints = constraints.copy(
            minWidth = width,
            maxWidth = width,
            minHeight = 0
        )

        val specialKeysPlaceable = measurables[0].measure(childConstraints)
        val mainCardPlaceable = measurables[1].measure(childConstraints)
        val totalHeight = specialKeysPlaceable.height + mainCardPlaceable.height + spacingPx

        layout(width, totalHeight) {
            if (position == SpecialKeysPosition.TOP) {
                specialKeysPlaceable.placeRelative(0, 0)
                mainCardPlaceable.placeRelative(0, specialKeysPlaceable.height + spacingPx)
            } else {
                mainCardPlaceable.placeRelative(0, 0)
                specialKeysPlaceable.placeRelative(0, mainCardPlaceable.height + spacingPx)
            }
        }
    }
}

@Composable
private fun ModifierControlBar(
    enabled: Boolean,
    keyboardSize: KeyboardSize,
    ctrlArmed: Boolean,
    altArmed: Boolean,
    winArmed: Boolean,
    fnState: FnLayerState,
    fnEnabled: Boolean,
    allowFnLock: Boolean,
    backspaceRepeatConfig: BackspaceRepeatConfig = BackspaceRepeatConfig(),
    deleteAutoRepeatAllowed: Boolean = true,
    repeatCancelKey: Any? = Unit,
    onPressHaptic: (keyTag: String) -> Unit = {},
    onDeleteRepeatStartHaptic: () -> Unit = {},
    onDeleteRepeatTick: () -> Unit = {},
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onTapWin: () -> Unit,
    onEsc: () -> Unit,
    onTab: () -> Unit,
    onDelete: () -> Unit,
    onFnShortPress: () -> Unit,
    onFnLongPress: () -> Unit
) {
    val keyH = keyboardSize.specialKeyHeightDp.dp
    val textSp = (12f + keyboardSize.fontBoostSp * 0.6f).sp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        KeyboardKeyButton(
            label = "Ctrl",
            enabled = enabled,
            highlighted = ctrlArmed,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("CTRL") },
            onClick = onToggleCtrl,
            modifier = Modifier.weight(1f)
        )
        KeyboardKeyButton(
            label = "Alt",
            enabled = enabled,
            highlighted = altArmed,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("ALT") },
            onClick = onToggleAlt,
            modifier = Modifier.weight(1f)
        )
        KeyboardKeyButton(
            label = "Win",
            enabled = enabled,
            highlighted = winArmed,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("WIN") },
            onClick = onTapWin,
            modifier = Modifier.weight(1f)
        )
        KeyboardKeyButton(
            label = "Esc",
            enabled = enabled,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("ESC") },
            onClick = onEsc,
            modifier = Modifier.weight(1f)
        )
        KeyboardKeyButton(
            label = "Tab",
            enabled = enabled,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("TAB") },
            onClick = onTab,
            modifier = Modifier.weight(1f)
        )
        RepeatableActionKeyButton(
            label = stringResource(R.string.key_delete),
            contentDescriptionText = stringResource(R.string.cd_delete_repeat),
            enabled = enabled,
            repeatEnabled = backspaceRepeatConfig.enabled && deleteAutoRepeatAllowed,
            repeatConfig = backspaceRepeatConfig,
            cancelKey = repeatCancelKey,
            height = keyH,
            fontSize = textSp,
            cornerRadius = 10.dp,
            onPressHaptic = { onPressHaptic("DELETE") },
            onRepeatStartHaptic = onDeleteRepeatStartHaptic,
            onShortTap = onDelete,
            onRepeatTick = onDeleteRepeatTick,
            modifier = Modifier.weight(1f)
        )
        FnLayerKeyButton(
            fnState = fnState,
            enabled = fnEnabled,
            allowFnLock = allowFnLock,
            cancelKey = repeatCancelKey,
            height = keyH,
            fontSize = textSp,
            onPressHaptic = { onPressHaptic("FN") },
            onShortPress = onFnShortPress,
            onLongPress = onFnLongPress,
            modifier = Modifier.weight(0.9f)
        )
    }
}

@Composable
private fun SpanishAlphanumericGrid(
    enabled: Boolean,
    keyboardSize: KeyboardSize,
    shiftState: ShiftState,
    symbolsMode: Boolean,
    fnState: FnLayerState,
    fnGeneration: Long,
    functionKeysConfig: FunctionKeysConfig,
    pendingAccent: PendingAccent,
    wordSuggestions: List<WordSuggestion>,
    onSelectSuggestion: (WordSuggestion) -> Unit,
    onLongPressSuggestion: (WordSuggestion) -> Unit,
    touchLayoutGeneration: Long,
    onAlphabeticTouchObserved: (KeyTouchSample) -> Unit,
    voiceDictationState: VoiceDictationUiState = VoiceDictationUiState(),
    showTopMicrophoneButton: Boolean = true,
    onMicrophoneClick: () -> Unit = {},
    onCancelVoiceDictation: () -> Unit = {},
    spacebarCaretConfig: SpacebarCaretConfig = SpacebarCaretConfig(),
    onSpacebarCaretStep: (moveRight: Boolean) -> Unit = {},
    keyBoundsRegistry: KeyboardKeyBoundsRegistry,
    showDiagTestInside: Boolean = false,
    onDiagTestInside: () -> Unit = {},
    showDiagDownVsUp: Boolean = false,
    onDiagTestDown: () -> Unit = {},
    onDiagTestDownCanceled: () -> Unit = {},
    onDiagTestUp: () -> Unit = {},
    onDiagTestUpCanceled: () -> Unit = {},
    backspaceRepeatConfig: BackspaceRepeatConfig = BackspaceRepeatConfig(),
    onPressHaptic: (keyTag: String) -> Unit = {},
    onBackspaceRepeatStartHaptic: () -> Unit = {},
    onBackspaceRepeatTick: () -> Unit = {},
    onCharTap: (char: String, asciiShortcutVk: String?) -> Unit,
    onFunctionKeyTap: (fKeyCode: String) -> Unit,
    onFunctionKeyLongPress: (fKeyCode: String) -> Unit,
    onToggleShift: () -> Unit,
    onToggleSymbols: () -> Unit,
    onDeadAccentShortPress: () -> Unit,
    onDeadAccentLongPress: () -> Unit,
    onBackspace: () -> Unit,
    onSpace: () -> Unit,
    onEnter: () -> Unit
) {
    val mainRowH = keyboardSize.mainKeyHeightDp.dp
    val numFontSp = (15f + keyboardSize.fontBoostSp).sp
    val letterFontSp = (16f + keyboardSize.fontBoostSp).sp
    val actionFontSp = (12f + keyboardSize.fontBoostSp * 0.6f).sp

    val isUppercaseActive = shiftState != ShiftState.OFF
    val numberRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    val qRow = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
    val aRow = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ")
    val zRow = listOf("z", "x", "c", "v", "b", "n", "m")

    val symRow1 = listOf("¡", "¿", "@", "#", "$", "%", "&", "/", "(", ")")
    val symRow2 = listOf("´", "¨", "+", "-", "*", "=", "_", ":", ";", "€")
    val symRow3 = listOf("<", ">", "[", "]", "{", "}", "\\", "|", "\"", "'")
    val symRow4 = listOf("!", "?", "^", "~", "°", "º", "ª")

    // Contenedor dedicado de la cuadrícula de teclas: sin gesto horizontal propio
    // para que la futura Etapa 5 pueda superponer reconocimiento de trayectorias limpiamente.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Control diagnóstico temporal (Etapa C5.2-C7) DENTRO de AnimatedContent.
            // Altura añadida exacta = 38.dp (tecla) + 7.dp (bottom) + 4.dp (spacing) = 49.dp,
            // coincidiendo píxel a píxel con TEST OUTSIDE en X e Y cuando Posición = Arriba.
            if (showDiagTestInside) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 7.dp)
                ) {
                    KeyboardKeyButton(
                        label = "TEST INSIDE",
                        enabled = true,
                        highlighted = true,
                        height = 38.dp,
                        fontSize = 13.sp,
                        onClick = onDiagTestInside,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Controles diagnósticos temporales ACTION_DOWN vs ACTION_UP (Etapa C5.2-C12)
            if (showDiagDownVsUp) {
                DiagDownUpTestRow(
                    onTestDown = onDiagTestDown,
                    onTestDownCanceled = onDiagTestDownCanceled,
                    onTestUp = onDiagTestUp,
                    onTestUpCanceled = onDiagTestUpCanceled
                )
            }

            // Fila 1 integrada con geometría vertical estrictamente fija (Fase D.4.1 Checkpoint A):
            // - La altura total (upperStripH + interBandGap + lowerKeysH) depende únicamente de keyboardSize.
            // - Nunca varía al aparecer/desaparecer sugerencias, activar Fn, entrar a símbolos o desactivar predicciones.
            // - Banda superior (sugerencias / etiquetas F1..F10 / indicador Fn / reservado) y banda inferior
            //   (dígitos 1..0 / F1..F12 / símbolos) tienen zonas táctiles 100% disjuntas sin solapamiento.
            val topRowGeometry = KeyboardTopRowLayoutSpec.geometryFor(keyboardSize)
            val upperStripH = topRowGeometry.upperStripHeightDp.dp
            val interBandGap = topRowGeometry.interBandGapDp.dp
            val lowerKeysH = topRowGeometry.lowerKeysHeightDp.dp
            val fnLayerActive = fnState != FnLayerState.OFF && !symbolsMode
            val upperBandMode = KeyboardTopRowLayoutSpec.resolveUpperBandMode(
                symbolsMode = symbolsMode,
                fnState = fnState,
                suggestions = wordSuggestions,
                showSecondaryFnLabels = functionKeysConfig.showSecondaryLabels
            )
            val visibleSuggestions = KeyboardTopRowLayoutSpec.visibleSuggestions(
                symbolsMode = symbolsMode,
                fnState = fnState,
                suggestions = wordSuggestions
            )
            val suggestionFontSp = (12.5f + keyboardSize.fontBoostSp * 0.45f).sp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(topRowGeometry.totalHeightDp.dp),
                verticalArrangement = Arrangement.spacedBy(interBandGap)
            ) {
                // Banda superior integrada (altura fija constante = upperStripH):
                // [Sugerencia 1] [Sugerencia 2] [Sugerencia 3]  [Micrófono]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(upperStripH),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (voiceDictationState.isInlineBarVisible) {
                            InlineVoiceTranscriptionBar(
                                state = voiceDictationState,
                                height = upperStripH,
                                fontSize = suggestionFontSp,
                                onDismissOrCancel = onCancelVoiceDictation
                            )
                        } else {
                            when (upperBandMode) {
                                TopRowBandMode.SUGGESTIONS -> {
                                    IntegratedWordSuggestionStrip(
                                        suggestions = visibleSuggestions,
                                        enabled = enabled,
                                        height = upperStripH,
                                        fontSize = suggestionFontSp,
                                        onSelect = onSelectSuggestion,
                                        onLongPress = onLongPressSuggestion
                                    )
                                }
                                TopRowBandMode.FUNCTION_LABELS -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .fillMaxHeight(),
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        numberRow.forEach { digit ->
                                            val fnLabel = FunctionKeysController.DIRECT_LONG_PRESS_MAP[digit].orEmpty()
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight(),
                                                contentAlignment = Alignment.BottomCenter
                                            ) {
                                                Text(
                                                    text = fnLabel,
                                                    fontSize = 9.5.sp,
                                                    lineHeight = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                        alpha = if (enabled) 0.72f else 0.35f
                                                    ),
                                                    softWrap = false,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(bottom = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                TopRowBandMode.FN_LAYER -> {
                                    val fnBadgeText = if (fnState == FnLayerState.LOCKED) {
                                        "FN LOCK · F1–F12"
                                    } else {
                                        "FN · F1–F12"
                                    }
                                    Text(
                                        text = fnBadgeText,
                                        fontSize = 10.5.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary.copy(
                                            alpha = if (enabled) 0.92f else 0.45f
                                        ),
                                        softWrap = false,
                                        maxLines = 1
                                    )
                                }
                                TopRowBandMode.SYMBOLS,
                                TopRowBandMode.RESERVED_EMPTY -> {
                                    // Espacio reservado de altura exacta upperStripH para mantener invariante el layout
                                }
                            }
                        }
                    }

                    // Botón compacto de micrófono anclado al borde derecho de la franja de sugerencias (Fase D.4.6.1 B + D.5.3.5)
                    if (showTopMicrophoneButton) {
                        InlineStripMicrophoneButton(
                            phase = voiceDictationState.phase,
                            height = upperStripH,
                            onClick = onMicrophoneClick
                        )
                    }
                }

                // Banda inferior de teclas (altura fija constante = lowerKeysH, hitboxes independientes)
                if (symbolsMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(lowerKeysH),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        symRow1.forEach { ch ->
                            KeyboardKeyButton(
                                label = ch,
                                enabled = enabled,
                                height = lowerKeysH,
                                fontSize = numFontSp,
                                onPressHaptic = { onPressHaptic(charDiagTag(ch)) },
                                onClick = { onCharTap(ch, null) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else if (fnLayerActive) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(lowerKeysH),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        FunctionKeysController.FUNCTION_ROW.forEach { fCode ->
                            val fnFontSp = (
                                (if (fCode.length >= 3) 9.5f else 10.5f) +
                                    keyboardSize.fontBoostSp * 0.45f
                                ).sp
                            DirectFunctionKeyButton(
                                label = fCode,
                                enabled = enabled,
                                lockedAccent = fnState == FnLayerState.LOCKED,
                                cancelKey = fnGeneration,
                                height = lowerKeysH,
                                fontSize = fnFontSp,
                                onPressHaptic = { onPressHaptic(fCode) },
                                onActivate = { onFunctionKeyTap(fCode) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(lowerKeysH),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        numberRow.forEach { digit ->
                            val mappedFn = FunctionKeysController.DIRECT_LONG_PRESS_MAP[digit]
                            NumberWithFunctionLongPressKeyButton(
                                digit = digit,
                                // Etiquetas F1..F10 ahora residen en la banda superior fija sin solapamiento
                                secondaryFnLabel = null,
                                longPressEnabled = functionKeysConfig.longPressEnabled && mappedFn != null,
                                activationDurationMs = functionKeysConfig.activationDurationMs,
                                enabled = enabled,
                                cancelKey = fnGeneration,
                                height = lowerKeysH,
                                fontSize = numFontSp,
                                onPressHaptic = { onPressHaptic(charDiagTag(digit)) },
                                onShortTap = { onCharTap(digit, digit) },
                                onLongPressFunction = {
                                    if (mappedFn != null) {
                                        onFunctionKeyLongPress(mappedFn)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Fila 2: q..p o símbolos 2
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val items = if (symbolsMode) symRow2 else qRow
                items.forEach { ch ->
                    val display = if (!symbolsMode && isUppercaseActive) ch.uppercase(Locale("es", "ES")) else ch
                    KeyboardKeyButton(
                        label = display,
                        enabled = enabled,
                        height = mainRowH,
                        fontSize = letterFontSp,
                        onPressHaptic = { onPressHaptic(charDiagTag(ch)) },
                        onTouchSample = if (!symbolsMode && ch.length == 1) {
                            { xNorm, yNorm, wPx, hPx ->
                                onAlphabeticTouchObserved(
                                    KeyTouchSample(ch[0], xNorm, yNorm, wPx, hPx, touchLayoutGeneration)
                                )
                            }
                        } else null,
                        onClick = {
                            val vk = if (!symbolsMode) ch.uppercase(Locale.ROOT) else null
                            onCharTap(ch, vk)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned { coords ->
                                if (!symbolsMode) {
                                    keyBoundsRegistry.updateKeyBounds(ch, coords.boundsInParent())
                                }
                            }
                    )
                }
            }

            // Fila 3: a..ñ o símbolos 3
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val items = if (symbolsMode) symRow3 else aRow
                items.forEach { ch ->
                    val display = if (!symbolsMode && isUppercaseActive) ch.uppercase(Locale("es", "ES")) else ch
                    KeyboardKeyButton(
                        label = display,
                        enabled = enabled,
                        height = mainRowH,
                        fontSize = letterFontSp,
                        onPressHaptic = { onPressHaptic(charDiagTag(ch)) },
                        onTouchSample = if (!symbolsMode && ch.length == 1) {
                            { xNorm, yNorm, wPx, hPx ->
                                onAlphabeticTouchObserved(
                                    KeyTouchSample(ch[0], xNorm, yNorm, wPx, hPx, touchLayoutGeneration)
                                )
                            }
                        } else null,
                        onClick = {
                            val vk = if (!symbolsMode && ch != "ñ") ch.uppercase(Locale.ROOT) else null
                            onCharTap(ch, vk)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned { coords ->
                                if (!symbolsMode) {
                                    keyBoundsRegistry.updateKeyBounds(ch, coords.boundsInParent())
                                }
                            }
                    )
                }
            }

            // Fila 4: Shift (OFF / ONE_SHOT / LOCKED) + z..m + Backspace
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val isShiftLocked = shiftState == ShiftState.LOCKED
                val shiftLockShort = stringResource(R.string.key_shift_lock_short)
                val shiftDesc = stringResource(
                    when (shiftState) {
                        ShiftState.OFF -> R.string.cd_shift_off
                        ShiftState.ONE_SHOT -> R.string.cd_shift_one_shot
                        ShiftState.LOCKED -> R.string.cd_shift_locked
                    }
                )
                KeyboardKeyButton(
                    label = if (isShiftLocked) "⇪ $shiftLockShort" else "⇧",
                    enabled = enabled,
                    highlighted = shiftState == ShiftState.ONE_SHOT,
                    height = mainRowH,
                    fontSize = if (isShiftLocked) 10.sp else (17f + keyboardSize.fontBoostSp).sp,
                    customContainerColor = if (isShiftLocked) MaterialTheme.colorScheme.primary else null,
                    customContentColor = if (isShiftLocked) MaterialTheme.colorScheme.onPrimary else null,
                    onPressHaptic = { onPressHaptic("SHIFT") },
                    onClick = onToggleShift,
                    modifier = Modifier
                        .weight(1.45f)
                        .semantics { contentDescription = shiftDesc }
                )
                val items = if (symbolsMode) symRow4 else zRow
                items.forEach { ch ->
                    val display = if (!symbolsMode && isUppercaseActive) ch.uppercase(Locale("es", "ES")) else ch
                    KeyboardKeyButton(
                        label = display,
                        enabled = enabled,
                        height = mainRowH,
                        fontSize = letterFontSp,
                        onPressHaptic = { onPressHaptic(charDiagTag(ch)) },
                        onTouchSample = if (!symbolsMode && ch.length == 1) {
                            { xNorm, yNorm, wPx, hPx ->
                                onAlphabeticTouchObserved(
                                    KeyTouchSample(ch[0], xNorm, yNorm, wPx, hPx, touchLayoutGeneration)
                                )
                            }
                        } else null,
                        onClick = {
                            val vk = if (!symbolsMode) ch.uppercase(Locale.ROOT) else null
                            onCharTap(ch, vk)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned { coords ->
                                if (!symbolsMode) {
                                    keyBoundsRegistry.updateKeyBounds(ch, coords.boundsInParent())
                                }
                            }
                    )
                }
                RepeatableBackspaceKeyButton(
                    enabled = enabled,
                    repeatConfig = backspaceRepeatConfig,
                    height = mainRowH,
                    onPressHaptic = { onPressHaptic("BACKSPACE") },
                    onRepeatStartHaptic = onBackspaceRepeatStartHaptic,
                    onShortTap = onBackspace,
                    onRepeatTick = onBackspaceRepeatTick,
                    modifier = Modifier.weight(1.45f)
                )
            }

            // Fila 5: ?123 | ´ (tecla muerta) | , | Espacio | . | Enter
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                KeyboardKeyButton(
                    label = if (symbolsMode) "ABC" else "?123",
                    enabled = true,
                    highlighted = symbolsMode,
                    height = mainRowH,
                    fontSize = actionFontSp,
                    onPressHaptic = { onPressHaptic("SYMBOLS") },
                    onClick = onToggleSymbols,
                    modifier = Modifier.weight(1.35f)
                )
                DeadAccentKeyButton(
                    pendingAccent = pendingAccent,
                    enabled = enabled,
                    height = mainRowH,
                    onPressHaptic = { onPressHaptic("ACCENT_ACUTE") },
                    onShortPress = onDeadAccentShortPress,
                    onLongPress = onDeadAccentLongPress,
                    modifier = Modifier.weight(1.1f)
                )
                KeyboardKeyButton(
                    label = ",",
                    enabled = enabled,
                    height = mainRowH,
                    fontSize = (17f + keyboardSize.fontBoostSp).sp,
                    onPressHaptic = { onPressHaptic("CHAR") },
                    onClick = { onCharTap(",", null) },
                    modifier = Modifier.weight(0.95f)
                )
                SpacebarCaretKeyButton(
                    label = stringResource(R.string.key_space),
                    enabled = enabled,
                    height = mainRowH,
                    fontSize = actionFontSp,
                    caretConfig = spacebarCaretConfig,
                    onPressHaptic = { onPressHaptic("SPACE") },
                    onSpaceTap = onSpace,
                    onCaretStep = onSpacebarCaretStep,
                    modifier = Modifier.weight(3.1f)
                )
                KeyboardKeyButton(
                    label = ".",
                    enabled = enabled,
                    height = mainRowH,
                    fontSize = (17f + keyboardSize.fontBoostSp).sp,
                    onPressHaptic = { onPressHaptic("CHAR") },
                    onClick = { onCharTap(".", null) },
                    modifier = Modifier.weight(0.95f)
                )
                KeyboardKeyButton(
                    label = "↵",
                    enabled = enabled,
                    height = mainRowH,
                    fontSize = (18f + keyboardSize.fontBoostSp).sp,
                    customContainerColor = AndroidRemoteThemeTokens.colors.enterKeyBackground,
                    customContentColor = AndroidRemoteThemeTokens.colors.enterKeyContent,
                    onPressHaptic = { onPressHaptic("ENTER") },
                    onClick = onEnter,
                    modifier = Modifier.weight(1.55f)
                )
            }
        }
    }
}

@Composable
private fun NumericNavigationGrid(
    enabled: Boolean,
    keyboardSize: KeyboardSize,
    shiftState: ShiftState,
    backspaceRepeatConfig: BackspaceRepeatConfig = BackspaceRepeatConfig(),
    deleteAutoRepeatAllowed: Boolean = true,
    repeatCancelKey: Any? = Unit,
    showDiagTestInside: Boolean = false,
    onDiagTestInside: () -> Unit = {},
    showDiagDownVsUp: Boolean = false,
    onDiagTestDown: () -> Unit = {},
    onDiagTestDownCanceled: () -> Unit = {},
    onDiagTestUp: () -> Unit = {},
    onDiagTestUpCanceled: () -> Unit = {},
    onPressHaptic: (keyTag: String) -> Unit = {},
    onDeleteRepeatStartHaptic: () -> Unit = {},
    onDeleteRepeatTick: () -> Unit = {},
    onToggleShift: () -> Unit,
    onVirtualKey: (String) -> Unit
) {
    val rowH = keyboardSize.mainKeyHeightDp.dp
    fun pressFor(code: String): () -> Unit = { onPressHaptic(virtualKeyDiagTag(code)) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (showDiagTestInside) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 7.dp)
            ) {
                KeyboardKeyButton(
                    label = "TEST INSIDE",
                    enabled = true,
                    highlighted = true,
                    height = 38.dp,
                    fontSize = 13.sp,
                    onClick = onDiagTestInside,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (showDiagDownVsUp) {
            DiagDownUpTestRow(
                onTestDown = onDiagTestDown,
                onTestDownCanceled = onDiagTestDownCanceled,
                onTestUp = onDiagTestUp,
                onTestUpCanceled = onDiagTestUpCanceled
            )
        }

        // Fila 1: Imp Pant | Bloq Despl | Pausa | Bloq Num | / | * | -
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            KeyboardKeyButton(stringResource(R.string.key_print_screen), enabled, height = rowH, fontSize = 9.sp, maxLines = 2, onPressHaptic = pressFor("PRINTSCREEN"), onClick = { onVirtualKey("PRINTSCREEN") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton(stringResource(R.string.key_scroll_lock), enabled, height = rowH, fontSize = 9.sp, maxLines = 2, onPressHaptic = pressFor("SCROLLLOCK"), onClick = { onVirtualKey("SCROLLLOCK") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton(stringResource(R.string.key_pause), enabled, height = rowH, fontSize = 10.sp, onPressHaptic = pressFor("PAUSE"), onClick = { onVirtualKey("PAUSE") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton(stringResource(R.string.key_num_lock), enabled, height = rowH, fontSize = 9.sp, maxLines = 2, onPressHaptic = pressFor("NUMLOCK"), onClick = { onVirtualKey("NUMLOCK") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton("/", enabled, height = rowH, fontSize = 15.sp, onPressHaptic = pressFor("NUMPAD_DIV"), onClick = { onVirtualKey("NUMPAD_DIV") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton("*", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD_MUL"), onClick = { onVirtualKey("NUMPAD_MUL") }, modifier = Modifier.weight(1f))
            KeyboardKeyButton("-", enabled, height = rowH, fontSize = 17.sp, onPressHaptic = pressFor("NUMPAD_SUB"), onClick = { onVirtualKey("NUMPAD_SUB") }, modifier = Modifier.weight(1f))
        }

        // Filas 2 y 3 combinadas con tecla '+' alta de 2 filas (fiel a la captura de referencia)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(
                modifier = Modifier.weight(6f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    KeyboardKeyButton(stringResource(R.string.key_insert), enabled, height = rowH, fontSize = 11.sp, onPressHaptic = pressFor("INSERT"), onClick = { onVirtualKey("INSERT") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton(stringResource(R.string.key_home), enabled, height = rowH, fontSize = 10.sp, onPressHaptic = pressFor("HOME"), onClick = { onVirtualKey("HOME") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton(stringResource(R.string.key_page_up), enabled, height = rowH, fontSize = 9.sp, maxLines = 2, onPressHaptic = pressFor("PAGEUP"), onClick = { onVirtualKey("PAGEUP") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("7", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD7"), onClick = { onVirtualKey("NUMPAD7") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("8", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD8"), onClick = { onVirtualKey("NUMPAD8") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("9", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD9"), onClick = { onVirtualKey("NUMPAD9") }, modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RepeatableActionKeyButton(
                        label = stringResource(R.string.key_delete),
                        contentDescriptionText = stringResource(R.string.cd_delete_repeat),
                        enabled = enabled,
                        repeatEnabled = backspaceRepeatConfig.enabled && deleteAutoRepeatAllowed,
                        repeatConfig = backspaceRepeatConfig,
                        cancelKey = repeatCancelKey,
                        height = rowH,
                        fontSize = 10.sp,
                        cornerRadius = 9.dp,
                        onPressHaptic = pressFor("DELETE"),
                        onRepeatStartHaptic = onDeleteRepeatStartHaptic,
                        onShortTap = { onVirtualKey("DELETE") },
                        onRepeatTick = onDeleteRepeatTick,
                        modifier = Modifier.weight(1f)
                    )
                    KeyboardKeyButton(stringResource(R.string.key_end), enabled, height = rowH, fontSize = 11.sp, onPressHaptic = pressFor("END"), onClick = { onVirtualKey("END") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton(stringResource(R.string.key_page_down), enabled, height = rowH, fontSize = 9.sp, maxLines = 2, onPressHaptic = pressFor("PAGEDOWN"), onClick = { onVirtualKey("PAGEDOWN") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("4", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD4"), onClick = { onVirtualKey("NUMPAD4") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("5", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD5"), onClick = { onVirtualKey("NUMPAD5") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("6", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD6"), onClick = { onVirtualKey("NUMPAD6") }, modifier = Modifier.weight(1f))
                }
            }
            KeyboardKeyButton(
                label = "+",
                enabled = enabled,
                height = rowH * 2 + 4.dp,
                fontSize = 18.sp,
                onPressHaptic = pressFor("NUMPAD_ADD"),
                onClick = { onVirtualKey("NUMPAD_ADD") },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }

        // Filas 4 y 5 combinadas con tecla '↵' azul alta de 2 filas y '0' ancho (fiel a la captura)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(
                modifier = Modifier.weight(6f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val isShiftLocked = shiftState == ShiftState.LOCKED
                    KeyboardKeyButton(
                        label = stringResource(if (isShiftLocked) R.string.key_shift_lock_short else R.string.key_shift_numpad),
                        enabled = enabled,
                        highlighted = shiftState == ShiftState.ONE_SHOT,
                        height = rowH,
                        fontSize = 10.sp,
                        customContainerColor = if (isShiftLocked) MaterialTheme.colorScheme.primary else null,
                        customContentColor = if (isShiftLocked) MaterialTheme.colorScheme.onPrimary else null,
                        onPressHaptic = { onPressHaptic("SHIFT") },
                        onClick = onToggleShift,
                        modifier = Modifier.weight(1f)
                    )
                    KeyboardKeyButton("↑", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("UP"), onClick = { onVirtualKey("UP") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton(stringResource(R.string.key_menu), enabled, height = rowH, fontSize = 10.sp, onPressHaptic = pressFor("APPS"), onClick = { onVirtualKey("APPS") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("1", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD1"), onClick = { onVirtualKey("NUMPAD1") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("2", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD2"), onClick = { onVirtualKey("NUMPAD2") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("3", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD3"), onClick = { onVirtualKey("NUMPAD3") }, modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    KeyboardKeyButton("←", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("LEFT"), onClick = { onVirtualKey("LEFT") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("↓", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("DOWN"), onClick = { onVirtualKey("DOWN") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("→", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("RIGHT"), onClick = { onVirtualKey("RIGHT") }, modifier = Modifier.weight(1f))
                    KeyboardKeyButton("0", enabled, height = rowH, fontSize = 16.sp, onPressHaptic = pressFor("NUMPAD0"), onClick = { onVirtualKey("NUMPAD0") }, modifier = Modifier.weight(2f))
                    KeyboardKeyButton(".", enabled, height = rowH, fontSize = 17.sp, onPressHaptic = pressFor("NUMPAD_DEC"), onClick = { onVirtualKey("NUMPAD_DEC") }, modifier = Modifier.weight(1f))
                }
            }
            KeyboardKeyButton(
                label = "↵",
                enabled = enabled,
                height = rowH * 2 + 4.dp,
                fontSize = 19.sp,
                customContainerColor = AndroidRemoteThemeTokens.colors.enterKeyBackground,
                customContentColor = AndroidRemoteThemeTokens.colors.enterKeyContent,
                onPressHaptic = pressFor("NUMPAD_ENTER"),
                onClick = { onVirtualKey("NUMPAD_ENTER") },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun DeadAccentKeyButton(
    pendingAccent: PendingAccent,
    enabled: Boolean,
    height: Dp,
    onPressHaptic: () -> Unit = {},
    onShortPress: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var isPressed by remember { mutableStateOf(false) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnShortPress by rememberUpdatedState(onShortPress)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    val isActive = pendingAccent != PendingAccent.NONE
    val label = when (pendingAccent) {
        PendingAccent.NONE -> "´"
        PendingAccent.ACUTE -> "´"
        PendingAccent.DIAERESIS -> "¨"
    }
    val description = stringResource(
        when (pendingAccent) {
            PendingAccent.NONE -> R.string.cd_dead_accent_none
            PendingAccent.ACUTE -> R.string.cd_dead_accent_acute
            PendingAccent.DIAERESIS -> R.string.cd_dead_accent_diaeresis
        }
    )

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        isActive -> MaterialTheme.colorScheme.primaryContainer
        isPressed -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.78f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        isActive -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        isActive && enabled -> BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
    }

    Surface(
        modifier = modifier
            .height(height)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    isPressed = true
                    currentOnPressHaptic()
                    var longPressTriggered = false
                    val longPressJob: Job = scope.launch {
                        delay(DEAD_ACCENT_LONG_PRESS_MS)
                        longPressTriggered = true
                        currentOnLongPress()
                    }

                    val up = waitForUpOrCancellation()
                    longPressJob.cancel()
                    isPressed = false

                    if (up != null) {
                        down.consume()
                        up.consume()
                        if (!longPressTriggered) {
                            currentOnShortPress()
                        }
                    }
                }
            },
        shape = RoundedCornerShape(9.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                fontSize = if (isActive) 20.sp else 18.sp,
                fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

/**
 * Tecla Backspace accesible con repetición automática al mantener pulsado (Etapa C5.2-C14):
 * - Toque corto válido: envía exactamente un Backspace al soltar (sin duplicados).
 * - Pulsación mantenida (>= initialDelayMs): inicia repetición continua cada repeatIntervalMs
 *   y detiene de inmediato al levantar el dedo, salir del área, tocar con un segundo dedo,
 *   desconectar, pasar a segundo plano o desmontar el composable.
 * - Al soltar tras una repetición, NO envía un Backspace adicional.
 * - Preserva intacto el observador pasivo de SWAP (PointerEventPass.Initial) y la háptica ON_PRESS / ON_RELEASE.
 */
@Composable
private fun RepeatableBackspaceKeyButton(
    enabled: Boolean,
    repeatConfig: BackspaceRepeatConfig,
    height: Dp,
    onPressHaptic: () -> Unit,
    onRepeatStartHaptic: () -> Unit,
    onShortTap: () -> Unit,
    onRepeatTick: () -> Unit,
    modifier: Modifier = Modifier
) {
    RepeatableActionKeyButton(
        label = "⌫",
        contentDescriptionText = stringResource(R.string.cd_backspace_repeat),
        enabled = enabled,
        repeatEnabled = repeatConfig.enabled,
        repeatConfig = repeatConfig,
        cancelKey = Unit,
        height = height,
        fontSize = 16.sp,
        cornerRadius = 9.dp,
        onPressHaptic = onPressHaptic,
        onRepeatStartHaptic = onRepeatStartHaptic,
        onShortTap = onShortTap,
        onRepeatTick = onRepeatTick,
        modifier = modifier
    )
}

/**
 * Tecla repetible compartida para Backspace (Etapa C5.2-C14) y Delete/Supr (Etapa C5.2-C22).
 * - Toque corto: emite exactamente 1 evento al soltar dentro de la tecla.
 * - Pulsación sostenida (cuando repeatEnabled = true): espera initialDelayMs y repite cada repeatIntervalMs
 *   sin emitir ningún evento extra al soltar.
 * - Cancela inmediatamente ante desconexión, deshabilitación, cambio de layout/modo/SWAP, segundo dedo,
 *   salida del dedo fuera del área de la tecla, segundo plano (ON_PAUSE/ON_STOP) o desmontaje.
 */
@Composable
private fun RepeatableActionKeyButton(
    label: String,
    contentDescriptionText: String,
    enabled: Boolean,
    repeatEnabled: Boolean,
    repeatConfig: BackspaceRepeatConfig,
    cancelKey: Any? = Unit,
    height: Dp,
    fontSize: TextUnit,
    cornerRadius: Dp = 9.dp,
    onPressHaptic: () -> Unit,
    onRepeatStartHaptic: () -> Unit,
    onShortTap: () -> Unit,
    onRepeatTick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isPressed by remember { mutableStateOf(false) }
    var activeRepeatJob by remember { mutableStateOf<Job?>(null) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentRepeatEnabled by rememberUpdatedState(repeatEnabled)
    val currentRepeatConfig by rememberUpdatedState(repeatConfig)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnRepeatStartHaptic by rememberUpdatedState(onRepeatStartHaptic)
    val currentOnShortTap by rememberUpdatedState(onShortTap)
    val currentOnRepeatTick by rememberUpdatedState(onRepeatTick)

    fun stopRepeat() {
        activeRepeatJob?.cancel()
        activeRepeatJob = null
    }

    // Detener inmediatamente ante desconexión / estado deshabilitado
    LaunchedEffect(enabled) {
        if (!enabled) {
            stopRepeat()
            isPressed = false
        }
    }

    // Detener inmediatamente si se deshabilita la repetición (p. ej. al armar un modificador en DELETE)
    LaunchedEffect(repeatEnabled) {
        if (!repeatEnabled) {
            stopRepeat()
        }
    }

    // Detener inmediatamente ante cambio de modo, posición de teclas especiales o SWAP
    LaunchedEffect(cancelKey) {
        stopRepeat()
        isPressed = false
    }

    // Detener inmediatamente al desmontar el componente (cambio de pantalla o modo 123)
    DisposableEffect(Unit) {
        onDispose {
            stopRepeat()
            isPressed = false
        }
    }

    // Detener inmediatamente al enviar la app a segundo plano
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                stopRepeat()
                isPressed = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        isPressed -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        isPressed -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        isPressed && enabled -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
    }

    Surface(
        modifier = modifier
            .height(height)
            .semantics { contentDescription = contentDescriptionText }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val trackedPointerId = down.id
                    stopRepeat()
                    isPressed = true
                    // En modo ON_PRESS emite 1 pulso táctil al contacto inicial; en ON_RELEASE es no-op
                    currentOnPressHaptic()

                    var repeatStarted = false
                    val cfg = currentRepeatConfig
                    if (currentRepeatEnabled && cfg.enabled) {
                        val initialDelay = cfg.initialDelayMs.coerceIn(250L, 800L)
                        activeRepeatJob = scope.launch {
                            delay(initialDelay)
                            if (!isActive || !currentEnabled || !currentRepeatEnabled) return@launch
                            repeatStarted = true
                            // En modo ON_RELEASE emite 1 único pulso al comenzar a repetir (nunca continuo)
                            currentOnRepeatStartHaptic()
                            while (isActive && currentEnabled && currentRepeatEnabled) {
                                currentOnRepeatTick()
                                val interval = currentRepeatConfig.repeatIntervalMs.coerceIn(50L, 250L)
                                delay(interval)
                            }
                        }
                    }

                    var releasedInsideBounds = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            // Si un segundo dedo toca la pantalla, cancelar repetición accidental de inmediato
                            if (event.changes.count { it.pressed } > 1) {
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == trackedPointerId } ?: break
                            if (change.isConsumed) {
                                break
                            }
                            val pos = change.position
                            val insideBounds = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!insideBounds) {
                                // El dedo salió del área de la tecla: cancelar gesto y detener repetición
                                break
                            }
                            if (!change.pressed) {
                                change.consume()
                                releasedInsideBounds = true
                                break
                            }
                        }
                    } finally {
                        stopRepeat()
                        isPressed = false
                    }

                    if (releasedInsideBounds && !repeatStarted && currentEnabled) {
                        // Toque corto válido: exactamente 1 evento (sin duplicado tras repetición)
                        currentOnShortTap()
                    }
                }
            },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                fontSize = fontSize,
                fontWeight = if (isPressed) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

/**
 * Tecla FN de 3 estados (OFF / ONE_SHOT / LOCKED) con detección determinística de toque corto y sostenido
 * (umbral independiente: 450 ms) y sin expansión de área táctil superpuesta (Fase D.2.8).
 */
@Composable
private fun FnLayerKeyButton(
    fnState: FnLayerState,
    enabled: Boolean,
    allowFnLock: Boolean,
    cancelKey: Any?,
    height: Dp,
    fontSize: TextUnit,
    onPressHaptic: () -> Unit,
    onShortPress: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentAllowLock by rememberUpdatedState(allowFnLock)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnShortPress by rememberUpdatedState(onShortPress)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var isPressed by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }

    fun cancelHold() {
        holdJob?.cancel()
        holdJob = null
    }

    LaunchedEffect(enabled, cancelKey) {
        cancelHold()
        isPressed = false
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelHold()
            isPressed = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                cancelHold()
                isPressed = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        fnState == FnLayerState.LOCKED -> MaterialTheme.colorScheme.primary
        fnState == FnLayerState.ONE_SHOT || isPressed -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        fnState == FnLayerState.LOCKED -> MaterialTheme.colorScheme.onPrimary
        fnState == FnLayerState.ONE_SHOT || isPressed -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        !enabled -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
        fnState == FnLayerState.LOCKED -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        fnState == FnLayerState.ONE_SHOT || isPressed -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
    }
    val label = if (fnState == FnLayerState.LOCKED) "FN•" else "Fn"
    val fnCd = stringResource(R.string.cd_fn_key)

    Surface(
        modifier = modifier
            .height(height)
            .semantics { contentDescription = fnCd }
            .pointerInput(cancelKey) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val trackedId = down.id
                    cancelHold()
                    isPressed = true
                    currentOnPressHaptic()

                    var longPressFired = false
                    if (currentAllowLock) {
                        holdJob = scope.launch {
                            delay(FunctionKeysController.FN_LOCK_HOLD_THRESHOLD_MS)
                            if (!isActive || !currentEnabled) return@launch
                            longPressFired = true
                            currentOnLongPress()
                        }
                    }

                    var releasedInside = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) break
                            val change = event.changes.firstOrNull { it.id == trackedId } ?: break
                            if (change.isConsumed) break
                            val pos = change.position
                            val inside = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!inside) break
                            if (!change.pressed) {
                                change.consume()
                                releasedInside = true
                                break
                            }
                        }
                    } finally {
                        cancelHold()
                        isPressed = false
                    }

                    if (releasedInside && !longPressFired && currentEnabled) {
                        currentOnShortPress()
                    }
                }
            },
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                fontSize = fontSize,
                fontWeight = if (fnState != FnLayerState.OFF || isPressed) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                softWrap = false,
                maxLines = 1
            )
        }
    }
}

/**
 * Tecla directa de función F1–F12 dentro de la fila dinámica de 12 teclas (Fase D.2.8).
 * Usa región táctil estrictamente acotada a su caja visual (sin expansión superpuesta de 48 dp),
 * activación inmediata al soltar sin retardo de toque sostenido y cancelación ante transición de fila.
 */
@Composable
private fun DirectFunctionKeyButton(
    label: String,
    enabled: Boolean,
    lockedAccent: Boolean,
    cancelKey: Any?,
    height: Dp,
    fontSize: TextUnit,
    onPressHaptic: () -> Unit,
    onActivate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnActivate by rememberUpdatedState(onActivate)
    var isPressed by remember { mutableStateOf(false) }

    LaunchedEffect(enabled, cancelKey) {
        isPressed = false
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        isPressed -> MaterialTheme.colorScheme.primary
        lockedAccent -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        isPressed -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val border = when {
        !enabled -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
        isPressed || lockedAccent -> BorderStroke(1.25.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.9.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    }

    Surface(
        modifier = modifier
            .height(height)
            .semantics { contentDescription = label }
            .pointerInput(cancelKey, label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val trackedId = down.id
                    isPressed = true
                    currentOnPressHaptic()

                    var releasedInside = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) break
                            val change = event.changes.firstOrNull { it.id == trackedId } ?: break
                            if (change.isConsumed) break
                            val pos = change.position
                            val inside = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!inside) break
                            if (!change.pressed) {
                                change.consume()
                                releasedInside = true
                                break
                            }
                        }
                    } finally {
                        isPressed = false
                    }

                    if (releasedInside && currentEnabled) {
                        currentOnActivate()
                    }
                }
            },
        shape = RoundedCornerShape(7.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 0.5.dp)
        ) {
            Text(
                text = label,
                fontSize = fontSize,
                letterSpacing = (-0.3).sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                softWrap = false,
                maxLines = 1
            )
        }
    }
}

/**
 * Tecla numérica 1–0 con acceso directo opcional por toque sostenido a F1–F10 (Fase D.2.8).
 * - Toque corto: emite inmediatamente el dígito al soltar (0 ms de espera artificial).
 * - Toque sostenido (>= activationDurationMs): emite F1–F10 exactamente una vez, suprime el número
 *   y suprime cualquier duplicado al soltar.
 * - Cancelación limpia ante salida de límites, multitáctil, cambio de capa FN, pausa o desconexión.
 */
@Composable
private fun NumberWithFunctionLongPressKeyButton(
    digit: String,
    secondaryFnLabel: String?,
    longPressEnabled: Boolean,
    activationDurationMs: Long,
    enabled: Boolean,
    cancelKey: Any?,
    height: Dp,
    fontSize: TextUnit,
    onPressHaptic: () -> Unit,
    onShortTap: () -> Unit,
    onLongPressFunction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentLongPressEnabled by rememberUpdatedState(longPressEnabled)
    val currentActivationMs by rememberUpdatedState(activationDurationMs)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnShortTap by rememberUpdatedState(onShortTap)
    val currentOnLongPressFunction by rememberUpdatedState(onLongPressFunction)

    var isPressed by remember { mutableStateOf(false) }
    var activatedFnVisual by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }

    fun cancelHold() {
        holdJob?.cancel()
        holdJob = null
    }

    LaunchedEffect(enabled, cancelKey, longPressEnabled) {
        cancelHold()
        isPressed = false
        activatedFnVisual = false
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelHold()
            isPressed = false
            activatedFnVisual = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                cancelHold()
                isPressed = false
                activatedFnVisual = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        activatedFnVisual -> MaterialTheme.colorScheme.primary
        isPressed -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        activatedFnVisual -> MaterialTheme.colorScheme.onPrimary
        isPressed -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        !enabled -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
        activatedFnVisual || isPressed -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
    }

    Surface(
        modifier = modifier
            .height(height)
            .semantics {
                contentDescription = if (secondaryFnLabel != null) "$digit ($secondaryFnLabel)" else digit
            }
            .pointerInput(cancelKey, digit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val trackedId = down.id
                    cancelHold()
                    isPressed = true
                    activatedFnVisual = false
                    currentOnPressHaptic()

                    var longPressTriggered = false
                    if (currentLongPressEnabled) {
                        val threshold = FunctionKeysController.clampActivationDurationMs(currentActivationMs)
                        holdJob = scope.launch {
                            delay(threshold)
                            if (!isActive || !currentEnabled || !currentLongPressEnabled) return@launch
                            longPressTriggered = true
                            activatedFnVisual = true
                            currentOnLongPressFunction()
                        }
                    }

                    var releasedInside = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) break
                            val change = event.changes.firstOrNull { it.id == trackedId } ?: break
                            if (change.isConsumed) break
                            val pos = change.position
                            val inside = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!inside) break
                            if (!change.pressed) {
                                change.consume()
                                releasedInside = true
                                break
                            }
                        }
                    } finally {
                        cancelHold()
                        isPressed = false
                        activatedFnVisual = false
                    }

                    if (releasedInside && !longPressTriggered && currentEnabled) {
                        currentOnShortTap()
                    }
                }
            },
        shape = RoundedCornerShape(9.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 1.dp)
        ) {
            if (secondaryFnLabel != null) {
                Text(
                    text = secondaryFnLabel,
                    fontSize = 8.sp,
                    lineHeight = 9.sp,
                    fontWeight = if (activatedFnVisual) FontWeight.Bold else FontWeight.Medium,
                    color = if (activatedFnVisual) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        contentColor.copy(alpha = 0.65f)
                    },
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 1.dp)
                )
            }
            Text(
                text = digit,
                fontSize = fontSize,
                lineHeight = (fontSize.value + 1f).sp,
                fontWeight = if (isPressed || activatedFnVisual) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                softWrap = false,
                maxLines = 1,
                modifier = Modifier
                    .align(if (secondaryFnLabel != null) Alignment.BottomCenter else Alignment.Center)
                    .padding(bottom = if (secondaryFnLabel != null) 2.dp else 0.dp)
            )
        }
    }
}

@Composable
private fun KeyboardKeyButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    height: Dp = 38.dp,
    fontSize: TextUnit = 15.sp,
    maxLines: Int = 1,
    cornerRadius: Dp = 9.dp,
    customContainerColor: Color? = null,
    customContentColor: Color? = null,
    onPressHaptic: (() -> Unit)? = null,
    onTouchSample: ((xNormalized: Float, yNormalized: Float, widthPx: Float, heightPx: Float) -> Unit)? = null
) {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnTouchSample by rememberUpdatedState(onTouchSample)
    val pressHapticModifier = if (onPressHaptic != null || onTouchSample != null) {
        // Observador pasivo (no consume eventos) en PointerEventPass.Initial:
        // dispara la vibración en ACTION_DOWN y captura coordenadas normalizadas en teclas alfabéticas
        // sin interferir con el observador de SWAP ni con la detección/cancelación de onClick.
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (currentEnabled && event.type == PointerEventType.Press) {
                        val firstDown = event.changes.firstOrNull { it.pressed && !it.previousPressed }
                        if (firstDown != null) {
                            currentOnPressHaptic?.invoke()
                            val sampleCb = currentOnTouchSample
                            if (sampleCb != null && size.width > 0 && size.height > 0) {
                                val xNorm = (firstDown.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val yNorm = (firstDown.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                                sampleCb(xNorm, yNorm, size.width.toFloat(), size.height.toFloat())
                            }
                        }
                    }
                }
            }
        }
    } else {
        Modifier
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        customContainerColor != null -> customContainerColor
        highlighted -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        customContentColor != null -> customContentColor
        highlighted -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        highlighted && enabled -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        customContainerColor != null -> null
        else -> BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f))
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .height(height)
            .then(pressHapticModifier),
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = border
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 2.dp)
        ) {
            Text(
                text = label,
                fontSize = fontSize,
                lineHeight = (fontSize.value + 1.5f).sp,
                fontWeight = if (highlighted || customContainerColor != null) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = maxLines
            )
        }
    }
}

/**
 * Fila diagnóstica temporal (Etapa C5.2-C12) dentro del teclado:
 * - TEST DOWN: dispara exactamente una vibración al primer contacto (ACTION_DOWN).
 * - TEST UP: dispara exactamente una vibración al soltar (ACTION_UP) si el toque es válido.
 * No envía comandos al PC ni altera el observador pasivo de SWAP (PointerEventPass.Initial).
 */
@Composable
private fun DiagDownUpTestRow(
    onTestDown: () -> Unit,
    onTestDownCanceled: () -> Unit,
    onTestUp: () -> Unit,
    onTestUpCanceled: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DiagPointerKeyButton(
            label = "TEST DOWN",
            triggerOnDown = true,
            onTrigger = onTestDown,
            onCanceled = onTestDownCanceled,
            modifier = Modifier.weight(1f)
        )
        DiagPointerKeyButton(
            label = "TEST UP",
            triggerOnDown = false,
            onTrigger = onTestUp,
            onCanceled = onTestUpCanceled,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DiagPointerKeyButton(
    label: String,
    triggerOnDown: Boolean,
    onTrigger: () -> Unit,
    onCanceled: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isPressed by remember { mutableStateOf(false) }
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    val currentOnCanceled by rememberUpdatedState(onCanceled)

    val containerColor = if (isPressed) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (isPressed) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        modifier = modifier
            .height(42.dp)
            .semantics { contentDescription = label }
            .pointerInput(triggerOnDown) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    isPressed = true
                    if (triggerOnDown) {
                        currentOnTrigger()
                    }
                    val up = waitForUpOrCancellation()
                    isPressed = false
                    if (up != null) {
                        down.consume()
                        up.consume()
                        if (!triggerOnDown) {
                            currentOnTrigger()
                        }
                    } else {
                        currentOnCanceled()
                    }
                }
            },
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

/**
 * Franja integrada de sugerencias de palabras/frases dentro de la banda superior fija de la fila numérica
 * (hasta 3 opciones, contraste alto, truncado legible con elipsis, sin desplazamiento horizontal,
 * sin animaciones de altura y con objetivos táctiles independientes de los dígitos 1..0) — Fase D.4.1.
 */
private const val SUGGESTION_LONG_PRESS_MS = 500L

@Composable
private fun IntegratedWordSuggestionStrip(
    suggestions: List<WordSuggestion>,
    enabled: Boolean,
    height: Dp,
    fontSize: TextUnit,
    onSelect: (WordSuggestion) -> Unit,
    onLongPress: (WordSuggestion) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        suggestions.take(KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS).forEachIndexed { index, suggestion ->
            val isPrimary = index == 0
            val scope = rememberCoroutineScope()
            val currentEnabled by rememberUpdatedState(enabled)
            val currentSuggestion by rememberUpdatedState(suggestion)
            val currentOnSelect by rememberUpdatedState(onSelect)
            val currentOnLongPress by rememberUpdatedState(onLongPress)
            var isPressed by remember(suggestion.text, index) { mutableStateOf(false) }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .semantics {
                        contentDescription = suggestion.text
                    }
                    .pointerInput(index) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!currentEnabled) return@awaitEachGesture
                            val pressedSuggestion = currentSuggestion
                            isPressed = true
                            var longPressFired = false
                            var exitedBounds = false
                            val holdJob = scope.launch {
                                delay(SUGGESTION_LONG_PRESS_MS)
                                if (!exitedBounds && currentEnabled) {
                                    longPressFired = true
                                    isPressed = false
                                    currentOnLongPress(pressedSuggestion)
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        break
                                    }
                                    val pos = change.position
                                    if (pos.x < 0f || pos.y < 0f || pos.x > size.width || pos.y > size.height) {
                                        exitedBounds = true
                                        holdJob.cancel()
                                        isPressed = false
                                        break
                                    }
                                    if (longPressFired) {
                                        change.consume()
                                    }
                                }
                            } finally {
                                holdJob.cancel()
                                isPressed = false
                            }
                            if (!longPressFired && !exitedBounds && currentEnabled) {
                                currentOnSelect(pressedSuggestion)
                            }
                        }
                    },
                shape = RoundedCornerShape(7.dp),
                color = when {
                    isPressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                    isPrimary -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (isPrimary) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                border = BorderStroke(
                    width = if (isPrimary || isPressed) 1.25.dp else 0.9.dp,
                    color = if (isPrimary || isPressed) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                    }
                )
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 5.dp)
                ) {
                    Text(
                        text = suggestion.text,
                        fontSize = fontSize,
                        lineHeight = (fontSize.value + 1.5f).sp,
                        fontWeight = if (isPrimary) FontWeight.Bold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        softWrap = false,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Non-blocking inline progressive transcription strip rendered inside the fixed-height
 * suggestion band (Phase D.4.6.1 Checkpoint C).
 * Visually distinguishes unstable partial text (italic) from finalized/status/error text,
 * never resizes the trackpad, and keeps the entire keyboard immediately usable.
 */
@Composable
private fun InlineVoiceTranscriptionBar(
    state: VoiceDictationUiState,
    height: Dp,
    fontSize: TextUnit,
    onDismissOrCancel: () -> Unit
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val isListening = state.phase == VoiceDictationPhase.LISTENING || state.phase == VoiceDictationPhase.STREAMING
    val isError = state.phase == VoiceDictationPhase.ERROR
    val hasPartial = state.partialTranscript.isNotBlank()

    val displayText: String = when {
        isError -> {
            val detail = state.lastErrorDetail?.diagnosticTag
            val base = state.error?.name ?: "ERROR"
            if (detail != null) "⚠ $detail" else "⚠ $base"
        }
        hasPartial -> {
            // Keep the latest spoken tail visible in the bounded inline bar
            val raw = state.partialTranscript
            if (raw.length > 42) "…${raw.takeLast(41)}" else raw
        }
        state.phase == VoiceDictationPhase.PROCESSING -> stringResource(R.string.voice_inline_processing)
        state.phase == VoiceDictationPhase.INSERTING -> stringResource(
            R.string.voice_status_inserting,
            state.transmittedChars,
            state.totalCharsToTransmit
        )
        state.phase == VoiceDictationPhase.STREAMING -> {
            val last = state.lastCommittedText
            if (last.isNotBlank()) "✓ ${if (last.length > 36) "…${last.takeLast(35)}" else last}"
            else stringResource(R.string.voice_inline_streaming)
        }
        state.phase == VoiceDictationPhase.PAUSED -> stringResource(R.string.voice_inline_paused)
        else -> stringResource(R.string.voice_inline_listening)
    }

    val bgColor = when {
        isError -> extColors.statusWarning.copy(alpha = 0.16f)
        isListening -> extColors.statusError.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    }
    val borderColor = when {
        isError -> extColors.statusWarning.copy(alpha = 0.70f)
        isListening -> extColors.statusError.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    }
    val textColor = when {
        isError -> extColors.statusWarning
        hasPartial -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.onSurface
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = displayText,
                fontSize = (fontSize.value - 0.5f).coerceAtLeast(10.5f).sp,
                lineHeight = (fontSize.value + 1f).sp,
                fontStyle = if (hasPartial) FontStyle.Italic else FontStyle.Normal,
                fontWeight = if (isError || !hasPartial) FontWeight.Medium else FontWeight.Normal,
                color = textColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = onDismissOrCancel,
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                modifier = Modifier
                    .width(26.dp)
                    .height((height - 4.dp).coerceAtLeast(18.dp))
                    .semantics { contentDescription = "Cancel dictation" }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "✕",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Compact, accessible microphone toggle anchored to the right edge of the fixed-height
 * keyboard suggestion strip (Phase D.4.6.1 Checkpoint B).
 * Never alters keyboard height or trackpad dimensions.
 */
@Composable
private fun InlineStripMicrophoneButton(
    phase: VoiceDictationPhase,
    height: Dp,
    onClick: () -> Unit
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val accent = MaterialTheme.colorScheme.primary
    val isListening = phase == VoiceDictationPhase.LISTENING || phase == VoiceDictationPhase.STREAMING
    val isBusy = phase == VoiceDictationPhase.PROCESSING || phase == VoiceDictationPhase.INSERTING
    val isPausedOrReview = phase == VoiceDictationPhase.PAUSED || phase == VoiceDictationPhase.REVIEW || phase == VoiceDictationPhase.NEEDS_NETWORK_CONSENT
    val isError = phase == VoiceDictationPhase.ERROR

    val description = when {
        isListening -> stringResource(R.string.cd_toolbar_voice_listening)
        isBusy -> stringResource(R.string.cd_toolbar_voice_processing)
        isPausedOrReview -> stringResource(R.string.cd_toolbar_voice_review)
        isError -> stringResource(R.string.cd_toolbar_voice_error)
        else -> stringResource(R.string.cd_toolbar_voice_idle)
    }

    val containerColor = when {
        isListening -> extColors.statusError.copy(alpha = 0.24f)
        isBusy || isPausedOrReview -> accent.copy(alpha = 0.20f)
        isError -> extColors.statusWarning.copy(alpha = 0.20f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    }

    val borderColor = when {
        isListening -> extColors.statusError
        isBusy || isPausedOrReview -> accent
        isError -> extColors.statusWarning
        else -> accent.copy(alpha = 0.45f)
    }

    val iconColor = when {
        isListening -> extColors.statusError
        isBusy || isPausedOrReview -> accent
        isError -> extColors.statusWarning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(44.dp)
            .height(height)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        border = BorderStroke(
            width = if (isListening) 1.5.dp else 1.dp,
            color = borderColor
        )
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(16.dp)) {
                val w = size.width
                val h = size.height
                val strokeW = 1.6.dp.toPx()

                val capsuleW = w * 0.36f
                val capsuleH = h * 0.46f
                val capsuleLeft = (w - capsuleW) / 2f
                val capsuleTop = h * 0.08f
                if (isListening) {
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(capsuleLeft, capsuleTop),
                        size = Size(capsuleW, capsuleH),
                        cornerRadius = CornerRadius(capsuleW / 2f, capsuleW / 2f)
                    )
                } else {
                    drawRoundRect(
                        color = iconColor,
                        topLeft = Offset(capsuleLeft, capsuleTop),
                        size = Size(capsuleW, capsuleH),
                        cornerRadius = CornerRadius(capsuleW / 2f, capsuleW / 2f),
                        style = Stroke(width = strokeW)
                    )
                }

                val cradleW = w * 0.64f
                val cradleH = h * 0.42f
                val cradleLeft = (w - cradleW) / 2f
                val cradleTop = h * 0.28f
                drawArc(
                    color = iconColor,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(cradleLeft, cradleTop),
                    size = Size(cradleW, cradleH),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )

                val stemTop = cradleTop + cradleH
                val baseY = h * 0.90f
                drawLine(
                    color = iconColor,
                    start = Offset(w / 2f, stemTop),
                    end = Offset(w / 2f, baseY),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = iconColor,
                    start = Offset(w * 0.30f, baseY),
                    end = Offset(w * 0.70f, baseY),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

/**
 * Gboard-style Spacebar supporting both normal single-tap Space and horizontal drag text-caret
 * navigation via atomic LEFT/RIGHT virtual keys (Phase D.4.6.2 Checkpoint D).
 * Preserves exact Spacebar geometry, height, weight, and visual styling.
 */
@Composable
private fun SpacebarCaretKeyButton(
    label: String,
    enabled: Boolean,
    height: Dp,
    fontSize: TextUnit,
    caretConfig: SpacebarCaretConfig,
    onPressHaptic: () -> Unit,
    onSpaceTap: () -> Unit,
    onCaretStep: (moveRight: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val scope = rememberCoroutineScope()
    val controller = remember { SpacebarCaretGestureController() }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentConfig by rememberUpdatedState(caretConfig)
    val currentOnPressHaptic by rememberUpdatedState(onPressHaptic)
    val currentOnSpaceTap by rememberUpdatedState(onSpaceTap)
    val currentOnCaretStep by rememberUpdatedState(onCaretStep)

    var isPressed by remember { mutableStateOf(false) }
    var isNavigating by remember { mutableStateOf(false) }
    var edgeDirection by remember { mutableStateOf(0) }
    var edgeTickerJob by remember { mutableStateOf<Job?>(null) }

    fun stopEdgeTicker() {
        edgeTickerJob?.cancel()
        edgeTickerJob = null
        edgeDirection = 0
    }

    // Stop immediately on disconnect or when disabled
    LaunchedEffect(enabled, caretConfig.enabled) {
        if (!enabled || !caretConfig.enabled) {
            stopEdgeTicker()
            controller.onTouchEnd(wasCancelled = true)
            isPressed = false
            isNavigating = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            stopEdgeTicker()
            controller.onTouchEnd(wasCancelled = true)
        }
    }

    fun startEdgeTickerIfNeeded(activeGeneration: Long) {
        if (edgeTickerJob?.isActive == true) return
        edgeTickerJob = scope.launch {
            var lastTickMs = SystemClock.elapsedRealtime()
            while (
                isActive &&
                currentEnabled &&
                controller.navigating &&
                controller.gestureGeneration == activeGeneration &&
                controller.activeEdgeDirection != 0
            ) {
                delay(SpacebarCaretGestureController.EDGE_TICK_INTERVAL_MS)
                if (
                    !currentEnabled ||
                    !controller.navigating ||
                    controller.gestureGeneration != activeGeneration ||
                    controller.activeEdgeDirection == 0
                ) {
                    break
                }
                val nowMs = SystemClock.elapsedRealtime()
                val dtMs = (nowMs - lastTickMs).coerceAtLeast(1L)
                lastTickMs = nowMs
                val steps = controller.onEdgeHoldTick(
                    elapsedMs = dtMs,
                    config = currentConfig,
                    expectedGeneration = activeGeneration
                )
                edgeDirection = controller.activeEdgeDirection
                if (steps != 0 && controller.gestureGeneration == activeGeneration) {
                    val moveRight = steps > 0
                    repeat(kotlin.math.abs(steps)) {
                        currentOnCaretStep(moveRight)
                    }
                }
            }
            edgeDirection = 0
            edgeTickerJob = null
        }
    }

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        isNavigating -> MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
        isPressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
        isNavigating -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    }

    Surface(
        modifier = modifier
            .height(height)
            .semantics { contentDescription = label }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture
                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    isPressed = true
                    isNavigating = false
                    edgeDirection = 0
                    controller.onTouchDown((down.position.x / widthPx).coerceIn(0f, 1f))
                    val activeGen = controller.gestureGeneration
                    currentOnPressHaptic()

                    var wasCancelled = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed || !currentEnabled) {
                                if (change != null && change.isConsumed) {
                                    wasCancelled = true
                                }
                                break
                            }
                            val xNorm = (change.position.x / widthPx).coerceIn(0f, 1f)
                            val dxPx = change.position.x - change.previousPosition.x
                            val stepRes = controller.onHorizontalDrag(
                                deltaDp = dxPx / density,
                                config = currentConfig,
                                xNormalized = xNorm
                            )
                            if (stepRes.isNavigating) {
                                isNavigating = true
                                val currentEdge = controller.activeEdgeDirection
                                edgeDirection = currentEdge
                                change.consume()
                                // Detención síncrona inmediata al salir de un borde hacia el centro
                                if (currentEdge != 0) {
                                    startEdgeTickerIfNeeded(activeGen)
                                } else {
                                    stopEdgeTicker()
                                }
                                val count = kotlin.math.abs(stepRes.steps)
                                val moveRight = stepRes.steps > 0
                                repeat(count) {
                                    currentOnCaretStep(moveRight)
                                }
                            }
                        }
                    } finally {
                        stopEdgeTicker()
                        val shouldEmitSpace = controller.onTouchEnd(wasCancelled)
                        isPressed = false
                        isNavigating = false
                        if (shouldEmitSpace && currentEnabled) {
                            currentOnSpaceTap()
                        }
                    }
                }
            },
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        border = BorderStroke(if (isNavigating) 1.5.dp else 1.dp, borderColor)
    ) {
        Box(contentAlignment = Alignment.Center) {
            val displayLabel = when {
                !isNavigating -> label
                edgeDirection < 0 -> "◄◄  $label"
                edgeDirection > 0 -> "$label  ►►"
                else -> "◄  $label  ►"
            }
            Text(
                text = displayLabel,
                fontSize = fontSize,
                fontWeight = if (isNavigating) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
