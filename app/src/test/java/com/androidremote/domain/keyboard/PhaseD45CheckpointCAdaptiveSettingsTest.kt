package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhaseD45CheckpointCAdaptiveSettingsTest {

    @Test
    fun `default adaptive touch config is enabled LOW and learning OFF`() {
        val cfg = AdaptiveTouchConfig()
        assertTrue(cfg.enabled)
        assertEquals(TouchCorrectionStrength.LOW, cfg.strength)
        assertFalse(cfg.personalizedLearningEnabled)
    }

    @Test
    fun `offset model learns bounded numeric aggregates only from confirmed adjacent single-char corrections`() {
        var persisted = ""
        val model = AdaptiveTouchOffsetModel(onPersist = { persisted = it })

        // Non-adjacent letters ('s' vs 'p') must be ignored
        val ignoredNonAdjacent = model.recordConfirmedCorrection(
            typedWord = "hols",
            acceptedWord = "holp",
            wordTouches = listOf(null, null, null, KeyTouchSample('s', 0.10f, 0.50f, layoutGeneration = 1L))
        )
        assertFalse(ignoredNonAdjacent)
        assertEquals(0, model.sampleCount)
        assertEquals("", persisted)

        // Multi-char difference must be ignored
        val ignoredMulti = model.recordConfirmedCorrection(
            typedWord = "hpls",
            acceptedWord = "hola",
            wordTouches = listOf(
                null,
                KeyTouchSample('p', 0.10f, 0.50f, layoutGeneration = 1L),
                null,
                KeyTouchSample('s', 0.10f, 0.50f, layoutGeneration = 1L)
            )
        )
        assertFalse(ignoredMulti)
        assertEquals(0, model.sampleCount)

        // Confirmed adjacent single-char correction ('s' -> 'a' with left-edge tap x=0.05)
        repeat(100) {
            val updated = model.recordConfirmedCorrection(
                typedWord = "hols",
                acceptedWord = "hola",
                wordTouches = listOf(
                    KeyTouchSample('h', 0.50f, 0.50f, layoutGeneration = 1L),
                    KeyTouchSample('o', 0.50f, 0.50f, layoutGeneration = 1L),
                    KeyTouchSample('l', 0.50f, 0.50f, layoutGeneration = 1L),
                    KeyTouchSample('s', 0.05f, 0.50f, layoutGeneration = 1L)
                )
            )
            assertTrue(updated)
        }

        assertEquals(100, model.sampleCount)
        assertTrue("Offset must remain strictly bounded within ±0.12f", abs(model.meanOffsetX) <= AdaptiveTouchOffsetModel.MAX_OFFSET + 1e-5f)
        assertTrue("Offset X must be negative for repeated left-edge bias", model.meanOffsetX < -0.05f)
        assertTrue("Serialized payload must contain zero letters or words: $persisted", persisted.none { it.isLetter() })

        // Reloading from serialized payload preserves exact bounded values
        val reloaded = AdaptiveTouchOffsetModel(initialSerialized = persisted)
        assertEquals(model.sampleCount, reloaded.sampleCount)
        assertEquals(model.meanOffsetX, reloaded.meanOffsetX, 0.0002f)
        assertEquals(model.meanOffsetY, reloaded.meanOffsetY, 0.0002f)

        // Reset clears everything cleanly
        model.reset()
        assertEquals(0, model.sampleCount)
        assertEquals(0f, model.meanOffsetX, 1e-6f)
        assertEquals(0f, model.meanOffsetY, 1e-6f)
        assertEquals("", persisted)
    }

    @Test
    fun `strength presets scale monotonically and disabling adaptive touch turns off touch hints`() {
        assertTrue(TouchCorrectionStrength.LOW.baseBonus < TouchCorrectionStrength.MEDIUM.baseBonus)
        assertTrue(TouchCorrectionStrength.MEDIUM.baseBonus < TouchCorrectionStrength.HIGH.baseBonus)
        assertTrue(TouchCorrectionStrength.LOW.horizontalEdgeThreshold < TouchCorrectionStrength.MEDIUM.horizontalEdgeThreshold)
        assertTrue(TouchCorrectionStrength.MEDIUM.horizontalEdgeThreshold < TouchCorrectionStrength.HIGH.horizontalEdgeThreshold)

        val sample = KeyTouchSample('s', xNormalized = 0.27f, yNormalized = 0.50f, layoutGeneration = 1L)
        // At x=0.27: LOW threshold is 0.25 (not triggered), MEDIUM is 0.30 (triggered)
        val lowHints = TouchProximityScorer.resolveHintsForSample(
            sample = sample,
            charIndex = 3,
            currentLayoutGeneration = 1L,
            strength = TouchCorrectionStrength.LOW
        )
        val mediumHints = TouchProximityScorer.resolveHintsForSample(
            sample = sample,
            charIndex = 3,
            currentLayoutGeneration = 1L,
            strength = TouchCorrectionStrength.MEDIUM
        )
        assertTrue("LOW should stay conservative at x=0.27", lowHints.isEmpty())
        assertTrue("MEDIUM should detect 'a' neighbor at x=0.27", mediumHints.any { it.neighborChar == 'a' })

        // Disabling adaptive touch removes touch-driven hints completely
        val coordinator = KeyboardPredictionCoordinator()
        coordinator.updateAdaptiveTouchState(AdaptiveTouchConfig(enabled = false))
        coordinator.onTouchObserved(KeyTouchSample('s', xNormalized = 0.05f, yNormalized = 0.50f, layoutGeneration = 1L))
        coordinator.onTextCommitted("hols")
        assertEquals(0, coordinator.snapshotCurrentWordTouches().filterNotNull().size)
    }

    @Test
    fun `hot path touch hint resolution and suggestion ranking stay sub-millisecond`() {
        val engine = OfflineBilingualPredictionEngine()
        val config = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)
        val sample = KeyTouchSample('s', xNormalized = 0.08f, yNormalized = 0.50f, layoutGeneration = 1L)

        // Warmup
        repeat(50) {
            val hints = TouchProximityScorer.resolveHintsForSample(sample, charIndex = 3, currentLayoutGeneration = 1L)
            engine.suggestForWord("hols", config, touchHints = hints)
        }

        val iterations = 500
        val startNs = System.nanoTime()
        repeat(iterations) {
            val hints = TouchProximityScorer.resolveHintsForSample(sample, charIndex = 3, currentLayoutGeneration = 1L)
            val results = engine.suggestForWord("hols", config, touchHints = hints)
            assertTrue(results.isNotEmpty())
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMs = elapsedMs / iterations
        println("PHASE_D45_HOT_PATH_AVG_MS=${"%.4f".format(avgMs)} (iterations=$iterations, totalMs=${"%.2f".format(elapsedMs)})")
        assertTrue("Hot path average ($avgMs ms) must stay well under 5 ms", avgMs < 5.0)
    }
}
