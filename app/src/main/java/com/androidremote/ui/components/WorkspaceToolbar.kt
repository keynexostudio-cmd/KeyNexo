package com.androidremote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.domain.model.KeyboardMode
import com.androidremote.domain.model.ProductivityAction
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val LONG_PRESS_TASK_VIEW_MS = 550L

/**
 * Orden lógico verificable de botones en la barra de productividad [WorkspaceToolbar] (Fase D.5.3.6).
 * El micrófono de dictado por voz aparece inmediatamente después de Cambiar ventana.
 */
enum class WorkspaceToolbarItem {
    SETTINGS,
    COPY,
    CUT,
    PASTE,
    SWITCH_WINDOW,
    MICROPHONE,
    SWAP,
    KEYBOARD_MODE
}

fun resolveWorkspaceToolbarOrder(showMicrophoneButton: Boolean): List<WorkspaceToolbarItem> =
    if (showMicrophoneButton) {
        listOf(
            WorkspaceToolbarItem.SETTINGS,
            WorkspaceToolbarItem.COPY,
            WorkspaceToolbarItem.CUT,
            WorkspaceToolbarItem.PASTE,
            WorkspaceToolbarItem.SWITCH_WINDOW,
            WorkspaceToolbarItem.MICROPHONE,
            WorkspaceToolbarItem.SWAP,
            WorkspaceToolbarItem.KEYBOARD_MODE
        )
    } else {
        listOf(
            WorkspaceToolbarItem.SETTINGS,
            WorkspaceToolbarItem.COPY,
            WorkspaceToolbarItem.CUT,
            WorkspaceToolbarItem.PASTE,
            WorkspaceToolbarItem.SWITCH_WINDOW,
            WorkspaceToolbarItem.SWAP,
            WorkspaceToolbarItem.KEYBOARD_MODE
        )
    }

/**
 * Barra intermedia compacta de controles en una sola fila horizontal (48.dp):
 * 1. Ajustes (⚙)
 * 2. Copiar (Ctrl + C)
 * 3. Cortar (Ctrl + X)
 * 4. Pegar (Ctrl + V)
 * 5. Cambiar ventana (toque corto: Alt + Tab; pulsación larga 550 ms: Win + Tab)
 * 5b. Dictado por voz accesible (opcional, activo por defecto, justo después de Cambiar ventana)
 * 6. SWAP (⇅) — intercambia la posición vertical de teclado y trackpad
 * 7. Modo de teclado compacto (icono + 123 / ABC)
 */
