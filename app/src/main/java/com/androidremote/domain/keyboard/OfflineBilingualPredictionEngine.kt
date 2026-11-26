package com.androidremote.domain.keyboard

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Lightweight, 100% offline, deterministic bilingual keyboard intelligence engine
 * (Spanish first + English) — Phases D.4.0, D.4.1 & D.4.1.1.
 *
 * Capabilities:
 * - Prefix word completion with diacritic folding ("espanol" -> "español", "tamb" -> "también")
 *   and exact casing preservation (lower, Title, UPPER).
 * - Multi-candidate bounded Damerau-Levenshtein + keyboard/phonetic-proximity spelling correction
 *   ("cimo" -> "cómo", "como", "cima"; "hloa" -> "hola", "hoja", "ola"; "grasias" -> "gracias";
 *   "nesesito" -> "necesito", "necesita") — never auto-replaces without user tap.
 * - Continuous offline contextual next-word, short-phrase, and post-terminal sentence continuation
 *   using curated Spanish & English bigrams, trigrams, and follow-up sentence starters.
 *
 * Privacy & performance:
 * - Zero external dependencies, zero network access, zero logging of user input.
 * - Precomputed length buckets for bounded, sub-millisecond evaluation on-device.
 */
class OfflineBilingualPredictionEngine :
    WordPredictionEngine,
    SpellingCorrectionProvider,
    NextWordPredictor {

    private data class LexiconEntry(
        val word: String,
        val folded: String,
        val rankScore: Int,
        val languageCode: String
    )

    private data class NextWordCandidate(
        val text: String,
        val languageCode: String,
        val baseScore: Int,
        val isPhrase: Boolean
    )

    private val spanishEntries: List<LexiconEntry> = SPANISH_LEXICON.mapIndexed { idx, w ->
        LexiconEntry(word = w, folded = foldForMatch(w), rankScore = 1000 - idx, languageCode = "es")
    }

    private val englishEntries: List<LexiconEntry> = ENGLISH_LEXICON.mapIndexed { idx, w ->
        LexiconEntry(word = w, folded = foldForMatch(w), rankScore = 1000 - idx, languageCode = "en")
    }

    private val spanishByLength: Map<Int, List<LexiconEntry>> = spanishEntries.groupBy { it.folded.length }
    private val englishByLength: Map<Int, List<LexiconEntry>> = englishEntries.groupBy { it.folded.length }

    override fun suggest(
        currentWord: String,
        language: PredictionLanguage,
        maxSuggestions: Int
    ): List<WordSuggestion> = suggestForWord(
        currentWord = currentWord,
        config = KeyboardPredictionConfig(
            enabled = true,
            language = language,
            nextWordEnabled = true,
            spellingCorrectionEnabled = true,
            phraseSuggestionsEnabled = true
        ),
        maxSuggestions = maxSuggestions
    )

    override fun suggestForWord(
        currentWord: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int
    ): List<WordSuggestion> {
        if (!config.enabled || maxSuggestions <= 0) return emptyList()
        val trimmed = currentWord.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PREFIX_LEN) return emptyList()

        val foldedPrefix = foldForMatch(trimmed)
        if (foldedPrefix.isEmpty()) return emptyList()

        val casing = detectCasing(trimmed)
        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 6)

        // 1. Prefix & exact-folded (accent/ñ upgrade) completions
        fun collectPrefixFrom(entries: List<LexiconEntry>, langBonus: Int) {
            for (entry in entries) {
                if (entry.folded.startsWith(foldedPrefix)) {
                    val formatted = applyCasing(entry.word, casing)
                    val isExactIdentical = formatted == trimmed
                    if (isExactIdentical) continue
                    val isAccentUpgrade = entry.folded.length == foldedPrefix.length
                    val completionBonus = 320
                    val exactLengthBonus = if (isAccentUpgrade) 260 else 0
                    val shortGapBonus = maxOf(0, 60 - (entry.folded.length - foldedPrefix.length) * 8)
                    candidates.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = entry.languageCode,
                            score = entry.rankScore + langBonus + completionBonus + exactLengthBonus + shortGapBonus,
                            replacesCurrentWord = true,
                            kind = SuggestionKind.COMPLETION
                        )
                    )
                }
            }
        }

        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectPrefixFrom(spanishEntries, langBonus = 400)
                collectPrefixFrom(englishEntries, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectPrefixFrom(englishEntries, langBonus = 400)
                collectPrefixFrom(spanishEntries, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectPrefixFrom(spanishEntries, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectPrefixFrom(englishEntries, langBonus = 400)
            }
        }

        // 2. Intelligent offline multi-candidate spelling correction (when enabled and word >= 2 chars)
        if (config.spellingCorrectionEnabled && foldedPrefix.length >= 2) {
            val corrections = suggestCorrectionsInternal(
                trimmed = trimmed,
                folded = foldedPrefix,
                casing = casing,
                language = config.language,
                maxResults = maxSuggestions * 3
            )
            candidates.addAll(corrections)
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { suggestion ->
                suggestion.text != trimmed && seen.add(suggestion.text.lowercase(ES_LOCALE))
            }
            .take(maxSuggestions)
    }

    override fun suggestCorrections(
        word: String,
        language: PredictionLanguage,
        maxResults: Int
    ): List<WordSuggestion> {
        if (maxResults <= 0) return emptyList()
        val trimmed = word.trim()
        val folded = foldForMatch(trimmed)
        if (folded.length < 2 || folded.length > MAX_PREFIX_LEN) return emptyList()
        val casing = detectCasing(trimmed)
        val seen = HashSet<String>(maxResults * 2)
        return suggestCorrectionsInternal(
            trimmed = trimmed,
            folded = folded,
            casing = casing,
            language = language,
            maxResults = maxResults * 3
        )
            .sortedByDescending { it.score }
            .filter { it.text != trimmed && seen.add(it.text.lowercase(ES_LOCALE)) }
            .take(maxResults)
    }

    private fun suggestCorrectionsInternal(
        trimmed: String,
        folded: String,
        casing: WordCasing,
        language: PredictionLanguage,
        maxResults: Int
    ): List<WordSuggestion> {
        val results = ArrayList<WordSuggestion>(maxResults * 2)

        // 2a. Curated high-confidence typo / shorthand corrections (respects language mode)
        fun addCurated(map: Map<String, List<String>>, langCode: String, langBonus: Int) {
            val targets = map[folded] ?: return
            targets.forEachIndexed { idx, target ->
                val formatted = applyCasing(target, casing)
                if (formatted != trimmed) {
                    val isPhrase = target.contains(' ')
                    results.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = langCode,
                            score = 1380 + langBonus - idx * 45,
                            replacesCurrentWord = true,
                            kind = if (isPhrase) SuggestionKind.PHRASE else SuggestionKind.SPELLING_CORRECTION
                        )
                    )
                }
            }
        }

        when (language) {
            PredictionLanguage.SPANISH_FIRST -> {
                addCurated(SPANISH_CURATED_CORRECTIONS, "es", langBonus = 400)
                addCurated(ENGLISH_CURATED_CORRECTIONS, "en", langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                addCurated(ENGLISH_CURATED_CORRECTIONS, "en", langBonus = 400)
                addCurated(SPANISH_CURATED_CORRECTIONS, "es", langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                addCurated(SPANISH_CURATED_CORRECTIONS, "es", langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                addCurated(ENGLISH_CURATED_CORRECTIONS, "en", langBonus = 400)
            }
        }

        // 2b. Bounded Damerau-Levenshtein + keyboard/phonetic proximity over length-bucketed lexicon
        // Distance 1 for length 3..4 (prevents 50%-char false positives like "wind" -> "vida");
        // distance <= 2 for length >= 5 (with same-first-char guard for distance 2).
        val maxDist = when {
            folded.length >= 5 -> 2
            folded.length >= 3 -> 1
            else -> 0
        }
        if (maxDist == 0) return results

        fun collectFuzzy(byLength: Map<Int, List<LexiconEntry>>, langBonus: Int) {
            val minLen = maxOf(2, folded.length - maxDist)
            val maxLen = folded.length + maxDist
            for (len in minLen..maxLen) {
                val bucket = byLength[len] ?: continue
                for (entry in bucket) {
                    if (entry.folded == folded) continue
                    // Skip prefix matches already scored as COMPLETION
                    if (entry.folded.startsWith(folded)) continue

                    val dist = boundedDamerauLevenshtein(folded, entry.folded, maxDist)
                    if (dist in 1..maxDist) {
                        if (dist >= 2 && folded[0] != entry.folded[0]) continue
                        val formatted = applyCasing(entry.word, casing)
                        if (formatted == trimmed) continue
                        val distancePenalty = if (dist == 1) 180 else 460
                        val sameFirstCharBonus = if (folded[0] == entry.folded[0]) 95 else 0
                        val proximityBonus = if (dist == 1) singleEditProximityBonus(folded, entry.folded) else 0
                        val score = entry.rankScore + langBonus + sameFirstCharBonus + proximityBonus - distancePenalty
                        results.add(
                            WordSuggestion(
                                text = formatted,
                                languageCode = entry.languageCode,
                                score = score,
                                replacesCurrentWord = true,
                                kind = SuggestionKind.SPELLING_CORRECTION
                            )
                        )
                    }
                }
            }
        }

        when (language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectFuzzy(spanishByLength, langBonus = 400)
                collectFuzzy(englishByLength, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectFuzzy(englishByLength, langBonus = 400)
                collectFuzzy(spanishByLength, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectFuzzy(spanishByLength, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectFuzzy(englishByLength, langBonus = 400)
            }
        }

        return results
    }

    override fun predictNext(
        previousWord: String,
        language: PredictionLanguage,
        maxResults: Int
    ): List<WordSuggestion> = suggestNext(
        recentWords = listOf(previousWord),
        config = KeyboardPredictionConfig(
            enabled = true,
            language = language,
            nextWordEnabled = true,
            spellingCorrectionEnabled = true,
            phraseSuggestionsEnabled = true
        ),
        maxSuggestions = maxResults
    )

    override fun suggestNext(
        recentWords: List<String>,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int
    ): List<WordSuggestion> {
        if (!config.enabled || !config.nextWordEnabled || maxSuggestions <= 0) return emptyList()
        val cleaned = recentWords
            .map { foldForMatch(it.trim()) }
            .filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return emptyList()

        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 4)
        val lastWord = cleaned.last()
        val lastPair = if (cleaned.size >= 2) "${cleaned[cleaned.size - 2]} $lastWord" else null

        fun addNextCandidates(
            source: Map<String, List<NextWordCandidate>>,
            key: String,
            langBonus: Int,
            contextBonus: Int
        ) {
            val list = source[key] ?: return
            for (cand in list) {
                if (cand.isPhrase && !config.phraseSuggestionsEnabled) continue
                candidates.add(
                    WordSuggestion(
                        text = cand.text,
                        languageCode = cand.languageCode,
                        score = cand.baseScore + langBonus + contextBonus,
                        replacesCurrentWord = false,
                        kind = if (cand.isPhrase) SuggestionKind.PHRASE else SuggestionKind.NEXT_WORD
                    )
                )
            }
        }

        fun collectLanguage(
            trigrams: Map<String, List<NextWordCandidate>>,
            bigrams: Map<String, List<NextWordCandidate>>,
            langBonus: Int
        ) {
            if (lastPair != null) {
                addNextCandidates(trigrams, lastPair, langBonus = langBonus, contextBonus = 220)
            }
            addNextCandidates(bigrams, lastWord, langBonus = langBonus, contextBonus = 0)
        }

        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, langBonus = 400)
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, langBonus = 400)
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, langBonus = 400)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { seen.add(it.text.lowercase(ES_LOCALE)) }
            .take(maxSuggestions)
    }

    override fun suggestAfterTerminalPhrase(
        lastPhrase: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int
    ): List<WordSuggestion> {
        if (!config.enabled || !config.nextWordEnabled || maxSuggestions <= 0) return emptyList()
        val key = normalizePhraseKey(lastPhrase)
        if (key.isEmpty()) return emptyList()

        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 2)

        fun collect(source: Map<String, List<NextWordCandidate>>, langBonus: Int) {
            val list = source[key] ?: return
            for (cand in list) {
                if (cand.isPhrase && !config.phraseSuggestionsEnabled) continue
                candidates.add(
                    WordSuggestion(
                        text = cand.text,
                        languageCode = cand.languageCode,
                        score = cand.baseScore + langBonus,
                        replacesCurrentWord = false,
                        kind = if (cand.isPhrase) SuggestionKind.PHRASE else SuggestionKind.NEXT_WORD
                    )
                )
            }
        }

        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collect(SPANISH_TERMINAL_CONTINUATIONS, langBonus = 400)
                collect(ENGLISH_TERMINAL_CONTINUATIONS, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collect(ENGLISH_TERMINAL_CONTINUATIONS, langBonus = 400)
                collect(SPANISH_TERMINAL_CONTINUATIONS, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collect(SPANISH_TERMINAL_CONTINUATIONS, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collect(ENGLISH_TERMINAL_CONTINUATIONS, langBonus = 400)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { seen.add(it.text.lowercase(ES_LOCALE)) }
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

        private fun normalizePhraseKey(phrase: String): String =
            foldForMatch(phrase)
                .filter { it.isLetter() || it == ' ' }
                .trim()
                .replace(Regex("\\s+"), " ")

        /**
         * Bounded Optimal String Alignment (Damerau-Levenshtein) distance with early exit.
         * Returns `maxDist + 1` if the true distance exceeds [maxDist].
         */
        internal fun boundedDamerauLevenshtein(a: String, b: String, maxDist: Int): Int {
            val n = a.length
            val m = b.length
            if (abs(n - m) > maxDist) return maxDist + 1
            if (n == 0) return m
            if (m == 0) return n

            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in 0..n) dp[i][0] = i
            for (j in 0..m) dp[0][j] = j

            for (i in 1..n) {
                var rowMin = maxDist + 1
                val ca = a[i - 1]
                for (j in 1..m) {
                    val cb = b[j - 1]
                    val cost = if (ca == cb) 0 else 1
                    var best = minOf(
                        dp[i - 1][j] + 1,      // deletion
                        dp[i][j - 1] + 1,      // insertion
                        dp[i - 1][j - 1] + cost // substitution
                    )
                    if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                        best = minOf(best, dp[i - 2][j - 2] + 1) // adjacent transposition
                    }
                    dp[i][j] = best
                    if (best < rowMin) rowMin = best
                }
                if (rowMin > maxDist) return maxDist + 1
            }
            return dp[n][m]
        }

        private fun singleEditProximityBonus(typed: String, target: String): Int {
            if (typed.length != target.length) return 0
            var diffIdx = -1
            var diffCount = 0
            for (i in typed.indices) {
                if (typed[i] != target[i]) {
                    diffIdx = i
                    diffCount++
                    if (diffCount > 2) return 0
                }
            }
            // Adjacent transposition bonus (very common fast-typing typo like "hloa" -> "hola")
            if (diffCount == 2) {
                for (i in 0 until typed.length - 1) {
                    if (typed[i] == target[i + 1] && typed[i + 1] == target[i]) {
                        return 120
                    }
                }
                return 0
            }
            if (diffCount == 1 && diffIdx >= 0) {
                val c1 = typed[diffIdx]
                val c2 = target[diffIdx]
                if (areKeysNearOrPhonetic(c1, c2)) return 110
            }
            return 0
        }

        private fun areKeysNearOrPhonetic(a: Char, b: Char): Boolean {
            val neighbors = KEY_PROXIMITY_AND_PHONETIC[a] ?: return false
            return b in neighbors
        }

        private val KEY_PROXIMITY_AND_PHONETIC: Map<Char, String> = mapOf(
            'q' to "wa",
            'w' to "qesa",
            'e' to "wrds",
            'r' to "etfd",
            't' to "rygf",
            'y' to "tuhg",
            'u' to "yijh",
            'i' to "uokj",
            'o' to "iplk",
            'p' to "ol",
            'a' to "qwsz",
            's' to "awedxzccz",
            'd' to "erfcxs",
            'f' to "rtgvcd",
            'g' to "tyhbvfj",
            'h' to "yujnbg",
            'j' to "uikmnhg",
            'k' to "iolmj",
            'l' to "opk",
            'z' to "asxs",
            'x' to "zsdc",
            'c' to "xdfvs",
            'v' to "cfgbb",
            'b' to "vghnv",
            'n' to "bhjm",
            'm' to "njk"
        )

        private val SPANISH_CURATED_CORRECTIONS: Map<String, List<String>> = mapOf(
            "hi" to listOf("hola"),
            "hla" to listOf("hola", "hoja", "ola"),
            "hloa" to listOf("hola", "hoja", "ola"),
            "cimo" to listOf("cómo", "como", "cima"),
            "grasias" to listOf("gracias"),
            "grcias" to listOf("gracias"),
            "nesesito" to listOf("necesito", "necesita"),
            "nesecito" to listOf("necesito", "necesita"),
            "tambn" to listOf("también"),
            "tmb" to listOf("también"),
            "tbn" to listOf("también"),
            "estaz" to listOf("estás"),
            "estas" to listOf("estás"),
            "espanol" to listOf("español"),
            "xq" to listOf("porque", "por qué"),
            "pq" to listOf("porque", "por qué"),
            "fabor" to listOf("favor"),
            "porfa" to listOf("por favor"),
            "buenoz" to listOf("buenos"),
            "komo" to listOf("cómo", "como"),
            "qeu" to listOf("qué", "que"),
            "bn" to listOf("bien"),
            "msj" to listOf("mensaje")
        )

        private val ENGLISH_CURATED_CORRECTIONS: Map<String, List<String>> = mapOf(
            "teh" to listOf("the"),
            "thx" to listOf("thanks"),
            "pls" to listOf("please"),
            "plz" to listOf("please"),
            "helo" to listOf("hello"),
            "hllo" to listOf("hello"),
            "wiht" to listOf("with"),
            "taht" to listOf("that"),
            "becuase" to listOf("because"),
            "woudl" to listOf("would"),
            "shoudl" to listOf("should"),
            "coudl" to listOf("could"),
            "recieve" to listOf("receive"),
            "wierd" to listOf("weird")
        )

        private fun next(text: String, lang: String, score: Int, phrase: Boolean = text.contains(' ')) =
            NextWordCandidate(text = text, languageCode = lang, baseScore = score, isPhrase = phrase)

        private val SPANISH_TERMINAL_CONTINUATIONS: Map<String, List<NextWordCandidate>> = mapOf(
            "como estas" to listOf(
                next("Espero que bien", "es", 960, phrase = true),
                next("Todo bien por aquí", "es", 930, phrase = true),
                next("¿Todo bien?", "es", 900, phrase = true)
            ),
            "que tal" to listOf(
                next("¿Cómo va todo?", "es", 950, phrase = true),
                next("Espero que bien", "es", 920, phrase = true),
                next("Todo bien por aquí", "es", 890, phrase = true)
            ),
            "todo bien" to listOf(
                next("Gracias", "es", 940, phrase = false),
                next("Te cuento", "es", 910, phrase = true),
                next("¿Necesitas algo?", "es", 880, phrase = true)
            ),
            "como te va" to listOf(
                next("Espero que bien", "es", 950, phrase = true),
                next("Todo bien por aquí", "es", 920, phrase = true),
                next("Cuéntame", "es", 880, phrase = false)
            ),
            "y tu" to listOf(
                next("Todo bien", "es", 950, phrase = true),
                next("Muy bien gracias", "es", 920, phrase = true),
                next("Aquí trabajando", "es", 890, phrase = true)
            ),
            "como va todo" to listOf(
                next("Espero que bien", "es", 950, phrase = true),
                next("Por aquí todo bien", "es", 920, phrase = true),
                next("Avísame cualquier cosa", "es", 880, phrase = true)
            )
        )

        private val ENGLISH_TERMINAL_CONTINUATIONS: Map<String, List<NextWordCandidate>> = mapOf(
            "how are you" to listOf(
                next("Hope you are well", "en", 950, phrase = true),
                next("All good here", "en", 920, phrase = true),
                next("Let me know", "en", 890, phrase = true)
            ),
            "how is it going" to listOf(
                next("Hope all is well", "en", 950, phrase = true),
                next("All good here", "en", 920, phrase = true),
                next("Let me know", "en", 890, phrase = true)
            )
        )

        private val SPANISH_BIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hola" to listOf(
                next("¿cómo estás?", "es", 960, phrase = true),
                next("buenos días", "es", 920, phrase = true),
                next("¿qué tal?", "es", 890, phrase = true),
                next("gracias", "es", 820, phrase = false)
            ),
            "buenos" to listOf(
                next("días", "es", 970, phrase = false),
                next("resultados", "es", 850, phrase = false),
                next("días a todos", "es", 820, phrase = true)
            ),
            "buenas" to listOf(
                next("tardes", "es", 960, phrase = false),
                next("noches", "es", 950, phrase = false),
                next("noticias", "es", 840, phrase = false)
            ),
            "dias" to listOf(
                next("¿cómo estás?", "es", 940, phrase = true),
                next("a todos", "es", 910, phrase = true),
                next("espero que bien", "es", 880, phrase = true)
            ),
            "tardes" to listOf(
                next("¿cómo estás?", "es", 940, phrase = true),
                next("a todos", "es", 910, phrase = true),
                next("gracias", "es", 870, phrase = false)
            ),
            "noches" to listOf(
                next("a todos", "es", 940, phrase = true),
                next("hasta mañana", "es", 920, phrase = true),
                next("descansa", "es", 880, phrase = false)
            ),
            "gracias" to listOf(
                next("por", "es", 950, phrase = false),
                next("a ti", "es", 920, phrase = true),
                next("de nada", "es", 880, phrase = true),
                next("por todo", "es", 870, phrase = true)
            ),
            "muchas" to listOf(
                next("gracias", "es", 980, phrase = false),
                next("veces", "es", 860, phrase = false),
                next("cosas", "es", 820, phrase = false)
            ),
            "mucho" to listOf(
                next("gusto", "es", 940, phrase = false),
                next("mejor", "es", 910, phrase = false),
                next("tiempo", "es", 880, phrase = false)
            ),
            "por" to listOf(
                next("favor", "es", 970, phrase = false),
                next("eso", "es", 900, phrase = false),
                next("ejemplo", "es", 880, phrase = false),
                next("aquí", "es", 840, phrase = false)
            ),
            "favor" to listOf(
                next("revisa", "es", 940, phrase = false),
                next("espera", "es", 910, phrase = false),
                next("avísame", "es", 890, phrase = false)
            ),
            "de" to listOf(
                next("nada", "es", 940, phrase = false),
                next("acuerdo", "es", 920, phrase = false),
                next("nuevo", "es", 870, phrase = false)
            ),
            "como" to listOf(
                next("estás?", "es", 950, phrase = false),
                next("te va?", "es", 910, phrase = true),
                next("funciona", "es", 870, phrase = false)
            ),
            "que" to listOf(
                next("tal?", "es", 940, phrase = false),
                next("bien", "es", 910, phrase = false),
                next("bueno", "es", 890, phrase = false)
            ),
            "hasta" to listOf(
                next("luego", "es", 950, phrase = false),
                next("pronto", "es", 920, phrase = false),
                next("mañana", "es", 900, phrase = false)
            ),
            "nos" to listOf(
                next("vemos", "es", 940, phrase = false),
                next("vemos luego", "es", 910, phrase = true),
                next("hablamos", "es", 870, phrase = false)
            ),
            "estoy" to listOf(
                next("bien", "es", 950, phrase = false),
                next("listo", "es", 910, phrase = false),
                next("trabajando", "es", 880, phrase = false)
            ),
            "estamos" to listOf(
                next("listos", "es", 940, phrase = false),
                next("trabajando", "es", 910, phrase = false),
                next("en contacto", "es", 880, phrase = true)
            ),
            "esta" to listOf(
                next("bien", "es", 950, phrase = false),
                next("listo", "es", 910, phrase = false),
                next("funcionando", "es", 880, phrase = false)
            ),
            "este" to listOf(
                next("archivo", "es", 920, phrase = false),
                next("mensaje", "es", 900, phrase = false),
                next("problema", "es", 880, phrase = false)
            ),
            "esto" to listOf(
                next("funciona", "es", 940, phrase = false),
                next("está bien", "es", 910, phrase = true),
                next("es", "es", 880, phrase = false)
            ),
            "todo" to listOf(
                next("bien", "es", 960, phrase = false),
                next("listo", "es", 920, phrase = false),
                next("perfecto", "es", 890, phrase = false)
            ),
            "todos" to listOf(
                next("los días", "es", 930, phrase = true),
                next("están bien", "es", 900, phrase = true),
                next("gracias", "es", 870, phrase = false)
            ),
            "muy" to listOf(
                next("bien", "es", 960, phrase = false),
                next("bueno", "es", 910, phrase = false),
                next("rápido", "es", 870, phrase = false)
            ),
            "bien" to listOf(
                next("gracias", "es", 950, phrase = false),
                next("por aquí", "es", 920, phrase = true),
                next("¿y tú?", "es", 890, phrase = true)
            ),
            "sin" to listOf(
                next("problema", "es", 950, phrase = false),
                next("duda", "es", 910, phrase = false),
                next("embargo", "es", 880, phrase = false)
            ),
            "con" to listOf(
                next("mucho gusto", "es", 940, phrase = true),
                next("todo", "es", 900, phrase = false),
                next("eso", "es", 870, phrase = false)
            ),
            "un" to listOf(
                next("momento", "es", 940, phrase = false),
                next("poco", "es", 900, phrase = false),
                next("saludo", "es", 870, phrase = false)
            ),
            "una" to listOf(
                next("vez", "es", 930, phrase = false),
                next("pregunta", "es", 910, phrase = false),
                next("prueba", "es", 880, phrase = false)
            ),
            "no" to listOf(
                next("hay problema", "es", 940, phrase = true),
                next("puedo", "es", 900, phrase = false),
                next("funciona", "es", 880, phrase = false)
            ),
            "si" to listOf(
                next("claro", "es", 940, phrase = false),
                next("quieres", "es", 910, phrase = false),
                next("puedes", "es", 880, phrase = false)
            ),
            "ya" to listOf(
                next("está", "es", 950, phrase = false),
                next("listo", "es", 910, phrase = false),
                next("funciona", "es", 880, phrase = false)
            ),
            "lo" to listOf(
                next("siento", "es", 940, phrase = false),
                next("reviso", "es", 900, phrase = false),
                next("hago", "es", 870, phrase = false)
            ),
            "puedo" to listOf(
                next("ayudar", "es", 940, phrase = false),
                next("hacer", "es", 900, phrase = false),
                next("ver", "es", 870, phrase = false)
            ),
            "puedes" to listOf(
                next("ver", "es", 940, phrase = false),
                next("revisar", "es", 910, phrase = false),
                next("enviar", "es", 880, phrase = false)
            ),
            "puede" to listOf(
                next("ser", "es", 940, phrase = false),
                next("hacer", "es", 900, phrase = false),
                next("funcionar", "es", 870, phrase = false)
            ),
            "podemos" to listOf(
                next("hacer", "es", 940, phrase = false),
                next("ver", "es", 910, phrase = false),
                next("probar", "es", 880, phrase = false)
            ),
            "necesito" to listOf(
                next("ayuda", "es", 950, phrase = false),
                next("ver", "es", 900, phrase = false),
                next("revisar", "es", 870, phrase = false)
            ),
            "quiero" to listOf(
                next("ver", "es", 940, phrase = false),
                next("saber", "es", 910, phrase = false),
                next("probar", "es", 880, phrase = false)
            ),
            "tengo" to listOf(
                next("una pregunta", "es", 940, phrase = true),
                next("tiempo", "es", 900, phrase = false),
                next("que", "es", 880, phrase = false)
            ),
            "te" to listOf(
                next("envío", "es", 940, phrase = false),
                next("aviso", "es", 910, phrase = false),
                next("parece", "es", 880, phrase = false)
            ),
            "me" to listOf(
                next("parece", "es", 940, phrase = false),
                next("gusta", "es", 910, phrase = false),
                next("avisas", "es", 880, phrase = false)
            ),
            "tambien" to listOf(
                next("puedo", "es", 930, phrase = false),
                next("está bien", "es", 900, phrase = true),
                next("gracias", "es", 870, phrase = false)
            ),
            "ahora" to listOf(
                next("mismo", "es", 950, phrase = false),
                next("sí", "es", 910, phrase = false),
                next("puedo", "es", 880, phrase = false)
            ),
            "despues" to listOf(
                next("te aviso", "es", 940, phrase = true),
                next("hablamos", "es", 910, phrase = false),
                next("vemos", "es", 880, phrase = false)
            ),
            "hoy" to listOf(
                next("puedo", "es", 930, phrase = false),
                next("es", "es", 900, phrase = false),
                next("tengo", "es", 880, phrase = false)
            ),
            "manana" to listOf(
                next("hablamos", "es", 940, phrase = false),
                next("te aviso", "es", 910, phrase = true),
                next("vemos", "es", 880, phrase = false)
            ),
            "aqui" to listOf(
                next("todo bien", "es", 940, phrase = true),
                next("está", "es", 910, phrase = false),
                next("tienes", "es", 880, phrase = false)
            ),
            "claro" to listOf(
                next("que sí", "es", 950, phrase = true),
                next("sin problema", "es", 910, phrase = true),
                next("gracias", "es", 880, phrase = false)
            ),
            "perfecto" to listOf(
                next("muchas gracias", "es", 950, phrase = true),
                next("entonces", "es", 910, phrase = false),
                next("listo", "es", 880, phrase = false)
            ),
            "listo" to listOf(
                next("ya está", "es", 940, phrase = true),
                next("gracias", "es", 910, phrase = false),
                next("ahora", "es", 880, phrase = false)
            ),
            "espero" to listOf(
                next("que bien", "es", 950, phrase = true),
                next("que estés bien", "es", 920, phrase = true),
                next("tu respuesta", "es", 890, phrase = true)
            ),
            "creo" to listOf(
                next("que sí", "es", 950, phrase = true),
                next("que está bien", "es", 910, phrase = true),
                next("que funciona", "es", 880, phrase = true)
            ),
            "parece" to listOf(
                next("bien", "es", 950, phrase = false),
                next("perfecto", "es", 920, phrase = false),
                next("genial", "es", 890, phrase = false)
            ),
            "funciona" to listOf(
                next("muy bien", "es", 950, phrase = true),
                next("perfecto", "es", 920, phrase = false),
                next("ahora", "es", 880, phrase = false)
            ),
            "ayuda" to listOf(
                next("por favor", "es", 950, phrase = true),
                next("con esto", "es", 910, phrase = true),
                next("gracias", "es", 880, phrase = false)
            ),
            "problema" to listOf(
                next("ya está", "es", 930, phrase = true),
                next("gracias", "es", 900, phrase = false),
                next("por aquí", "es", 870, phrase = true)
            ),
            "a" to listOf(
                next("todos", "es", 940, phrase = false),
                next("ti", "es", 910, phrase = false),
                next("ver", "es", 880, phrase = false)
            ),
            "ti" to listOf(
                next("por todo", "es", 940, phrase = true),
                next("también", "es", 910, phrase = false),
                next("un saludo", "es", 880, phrase = true)
            ),
            "nada" to listOf(
                next("con gusto", "es", 940, phrase = true),
                next("cuando quieras", "es", 910, phrase = true),
                next("un saludo", "es", 880, phrase = true)
            ),
            "saludos" to listOf(
                next("a todos", "es", 950, phrase = true),
                next("hasta pronto", "es", 910, phrase = true),
                next("gracias", "es", 880, phrase = false)
            ),
            "disculpa" to listOf(
                next("por favor", "es", 940, phrase = true),
                next("la espera", "es", 910, phrase = true),
                next("un momento", "es", 880, phrase = true)
            ),
            "perdon" to listOf(
                next("por la espera", "es", 940, phrase = true),
                next("un momento", "es", 910, phrase = true),
                next("gracias", "es", 880, phrase = false)
            ),
            "luego" to listOf(
                next("te aviso", "es", 940, phrase = true),
                next("hablamos", "es", 910, phrase = false),
                next("nos vemos", "es", 880, phrase = true)
            ),
            "pronto" to listOf(
                next("te aviso", "es", 940, phrase = true),
                next("hablamos", "es", 910, phrase = false),
                next("saludos", "es", 880, phrase = false)
            ),
            "para" to listOf(
                next("ver", "es", 930, phrase = false),
                next("ti", "es", 900, phrase = false),
                next("eso", "es", 870, phrase = false)
            ),
            "pero" to listOf(
                next("bueno", "es", 930, phrase = false),
                next("ahora", "es", 900, phrase = false),
                next("creo que", "es", 870, phrase = true)
            ),
            "porque" to listOf(
                next("no", "es", 930, phrase = false),
                next("ahora", "es", 900, phrase = false),
                next("necesito", "es", 870, phrase = false)
            ),
            "cuando" to listOf(
                next("puedas", "es", 950, phrase = false),
                next("quieras", "es", 920, phrase = false),
                next("estés listo", "es", 880, phrase = true)
            ),
            "donde" to listOf(
                next("está", "es", 940, phrase = false),
                next("estás", "es", 910, phrase = false),
                next("puedo", "es", 880, phrase = false)
            ),
            "hacer" to listOf(
                next("una prueba", "es", 940, phrase = true),
                next("esto", "es", 910, phrase = false),
                next("el cambio", "es", 880, phrase = true)
            ),
            "enviar" to listOf(
                next("el archivo", "es", 940, phrase = true),
                next("el mensaje", "es", 910, phrase = true),
                next("ahora", "es", 880, phrase = false)
            ),
            "envio" to listOf(
                next("el archivo", "es", 940, phrase = true),
                next("el mensaje", "es", 910, phrase = true),
                next("un saludo", "es", 880, phrase = true)
            ),
            "aviso" to listOf(
                next("cuando pueda", "es", 940, phrase = true),
                next("luego", "es", 910, phrase = false),
                next("pronto", "es", 880, phrase = false)
            )
        )

        private val SPANISH_TRIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "buenos dias" to listOf(
                next("¿cómo estás?", "es", 960, phrase = true),
                next("a todos", "es", 910, phrase = true),
                next("gracias", "es", 860, phrase = false)
            ),
            "buenas tardes" to listOf(
                next("¿cómo estás?", "es", 960, phrase = true),
                next("a todos", "es", 910, phrase = true),
                next("gracias", "es", 860, phrase = false)
            ),
            "buenas noches" to listOf(
                next("a todos", "es", 940, phrase = true),
                next("hasta mañana", "es", 920, phrase = true),
                next("gracias", "es", 860, phrase = false)
            ),
            "muchas gracias" to listOf(
                next("por todo", "es", 960, phrase = true),
                next("por", "es", 930, phrase = false),
                next("a ti", "es", 900, phrase = true)
            ),
            "gracias por" to listOf(
                next("todo", "es", 950, phrase = false),
                next("tu ayuda", "es", 930, phrase = true),
                next("avisar", "es", 890, phrase = false)
            ),
            "por favor" to listOf(
                next("revisa", "es", 940, phrase = false),
                next("espera", "es", 910, phrase = false),
                next("gracias", "es", 880, phrase = false)
            ),
            "todo bien" to listOf(
                next("gracias", "es", 950, phrase = false),
                next("por aquí", "es", 920, phrase = true),
                next("¿y tú?", "es", 890, phrase = true)
            ),
            "no hay" to listOf(
                next("problema", "es", 970, phrase = false),
                next("de qué", "es", 920, phrase = true),
                next("nada", "es", 880, phrase = false)
            ),
            "espero que" to listOf(
                next("estés bien", "es", 960, phrase = true),
                next("todo bien", "es", 930, phrase = true),
                next("puedas", "es", 890, phrase = false)
            ),
            "por aqui" to listOf(
                next("todo bien", "es", 950, phrase = true),
                next("gracias", "es", 910, phrase = false),
                next("¿y tú?", "es", 880, phrase = true)
            ),
            "a ti" to listOf(
                next("por todo", "es", 950, phrase = true),
                next("también", "es", 910, phrase = false),
                next("un saludo", "es", 880, phrase = true)
            ),
            "de nada" to listOf(
                next("con mucho gusto", "es", 950, phrase = true),
                next("cuando quieras", "es", 910, phrase = true),
                next("un saludo", "es", 880, phrase = true)
            ),
            "te envio" to listOf(
                next("el archivo", "es", 950, phrase = true),
                next("el mensaje", "es", 920, phrase = true),
                next("un saludo", "es", 880, phrase = true)
            ),
            "me parece" to listOf(
                next("muy bien", "es", 950, phrase = true),
                next("perfecto", "es", 920, phrase = false),
                next("genial", "es", 890, phrase = false)
            ),
            "necesito ayuda" to listOf(
                next("por favor", "es", 950, phrase = true),
                next("con esto", "es", 920, phrase = true),
                next("gracias", "es", 880, phrase = false)
            )
        )

        private val ENGLISH_BIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hello" to listOf(
                next("how are you?", "en", 950, phrase = true),
                next("there", "en", 920, phrase = false),
                next("everyone", "en", 890, phrase = false)
            ),
            "hi" to listOf(
                next("there", "en", 940, phrase = false),
                next("how are you?", "en", 920, phrase = true),
                next("everyone", "en", 880, phrase = false)
            ),
            "good" to listOf(
                next("morning", "en", 960, phrase = false),
                next("afternoon", "en", 930, phrase = false),
                next("evening", "en", 900, phrase = false)
            ),
            "morning" to listOf(
                next("everyone", "en", 940, phrase = false),
                next("how are you?", "en", 910, phrase = true),
                next("all", "en", 870, phrase = false)
            ),
            "thank" to listOf(
                next("you", "en", 980, phrase = false),
                next("you very much", "en", 930, phrase = true),
                next("you so much", "en", 900, phrase = true)
            ),
            "thanks" to listOf(
                next("a lot", "en", 950, phrase = true),
                next("for", "en", 920, phrase = false),
                next("so much", "en", 900, phrase = true)
            ),
            "you" to listOf(
                next("very much", "en", 940, phrase = true),
                next("can", "en", 900, phrase = false),
                next("later", "en", 870, phrase = false)
            ),
            "how" to listOf(
                next("are you?", "en", 960, phrase = true),
                next("is it going?", "en", 900, phrase = true),
                next("about", "en", 870, phrase = false)
            ),
            "see" to listOf(
                next("you later", "en", 950, phrase = true),
                next("you soon", "en", 920, phrase = true),
                next("you", "en", 890, phrase = false)
            ),
            "please" to listOf(
                next("let me know", "en", 940, phrase = true),
                next("check", "en", 910, phrase = false),
                next("wait", "en", 880, phrase = false)
            ),
            "no" to listOf(
                next("problem", "en", 960, phrase = false),
                next("worries", "en", 920, phrase = false),
                next("thanks", "en", 880, phrase = false)
            ),
            "let" to listOf(
                next("me know", "en", 960, phrase = true),
                next("me check", "en", 920, phrase = true),
                next("us", "en", 870, phrase = false)
            ),
            "sounds" to listOf(
                next("good", "en", 960, phrase = false),
                next("great", "en", 920, phrase = false),
                next("perfect", "en", 880, phrase = false)
            ),
            "there" to listOf(
                next("how are you?", "en", 940, phrase = true),
                next("is", "en", 900, phrase = false),
                next("are", "en", 870, phrase = false)
            ),
            "everyone" to listOf(
                next("how are you?", "en", 940, phrase = true),
                next("thanks", "en", 900, phrase = false),
                next("please", "en", 870, phrase = false)
            ),
            "great" to listOf(
                next("thanks", "en", 940, phrase = false),
                next("work", "en", 910, phrase = false),
                next("see you later", "en", 880, phrase = true)
            ),
            "ready" to listOf(
                next("to go", "en", 940, phrase = true),
                next("now", "en", 910, phrase = false),
                next("thanks", "en", 880, phrase = false)
            ),
            "sorry" to listOf(
                next("about that", "en", 940, phrase = true),
                next("for the delay", "en", 910, phrase = true),
                next("please wait", "en", 880, phrase = true)
            )
        )

        private val ENGLISH_TRIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "thank you" to listOf(
                next("very much", "en", 960, phrase = true),
                next("so much", "en", 930, phrase = true),
                next("for", "en", 900, phrase = false)
            ),
            "good morning" to listOf(
                next("everyone", "en", 950, phrase = false),
                next("how are you?", "en", 920, phrase = true),
                next("all", "en", 860, phrase = false)
            ),
            "see you" to listOf(
                next("later", "en", 960, phrase = false),
                next("soon", "en", 930, phrase = false),
                next("tomorrow", "en", 900, phrase = false)
            ),
            "let me" to listOf(
                next("know", "en", 970, phrase = false),
                next("check", "en", 930, phrase = false),
                next("see", "en", 890, phrase = false)
            ),
            "all good" to listOf(
                next("here", "en", 950, phrase = false),
                next("thanks", "en", 920, phrase = false),
                next("now", "en", 880, phrase = false)
            )
        )

        // High-frequency Spanish lexicon ordered by everyday & remote-PC productivity priority
        private val SPANISH_LEXICON: List<String> = listOf(
            "hola", "gracias", "buenos", "buenas", "días", "tardes", "noches", "por", "favor",
            "también", "está", "estás", "están", "estoy", "estamos", "estar", "estado", "esto", "esta", "este",
            "más", "muy", "mucho", "muchas", "muchos", "bien", "todo", "todos", "todas", "nada",
            "qué", "cómo", "cuándo", "dónde", "quién", "cuál", "cuáles", "porque", "para", "pero",
            "puede", "puedo", "puedes", "podemos", "pueden", "posible", "necesito", "necesita", "necesitas", "necesitamos", "quiero", "quiere",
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
            "tampoco", "todavía", "aún", "ya", "casi", "apenas", "demasiado", "bastante", "poco",
            "persona", "personas", "gente", "familia", "amigo", "amiga", "casa", "ciudad", "país", "mundo",
            "vida", "día", "semana", "mes", "hora", "minuto", "momento", "vez", "veces",
            "parte", "lugar", "caso", "forma", "manera", "ejemplo", "cambio", "cambios", "nivel", "tipo",
            "ayuda", "ayudar", "pregunta", "respuesta", "comentario", "nota", "notas", "texto",
            "palabra", "palabras", "frase", "idioma", "audio", "video", "imagen", "foto", "captura", "internet",
            "red", "señal", "batería", "volumen", "brillo", "modo", "tema", "oscuro", "tamaño",
            "espera", "esperar", "continuar", "detener", "reiniciar", "actualizar", "instalar", "descargar", "subir", "bajar",
            "mover", "seleccionar", "arrastrar", "soltar", "pulsar", "tocar", "activar", "desactivar", "habilitar", "deshabilitar",
            "ver", "mirar", "escuchar", "hablar", "decir", "pensar", "saber", "conocer", "entender", "recordar",
            "creo", "parece", "funciona", "funcionando", "excelente", "genial", "importante", "diferente", "disponible", "necesario",
            "gusto", "acuerdo", "luego", "pronto", "vemos", "hablamos", "siento", "reviso", "revisar", "aviso", "avisar", "saludo", "saludos",
            "tal", "bueno", "cima", "hoja", "ola", "espero", "disculpa", "perdón", "tú", "ti", "envío", "revisa", "descansa", "cuento", "noticias"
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
            "fast", "slow", "smooth", "easy", "ready", "done", "confirm", "continue", "wait",
            "everyone", "today", "tomorrow", "later", "soon", "great", "perfect", "receive", "weird", "sorry", "worries"
        ).distinct()
    }
}
