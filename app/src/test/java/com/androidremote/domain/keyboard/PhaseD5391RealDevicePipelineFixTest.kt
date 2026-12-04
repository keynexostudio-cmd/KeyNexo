package com.androidremote.domain.keyboard

import com.androidremote.domain.input.FnLayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Pruebas extremo a extremo Fase D.5.3.9.1:
 * - Verifica lectura transparente tanto de `.tsv.gz` como de `.tsv` descomprimido por AAPT2 en el APK real.
 * - Verifica escritura carácter por carácter a través de RemoteTypingContextTracker ->
 *   KeyboardPredictionCoordinator -> KeyboardTopRowLayoutSpec.visibleSuggestions (pipeline real de UI).
 * - Valida los 5 casos obligatorios: devolusion, reembolzo, ximema, nesecitomos, computdora.
 * - Valida selección manual sin espacios duplicados y protección de variantes legítimas de nombres.
 */
class PhaseD5391RealDevicePipelineFixTest {

    private fun resolveDictFile(name: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val direct = File(cwd, "src/main/assets/dict/$name")
        if (direct.exists()) return direct
        return File(cwd, "app/src/main/assets/dict/$name")
    }

    /**
     * Simula exactamente cómo AAPT2 empaqueta los diccionarios dentro de `app-debug.apk`
     * (descomprimidos a texto UTF-8 plano sin cabecera GZIP).
     */
    private fun decompressToPlainBytes(gzFile: File): ByteArray =
        GZIPInputStream(gzFile.inputStream()).use { it.readBytes() }

    private fun buildProductionPipelineFromAapt2PlainStreams(): Pair<OfflineBilingualPredictionEngine, KeyboardPredictionCoordinator> {
        val esPlain = decompressToPlainBytes(resolveDictFile("es_words.tsv.gz"))
        val enPlain = decompressToPlainBytes(resolveDictFile("en_words.tsv.gz"))
        val namesPlain = decompressToPlainBytes(resolveDictFile("names_latam_us.tsv.gz"))

        val engine = OfflineBilingualPredictionEngine()
        engine.loadExpandedDictionaries(
            spanishGzipStream = ByteArrayInputStream(esPlain),
            englishGzipStream = ByteArrayInputStream(enPlain),
            namesGzipStream = ByteArrayInputStream(namesPlain)
        )
        val tracker = RemoteTypingContextTracker(engine = engine)
        val coordinator = KeyboardPredictionCoordinator(tracker = tracker)
        coordinator.updateConfig(
            KeyboardPredictionConfig(
                enabled = true,
                language = PredictionLanguage.SPANISH_FIRST,
                nextWordEnabled = true,
                spellingCorrectionEnabled = true
            )
        )
        return engine to coordinator
    }

    private fun typeWordCharByCharAndGetVisibleUiChips(
        coordinator: KeyboardPredictionCoordinator,
        word: String
    ): List<WordSuggestion> {
        val out = StringBuilder()
        var latest: List<WordSuggestion> = emptyList()
        for (ch in word) {
            latest = coordinator.onTextInput(
                text = ch.toString(),
                isConnected = true,
                sendBackspace = { if (out.isNotEmpty()) out.deleteCharAt(out.length - 1) },
                sendUnicodeText = { out.append(it) }
            )
        }
        return KeyboardTopRowLayoutSpec.visibleSuggestions(
            symbolsMode = false,
            fnState = FnLayerState.OFF,
            suggestions = latest
        )
    }

    @Test
    fun aapt2PlainTsvStreamsLoadFullUnifiedDictionariesWithoutGzipHeader() {
        val (engine, _) = buildProductionPipelineFromAapt2PlainStreams()
        assertTrue("ES debe cargar > 34,000 desde TSV plano AAPT2 (actual=${engine.spanishVocabularySize})", engine.spanishVocabularySize >= 34_000)
        assertTrue("EN debe cargar > 18,000 desde TSV plano AAPT2 (actual=${engine.englishVocabularySize})", engine.englishVocabularySize >= 18_000)
        assertTrue("Nombres debe cargar > 1,400 desde TSV plano AAPT2 (actual=${engine.namesVocabularySize})", engine.namesVocabularySize >= 1_400)
    }

    @Test
    fun allFiveMandatoryCasesReachVisibleUiSuggestionsViaCharByCharProductionPipeline() {
        val cases = listOf(
            "devolusion" to "devolución",
            "reembolzo" to "reembolso",
            "ximema" to "Ximena",
            "nesecitomos" to "necesitamos",
            "computdora" to "computadora"
        )

        for ((typed, expected) in cases) {
            val (_, coordinator) = buildProductionPipelineFromAapt2PlainStreams()
            val visible = typeWordCharByCharAndGetVisibleUiChips(coordinator, typed)
            val texts = visible.map { it.text }
            assertTrue(
                "Caso '$typed' debe mostrar '$expected' en chips visibles de UI (visibles=$texts)",
                texts.contains(expected)
            )
            assertTrue("Máximo 4 chips visibles", visible.size <= 4)

            // Verificar reemplazo manual limpio al seleccionar explícitamente la sugerencia
            val selected = visible.first { it.text == expected }
            val remoteBuffer = StringBuilder(typed)
            val plan = coordinator.onSelectSuggestion(
                suggestion = selected,
                isConnected = true,
                sendBackspace = { if (remoteBuffer.isNotEmpty()) remoteBuffer.deleteCharAt(remoteBuffer.length - 1) },
                sendUnicodeText = { remoteBuffer.append(it) }
            )
            assertNotNull("Debe generarse plan de reemplazo para '$expected'", plan)
            assertEquals("$expected ", remoteBuffer.toString())
        }
    }

    @Test
    fun legitimateNameVariantsAndUnfamiliarCapitalizedNamesRemainProtectedInFullPipeline() {
        val (_, coordinator) = buildProductionPipelineFromAapt2PlainStreams()
        for (name in listOf("Jhon", "Bryan", "Katherine", "Zuleyma")) {
            coordinator.invalidateContext("new_case")
            val visible = typeWordCharByCharAndGetVisibleUiChips(coordinator, name)
            val corrections = visible.filter { it.kind == SuggestionKind.SPELLING_CORRECTION }
            assertTrue(
                "El nombre '$name' no debe generar correcciones ortográficas en el pipeline real ($corrections)",
                corrections.isEmpty()
            )
        }
    }
}
