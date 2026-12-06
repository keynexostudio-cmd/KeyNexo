package com.androidremote.domain.input

import com.androidremote.domain.model.MouseButton
import com.androidremote.domain.model.MouseButtonAction
import com.androidremote.domain.model.MouseHoldState

/**
 * Borde horizontal en el que se ubica la franja vertical de desplazamiento del trackpad.
 */
enum class ScrollStripSide {
    RIGHT,
    LEFT
}

/**
 * Política pura y compartida para el Modo zurdo (Fase D.5.5.0).
 *
 * Centraliza:
 * 1. La ubicación de la franja vertical de scroll (borde derecho por defecto; borde izquierdo en modo zurdo)
 *    sin invertir la dirección del scroll ni los ejes del cursor.
 * 2. El mapeo lógico de botones visibles del mouse (IZQUIERDO <-> DERECHO en modo zurdo; CENTRAL intacto)
 *    antes de llegar a cualquier transporte (Wi-Fi, USB Tethering, Bluetooth HID o ESP32-S3 USB HID),
 *    sin renombrar ni reposicionar los botones visuales en pantalla.
 * 3. La reconciliación segura de botones retenidos/bloqueados al alternar el modo.
 */
object LeftHandedModePolicy {

    /**
     * Ancho real configurado de la columna lateral de scroll y navegación en [TrackpadSurface].
     */
    const val SCROLL_STRIP_WIDTH_DP: Float = 42f

    fun resolveScrollStripSide(leftHandedMode: Boolean): ScrollStripSide =
        if (leftHandedMode) ScrollStripSide.LEFT else ScrollStripSide.RIGHT

    /**
     * Determina si una coordenada horizontal [touchXPx] cae dentro de la franja activa de scroll
     * usando el ancho medido real [totalWidthPx] y el ancho de franja [stripWidthPx].
     */
    fun isPointInScrollStrip(
        touchXPx: Float,
        totalWidthPx: Float,
        stripWidthPx: Float,
        leftHandedMode: Boolean
    ): Boolean {
        if (totalWidthPx <= 0f || stripWidthPx <= 0f) return false
        val effectiveStripWidth = stripWidthPx.coerceAtMost(totalWidthPx)
        return when (resolveScrollStripSide(leftHandedMode)) {
            ScrollStripSide.RIGHT -> touchXPx >= (totalWidthPx - effectiveStripWidth) && touchXPx <= totalWidthPx
            ScrollStripSide.LEFT -> touchXPx >= 0f && touchXPx <= effectiveStripWidth
        }
    }

    /**
     * Traduce el botón visible pulsado en [MouseButtonBar] al botón lógico del mouse
     * transmitido a Windows / Bluetooth HID / ESP32-S3 USB HID.
     */
    fun mapVisualMouseButton(
        visualButton: MouseButton,
        leftHandedMode: Boolean
    ): MouseButton {
        if (!leftHandedMode) return visualButton
        return when (visualButton) {
            MouseButton.LEFT -> MouseButton.RIGHT
            MouseButton.RIGHT -> MouseButton.LEFT
            MouseButton.MIDDLE -> MouseButton.MIDDLE
        }
    }

    /**
     * Determina si el botón visible dado corresponde al botón lógico actualmente bloqueado en [holdState],
     * de modo que el indicador de candado acompañe al botón que el usuario mantuvo presionado.
     */
    fun isVisualMouseButtonLocked(
        visualButton: MouseButton,
        holdState: MouseHoldState,
        leftHandedMode: Boolean
    ): Boolean = when (mapVisualMouseButton(visualButton, leftHandedMode)) {
        MouseButton.LEFT -> holdState.isLeftButtonLocked
        MouseButton.MIDDLE -> holdState.isMiddleButtonHeld
        MouseButton.RIGHT -> holdState.isRightButtonLocked
    }

    /**
     * Devuelve la lista determinista de botones lógicos actualmente retenidos en [holdState]
     * que deben recibir un evento UP antes de cambiar de modo para evitar estados atascados.
     */
    fun heldLogicalButtonsToRelease(holdState: MouseHoldState): List<MouseButton> = buildList(3) {
        if (holdState.isLeftButtonLocked) add(MouseButton.LEFT)
        if (holdState.isMiddleButtonHeld) add(MouseButton.MIDDLE)
        if (holdState.isRightButtonLocked) add(MouseButton.RIGHT)
    }

    /**
     * Reconcilia un cambio de modo zurdo emitiendo UP para cualquier botón lógico retenido
     * y retornando un [MouseHoldState] completamente limpio.
     */
    fun reconcileModeToggle(
        currentHoldState: MouseHoldState,
        emitButtonEvent: (MouseButton, MouseButtonAction) -> Unit
    ): MouseHoldState {
        val heldButtons = heldLogicalButtonsToRelease(currentHoldState)
        for (button in heldButtons) {
            emitButtonEvent(button, MouseButtonAction.UP)
        }
        return MouseHoldState()
    }
}
