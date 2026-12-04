package com.androidremote.domain.keyboard

import android.content.res.AssetManager
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Lightweight, 100% offline, deterministic bilingual WORD-ONLY keyboard intelligence engine
 * (Spanish first + English) — Phases D.4.0, D.4.1, D.4.1.1 & D.4.1.2.
 *
 * Strict Phase D.4.1.2 invariant:
 * - EVERY returned suggestion is a single lexical word ([SingleWordValidator.isSingleWord]).
 * - Multiword expressions and complete phrases are NEVER returned.
 *
 * Capabilities:
 * - Prefix word completion with diacritic folding ("sen"/"señ" -> "señor", "señora", "señorita";
 *   "espanol" -> "español"; "tamb" -> "también") and exact casing preservation.
 * - Multi-candidate bounded Damerau-Levenshtein + keyboard/phonetic-proximity spelling correction
 *   ("cimo" -> "cómo", "como", "cima"; "hloa" -> "hola", "hoja", "ola"; "grasias" -> "gracias";
 *   "nesesito" -> "necesito", "necesita") — never auto-replaces without user tap.
 * - Continuous word-by-word contextual next-word prediction using Spanish & English bigrams,
 *   trigrams, and capitalized single-word sentence starters after terminal punctuation.
 *
 * Privacy & performance:
 * - Zero external dependencies, zero network access, zero logging of user input.
 * - Precomputed length buckets for bounded, sub-millisecond evaluation on-device.
 */
