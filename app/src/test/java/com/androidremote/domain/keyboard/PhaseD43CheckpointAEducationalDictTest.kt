package com.androidremote.domain.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * Pruebas deterministas — Fase D.4.3 Checkpoint A:
 * - Capa separada de diccionario educativo con definiciones, uso, ejemplos, confusiones y consejos.
 * - Distinción exacta de tildes ("cómo" vs "como").
 * - Integridad de activos comprimidos y retorno limpio null cuando no existe definición verificada.
 */
class PhaseD43CheckpointAEducationalDictTest {

    private fun resolveAsset(relative: String): File = listOf(
        File("src/main/assets/$relative"),
        File("app/src/main/assets/$relative")
    ).first { it.exists() }

    @Test
    fun educationalDictionaryLoadsAssetsDistinguishesAccentsAndHandlesUnknownWordsCleanly() {
        val repo = EducationalDictionaryRepository()
        val esFile = resolveAsset(EducationalDictionaryRepository.ASSET_EDUCATIONAL_ES)
        val enFile = resolveAsset(EducationalDictionaryRepository.ASSET_EDUCATIONAL_EN)
        val licFile = resolveAsset("dict/LICENSE-EducationalDictionary.txt")
        assertTrue("Educational dictionary license file must exist", licFile.exists())

        FileInputStream(esFile).use { es ->
            FileInputStream(enFile).use { en ->
                repo.loadFromGzipStreams(es, en)
            }
        }
        assertTrue(repo.isExpandedLoaded)
        assertTrue("Expected >= 50 verified educational entries, got ${repo.entryCount}", repo.entryCount >= 50)

        // Exact accent contrast: cómo vs como
        val comoAccented = repo.lookup("cómo")
        assertNotNull(comoAccented)
        assertEquals("cómo", comoAccented!!.headword)
        assertTrue(comoAccented.examples.isNotEmpty())
        assertNotNull(comoAccented.writingTip)
        assertNotNull(comoAccented.confusedWith)

        val comoPlain = repo.lookup("como")
        assertNotNull(comoPlain)
        assertEquals("como", comoPlain!!.headword)

        // Expanded asset entries (Spanish & English)
        assertNotNull(repo.lookup("accesibilidad"))
        assertNotNull(repo.lookup("recomendación"))
        assertNotNull(repo.lookup("señorita"))
        assertNotNull(repo.lookup("their"))

        // Unknown / invented word returns null (never fabricates a definition)
        assertNull(repo.lookup("zxqwpk"))
        assertNull(repo.lookup("dos palabras"))
    }
}
