package com.androidremote.domain.keyboard

import com.androidremote.domain.input.FnLayerState
import com.androidremote.domain.voice.DictationLanguageMode
import com.androidremote.domain.voice.SpeechErrorDetail
import com.androidremote.domain.voice.VoiceDictationError
import com.androidremote.domain.voice.VoiceDictationPhase
import com.androidremote.domain.voice.VoiceDictationStateMachine
import com.androidremote.domain.voice.VoiceRecognitionCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Pruebas unitarias Fase D.5.3.9.2:
 * 1. Límite de 3 sugerencias legibles como máximo sin pérdida de calidad de ranking.
 * 2. Corrección de errores en la primera letra por vecindad QWERTY ("ficcionario" -> "diccionario")
 *    y preservación de los 6 casos obligatorios en el pipeline real carácter por carácter.
 * 3. Cancelación silenciosa de dictado por voz (sin "Error: NO_MATCH" en cancelación intencional,
 *    preservando errores genuinos, dictado exitoso y rechazo de callbacks tardíos).
 */
class PhaseD5392RefinementsAndSilentCancelTest {

    private fun resolveDictFile(name: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val direct = File(cwd, "src/main/assets/dict/$name")
        if (direct.exists()) return direct
        return File(cwd, "app/src/main/assets/dict/$name")
    }

    private fun buildProductionPipeline(): KeyboardPredictionCoordinator {
        val esPlain = GZIPInputStream(resolveDictFile("es_words.tsv.gz").inputStream()).use { it.readBytes() }
        val enPlain = GZIPInputStream(resolveDictFile("en_words.tsv.gz").inputStream()).use { it.readBytes() }
        val namesPlain = GZIPInputStream(resolveDictFile("names_latam_us.tsv.gz").inputStream()).use { it.readBytes() }
        val engine = OfflineBilingualPredictionEngine()
        engine.loadExpandedDictionaries(
            ByteArrayInputStream(esPlain),
            ByteArrayInputStream(enPlain),
            ByteArrayInputStream(namesPlain)
        )
        val coordinator = KeyboardPredictionCoordinator(RemoteTypingContextTracker(engine = engine))
        coordinator.updateConfig(
            KeyboardPredictionConfig(
                enabled = true,
                language = PredictionLanguage.SPANISH_FIRST,
                nextWordEnabled = true,
                spellingCorrectionEnabled = true
            )
        )
        return coordinator
    }

    private fun typeAndGetVisible(coordinator: KeyboardPredictionCoordinator, word: String): List<WordSuggestion> {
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
    fun allSixMandatoryExamplesIncludingFirstLetterTypoFiccionarioWorkWithMaxThreeSuggestions() {
        assertEquals(3, KeyboardTopRowLayoutSpec.MAX_VISIBLE_SUGGESTIONS)

        val cases = listOf(
            "ficcionario" to "diccionario",
            "devolusion" to "devolución",
            "reembolzo" to "reembolso",
            "ximema" to "Ximena",
            "nesecitomos" to "necesitamos",
            "computdora" to "computadora"
        )

        for ((typed, expected) in cases) {
            val coordinator = buildProductionPipeline()
            val visible = typeAndGetVisible(coordinator, typed)
            val texts = visible.map { it.text }
            assertTrue("Máximo 3 sugerencias legibles ($texts)", visible.size <= 3)
            assertTrue("Para '$typed' se esperaba '$expected' en $texts", texts.contains(expected))
        }
    }

    @Test
    fun intentionalMicrophoneCancellationSuppressesNoMatchWhilePreservingGenuineErrors() {
        val sm = VoiceDictationStateMachine(
            initialCapability = VoiceRecognitionCapability.ON_DEVICE,
            initialLanguageMode = DictationLanguageMode.SPANISH
        )

        // 1. Activación y cancelación inmediata tocando el micrófono sin hablar
        val s1 = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue(s1 > 0L)
        assertEquals(VoiceDictationPhase.LISTENING, sm.state.phase)

        val stopAction = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertEquals(0L, stopAction)
        // SpeechRecognizer dispara ERROR_NO_MATCH (7) tras stopListening() sin voz
        val afterNoMatch = sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(7),
            wasOnDeviceAttempt = true,
            standardRecognizerAvailable = true
        )
        assertEquals("Cancelación intencional debe volver a IDLE sin error", VoiceDictationPhase.IDLE, afterNoMatch.phase)
        assertNull("No debe mostrar error NO_SPEECH tras cancelar", afterNoMatch.error)
        assertNull("No debe mostrar lastErrorDetail ERROR_NO_MATCH tras cancelar", afterNoMatch.lastErrorDetail)

        // 2. Callback tardío de s1 después de iniciar nueva sesión s2 es ignorado
        val s2 = sm.onMicrophoneButtonTapped(hasAudioPermission = true)
        assertTrue(s2 > s1)
        val afterStale = sm.onRecognitionErrorDetail(
            sessionId = s1,
            detail = SpeechErrorDetail.fromAndroidErrorCode(7),
            wasOnDeviceAttempt = true,
            standardRecognizerAvailable = true
        )
        assertEquals(VoiceDictationPhase.LISTENING, afterStale.phase)
        assertNull(afterStale.error)

        // 3. Dictado exitoso sigue funcionando normalmente
        val finalState = sm.onFinalResult(s2, "hola mundo")
        assertEquals(VoiceDictationPhase.REVIEW, finalState.phase)
        assertEquals("hola mundo", finalState.draftTranscript)
        assertNull(finalState.error)

        // 4. Error genuino de permiso denegado NO se suprime
        sm.discardAndClose()
        val blocked = sm.onMicrophoneButtonTapped(hasAudioPermission = false)
        assertEquals(-1L, blocked)
        assertEquals(VoiceDictationPhase.ERROR, sm.state.phase)
        assertEquals(VoiceDictationError.PERMISSION_DENIED, sm.state.error)
    }
}
