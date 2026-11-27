package com.androidremote.domain.keyboard

import java.util.Locale

data class PersonalWordEntry(
    val word: String,
    val languageCode: String = "es",
    val confirmedCount: Int = 1,
    val caseStyle: CanonicalCaseStyle = CapitalizationEngine.classifyCanonicalCaseStyle(word)
)

/**
 * Privacy-first, opt-in local personalized dictionary with canonical lexical identity
 * (Phases D.4.2 – D.4.4).
 *
 * Canonical identity & migration guarantees:
 * - Stores ONE logical entry per case-folded Spanish/English word (preserving Ñ, Ü, and accents),
 *   preventing duplicates like "señorita", "Señorita", and "SEÑORITA".
 * - Preserves meaningful special casing for brands ("WhatsApp", "AndroidRemote", "OpenAI"),
 *   acronyms ("NASA"), and proper nouns ("Antigravity").
 * - Non-destructively migrates D.4.2/D.4.3 `word|lang|count` records without data loss.
 * - Disabled by default ([isEnabled] == false); 100% local and offline.
 */
class LocalPersonalDictionary(
    initialEnabled: Boolean = false,
    initialSerialized: String = "",
    private val isOrdinaryBaseWord: (word: String) -> Boolean = { false },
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
     * Explicitly adds or reinforces a single user-approved word using canonical lexical identity.
     * Case variants of an ordinary word ("señorita", "Señorita", "SEÑORITA") merge into one entry.
     * Mixed-case brands ("WhatsApp") and acronyms ("NASA") preserve their canonical casing.
     */
    fun addWord(rawWord: String, languageCode: String = "es"): Boolean {
        val cleaned = rawWord.trim()
        if (cleaned.length < 2 || cleaned.length > MAX_WORD_LENGTH) return false
        if (!SingleWordValidator.isSingleWord(cleaned)) return false

        val key = cleaned.lowercase(ES_LOCALE)
        val incomingStyle = resolveCaseStyle(cleaned)
        val canonicalWord = if (incomingStyle == CanonicalCaseStyle.ORDINARY) key else cleaned

        val existing = entries[key]
        if (existing != null) {
            val mergedStyle = mergeCaseStyle(existing.caseStyle, incomingStyle)
            val mergedWord = when {
                incomingStyle == CanonicalCaseStyle.MIXED_CASE -> cleaned
                incomingStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM && existing.caseStyle != CanonicalCaseStyle.MIXED_CASE -> cleaned
                existing.caseStyle == CanonicalCaseStyle.MIXED_CASE || existing.caseStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> existing.word
                mergedStyle == CanonicalCaseStyle.ORDINARY -> key
                else -> canonicalWord
            }
            entries[key] = existing.copy(
                word = mergedWord,
                confirmedCount = (existing.confirmedCount + 1).coerceAtMost(MAX_CONFIRM_COUNT),
                caseStyle = mergedStyle
            )
        } else {
            if (entries.size >= MAX_ENTRIES) return false
            entries[key] = PersonalWordEntry(
                word = canonicalWord,
                languageCode = if (languageCode == "en") "en" else "es",
                confirmedCount = 1,
                caseStyle = incomingStyle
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
                    kind = SuggestionKind.COMPLETION,
                    caseStyle = entry.caseStyle
                )
            }
            .toList()
    }

    override fun lookupApproximate(foldedWord: String, maxDist: Int, maxResults: Int): List<WordSuggestion> {
        if (!isEnabled || maxDist <= 0 || maxResults <= 0 || entries.isEmpty() || foldedWord.length < 3) {
            return emptyList()
        }
        val matches = ArrayList<WordSuggestion>(maxResults * 2)
        for (entry in entries.values) {
            val entryFolded = OfflineBilingualPredictionEngine.foldForMatch(entry.word)
            if (entryFolded.startsWith(foldedWord) && entryFolded != foldedWord) continue
            val dist = OfflineBilingualPredictionEngine.boundedDamerauLevenshtein(foldedWord, entryFolded, maxDist)
            if (dist in 1..maxDist) {
                if (dist >= 2 && foldedWord[0] != entryFolded[0]) continue
                matches.add(
                    WordSuggestion(
                        text = entry.word,
                        languageCode = entry.languageCode,
                        score = BASE_PERSONAL_SCORE + entry.confirmedCount * 20 - dist * 160,
                        replacesCurrentWord = true,
                        kind = SuggestionKind.SPELLING_CORRECTION,
                        caseStyle = entry.caseStyle
                    )
                )
            }
        }
        return matches.sortedByDescending { it.score }.take(maxResults)
    }

    internal fun serialize(): String =
        entries.values.joinToString("\n") { e ->
            "${e.word}|${e.languageCode}|${e.confirmedCount}|${e.caseStyle.name}"
        }

    private fun deserializeIntoEntries(raw: String) {
        for (line in raw.lineSequence()) {
            val parts = line.split('|')
            if (parts.isEmpty()) continue
            val word = parts[0].trim()
            if (word.length !in 2..MAX_WORD_LENGTH || !SingleWordValidator.isSingleWord(word)) continue
            val lang = parts.getOrNull(1)?.takeIf { it == "es" || it == "en" } ?: "es"
            val count = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(1, MAX_CONFIRM_COUNT) ?: 1
            val storedStyle = parts.getOrNull(3)
            val style = if (storedStyle != null) {
                CanonicalCaseStyle.fromStored(storedStyle, word)
            } else {
                resolveCaseStyle(word)
            }
            val key = word.lowercase(ES_LOCALE)
            val canonicalWord = if (style == CanonicalCaseStyle.ORDINARY) key else word
            val existing = entries[key]
            if (existing != null) {
                val mergedStyle = mergeCaseStyle(existing.caseStyle, style)
                val mergedWord = when {
                    style == CanonicalCaseStyle.MIXED_CASE -> word
                    existing.caseStyle == CanonicalCaseStyle.MIXED_CASE -> existing.word
                    style == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> word
                    existing.caseStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> existing.word
                    mergedStyle == CanonicalCaseStyle.ORDINARY -> key
                    else -> existing.word
                }
                entries[key] = existing.copy(
                    word = mergedWord,
                    confirmedCount = (existing.confirmedCount + count).coerceAtMost(MAX_CONFIRM_COUNT),
                    caseStyle = mergedStyle
                )
            } else if (entries.size < MAX_ENTRIES) {
                entries[key] = PersonalWordEntry(
                    word = canonicalWord,
                    languageCode = lang,
                    confirmedCount = count,
                    caseStyle = style
                )
            }
        }
    }

    private fun resolveCaseStyle(cleaned: String): CanonicalCaseStyle {
        val rawStyle = CapitalizationEngine.classifyCanonicalCaseStyle(cleaned)
        // If an ordinary base-dictionary word (e.g. "Señorita" auto-capitalized by Android IME)
        // is saved in Title Case or ALL CAPS, treat it as ORDINARY so lowercase/Title/UPPER all work by context.
        if ((rawStyle == CanonicalCaseStyle.TITLE_PROPER || rawStyle == CanonicalCaseStyle.ALL_CAPS_ACRONYM) &&
            isOrdinaryBaseWord(cleaned)
        ) {
            return CanonicalCaseStyle.ORDINARY
        }
        return rawStyle
    }

    private fun mergeCaseStyle(a: CanonicalCaseStyle, b: CanonicalCaseStyle): CanonicalCaseStyle = when {
        a == CanonicalCaseStyle.MIXED_CASE || b == CanonicalCaseStyle.MIXED_CASE -> CanonicalCaseStyle.MIXED_CASE
        a == CanonicalCaseStyle.ALL_CAPS_ACRONYM || b == CanonicalCaseStyle.ALL_CAPS_ACRONYM -> CanonicalCaseStyle.ALL_CAPS_ACRONYM
        a == CanonicalCaseStyle.ORDINARY || b == CanonicalCaseStyle.ORDINARY -> CanonicalCaseStyle.ORDINARY
        else -> CanonicalCaseStyle.TITLE_PROPER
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
