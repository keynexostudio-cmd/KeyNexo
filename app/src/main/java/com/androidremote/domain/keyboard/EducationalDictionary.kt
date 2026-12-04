package com.androidremote.domain.keyboard

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Structured educational entry for a single lexical word (Phase D.4.3 Checkpoint A).
 * Separate from the 48k prediction/spelling frequency lexicon.
 */
data class EducationalDictionaryEntry(
    val headword: String,
    val languageCode: String,
    val partOfSpeech: String,
    val shortMeaning: String,
    val usageExplanation: String,
    val examples: List<String>,
    val confusedWith: String? = null,
    val synonyms: List<String> = emptyList(),
    val writingTip: String? = null
)

/**
 * Offline, O(1)-indexed educational dictionary repository (Spanish-first + scalable English).
 *
 * Lookup order:
 * 1. Exact lowercase headword match (preserving accent distinctions such as "cómo" vs "como").
 * 2. Diacritic-folded fallback only when no exact match exists.
 * 3. Returns null when no verified local entry exists — never fabricates definitions.
 */
class EducationalDictionaryRepository {

    private data class Snapshot(
        val byExactLower: Map<String, EducationalDictionaryEntry>,
        val byFolded: Map<String, EducationalDictionaryEntry>
    )

    @Volatile
    private var snapshot: Snapshot = buildSnapshot(CORE_EDUCATIONAL_ENTRIES)

    @Volatile
    private var assetsLoaded: Boolean = false

    val entryCount: Int get() = snapshot.byExactLower.size
    val isExpandedLoaded: Boolean get() = assetsLoaded

    fun lookup(word: String, preferredLanguage: PredictionLanguage = PredictionLanguage.SPANISH_FIRST): EducationalDictionaryEntry? {
        val cleaned = word.trim()
        if (cleaned.isEmpty() || !SingleWordValidator.isSingleWord(cleaned)) return null
        val lower = cleaned.lowercase(ES_LOCALE)
        val snap = snapshot

        snap.byExactLower[lower]?.let { return it }

        val folded = OfflineBilingualPredictionEngine.foldForMatch(cleaned)
        return snap.byFolded[folded]
    }

    fun hasEntry(word: String): Boolean = lookup(word) != null

    fun loadFromGzipStreams(spanishStream: InputStream?, englishStream: InputStream?) {
        val loaded = ArrayList<EducationalDictionaryEntry>(CORE_EDUCATIONAL_ENTRIES.size + 128)
        loaded.addAll(CORE_EDUCATIONAL_ENTRIES)
        if (spanishStream != null) loaded.addAll(parseGzipTsv(spanishStream, "es"))
        if (englishStream != null) loaded.addAll(parseGzipTsv(englishStream, "en"))
        snapshot = buildSnapshot(loaded)
        assetsLoaded = true
    }