@Composable
fun WorkspaceToolbar(
    isConnected: Boolean,
    keyboardMode: KeyboardMode,
    isWorkspaceSwapped: Boolean,
    swapEnabled: Boolean,
    showMicrophoneButton: Boolean = true,
    voiceDictationPhase: VoiceDictationPhase = VoiceDictationPhase.IDLE,
    onOpenSettings: () -> Unit,
    onProductivityAction: (ProductivityAction) -> Unit,
    onToggleWorkspaceSwap: () -> Unit,
    onMicrophoneClick: () -> Unit = {},
    onToggleKeyboardMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val accentColor = MaterialTheme.colorScheme.primary
    val extColors = AndroidRemoteThemeTokens.colors

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 1. Ajustes
        val settingsDesc = stringResource(R.string.cd_toolbar_settings)
        Surface(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenSettings()
            },
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .semantics { contentDescription = settingsDesc },
            shape = RoundedCornerShape(13.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
            )
        ) {
            Box(contentAlignment = Alignment.Center) {
                SettingsGearIcon(
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        // 2. Copiar (Ctrl + C)
        QuickActionIconButton(
            description = stringResource(R.string.cd_toolbar_copy),
            enabled = isConnected,
            borderColor = accentColor,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onProductivityAction(ProductivityAction.COPY)
            },
            icon = { tintAlpha ->
                CopyActionIcon(
                    color = extColors.toolbarCopyIcon.copy(alpha = tintAlpha),
                    modifier = Modifier.size(21.dp)
                )
            },
            modifier = Modifier.weight(1f)
        )

        // 3. Cortar (Ctrl + X)
        QuickActionIconButton(
            description = stringResource(R.string.cd_toolbar_cut),
            enabled = isConnected,
            borderColor = accentColor,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onProductivityAction(ProductivityAction.CUT)
            },
            icon = { tintAlpha ->
                CutActionIcon(
                    color = extColors.toolbarCutIcon.copy(alpha = tintAlpha),
                    modifier = Modifier.size(21.dp)
                )
            },
            modifier = Modifier.weight(1f)
        )

        // 4. Pegar (Ctrl + V)
        QuickActionIconButton(
            description = stringResource(R.string.cd_toolbar_paste),
            enabled = isConnected,
            borderColor = accentColor,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onProductivityAction(ProductivityAction.PASTE)
            },
            icon = { tintAlpha ->
                PasteActionIcon(
                    color = extColors.toolbarPasteIcon.copy(alpha = tintAlpha),
                    modifier = Modifier.size(21.dp)
                )
            },
            modifier = Modifier.weight(1f)
        )

        // 5. Cambiar ventana (toque corto: Alt+Tab | pulsación larga 550 ms: Win+Tab Vista de tareas)
        SwitchWindowToolbarButton(
            enabled = isConnected,
            accentColor = accentColor,
            onShortTapAltTab = { onProductivityAction(ProductivityAction.SWITCH_WINDOW) },
            onLongPressTaskView = { onProductivityAction(ProductivityAction.TASK_VIEW) },
            modifier = Modifier.weight(1f)
        )

        // 5b. Dictado por voz accesible inmediatamente después de Cambiar ventana (Fase D.5.3.6)
        if (showMicrophoneButton) {
            MicrophoneToolbarButton(
                phase = voiceDictationPhase,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onMicrophoneClick()
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 6. SWAP (⇅) — intercambia verticalmente teclado y trackpad (deshabilitado durante gestos activos)
        SwapLayoutToolbarButton(
            isSwapped = isWorkspaceSwapped,
            enabled = swapEnabled,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleWorkspaceSwap()
            },
            modifier = Modifier.weight(1f)
        )

        // 7. Selector compacto de modo de teclado (icono + 123 / ABC)
        CompactKeyboardModeButton(
            keyboardMode = keyboardMode,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleKeyboardMode()
            },
            modifier = Modifier.weight(if (showMicrophoneButton) 1.22f else 1.35f)
        )
    }
}