class OfflineBilingualPredictionEngine(
    @Volatile private var personalizedProvider: PersonalizedDictionaryProvider? = null
) :
    WordPredictionEngine,
    SpellingCorrectionProvider,
    NextWordPredictor {

    private data class NextWordCandidate(
        val word: String,
        val languageCode: String,
        val baseScore: Int
    )

    private val coreSpanishEntries: List<OfflineLexiconIndex.Entry> = SPANISH_LEXICON
        .filter { SingleWordValidator.isSingleWord(it) }
        .mapIndexed { idx, w ->
            OfflineLexiconIndex.Entry(
                word = w,
                folded = foldForMatch(w),
                rankScore = 1000 - idx,
                languageCode = "es"
            )
        }

    private val coreEnglishEntries: List<OfflineLexiconIndex.Entry> = ENGLISH_LEXICON
        .filter { SingleWordValidator.isSingleWord(it) }
        .mapIndexed { idx, w ->
            OfflineLexiconIndex.Entry(
                word = w,
                folded = foldForMatch(w),
                rankScore = 1000 - idx,
                languageCode = "en"
            )
        }

    @Volatile
    private var spanishIndex: OfflineLexiconIndex = OfflineLexiconIndex.build("es", coreSpanishEntries)

    @Volatile
    private var englishIndex: OfflineLexiconIndex = OfflineLexiconIndex.build("en", coreEnglishEntries)

    @Volatile
    private var namesIndex: OfflineLexiconIndex = OfflineLexiconIndex.empty("names")

    @Volatile
    private var expandedSpanishContext: OfflineContextGraph = OfflineContextGraph.empty("es")

    @Volatile
    private var expandedEnglishContext: OfflineContextGraph = OfflineContextGraph.empty("en")

    @Volatile
    private var expandedLoaded: Boolean = false

    val spanishVocabularySize: Int get() = spanishIndex.entryCount
    val englishVocabularySize: Int get() = englishIndex.entryCount
    val namesVocabularySize: Int get() = namesIndex.entryCount
    val isExpandedDictionaryLoaded: Boolean get() = expandedLoaded

    fun loadExpandedContextGraphs(spanishStream: InputStream?, englishStream: InputStream?) {
        if (spanishStream != null) {
            expandedSpanishContext = OfflineContextGraph.loadFromGzipTsv(spanishStream, "es")
        }
        if (englishStream != null) {
            expandedEnglishContext = OfflineContextGraph.loadFromGzipTsv(englishStream, "en")
        }
    }

    fun loadExpandedContextFromAssets(assets: AssetManager): Boolean {
        val es = OfflineContextGraph.loadFromAssets(assets, OfflineContextGraph.ASSET_CONTEXT_ES, "es")
        val en = OfflineContextGraph.loadFromAssets(assets, OfflineContextGraph.ASSET_CONTEXT_EN, "en")
        if (es != null) expandedSpanishContext = es
        if (en != null) expandedEnglishContext = en
        return es != null || en != null
    }

    fun setPersonalizedProvider(provider: PersonalizedDictionaryProvider?) {
        personalizedProvider = provider
    }

    /**
     * Loads the expanded offline gzipped frequency dictionaries from streams (safe to call on Dispatchers.IO).
     * Merges with core fallback entries and swaps indexes atomically without blocking UI.
     */
    fun loadExpandedDictionaries(
        spanishGzipStream: InputStream?,
        englishGzipStream: InputStream?,
        namesGzipStream: InputStream? = null
    ) {
        val nextEs = if (spanishGzipStream != null) {
            OfflineLexiconIndex.loadFromGzipTsv(spanishGzipStream, "es", coreSpanishEntries)
        } else {
            spanishIndex
        }
        val nextEn = if (englishGzipStream != null) {
            OfflineLexiconIndex.loadFromGzipTsv(englishGzipStream, "en", coreEnglishEntries)
        } else {
            englishIndex
        }
        val nextNames = if (namesGzipStream != null) {
            OfflineLexiconIndex.loadFromGzipTsv(namesGzipStream, "names", emptyList())
        } else {
            namesIndex
        }
        spanishIndex = nextEs
        englishIndex = nextEn
        namesIndex = nextNames
        expandedLoaded = true
    }

    /**
     * Convenience loader for Android [AssetManager] (`assets/dict/es_words.tsv.gz`, `en_words.tsv.gz`,
     * and unified Latin American / US `names_latam_us.tsv.gz`).
     * Call exclusively from a background IO dispatcher.
     */
    fun loadExpandedDictionariesFromAssets(assets: AssetManager): Boolean = try {
        val esStream = OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, ASSET_ES_DICT)
        val enStream = OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, ASSET_EN_DICT)
        val namesStream = OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, ASSET_NAMES_DICT)
        if (esStream == null && enStream == null && namesStream == null) {
            false
        } else {
            loadExpandedDictionaries(esStream, enStream, namesStream)
            true
        }
    } catch (_: Exception) {
        false
    }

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
            phraseSuggestionsEnabled = false
        ),
        maxSuggestions = maxSuggestions
    )

    override fun suggestForWord(
        currentWord: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int
    ): List<WordSuggestion> = suggestForWord(
        currentWord = currentWord,
        config = config,
        maxSuggestions = maxSuggestions,
        touchHints = emptyList()
    )

    fun suggestForWord(
        currentWord: String,
        config: KeyboardPredictionConfig,
        maxSuggestions: Int = 4,
        touchHints: List<TouchCharHint> = emptyList(),
        touchStrength: TouchCorrectionStrength = TouchCorrectionStrength.LOW
    ): List<WordSuggestion> {
        if (!config.enabled || maxSuggestions <= 0) return emptyList()
        val trimmed = currentWord.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PREFIX_LEN) return emptyList()

        val foldedPrefix = foldForMatch(trimmed)
        if (foldedPrefix.isEmpty()) return emptyList()

        val casing = detectCasing(trimmed)
        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 6)

        // 0. Optional user-authorized local personalized dictionary (highest priority when enabled)
        personalizedProvider?.lookupPrefix(trimmed, maxSuggestions)?.forEach { p ->
            if (SingleWordValidator.isSingleWord(p.text)) {
                val formatted = CapitalizationEngine.formatForContext(
                    canonicalWord = p.text,
                    caseStyle = p.caseStyle,
                    typedPrefix = trimmed,
                    shiftMode = KeyboardShiftMode.OFF,
                    isSentenceStart = false,
                    isContextSynchronized = true
                )
                if (formatted != trimmed) {
                    candidates.add(p.copy(text = formatted, replacesCurrentWord = true))
                }
            }
        }

        // 0b. Built-in canonical mixed-case app/brand/tech names (prefix & exact case-upgrade completion)
        for (brand in CANONICAL_BRAND_ENTRIES) {
            val langAllowed = brand.isCrossLingual || when (config.language) {
                PredictionLanguage.SPANISH_ONLY -> brand.languageCode == "es"
                PredictionLanguage.ENGLISH_ONLY -> brand.languageCode == "en"
                else -> true
            }
            if (!langAllowed) continue
            if (brand.folded.startsWith(foldedPrefix)) {
                val formatted = CapitalizationEngine.formatForContext(
                    canonicalWord = brand.word,
                    caseStyle = brand.caseStyle,
                    typedPrefix = trimmed,
                    shiftMode = KeyboardShiftMode.OFF,
                    isSentenceStart = false,
                    isContextSynchronized = true
                )
                if (formatted != trimmed) {
                    val exactUpgradeBonus = if (brand.folded.length == foldedPrefix.length) 260 else 0
                    candidates.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = brand.languageCode,
                            score = 1320 + exactUpgradeBonus,
                            replacesCurrentWord = true,
                            kind = SuggestionKind.COMPLETION,
                            caseStyle = brand.caseStyle
                        )
                    )
                }
            }
        }

        // 1. Indexed O(log N) / O(1) prefix & exact-folded (accent/ñ upgrade) completions
        fun collectPrefixFrom(index: OfflineLexiconIndex, langBonus: Int) {
            val entries = index.lookupPrefix(foldedPrefix, maxCandidates = maxSuggestions * 8)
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

        val esIdx = spanishIndex
        val enIdx = englishIndex
        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectPrefixFrom(esIdx, langBonus = 400)
                collectPrefixFrom(enIdx, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectPrefixFrom(enIdx, langBonus = 400)
                collectPrefixFrom(esIdx, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectPrefixFrom(esIdx, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectPrefixFrom(enIdx, langBonus = 400)
            }
        }

        // 1b. Unified Latin American & US names/surnames prefix completion (preserving proper capitalization)
        val namesIdx = namesIndex
        if (namesIdx.entryCount > 0 && foldedPrefix.length >= 2) {
            val nameEntries = namesIdx.lookupPrefix(foldedPrefix, maxCandidates = maxSuggestions * 4)
            for (entry in nameEntries) {
                val formatted = if (casing == WordCasing.UPPER) {
                    entry.word.uppercase(ES_LOCALE)
                } else {
                    entry.word
                }
                if (formatted != trimmed) {
                    val exactFoldBonus = if (entry.folded == foldedPrefix) 560 else 0
                    val capBonus = if (trimmed.firstOrNull()?.isUpperCase() == true) 220 else 0
                    val lengthDiffPenalty = (entry.folded.length - foldedPrefix.length) * 14
                    candidates.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = if (config.language == PredictionLanguage.ENGLISH_ONLY) "en" else "es",
                            score = entry.rankScore + 800 + exactFoldBonus + capBonus - lengthDiffPenalty,
                            replacesCurrentWord = true,
                            kind = SuggestionKind.COMPLETION,
                            caseStyle = CapitalizationEngine.classifyCanonicalCaseStyle(entry.word)
                        )
                    )
                }
            }
        }

        // 2. Intelligent offline multi-candidate spelling correction (single words only)
        if (config.spellingCorrectionEnabled && foldedPrefix.length >= 2) {
            val corrections = suggestCorrectionsInternal(
                trimmed = trimmed,
                folded = foldedPrefix,
                casing = casing,
                language = config.language,
                maxResults = maxSuggestions * 3,
                touchHints = touchHints,
                touchStrength = touchStrength
            )
            candidates.addAll(corrections)
        }

        val seen = HashSet<String>(maxSuggestions * 2)
        val ranked = if (candidates.isEmpty()) {
            mutableListOf()
        } else {
            candidates
                .sortedByDescending { it.score }
                .filter { suggestion ->
                    SingleWordValidator.isSingleWord(suggestion.text) &&
                        suggestion.text != trimmed &&
                        seen.add(suggestion.text.lowercase(ES_LOCALE))
                }
                .take(maxSuggestions)
                .toMutableList()
        }

        // Phase D.4.3 Checkpoint B: Unknown typed word eligibility.
        // Surface the user's exact typed word as an explicit unknown-word candidate ONLY when:
        // - No prefix completions or spelling corrections exist (never overwriting valid completions/corrections),
        // - It is a plausible custom word (>= 5 letters, or capitalized proper noun >= 4 letters, with a vowel),
        // - Not already known in active lexicon / personal dictionary, and not a prefix in an excluded language.
        val isCapitalizedProper = trimmed.isNotEmpty() && trimmed[0].isUpperCase()
        val meetsUnknownLength = trimmed.length >= 5 || (isCapitalizedProper && trimmed.length >= 4)
        if (ranked.isEmpty() &&
            meetsUnknownLength &&
            SingleWordValidator.isSingleWord(trimmed) &&
            looksLikePlausibleLexicalWord(foldedPrefix) &&
            !isKnownWord(foldedPrefix, trimmed, config.language) &&
            !isInExcludedLanguageOnly(foldedPrefix, config.language)
        ) {
            val primaryLang = when (config.language) {
                PredictionLanguage.ENGLISH_FIRST, PredictionLanguage.ENGLISH_ONLY -> "en"
                else -> "es"
            }
            ranked.add(
                WordSuggestion(
                    text = trimmed,
                    languageCode = primaryLang,
                    score = 1,
                    replacesCurrentWord = true,
                    kind = SuggestionKind.COMPLETION,
                    isUnknownTypedWord = true
                )
            )
        }

        return ranked
    }

    private fun isInExcludedLanguageOnly(folded: String, language: PredictionLanguage): Boolean = when (language) {
        PredictionLanguage.SPANISH_ONLY -> englishIndex.lookupPrefix(folded, 1).isNotEmpty()
        PredictionLanguage.ENGLISH_ONLY -> spanishIndex.lookupPrefix(folded, 1).isNotEmpty()
        else -> false
    }

    private fun looksLikePlausibleLexicalWord(folded: String): Boolean {
        if (folded.length < 3) return false
        var hasVowel = false
        for (ch in folded) {
            if (ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u' || ch == 'y') {
                hasVowel = true
                break
            }
        }
        return hasVowel
    }

    fun isKnownWord(word: String, language: PredictionLanguage = PredictionLanguage.SPANISH_FIRST): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty() || !SingleWordValidator.isSingleWord(trimmed)) return false
        return isKnownWord(foldForMatch(trimmed), trimmed, language)
    }

    private fun isKnownWord(folded: String, raw: String, language: PredictionLanguage): Boolean {
        val personalHit = personalizedProvider?.lookupPrefix(raw, 5)
            ?.any { foldForMatch(it.text) == folded } == true
        if (personalHit) return true
        if (namesIndex.containsExact(folded)) return true
        return when (language) {
            PredictionLanguage.SPANISH_ONLY -> spanishIndex.containsExact(folded)
            PredictionLanguage.ENGLISH_ONLY -> englishIndex.containsExact(folded)
            PredictionLanguage.SPANISH_FIRST,
            PredictionLanguage.ENGLISH_FIRST -> spanishIndex.containsExact(folded) || englishIndex.containsExact(folded)
        }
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
            .filter {
                SingleWordValidator.isSingleWord(it.text) &&
                    it.text != trimmed &&
                    seen.add(it.text.lowercase(ES_LOCALE))
            }
            .take(maxResults)
    }

    private fun suggestCorrectionsInternal(
        trimmed: String,
        folded: String,
        casing: WordCasing,
        language: PredictionLanguage,
        maxResults: Int,
        touchHints: List<TouchCharHint> = emptyList(),
        touchStrength: TouchCorrectionStrength = TouchCorrectionStrength.LOW
    ): List<WordSuggestion> {
        val results = ArrayList<WordSuggestion>(maxResults * 2)

        // Fase D.5.3.8 / D.5.3.9: proteger nombres propios canónicos/marcas, nombres/apellidos conocidos
        // y acrónimos técnicos en mayúsculas contra correcciones ortográficas indebidas.
        val isAllCapsTechnicalAcronym = trimmed.length in 2..6 &&
            trimmed.any { it in 'A'..'Z' } &&
            trimmed.all { it in 'A'..'Z' || it in '0'..'9' }
        val isExactCanonicalBrand = CANONICAL_BRAND_ENTRIES.any { it.folded == folded }
        val isExactKnownName = namesIndex.containsExact(folded)
        if (isAllCapsTechnicalAcronym || isExactCanonicalBrand || isExactKnownName) {
            return results
        }

        // 2a. Curated high-confidence single-word typo / shorthand corrections
        fun addCurated(map: Map<String, List<String>>, langCode: String, langBonus: Int) {
            val targets = map[folded] ?: return
            targets.forEachIndexed { idx, target ->
                if (!SingleWordValidator.isSingleWord(target)) return@forEachIndexed
                val formatted = applyCasing(target, casing)
                if (formatted != trimmed) {
                    results.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = langCode,
                            score = 1380 + langBonus - idx * 45,
                            replacesCurrentWord = true,
                            kind = SuggestionKind.SPELLING_CORRECTION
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
        val maxDist = when {
            folded.length >= 5 -> 2
            folded.length >= 3 -> 1
            else -> 0
        }
        if (maxDist == 0) return results

        // 2a-bis. Approximate spelling correction over user-authorized personal dictionary
        personalizedProvider?.lookupApproximate(folded, maxDist, maxResults)?.forEach { p ->
            val formatted = CapitalizationEngine.formatForContext(
                canonicalWord = p.text,
                caseStyle = p.caseStyle,
                typedPrefix = trimmed,
                shiftMode = KeyboardShiftMode.OFF,
                isSentenceStart = false,
                isContextSynchronized = true
            )
            if (formatted != trimmed) {
                results.add(p.copy(text = formatted))
            }
        }

        // 2a-ter. Approximate spelling correction over built-in canonical app/brand/tech names
        for (brand in CANONICAL_BRAND_ENTRIES) {
            val langAllowed = brand.isCrossLingual || when (language) {
                PredictionLanguage.SPANISH_ONLY -> brand.languageCode == "es"
                PredictionLanguage.ENGLISH_ONLY -> brand.languageCode == "en"
                else -> true
            }
            if (!langAllowed) continue
            if (brand.folded == folded || brand.folded.startsWith(folded)) continue
            val dist = boundedDamerauLevenshtein(folded, brand.folded, maxDist)
            if (dist in 1..maxDist) {
                if (dist >= 2 && folded[0] != brand.folded[0]) continue
                val formatted = CapitalizationEngine.formatForContext(
                    canonicalWord = brand.word,
                    caseStyle = brand.caseStyle,
                    typedPrefix = trimmed,
                    shiftMode = KeyboardShiftMode.OFF,
                    isSentenceStart = false,
                    isContextSynchronized = true
                )
                if (formatted != trimmed) {
                    val penalty = if (dist == 1) 140 else 380
                    results.add(
                        WordSuggestion(
                            text = formatted,
                            languageCode = brand.languageCode,
                            score = 1650 - penalty,
                            replacesCurrentWord = true,
                            kind = SuggestionKind.SPELLING_CORRECTION,
                            caseStyle = brand.caseStyle
                        )
                    )
                }
            }
        }

        val isCapitalizedInput = trimmed.isNotEmpty() && trimmed[0].isUpperCase() && casing == WordCasing.TITLE
        val maxWeightedCost = when {
            isCapitalizedInput -> 1.05f // Conservative for capitalized unfamiliar customer names
            folded.length >= 7 -> 2.25f
            folded.length >= 5 -> 1.85f
            else -> 1.15f
        }
        val queryPhonetic = SpanishPhoneticNormalizer.normalize(folded)

        fun collectFuzzy(index: OfflineLexiconIndex, langBonus: Int) {
            val neighborFirstChars = KEY_PROXIMITY_AND_PHONETIC[folded[0]].orEmpty()
            val primaryCandidates = index.fuzzyCandidatesFor(folded, maxDist, neighborFirstChars)
            val phoneticCandidates = if (folded.length >= 4) index.phoneticCandidatesFor(queryPhonetic) else emptyList()

            val seenEntryWords = HashSet<String>(primaryCandidates.size + phoneticCandidates.size + 16)
            fun evaluateCandidate(entry: OfflineLexiconIndex.Entry) {
                if (!seenEntryWords.add(entry.word)) return
                if (entry.folded == folded) return
                if (entry.folded.startsWith(folded)) return
                if (abs(folded.length - entry.folded.length) > maxDist + 1) return

                val wCost = weightedDamerauLevenshtein(folded, entry.folded, maxWeightedCost)
                if (wCost <= 0f || wCost > maxWeightedCost) return
                if (wCost >= 1.40f && folded[0] != entry.folded[0] && queryPhonetic.firstOrNull() != entry.phonetic.firstOrNull()) {
                    return
                }

                val formatted = applyCasing(entry.word, casing)
                if (formatted == trimmed) return
                val costPenalty = (wCost * 340f).toInt()
                val sameFirstCharBonus = if (folded[0] == entry.folded[0]) 95 else 0
                val phoneticExactBonus = if (queryPhonetic == entry.phonetic) 130 else 0
                val proximityBonus = if (wCost <= 1.0f) singleEditProximityBonus(folded, entry.folded) else 0
                val touchBonus = TouchProximityScorer.computeCandidateBonus(entry.folded, touchHints, touchStrength)
                val score = entry.rankScore + langBonus + sameFirstCharBonus + phoneticExactBonus + proximityBonus + touchBonus - costPenalty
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

            for (entry in primaryCandidates) evaluateCandidate(entry)
            for (entry in phoneticCandidates) evaluateCandidate(entry)
        }

        val esIdx = spanishIndex
        val enIdx = englishIndex
        val namesIdx = namesIndex
        when (language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectFuzzy(esIdx, langBonus = 400)
                collectFuzzy(enIdx, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectFuzzy(enIdx, langBonus = 400)
                collectFuzzy(esIdx, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectFuzzy(esIdx, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectFuzzy(enIdx, langBonus = 400)
            }
        }

        // Fase D.5.3.9.1: permitir sugerencias manuales de nombres conocidos mal escritos (ej. "ximema" -> "Ximena")
        // conservando mayúscula canónica, sin tocar variantes legítimas ni nombres desconocidos capitalizados.
        if (namesIdx.entryCount > 0 && folded.length >= 4 && !isCapitalizedInput) {
            val nameMaxCost = 1.15f
            val neighborFirstChars = KEY_PROXIMITY_AND_PHONETIC[folded[0]].orEmpty()
            val nameCandidates = namesIdx.fuzzyCandidatesFor(folded, 1, neighborFirstChars) +
                namesIdx.phoneticCandidatesFor(queryPhonetic)
            val seenNames = HashSet<String>(nameCandidates.size + 8)
            for (entry in nameCandidates) {
                if (!seenNames.add(entry.word)) continue
                if (entry.folded == folded || entry.folded.startsWith(folded)) continue
                if (abs(folded.length - entry.folded.length) > 1) continue
                val wCost = weightedDamerauLevenshtein(folded, entry.folded, nameMaxCost)
                if (wCost <= 0f || wCost > nameMaxCost) continue
                if (folded[0] != entry.folded[0] && queryPhonetic.firstOrNull() != entry.phonetic.firstOrNull()) continue
                val formatted = if (casing == WordCasing.UPPER) entry.word.uppercase(ES_LOCALE) else entry.word
                if (formatted == trimmed) continue
                val costPenalty = (wCost * 340f).toInt()
                val sameFirstCharBonus = if (folded[0] == entry.folded[0]) 95 else 0
                val phoneticExactBonus = if (queryPhonetic == entry.phonetic) 130 else 0
                val touchBonus = TouchProximityScorer.computeCandidateBonus(entry.folded, touchHints, touchStrength)
                results.add(
                    WordSuggestion(
                        text = formatted,
                        languageCode = if (language == PredictionLanguage.ENGLISH_ONLY) "en" else "es",
                        score = entry.rankScore + 420 + sameFirstCharBonus + phoneticExactBonus + touchBonus - costPenalty,
                        replacesCurrentWord = true,
                        kind = SuggestionKind.SPELLING_CORRECTION,
                        caseStyle = CapitalizationEngine.classifyCanonicalCaseStyle(entry.word)
                    )
                )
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
            phraseSuggestionsEnabled = false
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
                if (!SingleWordValidator.isSingleWord(cand.word)) continue
                candidates.add(
                    WordSuggestion(
                        text = cand.word,
                        languageCode = cand.languageCode,
                        score = cand.baseScore + langBonus + contextBonus,
                        replacesCurrentWord = false,
                        kind = SuggestionKind.NEXT_WORD
                    )
                )
            }
        }

        fun collectLanguage(
            trigrams: Map<String, List<NextWordCandidate>>,
            bigrams: Map<String, List<NextWordCandidate>>,
            expandedGraph: OfflineContextGraph,
            langBonus: Int
        ) {
            if (lastPair != null) {
                for (e in expandedGraph.lookupTrigram(lastPair)) {
                    candidates.add(
                        WordSuggestion(
                            text = e.word,
                            languageCode = e.languageCode,
                            score = e.score + langBonus + 240,
                            replacesCurrentWord = false,
                            kind = SuggestionKind.NEXT_WORD
                        )
                    )
                }
                addNextCandidates(trigrams, lastPair, langBonus = langBonus, contextBonus = 220)
            }
            for (e in expandedGraph.lookupBigram(lastWord)) {
                candidates.add(
                    WordSuggestion(
                        text = e.word,
                        languageCode = e.languageCode,
                        score = e.score + langBonus + 20,
                        replacesCurrentWord = false,
                        kind = SuggestionKind.NEXT_WORD
                    )
                )
            }
            addNextCandidates(bigrams, lastWord, langBonus = langBonus, contextBonus = 0)
        }

        val esCtx = expandedSpanishContext
        val enCtx = expandedEnglishContext
        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, esCtx, langBonus = 400)
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, enCtx, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, enCtx, langBonus = 400)
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, esCtx, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collectLanguage(SPANISH_TRIGRAMS, SPANISH_BIGRAMS, esCtx, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collectLanguage(ENGLISH_TRIGRAMS, ENGLISH_BIGRAMS, enCtx, langBonus = 400)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { SingleWordValidator.isSingleWord(it.text) && seen.add(it.text.lowercase(ES_LOCALE)) }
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
        val tokens = key.split(' ')
        val lookupKeys = buildList {
            add(key)
            if (tokens.size >= 2) add("${tokens[tokens.size - 2]} ${tokens.last()}")
            if (tokens.size >= 1) add(tokens.last())
        }.distinct()

        val candidates = ArrayList<WordSuggestion>(maxSuggestions * 2)

        fun collect(source: Map<String, List<NextWordCandidate>>, langBonus: Int) {
            for ((idx, lookupKey) in lookupKeys.withIndex()) {
                val list = source[lookupKey] ?: continue
                val specificityBonus = (lookupKeys.size - idx) * 40
                for (cand in list) {
                    if (!SingleWordValidator.isSingleWord(cand.word)) continue
                    candidates.add(
                        WordSuggestion(
                            text = cand.word,
                            languageCode = cand.languageCode,
                            score = cand.baseScore + langBonus + specificityBonus,
                            replacesCurrentWord = false,
                            kind = SuggestionKind.NEXT_WORD
                        )
                    )
                }
            }
        }

        when (config.language) {
            PredictionLanguage.SPANISH_FIRST -> {
                collect(SPANISH_TERMINAL_STARTERS, langBonus = 400)
                collect(ENGLISH_TERMINAL_STARTERS, langBonus = 0)
            }
            PredictionLanguage.ENGLISH_FIRST -> {
                collect(ENGLISH_TERMINAL_STARTERS, langBonus = 400)
                collect(SPANISH_TERMINAL_STARTERS, langBonus = 0)
            }
            PredictionLanguage.SPANISH_ONLY -> {
                collect(SPANISH_TERMINAL_STARTERS, langBonus = 400)
            }
            PredictionLanguage.ENGLISH_ONLY -> {
                collect(ENGLISH_TERMINAL_STARTERS, langBonus = 400)
            }
        }

        if (candidates.isEmpty()) return emptyList()

        val seen = HashSet<String>(maxSuggestions * 2)
        return candidates
            .sortedByDescending { it.score }
            .filter { SingleWordValidator.isSingleWord(it.text) && seen.add(it.text.lowercase(ES_LOCALE)) }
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
        const val ASSET_ES_DICT = "dict/es_words.tsv.gz"
        const val ASSET_EN_DICT = "dict/en_words.tsv.gz"
        const val ASSET_NAMES_DICT = "dict/names_latam_us.tsv.gz"
        private const val MAX_PREFIX_LEN = 32
        private val ES_LOCALE = Locale("es", "ES")

        private data class CanonicalBrandEntry(
            val word: String,
            val folded: String,
            val languageCode: String,
            val caseStyle: CanonicalCaseStyle,
            val isCrossLingual: Boolean
        )

        private fun brand(word: String, lang: String = "es", crossLingual: Boolean = true) = CanonicalBrandEntry(
            word = word,
            folded = foldForMatch(word),
            languageCode = lang,
            caseStyle = CapitalizationEngine.classifyCanonicalCaseStyle(word),
            isCrossLingual = crossLingual
        )

        private val CANONICAL_BRAND_ENTRIES: List<CanonicalBrandEntry> = listOf(
            brand("WhatsApp"),
            brand("Telegram"),
            brand("YouTube"),
            brand("Spotify"),
            brand("Google"),
            brand("Microsoft"),
            brand("ChatGPT"),
            brand("OpenAI"),
            brand("AndroidRemote"),
            brand("KeyNexo"),
            brand("Savage"),
            brand("Android"),
            brand("Bluetooth"),
            brand("GitHub"),
            brand("Instagram"),
            brand("Gmail"),
            brand("Chrome"),
            brand("Xiaomi"),
            brand("Poco"),
            brand("HyperOS"),
            brand("PayPal"),
            brand("Blender"),
            brand("AutoCAD"),
            brand("SolidWorks"),
            brand("Espressif"),
            brand("Windows", lang = "en", crossLingual = false)
        )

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
                        dp[i - 1][j] + 1,
                        dp[i][j - 1] + 1,
                        dp[i - 1][j - 1] + cost
                    )
                    if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                        best = minOf(best, dp[i - 2][j - 2] + 1)
                    }
                    dp[i][j] = best
                    if (best < rowMin) rowMin = best
                }
                if (rowMin > maxDist) return maxDist + 1
            }
            return dp[n][m]
        }

        private fun isSpanishPhoneticPair(a: Char, b: Char): Boolean =
            (a == 's' && (b == 'c' || b == 'z')) ||
                (b == 's' && (a == 'c' || a == 'z')) ||
                (a == 'c' && b == 'z') || (a == 'z' && b == 'c') ||
                (a == 'b' && b == 'v') || (a == 'v' && b == 'b') ||
                (a == 'g' && b == 'j') || (a == 'j' && b == 'g') ||
                (a == 'y' && b == 'i') || (a == 'i' && b == 'y') ||
                (a == 'k' && b == 'c') || (a == 'c' && b == 'k')

        private fun isVowel(c: Char): Boolean =
            c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u'

        /**
         * Distancia Damerau-Levenshtein ponderada por geometría QWERTY 2D y fonética española (Fase D.5.3.9).
         * Permite recuperar combinaciones realistas de errores (como "nesecitomos" -> "necesitamos")
         * manteniendo rechazo estricto de palabras no relacionadas y baja latencia mediante salida temprana.
         */
        internal fun weightedDamerauLevenshtein(a: String, b: String, maxCost: Float): Float {
            val n = a.length
            val m = b.length
            if (n == 0) return m.toFloat()
            if (m == 0) return n.toFloat()
            if (abs(n - m) * 0.45f > maxCost) return maxCost + 1f

            val inf = maxCost + 10f
            val dp = Array(n + 1) { FloatArray(m + 1) { inf } }
            dp[0][0] = 0f
            for (i in 1..n) {
                val delCost = if (a[i - 1] == 'h' || (i > 1 && a[i - 1] == a[i - 2])) 0.45f else 0.85f
                dp[i][0] = dp[i - 1][0] + delCost
            }
            for (j in 1..m) {
                val insCost = if (b[j - 1] == 'h' || (j > 1 && b[j - 1] == b[j - 2])) 0.45f else 0.85f
                dp[0][j] = dp[0][j - 1] + insCost
            }

            for (i in 1..n) {
                var rowMin = inf
                val ca = a[i - 1]
                val delCost = if (ca == 'h' || (i > 1 && ca == a[i - 2])) 0.45f else 0.85f
                for (j in 1..m) {
                    val cb = b[j - 1]
                    val insCost = if (cb == 'h' || (j > 1 && cb == b[j - 2])) 0.45f else 0.85f
                    val subCost = when {
                        ca == cb -> 0f
                        isSpanishPhoneticPair(ca, cb) -> 0.35f
                        TouchProximityScorer.keyDistance(ca, cb) <= 1.15f -> 0.55f
                        TouchProximityScorer.keyDistance(ca, cb) <= 1.65f || (isVowel(ca) && isVowel(cb)) -> 0.75f
                        else -> 1.20f
                    }
                    var best = minOf(
                        dp[i - 1][j] + delCost,
                        dp[i][j - 1] + insCost,
                        dp[i - 1][j - 1] + subCost
                    )
                    if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                        best = minOf(best, dp[i - 2][j - 2] + 0.75f)
                    }
                    dp[i][j] = best
                    if (best < rowMin) rowMin = best
                }
                if (rowMin > maxCost) return maxCost + 1f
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

        // Strictly single-word curated typo corrections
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
            "xq" to listOf("porque"),
            "pq" to listOf("porque"),
            "fabor" to listOf("favor"),
            "porfa" to listOf("favor"),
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

        private fun next(word: String, lang: String, score: Int) =
            NextWordCandidate(word = word, languageCode = lang, baseScore = score)

        // Single-word capitalized sentence starters after terminal punctuation ('.', '?', '!')
        private val SPANISH_TERMINAL_STARTERS: Map<String, List<NextWordCandidate>> = mapOf(
            "como estas" to listOf(
                next("Espero", "es", 960),
                next("Todo", "es", 930),
                next("Gracias", "es", 900)
            ),
            "que tal" to listOf(
                next("Todo", "es", 950),
                next("Espero", "es", 920),
                next("Gracias", "es", 890)
            ),
            "todo bien" to listOf(
                next("Gracias", "es", 940),
                next("Ahora", "es", 910),
                next("Te", "es", 880)
            ),
            "estas" to listOf(
                next("Espero", "es", 950),
                next("Todo", "es", 920),
                next("Gracias", "es", 890)
            ),
            "bien" to listOf(
                next("Gracias", "es", 950),
                next("Ahora", "es", 910),
                next("Te", "es", 880)
            ),
            "gracias" to listOf(
                next("Espero", "es", 940),
                next("Hasta", "es", 910),
                next("Saludos", "es", 880)
            )
        )

        private val ENGLISH_TERMINAL_STARTERS: Map<String, List<NextWordCandidate>> = mapOf(
            "how are you" to listOf(
                next("Hope", "en", 950),
                next("Thanks", "en", 920),
                next("Let", "en", 890)
            ),
            "you" to listOf(
                next("Hope", "en", 940),
                next("Thanks", "en", 910),
                next("All", "en", 880)
            ),
            "thanks" to listOf(
                next("See", "en", 940),
                next("Let", "en", 910),
                next("Please", "en", 880)
            )
        )

        // Word-only Spanish bigram graph for continuous one-word-at-a-time composition
        private val SPANISH_BIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hola" to listOf(
                next("cómo", "es", 960),
                next("estás", "es", 930),
                next("buenos", "es", 900),
                next("señorita", "es", 860)
            ),
            "buenos" to listOf(
                next("días", "es", 970),
                next("resultados", "es", 850),
                next("tiempos", "es", 820)
            ),
            "buenas" to listOf(
                next("tardes", "es", 960),
                next("noches", "es", 950),
                next("noticias", "es", 840)
            ),
            "dias" to listOf(
                next("cómo", "es", 940),
                next("espero", "es", 910),
                next("gracias", "es", 880)
            ),
            "tardes" to listOf(
                next("cómo", "es", 940),
                next("a", "es", 910),
                next("gracias", "es", 870)
            ),
            "noches" to listOf(
                next("a", "es", 940),
                next("hasta", "es", 920),
                next("descansa", "es", 880)
            ),
            "gracias" to listOf(
                next("por", "es", 950),
                next("a", "es", 920),
                next("de", "es", 880)
            ),
            "muchas" to listOf(
                next("gracias", "es", 980),
                next("veces", "es", 860),
                next("cosas", "es", 820)
            ),
            "mucho" to listOf(
                next("gusto", "es", 940),
                next("mejor", "es", 910),
                next("tiempo", "es", 880)
            ),
            "por" to listOf(
                next("favor", "es", 970),
                next("eso", "es", 900),
                next("todo", "es", 880)
            ),
            "favor" to listOf(
                next("revisa", "es", 940),
                next("espera", "es", 910),
                next("avísame", "es", 890)
            ),
            "de" to listOf(
                next("nada", "es", 940),
                next("acuerdo", "es", 920),
                next("nuevo", "es", 870)
            ),
            "como" to listOf(
                next("estás", "es", 960),
                next("te", "es", 920),
                next("va", "es", 890)
            ),
            "estas" to listOf(
                next("hoy", "es", 950),
                next("bien", "es", 920),
                next("por", "es", 880)
            ),
            "estes" to listOf(
                next("bien", "es", 960),
                next("listo", "es", 910),
                next("mejor", "es", 880)
            ),
            "que" to listOf(
                next("estés", "es", 950),
                next("bien", "es", 920),
                next("tal", "es", 890)
            ),
            "tal" to listOf(
                next("todo", "es", 940),
                next("cómo", "es", 910),
                next("hoy", "es", 880)
            ),
            "va" to listOf(
                next("todo", "es", 950),
                next("bien", "es", 920),
                next("hoy", "es", 880)
            ),
            "hasta" to listOf(
                next("luego", "es", 950),
                next("pronto", "es", 920),
                next("mañana", "es", 900)
            ),
            "nos" to listOf(
                next("vemos", "es", 950),
                next("hablamos", "es", 910),
                next("ayuda", "es", 870)
            ),
            "vemos" to listOf(
                next("luego", "es", 950),
                next("pronto", "es", 920),
                next("mañana", "es", 890)
            ),
            "estoy" to listOf(
                next("bien", "es", 950),
                next("listo", "es", 910),
                next("trabajando", "es", 880)
            ),
            "estamos" to listOf(
                next("listos", "es", 940),
                next("trabajando", "es", 910),
                next("bien", "es", 880)
            ),
            "esta" to listOf(
                next("bien", "es", 950),
                next("listo", "es", 910),
                next("funcionando", "es", 880)
            ),
            "este" to listOf(
                next("archivo", "es", 920),
                next("mensaje", "es", 900),
                next("problema", "es", 880)
            ),
            "esto" to listOf(
                next("funciona", "es", 940),
                next("está", "es", 910),
                next("es", "es", 880)
            ),
            "todo" to listOf(
                next("bien", "es", 960),
                next("listo", "es", 920),
                next("perfecto", "es", 890)
            ),
            "todos" to listOf(
                next("los", "es", 930),
                next("están", "es", 900),
                next("gracias", "es", 870)
            ),
            "muy" to listOf(
                next("bien", "es", 960),
                next("bueno", "es", 910),
                next("rápido", "es", 870)
            ),
            "bien" to listOf(
                next("gracias", "es", 950),
                next("por", "es", 920),
                next("ahora", "es", 890)
            ),
            "sin" to listOf(
                next("problema", "es", 950),
                next("duda", "es", 910),
                next("embargo", "es", 880)
            ),
            "con" to listOf(
                next("mucho", "es", 940),
                next("todo", "es", 900),
                next("esto", "es", 870)
            ),
            "un" to listOf(
                next("momento", "es", 940),
                next("poco", "es", 900),
                next("saludo", "es", 870)
            ),
            "una" to listOf(
                next("vez", "es", 930),
                next("pregunta", "es", 910),
                next("prueba", "es", 880)
            ),
            "no" to listOf(
                next("hay", "es", 950),
                next("puedo", "es", 910),
                next("funciona", "es", 880)
            ),
            "hay" to listOf(
                next("problema", "es", 960),
                next("nada", "es", 910),
                next("tiempo", "es", 880)
            ),
            "si" to listOf(
                next("claro", "es", 940),
                next("quieres", "es", 910),
                next("puedes", "es", 880)
            ),
            "ya" to listOf(
                next("está", "es", 950),
                next("listo", "es", 910),
                next("funciona", "es", 880)
            ),
            "lo" to listOf(
                next("siento", "es", 940),
                next("reviso", "es", 900),
                next("hago", "es", 870)
            ),
            "puedo" to listOf(
                next("ayudar", "es", 940),
                next("hacer", "es", 900),
                next("ver", "es", 870)
            ),
            "puedes" to listOf(
                next("ver", "es", 940),
                next("revisar", "es", 910),
                next("enviar", "es", 880)
            ),
            "puede" to listOf(
                next("ser", "es", 940),
                next("hacer", "es", 900),
                next("funcionar", "es", 870)
            ),
            "podemos" to listOf(
                next("hacer", "es", 940),
                next("ver", "es", 910),
                next("probar", "es", 880)
            ),
            "necesito" to listOf(
                next("ayuda", "es", 950),
                next("ver", "es", 900),
                next("revisar", "es", 870)
            ),
            "quiero" to listOf(
                next("ver", "es", 940),
                next("saber", "es", 910),
                next("probar", "es", 880)
            ),
            "tengo" to listOf(
                next("una", "es", 940),
                next("tiempo", "es", 900),
                next("que", "es", 880)
            ),
            "te" to listOf(
                next("envío", "es", 940),
                next("aviso", "es", 910),
                next("parece", "es", 880)
            ),
            "me" to listOf(
                next("parece", "es", 940),
                next("gusta", "es", 910),
                next("avisas", "es", 880)
            ),
            "tambien" to listOf(
                next("puedo", "es", 930),
                next("está", "es", 900),
                next("gracias", "es", 870)
            ),
            "ahora" to listOf(
                next("mismo", "es", 950),
                next("sí", "es", 910),
                next("puedo", "es", 880)
            ),
            "despues" to listOf(
                next("te", "es", 940),
                next("hablamos", "es", 910),
                next("vemos", "es", 880)
            ),
            "hoy" to listOf(
                next("puedo", "es", 930),
                next("es", "es", 900),
                next("tengo", "es", 880)
            ),
            "manana" to listOf(
                next("hablamos", "es", 940),
                next("te", "es", 910),
                next("vemos", "es", 880)
            ),
            "aqui" to listOf(
                next("todo", "es", 940),
                next("está", "es", 910),
                next("tienes", "es", 880)
            ),
            "claro" to listOf(
                next("que", "es", 950),
                next("sin", "es", 910),
                next("gracias", "es", 880)
            ),
            "perfecto" to listOf(
                next("muchas", "es", 950),
                next("entonces", "es", 910),
                next("listo", "es", 880)
            ),
            "listo" to listOf(
                next("ya", "es", 940),
                next("gracias", "es", 910),
                next("ahora", "es", 880)
            ),
            "espero" to listOf(
                next("que", "es", 960),
                next("tu", "es", 910),
                next("poder", "es", 880)
            ),
            "creo" to listOf(
                next("que", "es", 960),
                next("sí", "es", 900),
                next("no", "es", 870)
            ),
            "parece" to listOf(
                next("bien", "es", 950),
                next("perfecto", "es", 920),
                next("genial", "es", 890)
            ),
            "funciona" to listOf(
                next("muy", "es", 950),
                next("perfecto", "es", 920),
                next("ahora", "es", 880)
            ),
            "ayuda" to listOf(
                next("por", "es", 950),
                next("con", "es", 910),
                next("gracias", "es", 880)
            ),
            "problema" to listOf(
                next("ya", "es", 930),
                next("gracias", "es", 900),
                next("ahora", "es", 870)
            ),
            "a" to listOf(
                next("todos", "es", 940),
                next("ti", "es", 910),
                next("ver", "es", 880)
            ),
            "ti" to listOf(
                next("por", "es", 940),
                next("también", "es", 910),
                next("gracias", "es", 880)
            ),
            "tu" to listOf(
                next("ayuda", "es", 940),
                next("mensaje", "es", 910),
                next("respuesta", "es", 880)
            ),
            "nada" to listOf(
                next("con", "es", 940),
                next("cuando", "es", 910),
                next("gracias", "es", 880)
            ),
            "saludos" to listOf(
                next("a", "es", 950),
                next("hasta", "es", 910),
                next("gracias", "es", 880)
            ),
            "disculpa" to listOf(
                next("por", "es", 940),
                next("la", "es", 910),
                next("un", "es", 880)
            ),
            "perdon" to listOf(
                next("por", "es", 940),
                next("un", "es", 910),
                next("gracias", "es", 880)
            ),
            "luego" to listOf(
                next("te", "es", 940),
                next("hablamos", "es", 910),
                next("nos", "es", 880)
            ),
            "pronto" to listOf(
                next("te", "es", 940),
                next("hablamos", "es", 910),
                next("saludos", "es", 880)
            ),
            "para" to listOf(
                next("ver", "es", 930),
                next("ti", "es", 900),
                next("eso", "es", 870)
            ),
            "pero" to listOf(
                next("bueno", "es", 930),
                next("ahora", "es", 900),
                next("creo", "es", 870)
            ),
            "porque" to listOf(
                next("no", "es", 930),
                next("ahora", "es", 900),
                next("necesito", "es", 870)
            ),
            "cuando" to listOf(
                next("puedas", "es", 950),
                next("quieras", "es", 920),
                next("estés", "es", 880)
            ),
            "donde" to listOf(
                next("está", "es", 940),
                next("estás", "es", 910),
                next("puedo", "es", 880)
            ),
            "hacer" to listOf(
                next("una", "es", 940),
                next("esto", "es", 910),
                next("el", "es", 880)
            ),
            "enviar" to listOf(
                next("el", "es", 940),
                next("un", "es", 910),
                next("ahora", "es", 880)
            ),
            "envio" to listOf(
                next("el", "es", 940),
                next("un", "es", 910),
                next("ahora", "es", 880)
            ),
            "aviso" to listOf(
                next("cuando", "es", 940),
                next("luego", "es", 910),
                next("pronto", "es", 880)
            ),
            "el" to listOf(
                next("archivo", "es", 940),
                next("mensaje", "es", 910),
                next("correo", "es", 880)
            ),
            "la" to listOf(
                next("pantalla", "es", 940),
                next("ventana", "es", 910),
                next("espera", "es", 880)
            ),
            "senor" to listOf(
                next("cómo", "es", 940),
                next("buenos", "es", 910),
                next("gracias", "es", 880)
            ),
            "senora" to listOf(
                next("cómo", "es", 940),
                next("buenos", "es", 910),
                next("gracias", "es", 880)
            ),
            "senorita" to listOf(
                next("cómo", "es", 940),
                next("buenos", "es", 910),
                next("gracias", "es", 880)
            )
        )

        // Word-only Spanish trigram boosts for accurate multi-step chaining
        private val SPANISH_TRIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hola como" to listOf(
                next("estás", "es", 980),
                next("te", "es", 930),
                next("va", "es", 900)
            ),
            "buenos dias" to listOf(
                next("cómo", "es", 960),
                next("a", "es", 910),
                next("gracias", "es", 880)
            ),
            "buenas tardes" to listOf(
                next("cómo", "es", 960),
                next("a", "es", 910),
                next("gracias", "es", 880)
            ),
            "buenas noches" to listOf(
                next("a", "es", 940),
                next("hasta", "es", 920),
                next("descansa", "es", 880)
            ),
            "muchas gracias" to listOf(
                next("por", "es", 970),
                next("a", "es", 920),
                next("de", "es", 880)
            ),
            "gracias por" to listOf(
                next("todo", "es", 960),
                next("tu", "es", 930),
                next("avisar", "es", 890)
            ),
            "por favor" to listOf(
                next("revisa", "es", 950),
                next("espera", "es", 920),
                next("avísame", "es", 890)
            ),
            "todo bien" to listOf(
                next("gracias", "es", 960),
                next("por", "es", 920),
                next("hoy", "es", 890)
            ),
            "no hay" to listOf(
                next("problema", "es", 970),
                next("de", "es", 920),
                next("nada", "es", 890)
            ),
            "espero que" to listOf(
                next("estés", "es", 970),
                next("todo", "es", 930),
                next("puedas", "es", 890)
            ),
            "por aqui" to listOf(
                next("todo", "es", 960),
                next("gracias", "es", 910),
                next("bien", "es", 880)
            ),
            "a ti" to listOf(
                next("por", "es", 950),
                next("también", "es", 910),
                next("gracias", "es", 880)
            ),
            "de nada" to listOf(
                next("con", "es", 950),
                next("cuando", "es", 910),
                next("gracias", "es", 880)
            ),
            "te envio" to listOf(
                next("el", "es", 960),
                next("un", "es", 920),
                next("ahora", "es", 880)
            ),
            "me parece" to listOf(
                next("muy", "es", 950),
                next("perfecto", "es", 920),
                next("genial", "es", 890)
            ),
            "necesito ayuda" to listOf(
                next("por", "es", 950),
                next("con", "es", 920),
                next("gracias", "es", 880)
            )
        )

        // Word-only English bigram graph
        private val ENGLISH_BIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hello" to listOf(
                next("how", "en", 950),
                next("there", "en", 920),
                next("everyone", "en", 890)
            ),
            "hi" to listOf(
                next("there", "en", 950),
                next("how", "en", 920),
                next("everyone", "en", 880)
            ),
            "good" to listOf(
                next("morning", "en", 960),
                next("afternoon", "en", 930),
                next("evening", "en", 900)
            ),
            "morning" to listOf(
                next("everyone", "en", 940),
                next("how", "en", 910),
                next("all", "en", 870)
            ),
            "thank" to listOf(
                next("you", "en", 980)
            ),
            "thanks" to listOf(
                next("for", "en", 950),
                next("so", "en", 920),
                next("again", "en", 880)
            ),
            "you" to listOf(
                next("very", "en", 940),
                next("can", "en", 900),
                next("later", "en", 870)
            ),
            "very" to listOf(
                next("much", "en", 970),
                next("good", "en", 910),
                next("well", "en", 880)
            ),
            "how" to listOf(
                next("are", "en", 970),
                next("is", "en", 920),
                next("about", "en", 880)
            ),
            "are" to listOf(
                next("you", "en", 970),
                next("we", "en", 900),
                next("they", "en", 870)
            ),
            "see" to listOf(
                next("you", "en", 960),
                next("the", "en", 900),
                next("this", "en", 870)
            ),
            "please" to listOf(
                next("let", "en", 950),
                next("check", "en", 920),
                next("wait", "en", 880)
            ),
            "no" to listOf(
                next("problem", "en", 960),
                next("worries", "en", 920),
                next("thanks", "en", 880)
            ),
            "let" to listOf(
                next("me", "en", 970),
                next("us", "en", 910)
            ),
            "me" to listOf(
                next("know", "en", 960),
                next("check", "en", 920),
                next("see", "en", 880)
            ),
            "sounds" to listOf(
                next("good", "en", 960),
                next("great", "en", 920),
                next("perfect", "en", 880)
            ),
            "there" to listOf(
                next("how", "en", 940),
                next("is", "en", 900),
                next("are", "en", 870)
            ),
            "everyone" to listOf(
                next("how", "en", 940),
                next("thanks", "en", 900),
                next("please", "en", 870)
            ),
            "great" to listOf(
                next("thanks", "en", 940),
                next("work", "en", 910),
                next("news", "en", 880)
            ),
            "ready" to listOf(
                next("to", "en", 950),
                next("now", "en", 910),
                next("thanks", "en", 880)
            ),
            "sorry" to listOf(
                next("about", "en", 950),
                next("for", "en", 920),
                next("please", "en", 880)
            )
        )

        private val ENGLISH_TRIGRAMS: Map<String, List<NextWordCandidate>> = mapOf(
            "hello how" to listOf(
                next("are", "en", 980),
                next("is", "en", 920)
            ),
            "how are" to listOf(
                next("you", "en", 980),
                next("we", "en", 900)
            ),
            "thank you" to listOf(
                next("very", "en", 960),
                next("so", "en", 930),
                next("for", "en", 900)
            ),
            "good morning" to listOf(
                next("everyone", "en", 950),
                next("how", "en", 920),
                next("all", "en", 860)
            ),
            "see you" to listOf(
                next("later", "en", 960),
                next("soon", "en", 930),
                next("tomorrow", "en", 900)
            ),
            "let me" to listOf(
                next("know", "en", 970),
                next("check", "en", 930),
                next("see", "en", 890)
            ),
            "all good" to listOf(
                next("here", "en", 950),
                next("thanks", "en", 920),
                next("now", "en", 880)
            )
        )

        // High-frequency Spanish lexicon (focused everyday + remote-PC + requested señorita/holgado/holandés expansion)
        private val SPANISH_LEXICON: List<String> = listOf(
            "hola", "gracias", "buenos", "buenas", "días", "tardes", "noches", "por", "favor",
            "también", "está", "estás", "estés", "están", "estoy", "estamos", "estar", "estado", "esto", "esta", "este",
            "más", "muy", "mucho", "muchas", "muchos", "bien", "todo", "todos", "todas", "nada",
            "qué", "cómo", "cuándo", "dónde", "quién", "cuál", "cuáles", "porque", "para", "pero",
            "señor", "señora", "señorita",
            "holgado", "holandés", "holandesa",
            "puede", "puedo", "puedes", "puedas", "podemos", "pueden", "posible", "poder",
            "necesito", "necesita", "necesitas", "necesitamos", "quiero", "quiere", "quieres", "quieras",
            "hacer", "haciendo", "hecho", "hago", "tengo", "tiene", "tienes", "tienen", "tenemos", "tener", "tiempo", "tiempos", "ahora",
            "después", "antes", "siempre", "nunca", "aquí", "allí", "ahí", "hoy", "ayer", "mañana",
            "año", "años", "español", "inglés", "niño", "pequeño", "grande", "mejor", "peor", "nuevo", "nueva",
            "información", "configuración", "conexión", "comunicación", "aplicación", "solución", "opción", "opciones",
            "versión", "sección", "función", "acción", "botón", "botones", "ratón", "teclado", "pantalla", "ventana",
            "computadora", "equipo", "sistema", "programa", "archivo", "archivos", "carpeta", "documento", "documentos",
            "página", "páginas", "número", "números", "código", "búsqueda", "buscar", "encontrar", "abrir", "cerrar",
            "guardar", "copiar", "pegar", "cortar", "borrar", "eliminar", "enviar", "recibir", "escribir", "leer",
            "mensaje", "mensajes", "correo", "teléfono", "dirección", "usuario", "contraseña", "cuenta", "sesión",
            "trabajo", "trabajar", "trabajando", "proyecto", "prueba", "pruebas", "probar", "resultado", "resultados", "problema", "problemas",
            "rápido", "rápida", "lento", "lenta", "fácil", "difícil", "cómodo", "cómoda", "suave", "continuo",
            "próximo", "próxima", "último", "última", "primero", "primera", "segundo", "segunda", "siguiente", "anterior",
            "arriba", "abajo", "izquierda", "derecha", "centro", "adelante", "atrás", "inicio", "final", "fin",
            "sí", "no", "claro", "perfecto", "correcto", "listo", "listos", "lista", "vale", "seguro", "segura",
            "solo", "sólo", "sobre", "entre", "desde", "hasta", "hacia", "contra", "durante", "según",
            "sin", "con", "como", "cuando", "donde", "mientras", "aunque", "entonces", "además", "así",
            "tampoco", "todavía", "aún", "ya", "casi", "apenas", "demasiado", "bastante", "poco",
            "persona", "personas", "gente", "familia", "amigo", "amiga", "casa", "ciudad", "país", "mundo",
            "vida", "día", "semana", "mes", "hora", "minuto", "momento", "vez", "veces",
            "parte", "lugar", "caso", "forma", "manera", "ejemplo", "cambio", "cambios", "nivel", "tipo",
            "ayuda", "ayudar", "pregunta", "respuesta", "comentario", "nota", "notas", "texto",
            "palabra", "palabras", "frase", "idioma", "audio", "video", "imagen", "foto", "captura", "internet",
            "red", "señal", "señalar", "señoría", "señores", "señoras", "señoritas", "batería", "volumen", "brillo", "modo", "tema", "oscuro", "tamaño",
            "espera", "esperar", "continuar", "detener", "reiniciar", "actualizar", "instalar", "descargar", "subir", "bajar",
            "mover", "seleccionar", "arrastrar", "soltar", "pulsar", "tocar", "activar", "desactivar", "habilitar", "deshabilitar",
            "ver", "mirar", "escuchar", "hablar", "decir", "pensar", "saber", "conocer", "entender", "recordar",
            "creo", "parece", "funciona", "funcionar", "funcionando", "excelente", "genial", "importante", "diferente", "disponible", "necesario",
            "gusto", "gusta", "acuerdo", "luego", "pronto", "vemos", "hablamos", "siento", "reviso", "revisar", "aviso", "avisar", "avisas", "avísame",
            "saludo", "saludos", "tal", "bueno", "cima", "hoja", "ola", "espero", "disculpa", "perdón",
            "tú", "tu", "ti", "envío", "revisa", "descansa", "cuento", "noticias", "mismo", "misma", "ser", "hay", "va", "es", "son",
            "el", "la", "los", "las", "un", "una", "de", "en", "a", "te", "me", "lo", "nos", "duda", "embargo", "cosas"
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
            "everyone", "today", "tomorrow", "later", "soon", "great", "perfect", "receive", "weird", "sorry", "worries",
            "you", "are", "is", "am", "we", "me", "us", "all", "here", "very", "much", "so", "for", "to", "now", "well", "hope", "again", "news"
        ).distinct()
    }
}
