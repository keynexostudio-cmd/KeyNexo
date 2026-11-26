package com.androidremote.domain.keyboard

import java.text.Normalizer
import java.util.Locale

/**
 * Lightweight, 100% offline, deterministic bilingual prefix-prediction engine (Spanish first + English).
 *
 * Design notes:
 * - Zero external dependencies, zero network access, zero logging of user input.
 * - Uses diacritic-folded prefix matching (e.g. "tamb" -> "también", "espan" -> "español")
 *   while preserving accented output and exact Spanish/English casing (lower, Title, UPPER).
 * - This is an initial frequency-ranked prefix lexicon, NOT a contextual LLM or spell-checker.
 */
class OfflineBilingualPredictionEngine : WordPredictionEngine {

    private data class LexiconEntry(
        val word: String,
        val folded: String,
        val rankScore: Int,
        val languageCode: String
    )

    private val spanishEntries: List<LexiconEntry> = SPANISH_LEXICON.mapIndexed { idx, w ->
        LexiconEntry(word = w, folded = foldForMatch(w), rankScore = 1000 - idx, languageCode = "es")
    }

    private val englishEntries: List<LexiconEntry> = ENGLISH_LEXICON.mapIndexed { idx, w ->
        LexiconEntry(word = w, folded = foldForMatch(w), rankScore = 1000 - idx, languageCode = "en")
    }

    override fun suggest(
        currentWord: String,
        language: PredictionLanguage,
        maxSuggestions: Int
    ): List<WordSuggestion> {
        if (maxSuggestions <= 0) return emptyList()
        val trimmed = currentWord.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PREFIX_LEN) return emptyList()

        val foldedPrefix = foldForMatch(trimmed)
        if (foldedPrefix.isEmpty()) return emptyList()

