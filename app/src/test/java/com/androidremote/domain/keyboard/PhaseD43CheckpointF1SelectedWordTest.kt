package com.androidremote.domain.keyboard

import com.androidremote.data.transport.ConnectionChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * Pruebas deterministas — Fase D.4.3 Checkpoint F1:
 * - Elegibilidad por transporte (fallo cerrado en Bluetooth HID unidireccional y receptores sin capacidad).
 * - Rechazo estricto de campos de contraseña, texto multilínea, selecciones largas y múltiples palabras.
 * - Corrección y completado de palabra seleccionada ("recomendasion" -> "recomendación", "recomen" -> "recomendación")
 *   sin espacio final ni alteración de puntuación vecina, y rechazo de tokens obsoletos (stale selection).
 */
class PhaseD43CheckpointF1SelectedWordTest {

    private fun createInspector(): SelectedWordInspector {
        val engine = OfflineBilingualPredictionEngine()
        val esDict = listOf(
            File("src/main/assets/${OfflineBilingualPredictionEngine.ASSET_ES_DICT}"),
            File("app/src/main/assets/${OfflineBilingualPredictionEngine.ASSET_ES_DICT}")
        ).first { it.exists() }
        val enDict = listOf(
            File("src/main/assets/${OfflineBilingualPredictionEngine.ASSET_EN_DICT}"),
            File("app/src/main/assets/${OfflineBilingualPredictionEngine.ASSET_EN_DICT}")
        ).first { it.exists() }
        FileInputStream(esDict).use { es ->
            FileInputStream(enDict).use { en ->
                engine.loadExpandedDictionaries(es, en)
            }
        }
        val edu = EducationalDictionaryRepository()
        return SelectedWordInspector(engine, edu)
    }

    @Test
    fun failsClosedOnBluetoothHidUnsupportedReceiverPasswordAndInvalidSelections() {
        val inspector = createInspector()

        assertEquals(
            SelectedWordUnavailableReason.BLUETOOTH_HID_UNIDIRECTIONAL,
            inspector.checkTransportEligibility(true, ConnectionChannel.BLUETOOTH, true)
        )
        assertEquals(
            SelectedWordUnavailableReason.RECEIVER_CAPABILITY_UNSUPPORTED,
            inspector.checkTransportEligibility(true, ConnectionChannel.WIFI, false)
        )
        assertNull(inspector.checkTransportEligibility(true, ConnectionChannel.WIFI, true))

        assertEquals(
            SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.PASSWORD_OR_PROTECTED_FIELD),
            inspector.validateReceivedSelection("secreto", "tok1", isPasswordOrProtectedField = true)
        )
        assertEquals(
            SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.MULTILINE_OR_TOO_LONG),
            inspector.validateReceivedSelection("linea1\nlinea2", "tok2", isPasswordOrProtectedField = false)
        )
        assertEquals(
            SelectedWordInspectionResult.Unavailable(SelectedWordUnavailableReason.NOT_SINGLE_WORD),
            inspector.validateReceivedSelection("dos palabras", "tok3", isPasswordOrProtectedField = false)
        )
    }

    @Test
    fun selectedWordCorrectionCompletionEducationAndStaleTokenRejectionWorkSafely() {
        val inspector = createInspector()
        val cfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)

        // 1. Misspelled selected word: "recomendasion" -> suggests "recomendación"
        val sel1 = inspector.validateReceivedSelection("recomendasion", "tok-100", false) as SelectedWordInspectionResult.Available
        val review1 = inspector.buildReview(sel1, cfg)
        val rec = review1.suggestions.firstOrNull { it.text == "recomendación" }
        assertNotNull("Expected 'recomendación' for 'recomendasion', got ${review1.suggestions}", rec)

        // Valid token produces single-word replacement WITHOUT trailing space
        val plan = inspector.buildScopedReplacement(review1, rec!!, currentActiveToken = "tok-100")
        assertNotNull(plan)
        assertEquals("recomendación", plan!!.replacementWord)
        assertTrue(SingleWordValidator.isSingleWord(plan.replacementWord))

        // Stale token is strictly rejected
        assertNull(inspector.buildScopedReplacement(review1, rec, currentActiveToken = "tok-999"))

        // 2. Unfinished selected word: "recomen" -> suggests "recomendación"
        val sel2 = inspector.validateReceivedSelection("recomen", "tok-200", false) as SelectedWordInspectionResult.Available
        val review2 = inspector.buildReview(sel2, cfg)
        assertTrue(review2.suggestions.any { it.text == "recomendación" })

        // 3. Known word: "cómo" -> educational explanation available without forcing replacement
        val sel3 = inspector.validateReceivedSelection("cómo", "tok-300", false) as SelectedWordInspectionResult.Available
        val review3 = inspector.buildReview(sel3, cfg)
        assertTrue(review3.isKnownWord)
        assertNotNull(review3.educationalEntry)
        assertEquals("cómo", review3.educationalEntry!!.headword)
    }
}
