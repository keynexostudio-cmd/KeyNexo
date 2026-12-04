package com.androidremote.domain.keyboard

import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.model.KeyboardSize

/**
 * Modo determinista de visualización de la banda superior integrada en la fila numérica (Fase D.4.1).
 *
 * Precedencia estricta:
 * 1. [SYMBOLS] si el teclado está en modo símbolos.
 * 2. [FN_LAYER] si la capa Fn (ONE_SHOT o LOCKED) está activa.
 * 3. [SUGGESTIONS] si hay sugerencias disponibles en modo normal.
 * 4. [FUNCTION_LABELS] si no hay sugerencias y están habilitadas las etiquetas F1..F10.
 * 5. [RESERVED_EMPTY] espacio reservado de idéntica altura cuando no aplica lo anterior.
 *
 * En todos los modos, la altura total de la fila permanece estrictamente constante para que el
 * trackpad superior/inferior nunca cambie de tamaño.
 */
enum class TopRowBandMode {
    SYMBOLS,
    FN_LAYER,
    SUGGESTIONS,
    FUNCTION_LABELS,
    RESERVED_EMPTY
}

/**
 * Geometría vertical fija de la fila numérica con banda superior integrada.
 * Garantiza zonas táctiles estrictamente disjuntas entre sugerencias (banda superior) y
 * dígitos 1..0 (banda inferior) mediante [interBandGapDp] > 0.
 */
data class TopRowGeometrySpec(
    val upperStripHeightDp: Int,
    val interBandGapDp: Int,
    val lowerKeysHeightDp: Int
) {
    val totalHeightDp: Int
        get() = upperStripHeightDp + interBandGapDp + lowerKeysHeightDp

    val upperStripTopDp: Int
        get() = 0

    val upperStripBottomDp: Int
        get() = upperStripHeightDp

    val lowerKeysTopDp: Int
        get() = upperStripHeightDp + interBandGapDp

    val lowerKeysBottomDp: Int
        get() = totalHeightDp

    val hasNonOverlappingHitZones: Boolean
        get() = upperStripHeightDp > 0 &&
            lowerKeysHeightDp > 0 &&
            interBandGapDp > 0 &&
            upperStripBottomDp < lowerKeysTopDp
}

/**
 * Contrato de geometría y precedencia para la franja integrada de sugerencias (Fase D.4.1 Checkpoint A).
 */
object KeyboardTopRowLayoutSpec {
    const val MAX_VISIBLE_SUGGESTIONS: Int = 4

    fun geometryFor(keyboardSize: KeyboardSize): TopRowGeometrySpec = when (keyboardSize) {
        KeyboardSize.NORMAL -> TopRowGeometrySpec(
            upperStripHeightDp = 26,
            interBandGapDp = 2,
            lowerKeysHeightDp = 34
        )
        KeyboardSize.LARGE -> TopRowGeometrySpec(
            upperStripHeightDp = 28,
            interBandGapDp = 2,
            lowerKeysHeightDp = 39
        )
        KeyboardSize.EXTRA_LARGE -> TopRowGeometrySpec(
            upperStripHeightDp = 30,
            interBandGapDp = 2,
            lowerKeysHeightDp = 42
        )
    }

    fun resolveUpperBandMode(
        symbolsMode: Boolean,
        fnState: FnLayerState,
        suggestions: List<WordSuggestion>,
        showSecondaryFnLabels: Boolean
    ): TopRowBandMode = when {
        symbolsMode -> TopRowBandMode.SYMBOLS
        fnState != FnLayerState.OFF -> TopRowBandMode.FN_LAYER
        suggestions.isNotEmpty() -> TopRowBandMode.SUGGESTIONS
        showSecondaryFnLabels -> TopRowBandMode.FUNCTION_LABELS
        else -> TopRowBandMode.RESERVED_EMPTY
    }

    fun visibleSuggestions(
        symbolsMode: Boolean,
        fnState: FnLayerState,
        suggestions: List<WordSuggestion>
    ): List<WordSuggestion> {
        if (symbolsMode || fnState != FnLayerState.OFF) return emptyList()
        return suggestions
            .filter { SingleWordValidator.isSingleWord(it.text) }
            .take(MAX_VISIBLE_SUGGESTIONS)
    }
}
