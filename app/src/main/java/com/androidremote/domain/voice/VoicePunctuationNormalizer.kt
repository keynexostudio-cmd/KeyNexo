package com.androidremote.domain.voice

import java.util.Locale

/**
 * Conservative Spanish/English voice punctuation normalizer (Phase D.4.6).
 *
 * Guarantees:
 * - Preserves accents (`áéíóúÁÉÍÓÚ`), `ñ/Ñ`, `ü/Ü`, digits and mixed-case proper names.
 * - Normalizes explicit punctuation commands (e.g. "coma", "punto", "nueva línea",
 *   "comma", "period", "new line", "question mark", "exclamation mark") conservatively.
 * - Avoids blindly replacing ordinary literal words such as "un punto de vista",
 *   "en coma", "a period of time".
 * - Always produces text intended for user review before transmission to Windows.
 */
object VoicePunctuationNormalizer {

    // Spanish prepositions/determiners that strongly indicate "punto" or "coma" is a literal noun
    private val SPANISH_LITERAL_BEFORE_PUNTO = setOf(
        "un", "el", "ese", "este", "otro", "primer", "segundo", "último", "cada", "de", "del", "al", "en", "sin", "mi", "tu", "su"
    )
    private val SPANISH_LITERAL_AFTER_PUNTO = setOf(
        "de", "en", "clave", "importante", "central", "fijo", "muerto", "final"
    )
    private val SPANISH_LITERAL_BEFORE_COMA = setOf(
        "en", "un", "el", "la", "una", "de", "del", "al", "por", "estado"
    )
    private val ENGLISH_LITERAL_BEFORE_PERIOD = setOf(
        "a", "the", "this", "that", "one", "short", "long", "brief", "grace", "trial", "waiting", "of", "in", "for"
    )
    private val ENGLISH_LITERAL_AFTER_PERIOD = setOf(
        "of", "in", "for", "time", "drama", "piece"
    )

    fun normalize(
        rawText: String,
        languageMode: DictationLanguageMode,
        enablePunctuationCommands: Boolean = true
    ): String {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ""
        if (!enablePunctuationCommands) {
            return collapseSpacesPreservingNewlines(trimmed)
        }

        val effectiveSpanish = languageMode != DictationLanguageMode.ENGLISH
        val effectiveEnglish = languageMode != DictationLanguageMode.SPANISH

        var working = trimmed

        // 1. Multi-word unambiguous commands first (case-insensitive, word boundaries)
        if (effectiveSpanish) {
            working = replacePhrase(working, "nueva línea", "\n")
            working = replacePhrase(working, "nueva linea", "\n")
            working = replacePhrase(working, "salto de línea", "\n")
            working = replacePhrase(working, "salto de linea", "\n")
            working = replacePhrase(working, "punto y aparte", ".\n")
            working = replacePhrase(working, "punto aparte", ".\n")
            working = replacePhrase(working, "punto y seguido", ".")
            working = replacePhrase(working, "punto final", ".")
            working = replacePhrase(working, "punto y coma", ";")
            working = replacePhrase(working, "dos puntos", ":")
            working = replacePhrase(working, "abrir signo de interrogación", "¿")
            working = replacePhrase(working, "abrir signo de interrogacion", "¿")
            working = replacePhrase(working, "abrir interrogación", "¿")
            working = replacePhrase(working, "abrir interrogacion", "¿")
            working = replacePhrase(working, "cerrar signo de interrogación", "?")
            working = replacePhrase(working, "cerrar signo de interrogacion", "?")
            working = replacePhrase(working, "signo de interrogación", "?")
            working = replacePhrase(working, "signo de interrogacion", "?")
            working = replacePhrase(working, "abrir signo de exclamación", "¡")
            working = replacePhrase(working, "abrir signo de exclamacion", "¡")
            working = replacePhrase(working, "abrir exclamación", "¡")
            working = replacePhrase(working, "abrir exclamacion", "¡")
            working = replacePhrase(working, "cerrar signo de exclamación", "!")
            working = replacePhrase(working, "cerrar signo de exclamacion", "!")
            working = replacePhrase(working, "signo de exclamación", "!")
            working = replacePhrase(working, "signo de exclamacion", "!")
        }

        if (effectiveEnglish) {
            working = replacePhrase(working, "new line", "\n")
            working = replacePhrase(working, "newline", "\n")
            working = replacePhrase(working, "full stop", ".")
            working = replacePhrase(working, "question mark", "?")
            working = replacePhrase(working, "exclamation mark", "!")
            working = replacePhrase(working, "exclamation point", "!")
        }

        // 2. Single-word potentially ambiguous commands handled conservatively token-by-token
        working = normalizeSingleWordCommands(working, effectiveSpanish, effectiveEnglish)

        // 3. Clean whitespace around punctuation while preserving explicit newlines and accents
        return cleanPunctuationSpacing(working)
    }

