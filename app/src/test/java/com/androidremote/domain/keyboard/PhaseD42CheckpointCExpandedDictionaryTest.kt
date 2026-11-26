package com.androidremote.domain.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import kotlin.system.measureNanoTime

/**
 * Pruebas deterministas y medición de rendimiento — Fase D.4.2 Checkpoint C:
 * - Carga real de los activos gzippeados (`assets/dict/es_words.tsv.gz` y `en_words.tsv.gz`, ~48,000 palabras).
 * - Cobertura de palabras comunes en español e inglés (incluyendo todas las solicitadas en Sección 10).
 * - Preservación de tildes, Ñ, mayúsculas, contrato solo-palabras y correcciones multi-candidato.
 * - Medición real de latencia de carga, búsqueda de prefijo y corrección aproximada.
 */
class PhaseD42CheckpointCExpandedDictionaryTest {

    private fun resolveAssetFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath")
        )
        return candidates.first { it.exists() }
    }

    private fun loadExpandedEngine(): Pair<OfflineBilingualPredictionEngine, Double> {
        val engine = OfflineBilingualPredictionEngine()
        val esFile = resolveAssetFile(OfflineBilingualPredictionEngine.ASSET_ES_DICT)
        val enFile = resolveAssetFile(OfflineBilingualPredictionEngine.ASSET_EN_DICT)
        val loadNs = measureNanoTime {
            FileInputStream(esFile).use { es ->
                FileInputStream(enFile).use { en ->
                    engine.loadExpandedDictionaries(es, en)
                }
            }
        }
        return engine to (loadNs / 1_000_000.0)
    }

    @Test
    fun expandedAssetsLoadTensOfThousandsOfWordsAndCoverRequiredSpanishAndEnglishVocabulary() {
        val (engine, loadMs) = loadExpandedEngine()
        assertTrue("Expected expanded dictionary loaded", engine.isExpandedDictionaryLoaded)
        assertTrue("Expected >= 25,000 Spanish entries, got ${engine.spanishVocabularySize}", engine.spanishVocabularySize >= 25_000)
        assertTrue("Expected >= 15,000 English entries, got ${engine.englishVocabularySize}", engine.englishVocabularySize >= 15_000)

        val esConfig = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            nextWordEnabled = true,
            spellingCorrectionEnabled = true,
            phraseSuggestionsEnabled = false
        )

        val requiredSpanishPrefixes = listOf(
            "maravillos" to "maravilloso",
            "conversaci" to "conversación",
            "herramient" to "herramienta",
            "accesibil" to "accesibilidad",
            "computad" to "computadora",
            "configurac" to "configuración",
            "aplicaci" to "aplicación",
            "informaci" to "información",
            "senorit" to "señorita",
            "señorit" to "señorita",
            "necesari" to "necesario",
            "necesitam" to "necesitamos",
            "universid" to "universidad",
            "restauran" to "restaurante"
        )
        for ((prefix, expected) in requiredSpanishPrefixes) {
            val res = engine.suggestForWord(prefix, esConfig, maxSuggestions = 3).map { it.text }
            assertTrue("Expected '$expected' for '$prefix', got $res", res.contains(expected))
            assertTrue(res.all { SingleWordValidator.isSingleWord(it) })
        }

        // Preserve core D.4.1.2 / D.4.2 multi-candidate corrections even with 48,000 words loaded
        val cimo = engine.suggestForWord("cimo", esConfig, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'cómo' for 'cimo', got $cimo", cimo.contains("cómo"))
        assertTrue("Expected 'como' for 'cimo', got $cimo", cimo.contains("como"))
        assertFalse(cimo.contains("ciudad"))

        val hloa = engine.suggestForWord("hloa", esConfig, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'hola' for 'hloa', got $hloa", hloa.contains("hola"))

        val grasias = engine.suggestForWord("grasias", esConfig, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'gracias' for 'grasias', got $grasias", grasias.contains("gracias"))

        val nesesito = engine.suggestForWord("nesesito", esConfig, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'necesito' for 'nesesito', got $nesesito", nesesito.contains("necesito"))

        // English expanded vocabulary
        val enOnly = esConfig.copy(language = PredictionLanguage.ENGLISH_ONLY)
        val enRes = engine.suggestForWord("developm", enOnly, maxSuggestions = 3).map { it.text }
        assertTrue("Expected 'development' in expanded English dict, got $enRes", enRes.contains("development"))

        // Measure lookup and correction latencies over 200 iterations each
        val prefixQueries = listOf("h", "ho", "hol", "sen", "config", "marav", "convers", "accesib", "devel", "compu")
        val prefixNs = measureNanoTime {
            repeat(20) {
                for (q in prefixQueries) {
                    engine.suggestForWord(q, esConfig, maxSuggestions = 3)
                }
            }
        }
        val avgPrefixMs = (prefixNs / 1_000_000.0) / (20 * prefixQueries.size)

        val typoQueries = listOf("cimo", "hloa", "grasias", "nesesito", "estaz", "tambn", "fabor", "helo")
        val typoNs = measureNanoTime {
            repeat(20) {
                for (q in typoQueries) {
                    engine.suggestForWord(q, esConfig, maxSuggestions = 3)
                }
            }
        }
        val avgTypoMs = (typoNs / 1_000_000.0) / (20 * typoQueries.size)

        println(
            "D4.2_PERF | es=${engine.spanishVocabularySize} en=${engine.englishVocabularySize} " +
                "loadMs=${"%.2f".format(loadMs)} avgPrefixMs=${"%.3f".format(avgPrefixMs)} " +
                "avgTypoMs=${"%.3f".format(avgTypoMs)}"
        )

        assertTrue("Average prefix lookup should be fast (< 15 ms), was $avgPrefixMs ms", avgPrefixMs < 15.0)
        assertTrue("Average typo correction should be fast (< 25 ms), was $avgTypoMs ms", avgTypoMs < 25.0)
    }
}
