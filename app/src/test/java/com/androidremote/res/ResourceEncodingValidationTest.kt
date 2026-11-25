package com.androidremote.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Validación automatizada de codificación UTF-8 en recursos de interfaz (Fase D.2.5.1).
 * Previene regresiones de mojibake (p. ej. "ConexiÃ³n", "aquÃ", "â€¢") en español e inglés.
 */
class ResourceEncodingValidationTest {

    private val mojibakePattern = Regex("Ã[\u0080-\u00BF]|Â¡|Â¿|Â°|â€|âœ|âš|ðŸ|\uFFFD")

    private fun resolveResFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativePath"),
            File("app/src/main/res/$relativePath")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("No se encontró el archivo de recursos: $relativePath (cwd=${File(".").absolutePath})")
    }

    @Test
    fun spanishStringsHaveValidUtf8ZeroMojibakeAndPreserveAccents() {
        val esFile = resolveResFile("values-es/strings.xml")
        val content = esFile.readText(StandardCharsets.UTF_8)

        val badMatches = mojibakePattern.findAll(content).map { it.value }.toList()
        assertEquals(
            "Se detectó mojibake en values-es/strings.xml: $badMatches",
            emptyList<String>(),
            badMatches
        )

        // Verificar que los caracteres españoles legítimos y símbolos Unicode siguen intactos
        assertTrue("Debe preservar 'Conexión'", content.contains("Conexión"))
        assertTrue("Debe preservar 'aquí'", content.contains("aquí"))
        assertTrue("Debe preservar 'automática'", content.contains("automática"))
        assertTrue("Debe preservar 'último' / 'Último'", content.contains("último") || content.contains("Último"))
        assertTrue("Debe preservar 'está'", content.contains("está"))
        assertTrue("Debe preservar 'ñ'", content.contains("ñ"))
        assertTrue("Debe preservar '¿'", content.contains("¿"))
        assertTrue("Debe preservar '•'", content.contains("•"))
    }

    @Test
    fun englishAndDefaultStringsHaveValidUtf8AndZeroMojibake() {
        for (rel in listOf("values/strings.xml", "values-en/strings.xml")) {
            val file = resolveResFile(rel)
            val content = file.readText(StandardCharsets.UTF_8)
            val badMatches = mojibakePattern.findAll(content).map { it.value }.toList()
            assertEquals(
                "Se detectó mojibake en $rel: $badMatches",
                emptyList<String>(),
                badMatches
            )
            assertTrue("$rel debe contener recursos válidos", content.contains("<string name=\"tab_connection\">"))
        }
    }
}
