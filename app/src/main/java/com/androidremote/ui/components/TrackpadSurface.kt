package com.androidremote.ui.components

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.data.transport.RemoteInputStatus
import com.androidremote.domain.input.LeftHandedModePolicy
import com.androidremote.domain.input.ScrollStripSide
import com.androidremote.domain.input.TrackpadTapGestureController
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.MouseHoldState
import com.androidremote.domain.model.NavigationButtonsPosition
import com.androidremote.domain.model.PersistentDragActivationMode
import com.androidremote.domain.model.PointerMovementConfig
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Superficie táctil principal del Trackpad diseñada para uso con una sola mano.
 * - Detecta desplazamientos relativos (X, Y) de un dedo y evita emitir eventos cuando el dedo está quieto.
 * - Cuando algún botón del mouse está bloqueado, un toque rápido en el área principal del trackpad
 *   (excluyendo la franja derecha de scroll) libera el botón bloqueado sin mover el cursor ni hacer clic.
 * - Levantar y reposicionar el dedo durante un arrastre activo no libera el botón accidentalmente.
 */
@Composable
fun TrackpadSurface(
    connectionState: ConnectionState,
    onTouchStart: () -> Unit,
    onFingerMove: (rawDx: Float, rawDy: Float) -> Unit,
    onTouchEnd: () -> Unit,
    modifier: Modifier = Modifier,
    mouseHoldState: MouseHoldState = MouseHoldState(),
    remoteInputStatus: RemoteInputStatus = RemoteInputStatus.NORMAL,
    activeChannel: ConnectionChannel = ConnectionChannel.WIFI,
    hapticConfig: HapticFeedbackConfig = HapticFeedbackConfig(),
    tapToClickEnabled: Boolean = true,
    trackpadTapReleasesButtonsEnabled: Boolean = true,
    dragActivationMode: PersistentDragActivationMode = PointerMovementConfig.DEFAULT_DRAG_ACTIVATION_MODE,
    doubleTapProtectionIntervalMs: Long = PointerMovementConfig.DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS,
    singleTouchHoldActivationMs: Long = PointerMovementConfig.DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS,
    onNormalSingleTap: () -> Unit = {},
    onPersistentDragLock: () -> Unit = {},
    onReleaseLockedButtonTap: () -> Unit = {},
    onScrollStart: () -> Unit = {},
    onVerticalScroll: (rawDy: Float) -> Unit = {},
    onScrollStep: (scrollUp: Boolean) -> Unit = {},
    onScrollEnd: () -> Unit = {},
    scrollArrowCancelKey: Any? = Unit,
    navigationButtonsPosition: NavigationButtonsPosition = NavigationButtonsPosition.DEFAULT,
    leftHandedMode: Boolean = false,
    onScrollArrowRepeatStart: () -> Unit = {},
    onScrollArrowRepeatTick: (scrollUp: Boolean) -> Unit = {},
    onScrollArrowRepeatEnd: () -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onNavigateForward: () -> Unit = {},
    onActiveTouchChanged: (Boolean) -> Unit = {}
) {
    val isConnected = connectionState is ConnectionState.Connected
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var activeTouchPoint by remember { mutableStateOf<Offset?>(null) }
    var isTouchingScrollStrip by remember { mutableStateOf(false) }
    var isTouchingNavButton by remember { mutableStateOf(false) }
    var activeScrollArrowDirection by remember { mutableStateOf<ScrollArrowDirection?>(null) }
    var lastDragStrokeEndMs by remember { mutableLongStateOf(0L) }
    val tapController = remember { TrackpadTapGestureController() }
    var pendingSingleTapClickJob by remember { mutableStateOf<Job?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun cancelPendingNormalTap() {
        pendingSingleTapClickJob?.cancel()
        pendingSingleTapClickJob = null
        tapController.invalidatePending()
    }

    val effectiveScrollCancelKey = Triple(scrollArrowCancelKey, navigationButtonsPosition, leftHandedMode)

    LaunchedEffect(navigationButtonsPosition, leftHandedMode) {
        isTouchingScrollStrip = false
        isTouchingNavButton = false
        activeScrollArrowDirection = null
    }

    LaunchedEffect(dragActivationMode, tapToClickEnabled, isConnected, scrollArrowCancelKey) {
        cancelPendingNormalTap()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                cancelPendingNormalTap()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            cancelPendingNormalTap()
        }
    }

    val currentOnActiveTouchChanged by rememberUpdatedState(onActiveTouchChanged)
    val isAnySurfaceTouchActive = activeTouchPoint != null ||
        isTouchingScrollStrip ||
        isTouchingNavButton ||
        activeScrollArrowDirection != null

    LaunchedEffect(isAnySurfaceTouchActive) {
        currentOnActiveTouchChanged(isAnySurfaceTouchActive)
    }
    DisposableEffect(Unit) {
        onDispose {
            currentOnActiveTouchChanged(false)
        }
    }

    val isAnyButtonHeld = mouseHoldState.isLeftButtonLocked ||
        mouseHoldState.isMiddleButtonHeld ||
        mouseHoldState.isRightButtonLocked

    val currentIsConnected by rememberUpdatedState(isConnected)
    val currentIsAnyButtonHeld by rememberUpdatedState(isAnyButtonHeld)
    val currentIsMiddleButtonHeld by rememberUpdatedState(mouseHoldState.isMiddleButtonHeld)
    val currentTapToClickEnabled by rememberUpdatedState(tapToClickEnabled)
    val currentTrackpadTapReleasesButtonsEnabled by rememberUpdatedState(trackpadTapReleasesButtonsEnabled)
    val currentDragActivationMode by rememberUpdatedState(dragActivationMode)
    val currentDoubleTapProtectionIntervalMs by rememberUpdatedState(doubleTapProtectionIntervalMs)
    val currentSingleTouchHoldActivationMs by rememberUpdatedState(singleTouchHoldActivationMs)
    val currentOnTouchStart by rememberUpdatedState(onTouchStart)
    val currentOnFingerMove by rememberUpdatedState(onFingerMove)
    val currentOnTouchEnd by rememberUpdatedState(onTouchEnd)
    val currentOnNormalSingleTap by rememberUpdatedState(onNormalSingleTap)
    val currentOnPersistentDragLock by rememberUpdatedState(onPersistentDragLock)
    val currentOnReleaseLockedButtonTap by rememberUpdatedState(onReleaseLockedButtonTap)

    val extColors = AndroidRemoteThemeTokens.colors
    val borderColor = when {
        isAnyButtonHeld -> extColors.trackpadLockedBorder
        isConnected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }

    val scrollStripSide = LeftHandedModePolicy.resolveScrollStripSide(leftHandedMode)

    // Columna lateral de scroll vertical y navegación (42.dp fijos, sin reducir el ancho del trackpad):
    // - Modo normal (diestro): borde DERECHO.
    // - Modo zurdo (D.5.5.0): borde IZQUIERDO (mismo ancho, sensibilidad y dirección de scroll).
    val renderNavigationButtons: @Composable () -> Unit = {
        TrackpadNavigationButton(
            isBack = true,
            enabled = isConnected,
            hapticConfig = hapticConfig,
            cancelKey = effectiveScrollCancelKey,
            onClick = onNavigateBack,
            onTouchActiveChanged = { isTouchingNavButton = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        )
        TrackpadNavigationButton(
            isBack = false,
            enabled = isConnected,
            hapticConfig = hapticConfig,
            cancelKey = effectiveScrollCancelKey,
            onClick = onNavigateForward,
            onTouchActiveChanged = { isTouchingNavButton = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        )
    }

    val renderScrollAndNavColumn: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .width(42.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (navigationButtonsPosition == NavigationButtonsPosition.TOP) {
                renderNavigationButtons()
            }
            ScrollArrowRepeatButton(
                direction = ScrollArrowDirection.UP,
                enabled = isConnected,
                otherArrowActive = activeScrollArrowDirection == ScrollArrowDirection.DOWN,
                hapticConfig = hapticConfig,
                cancelKey = effectiveScrollCancelKey,
                onShortTap = { onScrollStep(true) },
                onRepeatStart = onScrollArrowRepeatStart,
                onRepeatTick = { onScrollArrowRepeatTick(true) },
                onRepeatEnd = onScrollArrowRepeatEnd,
                onPressOwnershipChanged = { active ->
                    if (active) {
                        if (activeScrollArrowDirection == null) {
                            activeScrollArrowDirection = ScrollArrowDirection.UP
                        }
                    } else if (activeScrollArrowDirection == ScrollArrowDirection.UP) {
                        activeScrollArrowDirection = null
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
            VerticalScrollStrip(
                isConnected = isConnected,
                cancelKey = effectiveScrollCancelKey,
                onScrollStart = onScrollStart,
                onVerticalScroll = onVerticalScroll,
                onScrollEnd = onScrollEnd,
                onStripTouchChanged = { isTouchingScrollStrip = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
            ScrollArrowRepeatButton(
                direction = ScrollArrowDirection.DOWN,
                enabled = isConnected,
                otherArrowActive = activeScrollArrowDirection == ScrollArrowDirection.UP,
                hapticConfig = hapticConfig,
                cancelKey = effectiveScrollCancelKey,
                onShortTap = { onScrollStep(false) },
                onRepeatStart = onScrollArrowRepeatStart,
                onRepeatTick = { onScrollArrowRepeatTick(false) },
                onRepeatEnd = onScrollArrowRepeatEnd,
                onPressOwnershipChanged = { active ->
                    if (active) {
                        if (activeScrollArrowDirection == null) {
                            activeScrollArrowDirection = ScrollArrowDirection.DOWN
                        }
                    } else if (activeScrollArrowDirection == ScrollArrowDirection.DOWN) {
                        activeScrollArrowDirection = null
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
            )
            if (navigationButtonsPosition == NavigationButtonsPosition.BOTTOM) {
                renderNavigationButtons()
            }
        }
    }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (scrollStripSide == ScrollStripSide.LEFT) {
            renderScrollAndNavColumn()
        }
        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            shape = RoundedCornerShape(22.dp),
            color = if (isAnyButtonHeld) extColors.trackpadLockedBackground else extColors.trackpadBackground,
            border = BorderStroke(if (isAnyButtonHeld) 4.dp else 2.dp, borderColor)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        val releaseTapSlopPx = 7.dp.toPx()
                        val normalTapSlopPx = 8.dp.toPx()
                        val doubleTapMaxDistancePx = 48.dp.toPx()

                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val trackedId = down.id
                            val downPosition = down.position
                            var lastPosition = downPosition
                            val downTimeMs = SystemClock.elapsedRealtime()

                            // El área principal del trackpad está completamente separada de la franja derecha de scroll
                            val buttonHeldAtTouchStart = currentIsAnyButtonHeld
                            val middleHeldAtTouchStart = currentIsMiddleButtonHeld
                            val canDetectNormalTap = !buttonHeldAtTouchStart &&
                                currentTapToClickEnabled

                        val modeAtTouchStart = currentDragActivationMode
                        val doubleTapIntervalAtTouchStart = currentDoubleTapProtectionIntervalMs
                        val singleHoldMsAtTouchStart = currentSingleTouchHoldActivationMs

                        val (isSecondTouchForDragPending, downPlan) = tapController.onNormalTouchDown(
                            downTimeMs = downTimeMs,
                            downX = downPosition.x,
                            downY = downPosition.y,
                            canDetectNormalTap = canDetectNormalTap,
                            mode = modeAtTouchStart,
                            doubleTapProtectionIntervalMs = doubleTapIntervalAtTouchStart,
                            singleTouchHoldActivationMs = singleHoldMsAtTouchStart,
                            doubleTapMaxDistancePx = doubleTapMaxDistancePx
                        )

                        var hasMovedBeyondReleaseSlop = false
                        var hasMovedBeyondNormalTapSlop = false
                        var hadMultiplePointers = false
                        var dragLockedDuringThisGesture = false

                        fun launchHoldLockTimer(expectedGen: Long, delayMs: Long): Job =
                            scope.launch {
                                delay(delayMs)
                                if (currentIsConnected &&
                                    !hadMultiplePointers &&
                                    !hasMovedBeyondNormalTapSlop &&
                                    !dragLockedDuringThisGesture &&
                                    tapController.isGenerationActive(expectedGen)
                                ) {
                                    dragLockedDuringThisGesture = true
                                    tapController.onDragLockedActivated()
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnPersistentDragLock()
                                }
                            }

                        var dragHoldTimerJob: Job? = when (downPlan) {
                            is TrackpadTapGestureController.DownPlan.StartDoubleTapPending -> {
                                pendingSingleTapClickJob?.cancel()
                                pendingSingleTapClickJob = null
                                launchHoldLockTimer(downPlan.generation, downPlan.holdActivationDelayMs)
                            }
                            is TrackpadTapGestureController.DownPlan.StartSingleTouchHold -> {
                                pendingSingleTapClickJob?.cancel()
                                pendingSingleTapClickJob = null
                                launchHoldLockTimer(downPlan.generation, downPlan.holdActivationDelayMs)
                            }
                            is TrackpadTapGestureController.DownPlan.FlushPendingSingleClick -> {
                                pendingSingleTapClickJob?.cancel()
                                pendingSingleTapClickJob = null
                                if (currentIsConnected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnNormalSingleTap()
                                }
                                downPlan.nextHoldPlan?.let { launchHoldLockTimer(it.generation, it.holdActivationDelayMs) }
                            }
                            TrackpadTapGestureController.DownPlan.None -> null
                        }

                        activeTouchPoint = lastPosition
                        currentOnTouchStart()

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) {
                                    hadMultiplePointers = true
                                    dragHoldTimerJob?.cancel()
                                    dragHoldTimerJob = null
                                }
                                val pointerChange = event.changes.firstOrNull { it.id == trackedId }
                                    ?: event.changes.firstOrNull { it.pressed }

                                if (pointerChange == null || !pointerChange.pressed) {
                                    break
                                }

                                val currentPosition = pointerChange.position
                                val rawDx = currentPosition.x - lastPosition.x
                                val rawDy = currentPosition.y - lastPosition.y
                                lastPosition = currentPosition
                                activeTouchPoint = currentPosition

                                if (rawDx != 0f || rawDy != 0f) {
                                    pointerChange.consume()

                                    if (buttonHeldAtTouchStart && !hasMovedBeyondReleaseSlop) {
                                        val totalDistance = hypot(
                                            currentPosition.x - downPosition.x,
                                            currentPosition.y - downPosition.y
                                        )
                                        val elapsedMs = SystemClock.elapsedRealtime() - downTimeMs
                                        if (totalDistance > releaseTapSlopPx || elapsedMs > MAX_RELEASE_TAP_MS) {
                                            hasMovedBeyondReleaseSlop = true
                                        }
                                    } else if (canDetectNormalTap && !hasMovedBeyondNormalTapSlop) {
                                        val totalDistance = hypot(
                                            currentPosition.x - downPosition.x,
                                            currentPosition.y - downPosition.y
                                        )
                                        val elapsedMs = SystemClock.elapsedRealtime() - downTimeMs
                                        val exceededSlop = totalDistance > normalTapSlopPx
                                        val exceededLegacyTapTime = modeAtTouchStart == PersistentDragActivationMode.DOUBLE_TAP_HOLD &&
                                            elapsedMs > MAX_NORMAL_TAP_MS
                                        if (exceededSlop || exceededLegacyTapTime) {
                                            hasMovedBeyondNormalTapSlop = true
                                            // En Modo B (Toque sostenido): mover más allá del umbral cancela inmediatamente
                                            // la activación de arrastre y entra en movimiento normal del cursor sin retardo.
                                            if (modeAtTouchStart == PersistentDragActivationMode.SINGLE_TOUCH_HOLD) {
                                                dragHoldTimerJob?.cancel()
                                                dragHoldTimerJob = null
                                            } else if (isSecondTouchForDragPending && !dragLockedDuringThisGesture && !hadMultiplePointers) {
                                                // En Modo A (Doble toque sostenido): deslizar en el 2.º toque activa DRAG_LOCKED.
                                                dragHoldTimerJob?.cancel()
                                                dragHoldTimerJob = null
                                                dragLockedDuringThisGesture = true
                                                tapController.onDragLockedActivated()
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                currentOnPersistentDragLock()
                                            }
                                        }
                                    }

                                    // Mientras es candidato a toque rápido (liberación o tap-to-click), no mueve el cursor.
                                    // Una vez activado DRAG_LOCKED, todo movimiento arrastra el elemento seleccionado.
                                    val shouldSendPointerMove = when {
                                        dragLockedDuringThisGesture -> true
                                        buttonHeldAtTouchStart -> hasMovedBeyondReleaseSlop
                                        else -> !canDetectNormalTap || hasMovedBeyondNormalTapSlop
                                    }
                                    if (shouldSendPointerMove) {
                                        currentOnFingerMove(rawDx, rawDy)
                                    }
                                }
                            }
                        } finally {
                            dragHoldTimerJob?.cancel()
                            activeTouchPoint = null
                            val upTimeMs = SystemClock.elapsedRealtime()
                            val touchDurationMs = upTimeMs - downTimeMs

                            if (dragLockedDuringThisGesture) {
                                // Se activó DRAG_LOCKED en este gesto: al levantar el dedo NO se envía BTN|L|U.
                                // Guardamos lastDragStrokeEndMs para proteger el reposicionamiento del dedo.
                                lastDragStrokeEndMs = upTimeMs
                                tapController.onDragLockedActivated()
                                currentOnTouchEnd()
                            } else if (buttonHeldAtTouchStart) {
                                if (hasMovedBeyondReleaseSlop) {
                                    // Fin de un trazo de arrastre activo: guardar marca de tiempo para
                                    // proteger el reposicionamiento inmediato del dedo y NO soltar el botón.
                                    lastDragStrokeEndMs = upTimeMs
                                    currentOnTouchEnd()
                                } else if (currentTrackpadTapReleasesButtonsEnabled) {
                                    val timeSinceLastDragMs = downTimeMs - lastDragStrokeEndMs
                                    val isIntentionalQuickReleaseTap = if (middleHeldAtTouchStart) {
                                        // Para MIDDLE (MMB): un único toque rápido válido sin movimiento libera
                                        // inmediatamente sin descartar toques breves (< 35 ms) ni requerir dos toques.
                                        !hadMultiplePointers &&
                                            touchDurationMs <= MAX_RELEASE_TAP_MS &&
                                            timeSinceLastDragMs >= REPOSITION_GUARD_AFTER_DRAG_MS
                                    } else {
                                        // Para LEFT y RIGHT: se preservan intactos los umbrales existentes.
                                        touchDurationMs in MIN_RELEASE_TAP_MS..MAX_RELEASE_TAP_MS &&
                                            timeSinceLastDragMs >= REPOSITION_GUARD_AFTER_DRAG_MS
                                    }

                                    if (isIntentionalQuickReleaseTap) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnReleaseLockedButtonTap()
                                    }
                                }
                            } else {
                                val upAction = tapController.onNormalTouchUp(
                                    upTimeMs = upTimeMs,
                                    downX = downPosition.x,
                                    downY = downPosition.y,
                                    touchDurationMs = touchDurationMs,
                                    canDetectNormalTap = canDetectNormalTap,
                                    hadMultiplePointers = hadMultiplePointers,
                                    hasMovedBeyondNormalTapSlop = hasMovedBeyondNormalTapSlop,
                                    isSecondTouchForDragPending = isSecondTouchForDragPending,
                                    mode = modeAtTouchStart,
                                    doubleTapProtectionIntervalMs = doubleTapIntervalAtTouchStart,
                                    singleTouchHoldActivationMs = singleHoldMsAtTouchStart,
                                    maxNormalTapMs = MAX_NORMAL_TAP_MS
                                )

                                when (upAction) {
                                    TrackpadTapGestureController.UpAction.ImmediateSingleClick -> {
                                        // Modo B (Toque sostenido): 0 ms de espera programada tras ACTION_UP
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnNormalSingleTap()
                                        val gestureWaitMs = (SystemClock.elapsedRealtime() - upTimeMs).coerceAtLeast(0L)
                                        Log.d("TrackpadTapLatency", "[TAP_IMMEDIATE] touchMs=$touchDurationMs gestureWaitMs=$gestureWaitMs")
                                    }
                                    TrackpadTapGestureController.UpAction.ImmediateDoubleClick -> {
                                        // Modo A (Doble toque sostenido): 2.º toque corto completado -> 2 BTN|L|C
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnNormalSingleTap()
                                        currentOnNormalSingleTap()
                                        Log.d("TrackpadTapLatency", "[TAP_DOUBLE_CLICK] touchMs=$touchDurationMs")
                                    }
                                    is TrackpadTapGestureController.UpAction.ScheduleDeferredSingleClick -> {
                                        // Modo A (Doble toque sostenido): esperar intervalo configurable y disparar háptica al confirmar clic
                                        val expectedGen = upAction.generation
                                        val delayMs = upAction.delayMs
                                        pendingSingleTapClickJob?.cancel()
                                        pendingSingleTapClickJob = scope.launch {
                                            delay(delayMs)
                                            pendingSingleTapClickJob = null
                                            if (currentIsConnected && tapController.tryConsumeDeferredClick(expectedGen)) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                currentOnNormalSingleTap()
                                                val gestureWaitMs = (SystemClock.elapsedRealtime() - upTimeMs).coerceAtLeast(0L)
                                                Log.d("TrackpadTapLatency", "[TAP_DEFERRED] touchMs=$touchDurationMs gestureWaitMs=$gestureWaitMs configuredMs=$delayMs")
                                            }
                                        }
                                    }
                                    TrackpadTapGestureController.UpAction.None -> {
                                        currentOnTouchEnd()
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // Guía visual discreta en el fondo del trackpad
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp)
            ) {
                val centerTitle = when {
                    mouseHoldState.isLeftButtonLocked -> stringResource(R.string.trackpad_title_left_locked)
                    mouseHoldState.isMiddleButtonHeld -> stringResource(R.string.trackpad_title_middle_locked)
                    mouseHoldState.isRightButtonLocked -> stringResource(R.string.trackpad_title_right_locked)
                    else -> stringResource(R.string.trackpad_title_default)
                }
                val centerSubtitle = when {
                    mouseHoldState.isLeftButtonLocked ->
                        stringResource(R.string.trackpad_subtitle_left_locked)
                    mouseHoldState.isMiddleButtonHeld ->
                        stringResource(R.string.trackpad_subtitle_middle_locked)
                    mouseHoldState.isRightButtonLocked ->
                        stringResource(R.string.trackpad_subtitle_right_locked)
                    isConnected -> stringResource(R.string.trackpad_subtitle_connected)
                    else -> stringResource(R.string.trackpad_subtitle_disconnected)
                }

                Text(
                    text = centerTitle,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isAnyButtonHeld) {
                        extColors.trackpadLockedText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    }
                )
                Text(
                    text = centerSubtitle,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    color = if (isAnyButtonHeld) {
                        extColors.trackpadLockedText.copy(alpha = 0.85f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.40f)
                    },
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            // Indicador visual suave bajo el dedo activo
            val touchIndicatorColor = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.fillMaxSize()) {
                val point = activeTouchPoint ?: return@Canvas
                drawCircle(
                    color = touchIndicatorColor.copy(alpha = 0.20f),
                    radius = 36.dp.toPx(),
                    center = point
                )
                drawCircle(
                    color = touchIndicatorColor.copy(alpha = 0.65f),
                    radius = 36.dp.toPx(),
                    center = point,
                    style = Stroke(width = 2.dp.toPx())
                )
            }

            // Indicador flotante no interactivo de estado de conexión (esquina superior derecha del trackpad):
            // sin clickable ni pointerInput para no interceptar jamás el movimiento, toques ni arrastres.
            val (statusDotColor, statusDescription) = when (connectionState) {
                is ConnectionState.Connected ->
                    extColors.statusConnected to stringResource(R.string.cd_status_connected)
                is ConnectionState.Connecting ->
                    extColors.statusWarning to stringResource(R.string.cd_status_connecting)
                is ConnectionState.Error ->
                    if (connectionState.isRetrying) {
                        extColors.statusWarning to stringResource(R.string.cd_status_reconnecting)
                    } else {
                        extColors.statusError to stringResource(R.string.cd_status_disconnected)
                    }
                is ConnectionState.Disconnected ->
                    extColors.statusError to stringResource(R.string.cd_status_disconnected)
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 10.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Indicador compacto no intrusivo de estado de entrada en Windows (Fase D.2.3):
                // Solo visible cuando hay estado no normal; sin clickable ni pointerInput para no interceptar toques.
                if (isConnected && remoteInputStatus != RemoteInputStatus.NORMAL) {
                    val (badgeText, badgeBg, badgeFg) = when (remoteInputStatus) {
                        RemoteInputStatus.RESTRICTED -> Triple(
                            stringResource(R.string.input_status_restricted),
                            extColors.statusWarning.copy(alpha = 0.22f),
                            extColors.statusWarning
                        )
                        RemoteInputStatus.ELEVATED_ACTIVE -> Triple(
                            stringResource(R.string.input_status_elevated),
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                            MaterialTheme.colorScheme.primary
                        )
                        RemoteInputStatus.RECOVERING -> Triple(
                            stringResource(R.string.input_status_recovering),
                            extColors.statusWarning.copy(alpha = 0.18f),
                            extColors.statusWarning
                        )
                        RemoteInputStatus.NORMAL -> Triple(
                            stringResource(R.string.input_status_normal),
                            Color.Transparent,
                            Color.Transparent
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(badgeBg)
                            .border(1.dp, badgeFg.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .semantics { contentDescription = badgeText }
                    ) {
                        Text(
                            text = badgeText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeFg,
                            maxLines = 1
                        )
                    }
                }

                // Icono compacto de transporte activo (Wi-Fi o Bluetooth) dentro del indicador flotante existente,
                // sin alterar dimensiones del trackpad, teclado ni barra de herramientas (Fase D.3.4).
                val effectiveChannel = (connectionState as? ConnectionState.Connected)?.channel ?: activeChannel
                val transportIconDesc = stringResource(
                    if (effectiveChannel == ConnectionChannel.BLUETOOTH) R.string.cd_transport_bluetooth else R.string.cd_transport_wifi
                )
                CompactTransportIndicatorIcon(
                    channel = effectiveChannel,
                    color = statusDotColor.copy(alpha = 0.88f),
                    contentDescriptionText = transportIconDesc,
                    modifier = Modifier.size(12.dp)
                )

                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                        .border(
                            width = 1.2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
                            shape = CircleShape
                        )
                        .semantics { contentDescription = statusDescription }
                )
            }
        }
    }

        if (scrollStripSide == ScrollStripSide.RIGHT) {
            renderScrollAndNavColumn()
        }
    }
}

private enum class ScrollArrowDirection {
    UP,
    DOWN
}

/**
 * Botón funcional de flecha de desplazamiento vertical (↑ Subir / ↓ Bajar) con toque corto y
 * auto-repetición sostenida (Etapa C5.2-C22.1).
 * - Toque corto: exactamente 1 paso de desplazamiento en la dirección elegida.
 * - Pulsación sostenida: espera SCROLL_ARROW_INITIAL_DELAY_MS (300 ms) y repite cada
 *   SCROLL_ARROW_REPEAT_INTERVAL_MS (90 ms) sin evento extra al soltar y sin vibración continua.
 * - Aislamiento táctil total, exclusión mutua entre ↑ y ↓, y cancelación inmediata ante
 *   desconexión, cambio de layout/SWAP, multitáctil, salida de límites, segundo plano o desmontaje.
 */
@Composable
private fun ScrollArrowRepeatButton(
    direction: ScrollArrowDirection,
    enabled: Boolean,
    otherArrowActive: Boolean,
    hapticConfig: HapticFeedbackConfig,
    cancelKey: Any? = Unit,
    onShortTap: () -> Unit,
    onRepeatStart: () -> Unit,
    onRepeatTick: () -> Unit,
    onRepeatEnd: () -> Unit,
    onPressOwnershipChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var isPressed by remember { mutableStateOf(false) }
    var activeRepeatJob by remember { mutableStateOf<Job?>(null) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentOtherArrowActive by rememberUpdatedState(otherArrowActive)
    val currentHapticConfig by rememberUpdatedState(hapticConfig)
    val currentOnShortTap by rememberUpdatedState(onShortTap)
    val currentOnRepeatStart by rememberUpdatedState(onRepeatStart)
    val currentOnRepeatTick by rememberUpdatedState(onRepeatTick)
    val currentOnRepeatEnd by rememberUpdatedState(onRepeatEnd)
    val currentOnPressOwnershipChanged by rememberUpdatedState(onPressOwnershipChanged)

    fun stopRepeatAndRelease(notifyEnd: Boolean = false) {
        val hadJob = activeRepeatJob != null
        activeRepeatJob?.cancel()
        activeRepeatJob = null
        isPressed = false
        currentOnPressOwnershipChanged(false)
        if (notifyEnd || hadJob) {
            currentOnRepeatEnd()
        }
    }

    // Cancelar inmediatamente ante desconexión o deshabilitación
    LaunchedEffect(enabled) {
        if (!enabled) {
            stopRepeatAndRelease(notifyEnd = true)
        }
    }

    // Evitar repetición simultánea de flecha superior e inferior
    LaunchedEffect(otherArrowActive) {
        if (otherArrowActive) {
            stopRepeatAndRelease(notifyEnd = true)
        }
    }

    // Cancelar inmediatamente ante SWAP, cambio de posición de barra o tamaño de teclado
    LaunchedEffect(cancelKey) {
        stopRepeatAndRelease(notifyEnd = true)
    }

    // Cancelar inmediatamente al desmontar el componente
    DisposableEffect(Unit) {
        onDispose {
            stopRepeatAndRelease(notifyEnd = true)
        }
    }

    // Cancelar inmediatamente al pasar la app a segundo plano
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                stopRepeatAndRelease(notifyEnd = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isUp = direction == ScrollArrowDirection.UP
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        isPressed -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val arrowColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        isPressed -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.primary
    }
    val borderColor = when {
        isPressed && enabled -> MaterialTheme.colorScheme.primary
        enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f)
    }
    val contentDesc = stringResource(if (isUp) R.string.cd_scroll_up else R.string.cd_scroll_down)
    val hapticKeyTag = if (isUp) "SCROLL_ARROW_UP" else "SCROLL_ARROW_DOWN"

    Surface(
        modifier = modifier
            .semantics { contentDescription = contentDesc }
            .pointerInput(direction) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled || currentOtherArrowActive) return@awaitEachGesture

                    val trackedId = down.id
                    activeRepeatJob?.cancel()
                    activeRepeatJob = null
                    isPressed = true
                    currentOnPressOwnershipChanged(true)

                    var repeatStarted = false
                    activeRepeatJob = scope.launch {
                        delay(SCROLL_ARROW_INITIAL_DELAY_MS)
                        if (!isActive || !currentEnabled || currentOtherArrowActive) return@launch
                        repeatStarted = true
                        // Un único pulso táctil al iniciar la auto-repetición (nunca vibración continua)
                        HapticFeedbackHelper.performMouseButtonTap(
                            context = context,
                            view = view,
                            config = currentHapticConfig,
                            keyTag = "${hapticKeyTag}_REPEAT"
                        )
                        currentOnRepeatStart()
                        while (isActive && currentEnabled && !currentOtherArrowActive) {
                            currentOnRepeatTick()
                            delay(SCROLL_ARROW_REPEAT_INTERVAL_MS)
                        }
                    }

                    var releasedInsideBounds = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            // Si se detecta un segundo dedo o se activó la otra flecha, cancelar de inmediato
                            if (event.changes.count { it.pressed } > 1 || currentOtherArrowActive) {
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == trackedId } ?: break
                            if (change.isConsumed) {
                                break
                            }
                            val pos = change.position
                            val insideBounds = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!insideBounds) {
                                break
                            }
                            if (!change.pressed) {
                                change.consume()
                                releasedInsideBounds = true
                                break
                            }
                        }
                    } finally {
                        activeRepeatJob?.cancel()
                        activeRepeatJob = null
                        isPressed = false
                        currentOnPressOwnershipChanged(false)
                        if (repeatStarted) {
                            currentOnRepeatEnd()
                        }
                    }

                    if (releasedInsideBounds && !repeatStarted && currentEnabled && !currentOtherArrowActive) {
                        HapticFeedbackHelper.performMouseButtonTap(
                            context = context,
                            view = view,
                            config = currentHapticConfig,
                            keyTag = hapticKeyTag
                        )
                        currentOnShortTap()
                    }
                }
            },
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = arrowColor,
        border = BorderStroke(if (isPressed && enabled) 1.5.dp else 1.2.dp, borderColor)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(16.dp)) {
                val stroke = Stroke(
                    width = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
                val centerX = size.width / 2f
                val topY = size.height * 0.24f
                val bottomY = size.height * 0.76f
                val halfW = size.width * 0.34f
                val chevronPath = Path().apply {
                    if (isUp) {
                        moveTo(centerX - halfW, bottomY - size.height * 0.10f)
                        lineTo(centerX, topY)
                        lineTo(centerX + halfW, bottomY - size.height * 0.10f)
                    } else {
                        moveTo(centerX - halfW, topY + size.height * 0.10f)
                        lineTo(centerX, bottomY)
                        lineTo(centerX + halfW, topY + size.height * 0.10f)
                    }
                }
                drawPath(path = chevronPath, color = arrowColor, style = stroke)
            }
        }
    }
}

