package com.androidremote.domain.keyboard

import com.androidremote.domain.hid.HidDescriptor
import com.androidremote.domain.hid.HidKeyboardLayout
import com.androidremote.domain.hid.HidKeyboardLayoutMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas deterministas — Fase D.4.4.1 Checkpoint A:
 * - Aceptación fiable de sugerencias con Shift OFF, Shift ONE_SHOT ("Señorita") y Shift LOCKED ("SEÑORITA").
 * - Exactamente un espacio final por sugerencia aceptada y guarda contra disparos duplicados en el mismo gesto.
 * - Integridad de trazado Bluetooth HID para texto capitalizado + espacio final.
 */
class PhaseD441CheckpointAShiftSafetyTest {

    @Test
    fun shiftOneShotAndLockedSuggestionAcceptanceInsertsExactWordAndSingleSpace() {
        var nowMs = 1000L
        val engine = OfflineBilingualPredictionEngine()
        val tracker = RemoteTypingContextTracker(engine)
        val coord = KeyboardPredictionCoordinator(tracker, clockMs = { nowMs })
        coord.updateConfig(
            KeyboardPredictionConfig(
                enabled = true,
                language = PredictionLanguage.SPANISH_FIRST,
                nextWordEnabled = true,
                spellingCorrectionEnabled = true,
                phraseSuggestionsEnabled = false
            )
        )

        val win = StringBuilder()
        val bs: () -> Unit = { if (win.isNotEmpty()) win.deleteCharAt(win.length - 1) }
        val send: (String) -> Unit = { win.append(it) }

        // 1. Type lowercase "sen", then activate Shift ONE_SHOT -> select "Señorita"
        coord.onTextInput("sen", true, bs, send)
        coord.updateShiftMode(KeyboardShiftMode.ONE_SHOT)
        val titleSuggestion = coord.currentSuggestions.first { it.text == "Señorita" }
        val plan1 = coord.onSelectSuggestion(titleSuggestion, true, bs, send)
        coord.updateShiftMode(KeyboardShiftMode.OFF)

        assertNotNull(plan1)
        assertEquals("Señorita ", win.toString())
        assertEquals(1, win.count { it == ' ' })

        // Immediate duplicate tap within 120ms is safely ignored (zero extra spaces!)
        nowMs += 30L
        val dup = coord.onSelectSuggestion(titleSuggestion, true, bs, send)
        assertNull(dup)
        assertEquals("Señorita ", win.toString())

        // 2. Shift LOCKED -> select "CÓMO"
        nowMs += 200L
        coord.updateShiftMode(KeyboardShiftMode.LOCKED)
        val upperNext = coord.currentSuggestions.first { it.text == "CÓMO" }
        val plan2 = coord.onSelectSuggestion(upperNext, true, bs, send)
        assertNotNull(plan2)
        assertEquals("Señorita CÓMO ", win.toString())
        assertEquals(2, win.count { it == ' ' })
    }

    @Test
    fun bluetoothHidMappingProducesValidKeyStrokesForCapitalizedWordWithSingleSpace() {
        val strokes = HidKeyboardLayoutMapper.mapUnicodeText("Señorita ", HidKeyboardLayout.ES_LATAM)
        assertTrue(strokes.isNotEmpty())
        assertEquals(HidDescriptor.MOD_LEFT_SHIFT, strokes.first().modifierMask)
        // Last stroke must be a single SPACE (0x2C) with no modifiers held
        assertEquals(0x2C, strokes.last().usageId)
        assertEquals(0, strokes.last().modifierMask)
        assertEquals(1, strokes.count { it.usageId == 0x2C })
    }
}