    fun loadFromAssets(assets: AssetManager): Boolean = try {
        val es = OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, ASSET_EDUCATIONAL_ES)
        val en = OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, ASSET_EDUCATIONAL_EN)
        if (es == null && en == null) {
            false
        } else {
            loadFromGzipStreams(es, en)
            true
        }
    } catch (_: Exception) {
        false
    }

    private fun parseGzipTsv(stream: InputStream, defaultLang: String): List<EducationalDictionaryEntry> {
        val result = ArrayList<EducationalDictionaryEntry>(64)
        OfflineAssetStreamOpener.unwrapOptionalGzip(stream).use { decoded ->
            BufferedReader(InputStreamReader(decoded, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    if (line.isNotBlank() && !line.startsWith("#")) {
                        val cols = line.split('\t')
                        if (cols.size >= 5) {
                            val headword = cols[0].trim()
                            if (SingleWordValidator.isSingleWord(headword)) {
                                val lang = cols[1].trim().ifEmpty { defaultLang }
                                val pos = cols[2].trim()
                                val meaning = cols[3].trim()
                                val usage = cols[4].trim()
                                val examples = cols.getOrNull(5)
                                    ?.split('|')
                                    ?.map { it.trim() }
                                    ?.filter { it.isNotEmpty() }
                                    .orEmpty()
                                val confused = cols.getOrNull(6)?.trim()?.ifEmpty { null }
                                val synonyms = cols.getOrNull(7)
                                    ?.split(',')
                                    ?.map { it.trim() }
                                    ?.filter { it.isNotEmpty() }
                                    .orEmpty()
                                val tip = cols.getOrNull(8)?.trim()?.ifEmpty { null }
                                result.add(
                                    EducationalDictionaryEntry(
                                        headword = headword,
                                        languageCode = lang,
                                        partOfSpeech = pos,
                                        shortMeaning = meaning,
                                        usageExplanation = usage,
                                        examples = examples,
                                        confusedWith = confused,
                                        synonyms = synonyms,
                                        writingTip = tip
                                    )
                                )
                            }
                        }
                    }
                    line = reader.readLine()
                }
            }
        }
        return result
    }

    private fun buildSnapshot(entries: List<EducationalDictionaryEntry>): Snapshot {
        val exact = LinkedHashMap<String, EducationalDictionaryEntry>(entries.size * 2)
        val folded = LinkedHashMap<String, EducationalDictionaryEntry>(entries.size * 2)
        for (e in entries) {
            val lower = e.headword.lowercase(ES_LOCALE)
            exact[lower] = e
            val f = OfflineBilingualPredictionEngine.foldForMatch(e.headword)
            if (!folded.containsKey(f)) {
                folded[f] = e
            }
        }
        return Snapshot(byExactLower = exact, byFolded = folded)
    }

    companion object {
        const val ASSET_EDUCATIONAL_ES = "dict/educational_es.tsv.gz"
        const val ASSET_EDUCATIONAL_EN = "dict/educational_en.tsv.gz"
        private val ES_LOCALE = Locale("es", "ES")

        // Core verified educational entries available immediately before background asset load completes
        private val CORE_EDUCATIONAL_ENTRIES: List<EducationalDictionaryEntry> = listOf(
            EducationalDictionaryEntry(
                headword = "cómo",
                languageCode = "es",
                partOfSpeech = "Adverbio interrogativo / exclamativo",
                shortMeaning = "Se usa para preguntar o expresar de qué modo o manera ocurre algo.",
                usageExplanation = "Lleva tilde diacrítica en preguntas directas e indirectas y en exclamaciones.",
                examples = listOf("¿Cómo estás?", "No sé cómo hacerlo."),
                confusedWith = "como (sin tilde: comparación o forma del verbo comer).",
                synonyms = listOf("de qué manera", "de qué modo"),
                writingTip = "Escribe siempre 'cómo' con tilde cuando pregunta o exclama, incluso sin signos de interrogación."
            ),
            EducationalDictionaryEntry(
                headword = "como",
                languageCode = "es",
                partOfSpeech = "Conjunción / Adverbio / Verbo",
                shortMeaning = "Sirve para comparar, indicar modo o conjugar el verbo comer en 1.ª persona.",
                usageExplanation = "No lleva tilde cuando no tiene valor interrogativo ni exclamativo.",
                examples = listOf("Trabaja como ingeniero.", "Como frutas todos los días."),
                confusedWith = "cómo (con tilde: interrogativo o exclamativo).",
                synonyms = listOf("igual que", "según"),
                writingTip = "Si puedes sustituirlo por 'de qué manera' en una pregunta, usa 'cómo' con tilde."
            ),
            EducationalDictionaryEntry(
                headword = "qué",
                languageCode = "es",
                partOfSpeech = "Pronombre / Determinante interrogativo o exclamativo",
                shortMeaning = "Pregunta por cosas, ideas o acciones, o intensifica una exclamación.",
                usageExplanation = "Se tilda tanto en preguntas directas como indirectas.",
                examples = listOf("¿Qué necesitas?", "Dime qué opinas."),
                confusedWith = "que (sin tilde: conjunción o relativo).",
                writingTip = "Usa tilde en 'qué' cuando introduce una pregunta o exclamación."
            ),
            EducationalDictionaryEntry(
                headword = "estás",
                languageCode = "es",
                partOfSpeech = "Verbo (estar, 2.ª persona singular presente)",
                shortMeaning = "Indica el estado o ubicación actual de la persona con quien hablas.",
                usageExplanation = "Palabra aguda terminada en 's', por lo que siempre lleva tilde en la 'a'.",
                examples = listOf("¿Cómo estás hoy?", "Estás en la ventana correcta."),
                confusedWith = "estas (sin tilde: demostrativo femenino plural).",
                writingTip = "Recuerda la tilde: 'estás' es verbo; 'estas' señala objetos cercanos."
            ),
            EducationalDictionaryEntry(
                headword = "señorita",
                languageCode = "es",
                partOfSpeech = "Sustantivo femenino",
                shortMeaning = "Tratamiento de cortesía dirigido a una mujer joven o soltera.",
                usageExplanation = "Se escribe con 'ñ' y suele usarse al saludar o dirigirse con respeto.",
                examples = listOf("Buenos días, señorita.", "Muchas gracias, señorita."),
                synonyms = listOf("joven", "dama"),
                writingTip = "Se escribe siempre con 'ñ' (nunca con 'n')."
            ),
            EducationalDictionaryEntry(
                headword = "también",
                languageCode = "es",
                partOfSpeech = "Adverbio de afirmación",
                shortMeaning = "Indica igualdad, semejanza o adición respecto a algo mencionado antes.",
                usageExplanation = "Es una palabra aguda terminada en 'n', por lo que lleva tilde en la 'e'.",
                examples = listOf("Yo también voy.", "También funciona por Bluetooth."),
                confusedWith = "tan bien (dos palabras: grado de 'bien').",
                synonyms = listOf("igualmente", "además"),
                writingTip = "'También' es una sola palabra con tilde; 'tan bien' equivale a 'muy bien'."
            ),
            EducationalDictionaryEntry(
                headword = "porque",
                languageCode = "es",
                partOfSpeech = "Conjunción causal",
                shortMeaning = "Introduce la causa o el motivo de algo.",
                usageExplanation = "Se escribe junto y sin tilde al responder o explicar una razón.",
                examples = listOf("Lo reviso porque quiero estar seguro."),
                confusedWith = "por qué (pregunta), porqué (sustantivo: el motivo).",
                synonyms = listOf("ya que", "puesto que"),
                writingTip = "Si responde a una pregunta, es 'porque' (junto y sin tilde)."
            ),
            EducationalDictionaryEntry(
                headword = "recomendación",
                languageCode = "es",
                partOfSpeech = "Sustantivo femenino",
                shortMeaning = "Consejo o sugerencia útil que se da a alguien sobre una acción.",
                usageExplanation = "Termina en '-ción' con 'c' y lleva tilde en la 'o' por ser aguda terminada en 'n'.",
                examples = listOf("Necesito una recomendación.", "Gracias por tu recomendación."),
                synonyms = listOf("consejo", "sugerencia"),
                writingTip = "Se escribe con 'c' y tilde: recomendación (no 'recomendasion')."
            ),
            EducationalDictionaryEntry(
                headword = "hola",
                languageCode = "es",
                partOfSpeech = "Interjección",
                shortMeaning = "Saludo habitual y cordial al iniciar una conversación.",
                usageExplanation = "Se escribe siempre con 'h' inicial muda.",
                examples = listOf("Hola, ¿cómo estás?", "Hola a todos."),
                confusedWith = "ola (sin 'h': onda grande en el mar).",
                synonyms = listOf("saludos", "buenas"),
                writingTip = "Saludo con 'h' ('hola'); onda del mar sin 'h' ('ola')."
            ),
            EducationalDictionaryEntry(
                headword = "gracias",
                languageCode = "es",
                partOfSpeech = "Interjección / Sustantivo",
                shortMeaning = "Expresión de cortesía para mostrar agradecimiento.",
                usageExplanation = "Se escribe con 'c' antes de 'i' (nunca con 's').",
                examples = listOf("Muchas gracias por tu ayuda."),
                synonyms = listOf("agradecido", "te lo agradezco"),
                writingTip = "Recuerda la 'c': 'gracias' (no 'grasias')."
            ),
            EducationalDictionaryEntry(
                headword = "necesito",
                languageCode = "es",
                partOfSpeech = "Verbo (necesitar, 1.ª persona singular)",
                shortMeaning = "Expresa que algo hace falta o resulta indispensable.",
                usageExplanation = "Se escribe con 'c' primero y 's' después: ne-ce-si-to.",
                examples = listOf("Necesito ayuda con este archivo."),
                synonyms = listOf("requiero", "preciso"),
                writingTip = "Orden correcto: primero 'c', luego 's' ('necesito', no 'nesesito')."
            ),
            EducationalDictionaryEntry(
                headword = "hello",
                languageCode = "en",
                partOfSpeech = "Interjection",
                shortMeaning = "Standard polite greeting used to start a conversation.",
                usageExplanation = "Appropriate in both casual and professional English messages.",
                examples = listOf("Hello, how are you?", "Hello everyone."),
                synonyms = listOf("hi", "greetings"),
                writingTip = "Spelled with double 'l': hello."
            )
        )
    }
}
