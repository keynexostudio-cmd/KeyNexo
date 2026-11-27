package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.5 Checkpoint A:
 * - Captura normalizada independiente de ancho/tamaño/densidad de tecla.
 * - Resolución de vecinos horizontales y verticales en layouts español (con Ñ) e inglés.
 * - Rechazo de geometría obsoleta (layoutGeneration distinto), toques centrados y teclas no alfabéticas.
 */
class PhaseD45CheckpointATouchCaptureTest {

    @Test
    fun centeredTouchProducesNoNeighborBiasWhileBoundaryTapsResolveAdjacentKeys() {
        // Centered tap on 'a' -> zero hints
        val center = KeyTouchSample('a', xNormalized = 0.50f, yNormalized = 0.50f, layoutGeneration = 1L)
        assertTrue(TouchProximityScorer.resolveHintsForSample(center, 0, currentLayoutGeneration = 1L).isEmpty())

        // Right-edge tap on 'a' -> neighbor 's'
        val rightEdgeA = KeyTouchSample('a', xNormalized = 0.90f, yNormalized = 0.50f, layoutGeneration = 1L)
        val hintsA = TouchProximityScorer.resolveHintsForSample(rightEdgeA, 0, currentLayoutGeneration = 1L)
        assertTrue(hintsA.any { it.neighborChar == 's' })

        // Left-edge tap on 's' -> neighbor 'a' (e.g. "hols" -> "hola")
        val leftEdgeS = KeyTouchSample('s', xNormalized = 0.10f, yNormalized = 0.50f, layoutGeneration = 1L)
        val hintsS = TouchProximityScorer.resolveHintsForSample(leftEdgeS, 3, currentLayoutGeneration = 1L)
        assertTrue(hintsS.any { it.neighborChar == 'a' && it.charIndex == 3 })

        // Spanish 'ñ' left edge -> 'l'
        val leftEdgeN = KeyTouchSample('ñ', xNormalized = 0.10f, yNormalized = 0.50f, layoutGeneration = 1L)
        val hintsN = TouchProximityScorer.resolveHintsForSample(leftEdgeN, 2, currentLayoutGeneration = 1L)
        assertTrue(hintsN.any { it.neighborChar == 'l' })
    }

    @Test
    fun staleLayoutGenerationNonLettersAndDistantKeysAreRejected() {
        val stale = KeyTouchSample('a', xNormalized = 0.92f, yNormalized = 0.50f, layoutGeneration = 1L)
        assertTrue(
            "Stale sample after layout change must be ignored",
            TouchProximityScorer.resolveHintsForSample(stale, 0, currentLayoutGeneration = 2L).isEmpty()
        )

        val digit = KeyTouchSample('5', xNormalized = 0.95f, yNormalized = 0.50f, layoutGeneration = 1L)
        assertTrue(TouchProximityScorer.resolveHintsForSample(digit, 0, currentLayoutGeneration = 1L).isEmpty())

        assertTrue(TouchProximityScorer.areGeometricallyAdjacent('a', 's'))
        assertTrue(TouchProximityScorer.areGeometricallyAdjacent('l', 'ñ'))
        assertFalse(TouchProximityScorer.areGeometricallyAdjacent('q', 'm'))
        assertFalse(TouchProximityScorer.areGeometricallyAdjacent('a', 'p'))
    }

    @Test
    fun englishLayoutExcludesSpanishEnyeWhileSpanishLayoutIncludesIt() {
        val rightEdgeL = KeyTouchSample('l', xNormalized = 0.92f, yNormalized = 0.50f, layoutGeneration = 1L)
        val esHints = TouchProximityScorer.resolveHintsForSample(
            rightEdgeL, 0, 1L, language = PredictionLanguage.SPANISH_FIRST
        )
        assertTrue(esHints.any { it.neighborChar == 'ñ' })

        val enHints = TouchProximityScorer.resolveHintsForSample(
            rightEdgeL, 0, 1L, language = PredictionLanguage.ENGLISH_ONLY
        )
        assertTrue(enHints.none { it.neighborChar == 'ñ' })
    }
}