/**
 * Botón compacto de navegación (Atrás ← / Adelante →) ubicado sobre la franja vertical de scroll.
 * - Ejecuta exactamente 1 acción por toque corto completado dentro de sus límites (sin auto-repetición ni bloqueo).
 * - Totalmente aislado táctilmente de la franja de scroll y del área principal del trackpad.
 */
@Composable
private fun TrackpadNavigationButton(
    isBack: Boolean,
    enabled: Boolean,
    hapticConfig: HapticFeedbackConfig,
    cancelKey: Any? = Unit,
    onClick: () -> Unit,
    onTouchActiveChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    var isPressed by remember { mutableStateOf(false) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentHapticConfig by rememberUpdatedState(hapticConfig)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnTouchActiveChanged by rememberUpdatedState(onTouchActiveChanged)

    LaunchedEffect(enabled, cancelKey) {
        isPressed = false
        currentOnTouchActiveChanged(false)
    }
    DisposableEffect(Unit) {
        onDispose {
            currentOnTouchActiveChanged(false)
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
    val borderColor = when {
        isPressed && enabled -> MaterialTheme.colorScheme.primary
        enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f)
    }
    val contentDesc = stringResource(if (isBack) R.string.cd_nav_back else R.string.cd_nav_forward)

    Surface(
        modifier = modifier
            .semantics { contentDescription = contentDesc }
            .pointerInput(isBack, cancelKey) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val trackedId = down.id
                    isPressed = true
                    currentOnTouchActiveChanged(true)
                    var releasedInsideBounds = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) {
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == trackedId } ?: break
                            if (change.isConsumed) {
                                break
                            }
                            val pos = change.position
                            val insideBounds = pos.x >= 0f && pos.x <= size.width.toFloat() &&
                                pos.y >= 0f && pos.y <= size.height.toFloat()
                            if (!insideBounds) {
                                break
                            }
                            if (!change.pressed) {
                                change.consume()
                                releasedInsideBounds = true
                                break
                            }
                        }
                    } finally {
                        isPressed = false
                        currentOnTouchActiveChanged(false)
                    }

                    if (releasedInsideBounds && currentEnabled) {
                        HapticFeedbackHelper.performMouseButtonTap(
                            context = context,
                            view = view,
                            config = currentHapticConfig,
                            keyTag = if (isBack) "NAV_BACK" else "NAV_FORWARD"
                        )
                        currentOnClick()
                    }
                }
            },
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(if (isPressed && enabled) 1.5.dp else 1.2.dp, borderColor)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(18.dp)) {
                val stroke = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
                val centerY = size.height / 2f
                val leftX = size.width * 0.18f
                val rightX = size.width * 0.82f
                val headSize = size.height * 0.28f

                // Línea horizontal de la flecha
                drawLine(
                    color = contentColor,
                    start = Offset(leftX, centerY),
                    end = Offset(rightX, centerY),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round
                )

                // Punta direccional: izquierda (←) para Atrás, derecha (→) para Adelante
                val headPath = Path().apply {
                    if (isBack) {
                        moveTo(leftX + headSize, centerY - headSize)
                        lineTo(leftX, centerY)
                        lineTo(leftX + headSize, centerY + headSize)
                    } else {
                        moveTo(rightX - headSize, centerY - headSize)
                        lineTo(rightX, centerY)
                        lineTo(rightX - headSize, centerY + headSize)
                    }
                }
                drawPath(path = headPath, color = contentColor, style = stroke)
            }
        }
    }
}

