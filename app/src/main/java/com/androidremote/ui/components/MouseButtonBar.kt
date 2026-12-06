package com.androidremote.ui.components

import android.util.Log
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.androidremote.R
import com.androidremote.domain.input.LeftHandedModePolicy
import com.androidremote.domain.model.HapticFeedbackConfig
import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseHoldState
import com.androidremote.ui.theme.AndroidRemoteThemeTokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "MouseButtonBar"
private val MouseBarHeight = 64.dp

/**
 * Fila de botones inferiores del mouse pensada para una sola mano, bajo el trackpad.
 * Proporciones Stage C2: IZQUIERDO (42%), CENTRAL con icono de rueda (16%) y DERECHO (42%),
 * con altura moderada de 64.dp para ceder 28.dp adicionales al trackpad sin perder accesibilidad.
 * Conserva intacta la lógica de toque rápido (clic / soltar) y retención persistente.
 */
@Composable
fun MouseButtonBar(
    isConnected: Boolean,
    mouseHoldState: MouseHoldState,
    holdDurationMs: Long,
    onButtonQuickTap: (MouseButton) -> Unit,
    onButtonHoldLock: (MouseButton) -> Unit,
    hapticConfig: HapticFeedbackConfig = HapticFeedbackConfig(),
    leftHandedMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Las posiciones y etiquetas visuales (IZQUIERDO / CENTRAL / DERECHO) nunca cambian.
    // Solo el estado visual de candado sigue al botón lógico que corresponde a cada botón visible.
    val isVisualLeftLocked = LeftHandedModePolicy.isVisualMouseButtonLocked(
        visualButton = MouseButton.LEFT,
        holdState = mouseHoldState,
        leftHandedMode = leftHandedMode
    )
    val isVisualMiddleLocked = LeftHandedModePolicy.isVisualMouseButtonLocked(
        visualButton = MouseButton.MIDDLE,
        holdState = mouseHoldState,
        leftHandedMode = leftHandedMode
    )
    val isVisualRightLocked = LeftHandedModePolicy.isVisualMouseButtonLocked(
        visualButton = MouseButton.RIGHT,
        holdState = mouseHoldState,
        leftHandedMode = leftHandedMode
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(MouseBarHeight),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HoldableMouseButton(
            button = MouseButton.LEFT,
            contentDescriptionText = stringResource(
                if (isVisualLeftLocked) R.string.cd_mouse_left_locked else R.string.cd_mouse_left
            ),
            isLocked = isVisualLeftLocked,
            enabled = isConnected || isVisualLeftLocked,
            holdDurationMs = holdDurationMs,
            hapticConfig = hapticConfig,
            unlockedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            unlockedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onQuickTap = { onButtonQuickTap(MouseButton.LEFT) },
            onHoldLock = { onButtonHoldLock(MouseButton.LEFT) },
            modifier = Modifier.weight(0.42f)
        ) { contentColor ->
            SideMouseButtonContent(
                label = stringResource(
                    if (isVisualLeftLocked) R.string.mouse_left_locked else R.string.mouse_left
                ),
                isLocked = isVisualLeftLocked,
                contentColor = contentColor
            )
        }

        HoldableMouseButton(
            button = MouseButton.MIDDLE,
            contentDescriptionText = stringResource(
                if (isVisualMiddleLocked) R.string.cd_mouse_middle_locked else R.string.cd_mouse_middle
            ),
            isLocked = isVisualMiddleLocked,
            enabled = isConnected || isVisualMiddleLocked,
            holdDurationMs = holdDurationMs,
            hapticConfig = hapticConfig,
            unlockedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            unlockedContentColor = MaterialTheme.colorScheme.onSurface,
            onQuickTap = { onButtonQuickTap(MouseButton.MIDDLE) },
            onHoldLock = { onButtonHoldLock(MouseButton.MIDDLE) },
            modifier = Modifier.weight(0.16f)
        ) { contentColor ->
            MiddleMouseWheelIcon(
                color = contentColor,
                isLocked = isVisualMiddleLocked,
                modifier = Modifier.size(28.dp)
            )
        }

        HoldableMouseButton(
            button = MouseButton.RIGHT,
            contentDescriptionText = stringResource(
                if (isVisualRightLocked) R.string.cd_mouse_right_locked else R.string.cd_mouse_right
            ),
            isLocked = isVisualRightLocked,
            enabled = isConnected || isVisualRightLocked,
            holdDurationMs = holdDurationMs,
            hapticConfig = hapticConfig,
            unlockedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            unlockedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onQuickTap = { onButtonQuickTap(MouseButton.RIGHT) },
            onHoldLock = { onButtonHoldLock(MouseButton.RIGHT) },
            modifier = Modifier.weight(0.42f)
        ) { contentColor ->
            SideMouseButtonContent(
                label = stringResource(
                    if (isVisualRightLocked) R.string.mouse_right_locked else R.string.mouse_right
                ),
                isLocked = isVisualRightLocked,
                contentColor = contentColor
            )
        }
    }
}