    private fun replacePhrase(input: String, phrase: String, replacement: String): String {
        val pattern = Regex("(?iu)(?<!\\p{L})${Regex.escape(phrase)}(?!\\p{L})")
        return pattern.replace(input) { " $replacement " }
    }

    private fun normalizeSingleWordCommands(
        input: String,
        allowSpanish: Boolean,
        allowEnglish: Boolean
    ): String {
        val lines = input.split('\n')
        return lines.joinToString("\n") { line ->
            val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return@joinToString ""
            val out = ArrayList<String>(tokens.size)
            for (i in tokens.indices) {
                val tok = tokens[i]
                val lower = tok.lowercase(Locale.ROOT)
                val prevLower = tokens.getOrNull(i - 1)?.lowercase(Locale.ROOT)?.trimEnd(',', '.', ';', ':', '!', '?')
                val nextLower = tokens.getOrNull(i + 1)?.lowercase(Locale.ROOT)?.trimEnd(',', '.', ';', ':', '!', '?')

                val mapped: String? = when {
                    allowSpanish && lower == "coma" -> {
                        val isLiteral = prevLower in SPANISH_LITERAL_BEFORE_COMA
                        if (isLiteral || i == 0) null else ","
                    }
                    allowSpanish && lower == "punto" -> {
                        val isLiteral = (prevLower in SPANISH_LITERAL_BEFORE_PUNTO) ||
                            (nextLower in SPANISH_LITERAL_AFTER_PUNTO)
                        if (isLiteral || i == 0) null else "."
                    }
                    allowEnglish && lower == "comma" -> {
                        if (i == 0 || prevLower == "a" || prevLower == "the") null else ","
                    }
                    allowEnglish && lower == "period" -> {
                        val isLiteral = (prevLower in ENGLISH_LITERAL_BEFORE_PERIOD) ||
                            (nextLower in ENGLISH_LITERAL_AFTER_PERIOD)
                        if (isLiteral || i == 0) null else "."
                    }
                    else -> null
                }
                out.add(mapped ?: tok)
            }
            out.joinToString(" ")
        }
    }

    private fun cleanPunctuationSpacing(input: String): String {
        val lines = input.split('\n').map { rawLine ->
            var line = rawLine.trim().replace(Regex("\\s+"), " ")
            // Remove space before closing punctuation
            line = line.replace(Regex("\\s+([,.;:?!])"), "$1")
            // Remove space right after Spanish opening punctuation
            line = line.replace(Regex("([¿¡])\\s+"), "$1")
            // Collapse accidental duplicate dots/commas created by mixed recognizer + command output
            line = line.replace(Regex(",{2,}"), ",")
            line = line.replace(Regex("\\.{2}(?!\\.)"), ".")
            line.trim()
        }
        return lines.joinToString("\n").trim()
    }

    private fun collapseSpacesPreservingNewlines(input: String): String {
        return input.split('\n').joinToString("\n") { line ->
            line.trim().replace(Regex("\\s+"), " ")
        }.trim()
    }
}