        val casing = detectCasing(trimmed)
        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 4)

        fun collectFrom(entries: List<LexiconEntry>, langBonus: Int) {
            for (entry in entries) {
                if (entry.folded.startsWith(foldedPrefix)) {
                    // Exact match without accent upgrade is still useful only if word differs or has completion;
                    // prioritize completions and accented upgrades.
                    val formatted = applyCasing(entry.word, casing)
                    val isExactIdentical = formatted == trimmed
                    val completionBonus = if (!isExactIdentical) 150 else 0
                    val exactLengthBonus = if (entry.folded.length == foldedPrefix.length && !isExactIdentical) 220 else 0
                    candidates.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = entry.languageCode,
                            score = entry.rankScore + langBonus + completionBonus + exactLengthBonus,
                            replacesCurrentWord = true
                        )
                    )
                }
            }
        }

        when (language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectFrom(spanishEntries, langBonus = 400)
                collectFrom(englishEntries, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectFrom(englishEntries, langBonus = 400)
                collectFrom(spanishEntries, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectFrom(spanishEntries, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectFrom(englishEntries, langBonus = 400)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { suggestion ->
                // Never suggest the exact already-typed word if identical, and deduplicate across languages
                suggestion.text != trimmed && seen.add(suggestion.text.lowercase(Locale.ROOT))
            }
            .take(maxSuggestions)
    }

    private enum class WordCasing { LOWER, TITLE, UPPER }

    private fun detectCasing(word: String): WordCasing {
        val letters = word.filter { it.isLetter() }
        if (letters.isEmpty()) return WordCasing.LOWER
        if (letters.length >= 2 && letters.all { it.isUpperCase() }) return WordCasing.UPPER
        if (letters[0].isUpperCase()) return WordCasing.TITLE
        return WordCasing.LOWER
    }

    private fun applyCasing(word: String, casing: WordCasing): String = when (casing) {
        WordCasing.LOWER -> word
        WordCasing.UPPER -> word.uppercase(ES_LOCALE)
        WordCasing.TITLE -> word.replaceFirstChar { it.titlecase(ES_LOCALE) }
    }

    companion object {
        private const val MAX_PREFIX_LEN = 32
        private val ES_LOCALE = Locale("es", "ES")

        internal fun foldForMatch(input: String): String {
            val normalized = Normalizer.normalize(input.lowercase(ES_LOCALE), Normalizer.Form.NFD)
            val sb = StringBuilder(normalized.length)
            for (ch in normalized) {
                if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        // High-frequency Spanish lexicon ordered by everyday & remote-PC productivity priority
        private val SPANISH_LEXICON: List<String> = listOf(
            "hola", "gracias", "buenos", "buenas", "días", "tardes", "noches", "por", "favor",
            "también", "está", "están", "estoy", "estamos", "estar", "estado", "esto", "esta", "este",
            "más", "muy", "mucho", "muchas", "muchos", "bien", "todo", "todos", "todas", "nada",
            "qué", "cómo", "cuándo", "dónde", "quién", "cuál", "cuáles", "porque", "para", "pero",
            "puede", "puedo", "puedes", "podemos", "pueden", "posible", "necesito", "necesita", "quiero", "quiere",
            "hacer", "haciendo", "hecho", "tengo", "tiene", "tienen", "tenemos", "tener", "tiempo", "ahora",
            "después", "antes", "siempre", "nunca", "aquí", "allí", "ahí", "hoy", "ayer", "mañana",
            "año", "años", "español", "inglés", "niño", "pequeño", "grande", "mejor", "peor", "nuevo", "nueva",
            "información", "configuración", "conexión", "comunicación", "aplicación", "solución", "opción", "opciones",
            "versión", "sección", "función", "acción", "botón", "botones", "ratón", "teclado", "pantalla", "ventana",
            "computadora", "equipo", "sistema", "programa", "archivo", "archivos", "carpeta", "documento", "documentos",
            "página", "páginas", "número", "números", "código", "búsqueda", "buscar", "encontrar", "abrir", "cerrar",
            "guardar", "copiar", "pegar", "cortar", "borrar", "eliminar", "enviar", "recibir", "escribir", "leer",
            "mensaje", "mensajes", "correo", "teléfono", "dirección", "usuario", "contraseña", "cuenta", "sesión",
            "trabajo", "trabajar", "proyecto", "prueba", "pruebas", "resultado", "resultados", "problema", "problemas",
            "rápido", "rápida", "lento", "lenta", "fácil", "difícil", "cómodo", "cómoda", "suave", "continuo",
            "próximo", "próxima", "último", "última", "primero", "primera", "segundo", "segunda", "siguiente", "anterior",
            "arriba", "abajo", "izquierda", "derecha", "centro", "adelante", "atrás", "inicio", "final", "fin",
            "sí", "no", "claro", "perfecto", "correcto", "listo", "lista", "vale", "seguro", "segura",
            "solo", "sólo", "sobre", "entre", "desde", "hasta", "hacia", "contra", "durante", "según",
            "sin", "con", "como", "cuando", "donde", "mientras", "aunque", "entonces", "además", "así",
            "también", "tampoco", "todavía", "aún", "ya", "casi", "apenas", "demasiado", "bastante", "poco",
            "persona", "personas", "gente", "familia", "amigo", "amiga", "casa", "ciudad", "país", "mundo",
            "vida", "día", "semana", "mes", "hora", "minuto", "segundo", "momento", "vez", "veces",
            "parte", "lugar", "caso", "forma", "manera", "ejemplo", "cambio", "cambios", "nivel", "tipo",
            "ayuda", "ayudar", "pregunta", "respuesta", "comentario", "nota", "notas", "lista", "texto",
            "palabra", "palabras", "frase", "idioma", "audio", "video", "imagen", "foto", "captura", "internet",
            "red", "señal", "batería", "volumen", "brillo", "modo", "tema", "oscuro", "claro", "tamaño",
            "espera", "esperar", "continuar", "detener", "reiniciar", "actualizar", "instalar", "descargar", "subir", "bajar",
            "mover", "seleccionar", "arrastrar", "soltar", "pulsar", "tocar", "activar", "desactivar", "habilitar", "deshabilitar",
            "ver", "mirar", "escuchar", "hablar", "decir", "pensar", "saber", "conocer", "entender", "recordar",
            "creo", "parece", "funciona", "funcionando", "excelente", "genial", "importante", "diferente", "disponible", "necesario"
        ).distinct()

        // High-frequency English lexicon for bilingual remote PC typing
        private val ENGLISH_LEXICON: List<String> = listOf(
            "hello", "thanks", "thank", "please", "good", "morning", "afternoon", "evening", "night", "welcome",
            "the", "that", "this", "these", "those", "there", "their", "they", "them", "then",
            "with", "without", "from", "into", "about", "after", "before", "between", "through", "during",
            "have", "has", "had", "will", "would", "could", "should", "can", "cannot", "must",
            "what", "when", "where", "which", "while", "who", "why", "how", "because", "however",
            "work", "working", "project", "test", "testing", "result", "results", "issue", "problem", "solution",
            "windows", "android", "computer", "system", "screen", "keyboard", "mouse", "pointer", "trackpad", "scroll",
            "settings", "connection", "bluetooth", "wifi", "network", "device", "host", "server", "client", "status",
            "file", "files", "folder", "document", "page", "window", "button", "menu", "option", "options",
            "open", "close", "save", "copy", "paste", "cut", "delete", "search", "find", "send",
            "message", "email", "text", "word", "words", "language", "spanish", "english", "update", "install",
            "start", "stop", "reset", "restart", "connect", "disconnect", "enable", "disable", "select", "cancel",
            "right", "left", "down", "back", "forward", "next", "previous", "first", "last", "new",
            "make", "take", "give", "know", "think", "want", "need", "help", "check", "verify",
            "important", "different", "available", "following", "information", "configuration", "application", "version",
            "fast", "slow", "smooth", "easy", "ready", "done", "confirm", "continue", "wait", "please"
        ).distinct()
    }
}
