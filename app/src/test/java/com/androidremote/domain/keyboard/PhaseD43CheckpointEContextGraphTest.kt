package com.androidremote.domain.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * Pruebas deterministas — Fase D.4.3 Checkpoint E:
 * - Recurso contextual separado (bigramas/trigramas) cargado desde assets/dict/context_*.tsv.gz.
 * - Estrictamente solo palabras individuales; sin frases ni duplicados.
 */
class PhaseD43CheckpointEContextGraphTest {

    private fun resolveAsset(relative: String): File = listOf(
        File("src/main/assets/$relative"),
        File("app/src/main/assets/$relative")
    ).first { it.exists() }

    @Test
    fun expandedOfflineContextGraphPredictsSingleWordsForSpanishAndEnglish() {
        val engine = OfflineBilingualPredictionEngine()
        val esFile = resolveAsset(OfflineContextGraph.ASSET_CONTEXT_ES)
        val enFile = resolveAsset(OfflineContextGraph.ASSET_CONTEXT_EN)
        FileInputStream(esFile).use { es ->
            FileInputStream(enFile).use { en ->
                engine.loadExpandedContextGraphs(es, en)
            }
        }

        val esCfg = KeyboardPredictionConfig(enabled = true, language = PredictionLanguage.SPANISH_FIRST)
        val afterNecesito = engine.suggestNext(listOf("Necesito"), esCfg, 3).map { it.text }
        assertTrue("Expected 'ayuda' after 'Necesito', got $afterNecesito", afterNecesito.contains("ayuda"))
        assertTrue(afterNecesito.contains("comprar"))
        assertTrue(afterNecesito.all { SingleWordValidator.isSingleWord(it) })

        val afterNecesitoAyuda = engine.suggestNext(listOf("Necesito", "ayuda"), esCfg, 3).map { it.text }
        assertTrue("Expected 'para' after 'Necesito ayuda', got $afterNecesitoAyuda", afterNecesitoAyuda.contains("para"))
        assertTrue(afterNecesitoAyuda.contains("con"))
        assertTrue(afterNecesitoAyuda.all { SingleWordValidator.isSingleWord(it) })

        val enCfg = esCfg.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val afterNeedHelp = engine.suggestNext(listOf("need", "help"), enCfg, 3).map { it.text }
        assertTrue("Expected 'with' after 'need help', got $afterNeedHelp", afterNeedHelp.contains("with"))
        assertTrue(afterNeedHelp.all { SingleWordValidator.isSingleWord(it) })
    }
}