@Composable
private fun VerticalScrollStrip(
    isConnected: Boolean,
    cancelKey: Any? = Unit,
    onScrollStart: () -> Unit,
    onVerticalScroll: (rawDy: Float) -> Unit,
    onScrollEnd: () -> Unit = {},
    onStripTouchChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var isTouchingStrip by remember { mutableStateOf(false) }

    val currentOnScrollStart by rememberUpdatedState(onScrollStart)
    val currentOnVerticalScroll by rememberUpdatedState(onVerticalScroll)
    val currentOnScrollEnd by rememberUpdatedState(onScrollEnd)
    val currentOnStripTouchChanged by rememberUpdatedState(onStripTouchChanged)

    LaunchedEffect(cancelKey) {
        isTouchingStrip = false
        currentOnStripTouchChanged(false)
    }
    LaunchedEffect(isTouchingStrip) {
        currentOnStripTouchChanged(isTouchingStrip)
    }
    DisposableEffect(Unit) {
        onDispose {
            currentOnStripTouchChanged(false)
        }
    }

    val extColors = AndroidRemoteThemeTokens.colors
    val stripBorderColor = when {
        isTouchingStrip -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
        isConnected -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = extColors.scrollStripBackground,
        border = BorderStroke(1.5.dp, stripBorderColor)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(cancelKey) {
                    val scrollTapSlopPx = 8.dp.toPx()

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val trackedId = down.id
                        val downPosition = down.position
                        var lastPosition = downPosition
                        var hasDraggedVertically = false

                        isTouchingStrip = true
                        currentOnScrollStart()

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pointerChange = event.changes.firstOrNull { it.id == trackedId }
                                    ?: event.changes.firstOrNull { it.pressed }

                                if (pointerChange == null || !pointerChange.pressed) {
                                    break
                                }

                                val currentPosition = pointerChange.position
                                val rawDy = currentPosition.y - lastPosition.y
                                lastPosition = currentPosition

                                if (rawDy != 0f) {
                                    pointerChange.consume()

                                    if (!hasDraggedVertically) {
                                        val totalDistance = hypot(
                                            currentPosition.x - downPosition.x,
                                            currentPosition.y - downPosition.y
                                        )
                                        if (totalDistance > scrollTapSlopPx) {
                                            hasDraggedVertically = true
                                        }
                                    }

                                    if (hasDraggedVertically) {
                                        currentOnVerticalScroll(rawDy)
                                    }
                                }
                            }
                        } finally {
                            isTouchingStrip = false
                            currentOnScrollEnd()
                        }
                    }
                }
        ) {
            // Cápsula central estriada (rueda táctil dedicada al deslizamiento continuo)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centerX = size.width / 2f
                val verticalInset = 10.dp.toPx()
                val trackTop = verticalInset
                val trackBottom = size.height - verticalInset
                val trackHeight = (trackBottom - trackTop).coerceAtLeast(0f)
                if (trackHeight > 20.dp.toPx()) {
                    val trackWidth = (size.width * 0.50f).coerceAtLeast(14.dp.toPx())
                    val trackLeft = centerX - (trackWidth / 2f)
                    val corner = CornerRadius(trackWidth / 2f, trackWidth / 2f)

                    drawRoundRect(
                        color = extColors.scrollCapsuleBackground,
                        topLeft = Offset(trackLeft, trackTop),
                        size = Size(trackWidth, trackHeight),
                        cornerRadius = corner
                    )
                    drawRoundRect(
                        color = extColors.scrollCapsuleBorder.copy(alpha = 0.55f),
                        topLeft = Offset(trackLeft, trackTop),
                        size = Size(trackWidth, trackHeight),
                        cornerRadius = corner,
                        style = Stroke(width = 1.dp.toPx())
                    )

                    val grooveStepPx = 6.dp.toPx()
                    val grooveInsetX = 3.dp.toPx()
                    val grooveColor = extColors.scrollCapsuleGroove.copy(alpha = if (isTouchingStrip) 0.60f else 0.38f)
                    var y = trackTop + 10.dp.toPx()
                    val maxY = trackBottom - 10.dp.toPx()
                    while (y <= maxY) {
                        drawLine(
                            color = grooveColor,
                            start = Offset(trackLeft + grooveInsetX, y),
                            end = Offset(trackLeft + trackWidth - grooveInsetX, y),
                            strokeWidth = 1.2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        y += grooveStepPx
                    }
                }
            }
        }
    }
}

