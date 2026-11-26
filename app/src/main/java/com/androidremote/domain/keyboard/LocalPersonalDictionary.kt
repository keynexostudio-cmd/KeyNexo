package com.androidremote.domain.keyboard

import java.util.Locale

data class PersonalWordEntry(
    val word: String,
    val languageCode: String = "es",
    val confirmedCount: Int = 1
)

/**
 * Privacy-first, opt-in local personalized dictionary (Phase D.4.2 Checkpoint D).
 *
 * Security & privacy invariants:
 * - Disabled by default ([isEnabled] == false).
 * - Never records full sentences, raw keypress histories, or passwords.
 * - Accepts ONLY validated single lexical words ([SingleWordValidator.isSingleWord]).
 * - Bounded to [MAX_ENTRIES] words and [MAX_WORD_LENGTH] chars per word.
 * - 100% local persistence via caller-supplied serialization hook; zero network access.
 */
class LocalPersonalDictionary(
    initialEnabled: Boolean = false,
    initialSerialized: String = "",
    private val onPersist: (serialized: String) -> Unit = {}
) : PersonalizedDictionaryProvider {

    private val entries = LinkedHashMap<String, PersonalWordEntry>()

    @Volatile
    var isEnabled: Boolean = initialEnabled
        private set

    init {
        if (initialSerialized.isNotBlank()) {
            deserializeIntoEntries(initialSerialized)
        }
    }

    fun setEnabled(enabled: Boolean) {
        isEnabled = enabled
    }

    fun allWords(): List<PersonalWordEntry> =
        entries.values.sortedWith(
            compareByDescending<PersonalWordEntry> { it.confirmedCount }
                .thenBy { it.word.lowercase(ES_LOCALE) }
        )

    /**
     * Explicitly adds or reinforces a single user-approved word.
     * Rejects multiword strings, blank text, or entries exceeding length/capacity bounds.
     */
    fun addWord(rawWord: String, languageCode: String = "es"): Boolean {
        val cleaned = rawWord.trim()
        if (cleaned.length < 2 || cleaned.length > MAX_WORD_LENGTH) return false
        if (!SingleWordValidator.isSingleWord(cleaned)) return false

        val key = cleaned.lowercase(ES_LOCALE)
        val existing = entries[key]
        if (existing != null) {
            entries[key] = existing.copy(
                word = cleaned,
                confirmedCount = (existing.confirmedCount + 1).coerceAtMost(MAX_CONFIRM_COUNT)
            )
        } else {
            if (entries.size >= MAX_ENTRIES) return false
            entries[key] = PersonalWordEntry(
                word = cleaned,
                languageCode = if (languageCode == "en") "en" else "es",
                confirmedCount = 1
            )
        }
        persist()
        return true
    }

    /**
     * Reinforces an already-saved word when the user confirms it (never silently adds unknown words).
     */
    fun recordConfirmedSelectionIfSaved(word: String) {
        if (!isEnabled) return
        val key = word.trim().lowercase(ES_LOCALE)
        val existing = entries[key] ?: return
        entries[key] = existing.copy(
            confirmedCount = (existing.confirmedCount + 1).coerceAtMost(MAX_CONFIRM_COUNT)
        )
        persist()
    }

    fun removeWord(word: String): Boolean {
        val key = word.trim().lowercase(ES_LOCALE)
        val removed = entries.remove(key) != null
        if (removed) persist()
        return removed
    }

    fun clearAll() {
        if (entries.isEmpty()) return
        entries.clear()
        persist()
    }

    override fun lookupPrefix(prefix: String, maxResults: Int): List<WordSuggestion> {
        if (!isEnabled || maxResults <= 0 || entries.isEmpty()) return emptyList()
        val foldedPrefix = OfflineBilingualPredictionEngine.foldForMatch(prefix.trim())
        if (foldedPrefix.isEmpty()) return emptyList()

        return entries.values
            .asSequence()
            .filter { entry ->
                OfflineBilingualPredictionEngine.foldForMatch(entry.word).startsWith(foldedPrefix)
            }
            .sortedByDescending { it.confirmedCount }
            .take(maxResults)
            .map { entry ->
                WordSuggestion(
                    text = entry.word,
                    languageCode = entry.languageCode,
                    score = BASE_PERSONAL_SCORE + entry.confirmedCount * 20,
                    replacesCurrentWord = true,
                    kind = SuggestionKind.COMPLETION
                )
            }
            .toList()
    }

    internal fun serialize(): String =
        entries.values.joinToString("\n") { e -> "${e.word}|${e.languageCode}|${e.confirmedCount}" }

    private fun deserializeIntoEntries(raw: String) {
        for (line in raw.lineSequence()) {
            val parts = line.split('|')
            if (parts.isEmpty()) continue
            val word = parts[0].trim()
            if (word.length !in 2..MAX_WORD_LENGTH || !SingleWordValidator.isSingleWord(word)) continue
            val lang = parts.getOrNull(1)?.takeIf { it == "es" || it == "en" } ?: "es"
            val count = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(1, MAX_CONFIRM_COUNT) ?: 1
            val key = word.lowercase(ES_LOCALE)
            if (entries.size < MAX_ENTRIES) {
                entries[key] = PersonalWordEntry(word = word, languageCode = lang, confirmedCount = count)
            }
        }
    }

    private fun persist() {
        onPersist(serialize())
    }

    companion object {
        const val MAX_ENTRIES = 500
        const val MAX_WORD_LENGTH = 32
        private const val MAX_CONFIRM_COUNT = 50
        private const val BASE_PERSONAL_SCORE = 1850
        private val ES_LOCALE = Locale("es", "ES")
    }
}