@Composable
private fun QuickActionIconButton(
    description: String,
    enabled: Boolean,
    borderColor: Color,
    onClick: () -> Unit,
    icon: @Composable (tintAlpha: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val tintAlpha = if (enabled) 1f else 0.38f
    val containerColor = if (enabled) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    val strokeColor = if (enabled) {
        borderColor.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        border = BorderStroke(1.2.dp, strokeColor)
    ) {
        Box(contentAlignment = Alignment.Center) {
            icon(tintAlpha)
        }
    }
}

@Composable
private fun SwitchWindowToolbarButton(
    enabled: Boolean,
    accentColor: Color,
    onShortTapAltTab: () -> Unit,
    onLongPressTaskView: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var isPressed by remember { mutableStateOf(false) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnShortTap by rememberUpdatedState(onShortTapAltTab)
    val currentOnLongPress by rememberUpdatedState(onLongPressTaskView)

    val tintAlpha = if (enabled) 1f else 0.38f
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        isPressed -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val strokeColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
        isPressed -> accentColor
        else -> accentColor.copy(alpha = 0.42f)
    }

    val switchDesc = stringResource(R.string.cd_toolbar_switch_window)
    Surface(
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = switchDesc }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    isPressed = true
                    var longPressFired = false
                    val longPressJob: Job = scope.launch {
                        delay(LONG_PRESS_TASK_VIEW_MS)
                        longPressFired = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentOnLongPress()
                    }

                    val up = waitForUpOrCancellation()
                    longPressJob.cancel()
                    isPressed = false

                    if (up != null) {
                        down.consume()
                        up.consume()
                        if (!longPressFired) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnShortTap()
                        }
                    }
                }
            },
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        border = BorderStroke(1.2.dp, strokeColor)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            SwitchWindowActionIcon(
                color = accentColor.copy(alpha = tintAlpha),
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun SwapLayoutToolbarButton(
    isSwapped: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        isSwapped -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val iconColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        isSwapped -> accent
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
        isSwapped -> accent
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f)
    }
    val description = stringResource(
        if (isSwapped) R.string.cd_toolbar_swap_restore else R.string.cd_toolbar_swap_toggle
    )

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        border = BorderStroke(if (isSwapped) 1.6.dp else 1.dp, borderColor)
    ) {
        Box(contentAlignment = Alignment.Center) {
            SwapVerticalArrowsIcon(
                color = iconColor,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun SwapVerticalArrowsIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeW = 1.9.dp.toPx()
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topY = size.height * 0.16f
        val bottomY = size.height * 0.84f
        val headW = size.width * 0.17f
        val headH = size.height * 0.20f

        // Flecha izquierda hacia arriba (↑)
        val leftX = size.width * 0.32f
        drawLine(
            color = color,
            start = Offset(leftX, bottomY),
            end = Offset(leftX, topY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
        val upHead = Path().apply {
            moveTo(leftX - headW, topY + headH)
            lineTo(leftX, topY)
            lineTo(leftX + headW, topY + headH)
        }
        drawPath(path = upHead, color = color, style = stroke)

        // Flecha derecha hacia abajo (↓)
        val rightX = size.width * 0.68f
        drawLine(
            color = color,
            start = Offset(rightX, topY),
            end = Offset(rightX, bottomY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
        val downHead = Path().apply {
            moveTo(rightX - headW, bottomY - headH)
            lineTo(rightX, bottomY)
            lineTo(rightX + headW, bottomY - headH)
        }
        drawPath(path = downHead, color = color, style = stroke)
    }
}

@Composable
private fun CompactKeyboardModeButton(
    keyboardMode: KeyboardMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val isAlphanumericActive = keyboardMode == KeyboardMode.ALPHANUMERIC
    val label = if (isAlphanumericActive) "123" else "ABC"
    val containerColor = if (isAlphanumericActive) extColors.modeToNumContainer else extColors.modeToAlphaContainer
    val borderColor = if (isAlphanumericActive) extColors.modeToNumBorder else extColors.modeToAlphaBorder
    val contentColor = if (isAlphanumericActive) extColors.modeToNumContent else extColors.modeToAlphaContent
    val description = stringResource(
        if (isAlphanumericActive) R.string.cd_toolbar_mode_numeric else R.string.cd_toolbar_mode_alpha
    )

    Surface(
        onClick = onClick,
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.5.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
        ) {
            KeyboardModeIcon(
                color = borderColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CopyActionIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corner = CornerRadius(2.4.dp.toPx(), 2.4.dp.toPx())
        val rectW = size.width * 0.58f
        val rectH = size.height * 0.64f

        drawRoundRect(
            color = color.copy(alpha = color.alpha * 0.72f),
            topLeft = Offset(size.width * 0.10f, size.height * 0.10f),
            size = Size(rectW, rectH),
            cornerRadius = corner,
            style = stroke
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.32f, size.height * 0.28f),
            size = Size(rectW, rectH),
            cornerRadius = corner,
            style = stroke
        )
    }
}

@Composable
private fun CutActionIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeW = 1.8.dp.toPx()
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val ringR = size.minDimension * 0.15f

        val topRingCenter = Offset(size.width * 0.24f, size.height * 0.28f)
        val bottomRingCenter = Offset(size.width * 0.24f, size.height * 0.72f)

        // Anillos de las tijeras
        drawCircle(color = color, radius = ringR, center = topRingCenter, style = stroke)
        drawCircle(color = color, radius = ringR, center = bottomRingCenter, style = stroke)

        // Hojas cruzadas de las tijeras
        drawLine(
            color = color,
            start = Offset(topRingCenter.x + ringR * 0.75f, topRingCenter.y + ringR * 0.45f),
            end = Offset(size.width * 0.88f, size.height * 0.76f),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(bottomRingCenter.x + ringR * 0.75f, bottomRingCenter.y - ringR * 0.45f),
            end = Offset(size.width * 0.88f, size.height * 0.24f),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun PasteActionIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val boardCorner = CornerRadius(2.6.dp.toPx(), 2.6.dp.toPx())
        val clipCorner = CornerRadius(1.6.dp.toPx(), 1.6.dp.toPx())

        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.18f, size.height * 0.20f),
            size = Size(size.width * 0.64f, size.height * 0.70f),
            cornerRadius = boardCorner,
            style = stroke
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.34f, size.height * 0.08f),
            size = Size(size.width * 0.32f, size.height * 0.18f),
            cornerRadius = clipCorner,
            style = stroke
        )
    }
}

@Composable
private fun SwitchWindowActionIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corner = CornerRadius(2.4.dp.toPx(), 2.4.dp.toPx())
        val winW = size.width * 0.60f
        val winH = size.height * 0.56f

        val backLeft = size.width * 0.08f
        val backTop = size.height * 0.12f
        drawRoundRect(
            color = color.copy(alpha = color.alpha * 0.68f),
            topLeft = Offset(backLeft, backTop),
            size = Size(winW, winH),
            cornerRadius = corner,
            style = stroke
        )

        val frontLeft = size.width * 0.32f
        val frontTop = size.height * 0.34f
        drawRoundRect(
            color = color,
            topLeft = Offset(frontLeft, frontTop),
            size = Size(winW, winH),
            cornerRadius = corner,
            style = stroke
        )
        drawLine(
            color = color,
            start = Offset(frontLeft, frontTop + winH * 0.32f),
            end = Offset(frontLeft + winW, frontTop + winH * 0.32f),
            strokeWidth = 1.5.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun KeyboardModeIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeW = 1.6.dp.toPx()
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corner = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())

        // Marco del teclado
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.06f, size.height * 0.18f),
            size = Size(size.width * 0.88f, size.height * 0.64f),
            cornerRadius = corner,
            style = stroke
        )

        // Puntos de teclas superiores
        val dotR = 1.1.dp.toPx()
        val row1Y = size.height * 0.38f
        val row2Y = size.height * 0.54f
        listOf(0.24f, 0.42f, 0.60f, 0.76f).forEach { xFrac ->
            drawCircle(color = color, radius = dotR, center = Offset(size.width * xFrac, row1Y))
        }
        listOf(0.24f, 0.42f, 0.60f, 0.76f).forEach { xFrac ->
            drawCircle(color = color, radius = dotR, center = Offset(size.width * xFrac, row2Y))
        }

        // Barra espaciadora inferior
        drawLine(
            color = color,
            start = Offset(size.width * 0.30f, size.height * 0.69f),
            end = Offset(size.width * 0.70f, size.height * 0.69f),
            strokeWidth = 1.6.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun SettingsGearIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerR = size.minDimension * 0.42f
        val ringR = size.minDimension * 0.28f
        val innerR = size.minDimension * 0.13f
        val strokeW = 1.8.dp.toPx()

        drawCircle(
            color = color,
            radius = ringR,
            center = center,
            style = Stroke(width = strokeW)
        )
        drawCircle(
            color = color,
            radius = innerR,
            center = center,
            style = Stroke(width = strokeW * 0.85f)
        )

        val teeth = 8
        for (i in 0 until teeth) {
            val angle = (2.0 * PI * i) / teeth
            val start = Offset(
                x = center.x + (ringR * cos(angle)).toFloat(),
                y = center.y + (ringR * sin(angle)).toFloat()
            )
            val end = Offset(
                x = center.x + (outerR * cos(angle)).toFloat(),
                y = center.y + (outerR * sin(angle)).toFloat()
            )
            drawLine(
                color = color,
                start = start,
                end = end,
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun MicrophoneToolbarButton(
    phase: VoiceDictationPhase,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extColors = AndroidRemoteThemeTokens.colors
    val accent = MaterialTheme.colorScheme.primary
    val isListening = phase == VoiceDictationPhase.LISTENING
    val isBusy = phase == VoiceDictationPhase.PROCESSING || phase == VoiceDictationPhase.INSERTING
    val isReview = phase == VoiceDictationPhase.REVIEW || phase == VoiceDictationPhase.NEEDS_NETWORK_CONSENT
    val isError = phase == VoiceDictationPhase.ERROR

    val description = when {
        isListening -> stringResource(R.string.cd_toolbar_voice_listening)
        isBusy -> stringResource(R.string.cd_toolbar_voice_processing)
        isReview -> stringResource(R.string.cd_toolbar_voice_review)
        isError -> stringResource(R.string.cd_toolbar_voice_error)
        else -> stringResource(R.string.cd_toolbar_voice_idle)
    }

    val containerColor = when {
        isListening -> extColors.statusError.copy(alpha = 0.22f)
        isBusy || isReview -> accent.copy(alpha = 0.20f)
        isError -> extColors.statusWarning.copy(alpha = 0.18f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }

    val borderColor = when {
        isListening -> extColors.statusError
        isBusy || isReview -> accent
        isError -> extColors.statusWarning
        else -> accent.copy(alpha = 0.42f)
    }

    val iconColor = when {
        isListening -> extColors.statusError
        isBusy || isReview -> accent
        isError -> extColors.statusWarning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .height(48.dp)
            .semantics { contentDescription = description },
        shape = RoundedCornerShape(13.dp),
        color = containerColor,
        border = BorderStroke(
            width = if (isListening || isReview) 1.6.dp else 1.dp,
            color = borderColor
        )
    ) {
        Box(contentAlignment = Alignment.Center) {
            MicrophoneActionIcon(
                color = iconColor,
                isActive = isListening,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun MicrophoneActionIcon(
    color: Color,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = 1.9.dp.toPx()

        // Capsule body
        val capsuleW = w * 0.34f
        val capsuleH = h * 0.46f
        val capsuleLeft = (w - capsuleW) / 2f
        val capsuleTop = h * 0.10f
        if (isActive) {
            drawRoundRect(
                color = color,
                topLeft = Offset(capsuleLeft, capsuleTop),
                size = Size(capsuleW, capsuleH),
                cornerRadius = CornerRadius(capsuleW / 2f, capsuleW / 2f)
            )
        } else {
            drawRoundRect(
                color = color,
                topLeft = Offset(capsuleLeft, capsuleTop),
                size = Size(capsuleW, capsuleH),
                cornerRadius = CornerRadius(capsuleW / 2f, capsuleW / 2f),
                style = Stroke(width = strokeW)
            )
        }

        // U-shaped cradle arc
        val cradleW = w * 0.62f
        val cradleH = h * 0.42f
        val cradleLeft = (w - cradleW) / 2f
        val cradleTop = h * 0.28f
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(cradleLeft, cradleTop),
            size = Size(cradleW, cradleH),
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )

        // Stem and base
        val stemTop = cradleTop + cradleH
        val baseY = h * 0.88f
        drawLine(
            color = color,
            start = Offset(w / 2f, stemTop),
            end = Offset(w / 2f, baseY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.32f, baseY),
            end = Offset(w * 0.68f, baseY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round
        )
    }
}
