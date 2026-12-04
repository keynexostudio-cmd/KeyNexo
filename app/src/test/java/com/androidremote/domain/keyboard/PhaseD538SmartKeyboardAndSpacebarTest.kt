package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pruebas unitarias Fase D.5.3.8:
 * - Diccionario español offline ampliado (acentos, ñ/ü, regional Colombia/LATAM, conjugaciones, rendimiento).
 * - Sugerencias ortográficas múltiples exclusivamente manuales (computdora -> computadora, computadoras, computador).
 * - Protección de nombres propios y acrónimos técnicos.
 * - Navegación de cursor en barra espaciadora estilo Gboard con bordes continuos, detención inmediata y generación anti-obsolescencia.
 */
class PhaseD538SmartKeyboardAndSpacebarTest {

    private fun resolveDictFile(name: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val direct = File(cwd, "src/main/assets/dict/$name")
        if (direct.exists()) return direct
        return File(cwd, "app/src/main/assets/dict/$name")
    }

    private fun loadExpandedEngine(): Pair<OfflineBilingualPredictionEngine, Long> {
        val esFile = resolveDictFile("es_words.tsv.gz")
        val enFile = resolveDictFile("en_words.tsv.gz")
        assertTrue("Debe existir es_words.tsv.gz", esFile.exists())
        assertTrue("Debe existir en_words.tsv.gz", enFile.exists())

        val engine = OfflineBilingualPredictionEngine()
        val startNs = System.nanoTime()
        esFile.inputStream().use { esStream ->
            enFile.inputStream().use { enStream ->
                engine.loadExpandedDictionaries(esStream, enStream)
            }
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return engine to elapsedMs
    }

    @Test
    fun expandedSpanishDictionaryLoadsOfflineFastWithAccentsRegionalAndTechTerms() {
        val (engine, loadMs) = loadExpandedEngine()
        assertTrue("Diccionario español ampliado debe superar 33,000 entradas (actual=${engine.spanishVocabularySize})", engine.spanishVocabularySize >= 33_000)
        assertTrue("Diccionario inglés debe mantenerse cargado (actual=${engine.englishVocabularySize})", engine.englishVocabularySize >= 10_000)
        assertTrue("Carga offline debe ser rápida (< 3000 ms en JVM, real=$loadMs ms)", loadMs < 3000L)

        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        // Acentos, ñ, ü, vocabulario regional colombiano/LATAM y términos técnicos/3D
        val probePrefixes = mapOf(
            "pingui" to "pingüino",
            "bilingu" to "bilingüe",
            "verguen" to "vergüenza",
            "accesibil" to "accesibilidad",
            "computad" to "computadora",
            "parquead" to "parqueadero",
            "configura" to "configuración",
            "microcontrol" to "microcontrolador"
        )
        for ((prefix, expected) in probePrefixes) {
            val suggestions = engine.suggestForWord(prefix, cfg, maxSuggestions = 5).map { it.text }
            assertTrue("Para '$prefix' se esperaba '$expected' en $suggestions", suggestions.contains(expected))
        }
    }

    @Test
    fun computdoraProducesMultipleRelevantManualAlternativesIncludingComputadoraComputadorasComputador() {
        val (engine, _) = loadExpandedEngine()
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_ONLY,
            spellingCorrectionEnabled = true
        )

        val suggestions = engine.suggestForWord("computdora", cfg, maxSuggestions = 3).map { it.text }
        assertEquals("computadora", suggestions.firstOrNull())
        assertTrue("Debe incluir múltiples alternativas relevantes (actual=$suggestions)", suggestions.size >= 2)
        assertTrue(
            "Debe incluir 'computadoras' o 'computador' además de 'computadora' (actual=$suggestions)",
            suggestions.contains("computadoras") || suggestions.contains("computador")
        )
    }

    @Test
    fun spellingCorrectionHandlesSubstitutionsInsertionsDeletionsAndTranspositionsManuallyOnly() {
        val (engine, _) = loadExpandedEngine()
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        // Sustitución (grasias -> gracias), transposición (hloa -> hola), inserción (tecladoo -> teclado)
        val sub = engine.suggestForWord("grasias", cfg, maxSuggestions = 3).map { it.text }
        assertTrue("Sustitución 'grasias' debe sugerir 'gracias' ($sub)", sub.contains("gracias"))

        val trans = engine.suggestForWord("hloa", cfg, maxSuggestions = 3).map { it.text }
        assertTrue("Transposición 'hloa' debe sugerir 'hola' ($trans)", trans.contains("hola"))

        val ins = engine.suggestForWord("tecladoo", cfg, maxSuggestions = 3).map { it.text }
        assertTrue("Inserción 'tecladoo' debe sugerir 'teclado' ($ins)", ins.contains("teclado"))

        // Exclusivamente manual: escribir espacio NUNCA auto-reemplaza la palabra original
        val tracker = RemoteTypingContextTracker(engine = engine)
        val coordinator = KeyboardPredictionCoordinator(tracker = tracker)
        coordinator.updateConfig(cfg)
        for (ch in "computdora") {
            coordinator.onTextCommitted(ch.toString())
        }
        val beforeSpace = coordinator.currentSuggestions.map { it.text }
        assertTrue("Debe ofrecer 'computadora' como sugerencia manual ($beforeSpace)", beforeSpace.contains("computadora"))
        assertEquals("computdora", tracker.currentWord)

        // Al pulsar Espacio, no se emite reemplazo automático alguno y la palabra anterior queda tal cual se escribió
        coordinator.onTextCommitted(" ")
        assertEquals("", tracker.currentWord)
        assertEquals("computdora", tracker.lastCommittedWords.lastOrNull())
    }