@Composable
private fun HoldableMouseButton(
    button: MouseButton,
    contentDescriptionText: String,
    isLocked: Boolean,
    enabled: Boolean,
    holdDurationMs: Long,
    hapticConfig: HapticFeedbackConfig,
    unlockedContainerColor: Color,
    unlockedContentColor: Color,
    onQuickTap: () -> Unit,
    onHoldLock: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (contentColor: Color) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var isPressed by remember { mutableStateOf(false) }

    val currentEnabled by rememberUpdatedState(enabled)
    val currentIsLocked by rememberUpdatedState(isLocked)
    val currentHoldDurationMs by rememberUpdatedState(holdDurationMs)
    val currentHapticConfig by rememberUpdatedState(hapticConfig)
    val currentOnQuickTap by rememberUpdatedState(onQuickTap)
    val currentOnHoldLock by rememberUpdatedState(onHoldLock)

    val extColors = AndroidRemoteThemeTokens.colors
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        isLocked -> extColors.mouseButtonLockedBackground
        isPressed -> unlockedContainerColor.copy(alpha = 0.78f)
        else -> unlockedContainerColor
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        isLocked -> extColors.mouseButtonLockedContent
        else -> unlockedContentColor
    }
    val buttonBorder = when {
        isLocked -> BorderStroke(3.dp, extColors.mouseButtonLockedBorder)
        !extColors.isDarkSurface -> BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f))
        else -> null
    }

    Surface(
        modifier = modifier
            .height(MouseBarHeight)
            .semantics { contentDescription = contentDescriptionText }
            .pointerInput(button) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture

                    val lockedAtDown = currentIsLocked
                    isPressed = true
                    HapticFeedbackHelper.performMouseButtonTap(context, view, currentHapticConfig, keyTag = "MOUSE_${button.name}_DOWN")
                    Log.d(TAG, "[TOUCH_DOWN] button=$button isLockedAtDown=$lockedAtDown")

                    var lockedDuringCurrentPress = false
                    val effectiveHoldMs = currentHoldDurationMs.coerceIn(500L, 3000L)
                    val holdTimerJob: Job? = if (!lockedAtDown) {
                        scope.launch {
                            delay(effectiveHoldMs)
                            lockedDuringCurrentPress = true
                            HapticFeedbackHelper.performMouseButtonConfirmation(context, view, currentHapticConfig, keyTag = "MOUSE_${button.name}_LOCK")
                            Log.d(TAG, "[HOLD_LOCK_TRIGGERED] button=$button holdMs=$effectiveHoldMs -> invoking onHoldLock()")
                            currentOnHoldLock()
                        }
                    } else {
                        null
                    }

                    val up = waitForUpOrCancellation()
                    holdTimerJob?.cancel()
                    isPressed = false

                    if (up != null) {
                        down.consume()
                        up.consume()
                        if (!lockedDuringCurrentPress) {
                            HapticFeedbackHelper.performMouseButtonTap(context, view, currentHapticConfig, keyTag = "MOUSE_${button.name}_UP")
                            Log.d(TAG, "[QUICK_TAP_UP] button=$button lockedAtDown=$lockedAtDown -> invoking onQuickTap()")
                            currentOnQuickTap()
                        } else {
                            Log.d(TAG, "[HOLD_LOCK_UP] button=$button finger lifted after lock -> keeping button locked")
                        }
                    } else {
                        Log.d(TAG, "[TOUCH_CANCELLED] button=$button lockedDuringCurrentPress=$lockedDuringCurrentPress")
                    }
                }
            },
        shape = RoundedCornerShape(15.dp),
        color = containerColor,
        contentColor = contentColor,
        border = buttonBorder
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            content(contentColor)
        }
    }
}

@Composable
private fun SideMouseButtonContent(
    label: String,
    isLocked: Boolean,
    contentColor: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            maxLines = 1,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = contentColor
        )
        if (isLocked) {
            PadlockIndicatorIcon(
                color = contentColor,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun MiddleMouseWheelIcon(
    color: Color,
    isLocked: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeW = if (isLocked) 2.2.dp.toPx() else 1.8.dp.toPx()
        val stroke = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bodyW = size.width * 0.62f
        val bodyH = size.height * 0.84f
        val bodyLeft = (size.width - bodyW) / 2f
        val bodyTop = (size.height - bodyH) / 2f
        val bodyRadius = CornerRadius(bodyW * 0.48f, bodyW * 0.48f)

        // Contorno del mouse
        drawRoundRect(
            color = color,
            topLeft = Offset(bodyLeft, bodyTop),
            size = Size(bodyW, bodyH),
            cornerRadius = bodyRadius,
            style = stroke
        )

        // Línea horizontal divisoria de los botones superiores
        val dividerY = bodyTop + bodyH * 0.44f
        drawLine(
            color = color.copy(alpha = 0.55f),
            start = Offset(bodyLeft + strokeW * 0.5f, dividerY),
            end = Offset(bodyLeft + bodyW - strokeW * 0.5f, dividerY),
            strokeWidth = 1.2.dp.toPx()
        )

        // Rueda central del mouse (rellena sólida cuando está bloqueado para distinción clara)
        val wheelW = bodyW * 0.24f
        val wheelH = bodyH * 0.28f
        val wheelLeft = (size.width - wheelW) / 2f
        val wheelTop = bodyTop + bodyH * 0.14f
        val wheelRadius = CornerRadius(wheelW / 2f, wheelW / 2f)
        drawRoundRect(
            color = color,
            topLeft = Offset(wheelLeft, wheelTop),
            size = Size(wheelW, wheelH),
            cornerRadius = wheelRadius
        )
    }
}

@Composable
private fun PadlockIndicatorIcon(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeW = 1.7.dp.toPx()
        val bodyTop = size.height * 0.46f
        val bodyH = size.height * 0.46f
        val bodyW = size.width * 0.72f
        val bodyLeft = (size.width - bodyW) / 2f

        // Cuerpo del candado
        drawRoundRect(
            color = color,
            topLeft = Offset(bodyLeft, bodyTop),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        )

        // Arco superior del candado
        val archW = bodyW * 0.58f
        val archH = size.height * 0.42f
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset((size.width - archW) / 2f, size.height * 0.14f),
            size = Size(archW, archH),
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )
    }
}