private const val MIN_RELEASE_TAP_MS = 35L
private const val MAX_RELEASE_TAP_MS = 220L
private const val MAX_NORMAL_TAP_MS = 200L
private const val DOUBLE_TAP_DRAG_WINDOW_MS = 380L
private const val DRAG_HOLD_ACTIVATION_MS = 260L
private const val REPOSITION_GUARD_AFTER_DRAG_MS = 220L
private const val SCROLL_ARROW_INITIAL_DELAY_MS = 300L
private const val SCROLL_ARROW_REPEAT_INTERVAL_MS = 90L

@Composable
private fun CompactTransportIndicatorIcon(
    channel: ConnectionChannel,
    color: Color,
    contentDescriptionText: String,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier.semantics { contentDescription = contentDescriptionText }
    ) {
        val strokeW = 1.35.dp.toPx()
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (channel == ConnectionChannel.BLUETOOTH) {
            // Compact Bluetooth rune icon inside 12x12 dp
            val cx = size.width * 0.50f
            val path = Path().apply {
                moveTo(cx, size.height * 0.10f)
                lineTo(cx, size.height * 0.90f)
                moveTo(cx, size.height * 0.10f)
                lineTo(size.width * 0.78f, size.height * 0.32f)
                lineTo(size.width * 0.24f, size.height * 0.68f)
                moveTo(size.width * 0.24f, size.height * 0.32f)
                lineTo(size.width * 0.78f, size.height * 0.68f)
                lineTo(cx, size.height * 0.90f)
            }
            drawPath(path = path, color = color, style = stroke)
        } else {
            // Compact Wi-Fi arcs + dot inside 12x12 dp
            drawArc(
                color = color,
                startAngle = 225f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(size.width * 0.08f, size.height * 0.18f),
                size = Size(size.width * 0.84f, size.height * 0.84f),
                style = stroke
            )
            drawArc(
                color = color,
                startAngle = 225f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(size.width * 0.26f, size.height * 0.38f),
                size = Size(size.width * 0.48f, size.height * 0.48f),
                style = stroke
            )
            drawCircle(
                color = color,
                radius = 1.25.dp.toPx(),
                center = Offset(size.width * 0.50f, size.height * 0.80f)
            )
        }
    }
}