    @Test
    fun properNamesAndTechnicalAcronymsAreProtectedFromInappropriateSpellingCorrections() {
        val (engine, _) = loadExpandedEngine()
        val cfg = KeyboardPredictionConfig(
            enabled = true,
            language = PredictionLanguage.SPANISH_FIRST,
            spellingCorrectionEnabled = true
        )

        for (protectedTerm in listOf("KeyNexo", "Blender", "USB", "HID", "UART", "CAD")) {
            val corrections = engine.suggestForWord(protectedTerm, cfg, maxSuggestions = 3)
                .filter { it.kind == SuggestionKind.SPELLING_CORRECTION }
            assertTrue(
                "El término protegido '$protectedTerm' no debe generar correcciones indebidas ($corrections)",
                corrections.isEmpty()
            )
        }
    }

    @Test
    fun spacebarGboardNavigationRespectsCenterStopEdgeRepeatAndGenerationSafety() {
        val ctrl = SpacebarCaretGestureController()
        val cfg = SpacebarCaretConfig(enabled = true, sensitivity = SpacebarCaretSensitivity.MEDIUM)

        // 1. Toque normal -> 1 espacio
        ctrl.onTouchDown(initialXNormalized = 0.50f)
        assertTrue("Toque normal debe insertar exactamente un espacio", ctrl.onTouchEnd(wasCancelled = false))

        // 2. Pulsación larga sin arrastre -> sin navegación ni espacios repetidos
        ctrl.onTouchDown(initialXNormalized = 0.50f)
        val genStationary = ctrl.gestureGeneration
        repeat(15) {
            assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.50f, expectedGeneration = genStationary))
        }
        assertFalse(ctrl.navigating)
        assertTrue(ctrl.onTouchEnd(wasCancelled = false))

        // 3. Arrastre horizontal -> navega, borde izquierdo repite, centro detiene, borde derecho repite, soltar detiene
        ctrl.onTouchDown(initialXNormalized = 0.50f)
        val genDrag = ctrl.gestureGeneration
        val enter = ctrl.onHorizontalDrag(deltaDp = -16f, config = cfg, xNormalized = 0.05f)
        assertTrue(enter.isNavigating)
        assertEquals(-1, ctrl.activeEdgeDirection)

        var leftEdgeSteps = 0
        repeat(16) {
            val s = ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.05f, expectedGeneration = genDrag)
            assertTrue(s <= 0)
            leftEdgeSteps += s
        }
        assertTrue("Borde izquierdo debe emitir pasos continuos hacia la izquierda ($leftEdgeSteps)", leftEdgeSteps <= -3)

        // Volver al centro -> detención inmediata sin inercia
        ctrl.onHorizontalDrag(deltaDp = 4f, config = cfg, xNormalized = 0.50f)
        assertEquals(0, ctrl.activeEdgeDirection)
        repeat(10) {
            assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.50f, expectedGeneration = genDrag))
        }

        // Borde derecho -> pasos continuos hacia la derecha
        ctrl.onHorizontalDrag(deltaDp = 4f, config = cfg, xNormalized = 0.95f)
        assertEquals(1, ctrl.activeEdgeDirection)
        var rightEdgeSteps = 0
        repeat(16) {
            val s = ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.95f, expectedGeneration = genDrag)
            assertTrue(s >= 0)
            rightEdgeSteps += s
        }
        assertTrue("Borde derecho debe emitir pasos continuos hacia la derecha ($rightEdgeSteps)", rightEdgeSteps >= 3)

        // Soltar -> nunca inserta espacio extra y cualquier tick obsoleto con genDrag retorna 0
        assertFalse(ctrl.onTouchEnd(wasCancelled = false))
        assertEquals(0, ctrl.activeEdgeDirection)
        assertEquals(0, ctrl.onEdgeHoldTick(25L, cfg, xNormalized = 0.95f, expectedGeneration = genDrag))
    }
}
