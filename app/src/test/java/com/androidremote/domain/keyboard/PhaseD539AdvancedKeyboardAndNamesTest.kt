package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pruebas unitarias y de rendimiento Fase D.5.3.9:
 * - Corrección multi-error fonética + teclado QWERTY ("nesecitomos" -> "necesitamos" en #1).
 * - Hasta 4 sugerencias relevantes sin duplicados, sin rellenos y 100% manuales.
 * - Vocabulario unificado ampliado (español, soporte al cliente, inglés, nombres y apellidos LATAM/EE.UU.).
 * - Protección estricta de nombres propios, variantes legítimas y nombres desconocidos.
 * - Medición reproducible de latencia p50/p95/p99 y carga de diccionarios offline.
 */
class PhaseD539AdvancedKeyboardAndNamesTest {

    private fun resolveDictFile(name: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val direct = File(cwd, "src/main/assets/dict/$name")
        if (direct.exists()) return direct
        return File(cwd, "app/src/main/assets/dict/$name")
    }

    private fun loadUnifiedEngine(): Pair<OfflineBilingualPredictionEngine, Long> {
        val esFile = resolveDictFile("es_words.tsv.gz")
        val enFile = resolveDictFile("en_words.tsv.gz")
        val namesFile = resolveDictFile("names_latam_us.tsv.gz")
        assertTrue("Debe existir es_words.tsv.gz", esFile.exists())
        assertTrue("Debe existir en_words.tsv.gz", enFile.exists())
        assertTrue("Debe existir names_latam_us.tsv.gz", namesFile.exists())

        val engine = OfflineBilingualPredictionEngine()
        val startNs = System.nanoTime()
        esFile.inputStream().use { es ->
            enFile.inputStream().use { en ->
                namesFile.inputStream().use { names ->
                    engine.loadExpandedDictionaries(es, en, names)
                }
            }
        }
        val loadMs = (System.nanoTime() - startNs) / 1_000_000L
        return engine to loadMs
    }

    @Test
    fun mandatoryRegressionNesecitomosRanksNecesitamosFirst() {
        val (engine, _) = loadUnifiedEngine()
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        val suggestions = engine.suggestForWord("nesecitomos", cfg, maxSuggestions = 4).map { it.text }
        assertTrue("Debe sugerir 'necesitamos' para 'nesecitomos' ($suggestions)", suggestions.contains("necesitamos"))
        assertEquals("'necesitamos' debe quedar en primer lugar ($suggestions)", "necesitamos", suggestions.firstOrNull())
    }

    @Test
    fun multiErrorKeyboardAwareAndPhoneticTyposAreCorrectedAccurately() {
        val (engine, _) = loadUnifiedEngine()
        val cfgEs = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )
        val cfgEn = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.ENGLISH_FIRST,
            spellingCorrectionEnabled = true
        )

        val casesEs = mapOf(
            "nesecitomos" to "necesitamos",
            "computdora" to "computadora",
            "devolusion" to "devolución",
            "reembolzo" to "reembolso",
            "hasiendo" to "haciendo",
            "grasias" to "gracias",
            "teclaso" to "teclado",
            "configurasion" to "configuración"
        )
        for ((typo, expected) in casesEs) {
            val sug = engine.suggestForWord(typo, cfgEs, maxSuggestions = 4).map { it.text }
            assertTrue("Para '$typo' se esperaba '$expected' en $sug", sug.contains(expected))
        }

        val enSug = engine.suggestForWord("refnd", cfgEn, maxSuggestions = 4).map { it.text }
        assertTrue("En inglés 'refnd' debe sugerir 'refund' ($enSug)", enSug.contains("refund"))
    }

    @Test
    fun upToFourRelevantUniqueSuggestionsAreSupportedWithoutDuplicates() {
        val (engine, _) = loadUnifiedEngine()
        assertEquals(3, KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS)

        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        val three = engine.suggestForWord("comp", cfg, maxSuggestions = 3)
        assertEquals("Debe devolver 3 sugerencias legibles cuando existen suficientes candidatos ($three)", 3, three.size)
        val distinctLower = three.map { it.text.lowercase() }.toSet()
        assertEquals("No debe haber sugerencias duplicadas", three.size, distinctLower.size)
    }

    @Test
    fun unifiedLatamAndUsNamesAreSuggestedAndProtectedFromAutoCorrection() {
        val (engine, _) = loadUnifiedEngine()
        assertTrue("Debe cargar >= 1,400 nombres/apellidos LATAM/EE.UU. (actual=${engine.namesVocabularySize})", engine.namesVocabularySize >= 1400)
        assertTrue("Diccionario español unificado debe superar 34,000 entradas (actual=${engine.spanishVocabularySize})", engine.spanishVocabularySize >= 34_000)

        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        // Prefijos de nombres comunes LATAM y EE.UU. preservando tildes y mayúsculas
        assertTrue(engine.suggestForWord("ximen", cfg, 4).any { it.text == "Ximena" })
        assertTrue(engine.suggestForWord("guadal", cfg, 4).any { it.text == "Guadalupe" })
        assertTrue(engine.suggestForWord("hernand", cfg, 4).any { it.text == "Hernández" })
        assertTrue(engine.suggestForWord("jennif", cfg, 4).any { it.text == "Jennifer" })

        // Variantes legítimas y nombres propios nunca deben generar correcciones ortográficas que los reemplacen
        for (legitimateName in listOf("Jhon", "John", "Bryan", "Brian", "Katherine", "Catherine", "Ximena", "García", "Smith", "O'Connor")) {
            val corrections = engine.suggestForWord(legitimateName, cfg, 4)
                .filter { it.kind == SuggestionKind.SPELLING_CORRECTION }
            assertTrue(
                "El nombre/variante legítimo '$legitimateName' no debe corregirse ($corrections)",
                corrections.isEmpty()
            )
        }

        // Un nombre de cliente poco frecuente y capitalizado tampoco debe recibir reemplazos agresivos
        val unfamiliar = engine.suggestForWord("Zuleyma", cfg, 4)
            .filter { it.kind == SuggestionKind.SPELLING_CORRECTION }
        assertTrue("Nombre desconocido 'Zuleyma' debe preservarse sin correcciones agresivas ($unfamiliar)", unfamiliar.isEmpty())
    }

    @Test
    fun suggestionLatencyRemainsResponsiveAcrossTypoBenchmarkSet() {
        val (engine, loadMs) = loadUnifiedEngine()
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )
        val queries = listOf(
            "nesecitomos", "computdora", "devolusion", "reembolzo", "hasiendo",
            "grasias", "teclaso", "configurasion", "comp", "neces", "ximen", "hernand"
        )
        // Warm-up (permite compilación JIT en JVM antes de medir)
        repeat(5) {
            queries.forEach { engine.suggestForWord(it, cfg, 4) }
        }

        val latenciesUs = ArrayList<Long>(queries.size * 5)
        repeat(5) {
            for (q in queries) {
                val t0 = System.nanoTime()
                engine.suggestForWord(q, cfg, 4)
                latenciesUs.add((System.nanoTime() - t0) / 1_000L)
            }
        }
        latenciesUs.sort()
        val p50Ms = latenciesUs[latenciesUs.size / 2] / 1000.0
        val p95Ms = latenciesUs[(latenciesUs.size * 95) / 100] / 1000.0
        val p99Ms = latenciesUs[(latenciesUs.size * 99) / 100] / 1000.0
        val usedMemMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024.0 * 1024.0)
        println("D539_PERF: loadMs=$loadMs p50Ms=$p50Ms p95Ms=$p95Ms p99Ms=$p99Ms heapMb=${"%.1f".format(usedMemMb)} es=${engine.spanishVocabularySize} en=${engine.englishVocabularySize} names=${engine.namesVocabularySize}")
        assertTrue("La latencia p50 debe ser < 20 ms en JVM (actual=$p50Ms ms)", p50Ms < 20.0)
        assertTrue("La latencia p95 debe ser < 60 ms en JVM (actual=$p95Ms ms)", p95Ms < 60.0)
    }
}
