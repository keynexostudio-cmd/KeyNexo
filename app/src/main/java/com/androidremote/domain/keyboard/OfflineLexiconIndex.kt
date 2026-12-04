package com.androidremote.domain.keyboard

import android.content.res.AssetManager
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Helper compatible con AAPT2 (Fase D.5.3.9.1):
 * En compilaciones Android reales, AAPT2 descomprime automáticamente los archivos `.tsv.gz` en `assets/`
 * y elimina la extensión `.gz` dentro del APK (por ejemplo `dict/es_words.tsv.gz` -> `dict/es_words.tsv`).
 * Este helper abre tanto la ruta `.tsv` descomprimida como `.tsv.gz` y detecta la cabecera GZIP (0x1F 0x8B)
 * de forma transparente en Android real y en pruebas JVM.
 */
object OfflineAssetStreamOpener {
    fun unwrapOptionalGzip(stream: InputStream): InputStream {
        val buffered = if (stream is BufferedInputStream) stream else BufferedInputStream(stream, 8192)
        buffered.mark(2)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        return if (b0 == 0x1F && b1 == 0x8B) {
            GZIPInputStream(buffered)
        } else {
            buffered
        }
    }

    fun openAssetAutoDecompressed(assets: AssetManager, assetPath: String): InputStream? {
        val candidates = if (assetPath.endsWith(".gz", ignoreCase = true)) {
            listOf(assetPath.removeSuffix(".gz"), assetPath)
        } else {
            listOf(assetPath, "$assetPath.gz")
        }
        for (path in candidates) {
            try {
                return assets.open(path)
            } catch (_: Exception) {
            }
        }
        return null
    }
}

/**
 * Immutable, pre-indexed offline lexicon for fast O(log N) prefix completion and bounded
 * approximate spelling correction over 25,000–60,000+ entries (Phase D.4.2 Checkpoint C).
 *
 * Design:
 * - Sorted array by diacritic-folded key for allocation-light binary search prefix lookup.
 * - Precomputed top-candidate caches for 1-char and 2-char prefixes so short prefixes never scan
 *   thousands of entries.
 * - Partitioned `(firstChar, length)` buckets for bounded Damerau-Levenshtein correction in < 1 ms.
 */
/**
 * Normalizador fonético ligero y determinista para español/bilingüe (Fase D.5.3.9).
 * Agrupa confusiones frecuentes (seseo s/c/z, betacismo b/v, g/j ante e/i, ll/y, qu/k, h muda
 * y letras duplicadas accidentales) para recuperar candidatos multi-error como
 * "nesecitomos" -> "necesitamos" en < 1 ms sin elevar globalmente la distancia cruda.
 */
object SpanishPhoneticNormalizer {
    fun normalize(folded: String): String {
        if (folded.isEmpty()) return ""
        val sb = StringBuilder(folded.length)
        var i = 0
        val len = folded.length
        while (i < len) {
            val ch = folded[i]
            val next = if (i + 1 < len) folded[i + 1] else '\u0000'
            val mapped: Char = when {
                ch == 'h' -> {
                    i++
                    continue
                }
                ch == 'q' && next == 'u' -> {
                    i += 2
                    'k'
                }
                ch == 'l' && next == 'l' -> {
                    i += 2
                    'y'
                }
                ch == 'c' && (next == 'e' || next == 'i') -> {
                    i++
                    's'
                }
                ch == 'c' -> {
                    i++
                    'k'
                }
                ch == 'z' -> {
                    i++
                    's'
                }
                ch == 'v' -> {
                    i++
                    'b'
                }
                ch == 'j' && (next == 'e' || next == 'i') -> {
                    i++
                    'g'
                }
                else -> {
                    i++
                    ch
                }
            }
            if (sb.isEmpty() || sb[sb.length - 1] != mapped) {
                sb.append(mapped)
            }
        }
        return if (sb.isEmpty()) folded else sb.toString()
    }
}

class OfflineLexiconIndex private constructor(
    val languageCode: String,
    val entryCount: Int,
    private val sortedByFolded: Array<Entry>,
    private val topByFirstChar: Map<Char, List<Entry>>,
    private val topByTwoChars: Map<String, List<Entry>>,
    private val byFirstCharAndLength: Map<Int, List<Entry>>,
    private val byPhoneticExact: Map<String, List<Entry>>,
    private val byPhoneticFirstAndLength: Map<Int, List<Entry>>
) {
    data class Entry(
        val word: String,
        val folded: String,
        val rankScore: Int,
        val languageCode: String,
        val phonetic: String = SpanishPhoneticNormalizer.normalize(folded)
    )

    fun containsExact(foldedWord: String): Boolean {
        if (foldedWord.isEmpty() || sortedByFolded.isEmpty()) return false
        var i = lowerBound(foldedWord)
        while (i < sortedByFolded.size) {
            val e = sortedByFolded[i]
            if (e.folded == foldedWord) return true
            if (!e.folded.startsWith(foldedWord)) return false
            i++
        }
        return false
    }

    /**
     * Fast prefix lookup: O(1) for 1- and 2-char prefixes via precomputed top slices;
     * O(log N + K) binary search for prefixes >= 3 chars.
     */
    fun lookupPrefix(foldedPrefix: String, maxCandidates: Int = 24): List<Entry> {
        if (foldedPrefix.isEmpty() || sortedByFolded.isEmpty()) return emptyList()

        if (foldedPrefix.length == 1) {
            return topByFirstChar[foldedPrefix[0]].orEmpty()
        }
        if (foldedPrefix.length == 2) {
            return topByTwoChars[foldedPrefix].orEmpty()
        }

        val startIdx = lowerBound(foldedPrefix)
        if (startIdx >= sortedByFolded.size) return emptyList()

        val matches = ArrayList<Entry>(maxCandidates)
        var i = startIdx
        var scanned = 0
        while (i < sortedByFolded.size && scanned < MAX_PREFIX_SCAN) {
            val e = sortedByFolded[i]
            if (!e.folded.startsWith(foldedPrefix)) break
            matches.add(e)
            i++
            scanned++
        }
        return matches
    }

    /**
     * Returns bounded candidate buckets for weighted Damerau-Levenshtein correction (Phase D.5.3.9.2):
     * - Exact first char in length range `len-maxDist..len+maxDist`.
     * - Adjacent QWERTY/phonetic first chars in strictly bounded length range `len-1..len+1`
     *   (supports first-letter typos such as "ficcionario" -> "diccionario" without full-dictionary scans).
     */
    fun fuzzyCandidatesFor(folded: String, maxDist: Int, neighborChars: String): List<Entry> {
        if (folded.isEmpty() || maxDist <= 0) return emptyList()
        val len = folded.length
        val minLen = maxOf(2, len - maxDist)
        val maxLen = len + maxDist
        val result = ArrayList<Entry>(320)

        val exactFirst = folded[0]
        for (l in minLen..maxLen) {
            val bucket = byFirstCharAndLength[bucketKey(exactFirst, l)] ?: continue
            result.addAll(bucket)
        }

        if (neighborChars.isNotEmpty()) {
            val neighborMinLen = maxOf(2, len - 1)
            val neighborMaxLen = len + 1
            val seenNeighbors = HashSet<Char>(8)
            seenNeighbors.add(exactFirst)
            for (fc in neighborChars) {
                if (!seenNeighbors.add(fc)) continue
                for (l in neighborMinLen..neighborMaxLen) {
                    val bucket = byFirstCharAndLength[bucketKey(fc, l)] ?: continue
                    result.addAll(bucket)
                }
            }
        }
        return result
    }

    /**
     * Recuperación acotada de candidatos por clave fonética (Fase D.5.3.9):
     * 1. Coincidencias fonéticas exactas en O(1) (ej. "grasias" -> "gracias", "hasiendo" -> "haciendo").
     * 2. Cubetas `(primeraLetraFonetica, longitudFonetica ± 1)` para detectar combinaciones
     *    fonética + error de tecla (ej. "nesecitomos" -> "necesitamos").
     */
    fun phoneticCandidatesFor(phoneticKey: String): List<Entry> {
        if (phoneticKey.length < 3) return emptyList()
        val result = ArrayList<Entry>(128)
        byPhoneticExact[phoneticKey]?.let { result.addAll(it) }
        val fc = phoneticKey[0]
        val pLen = phoneticKey.length
        for (l in maxOf(3, pLen - 1)..(pLen + 1)) {
            byPhoneticFirstAndLength[bucketKey(fc, l)]?.let { result.addAll(it) }
        }
        return result
    }

    private fun lowerBound(prefix: String): Int {
        var lo = 0
        var hi = sortedByFolded.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedByFolded[mid].folded < prefix) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    companion object {
        private const val MAX_PREFIX_SCAN = 256
        private const val TOP_PER_CHAR = 32
        private const val TOP_PER_TWO_CHARS = 24
        private const val MAX_BUCKET_ENTRIES = 360

        private fun bucketKey(firstChar: Char, length: Int): Int =
            (firstChar.code shl 8) or (length and 0xFF)

        fun empty(languageCode: String): OfflineLexiconIndex = OfflineLexiconIndex(
            languageCode = languageCode,
            entryCount = 0,
            sortedByFolded = emptyArray(),
            topByFirstChar = emptyMap(),
            topByTwoChars = emptyMap(),
            byFirstCharAndLength = emptyMap(),
            byPhoneticExact = emptyMap(),
            byPhoneticFirstAndLength = emptyMap()
        )

        fun build(
            languageCode: String,
            entries: List<Entry>
        ): OfflineLexiconIndex {
            // Deduplicate by exact lowercase word keeping highest score
            val bestByWord = LinkedHashMap<String, Entry>(entries.size)
            for (e in entries) {
                if (!SingleWordValidator.isSingleWord(e.word) || e.folded.isEmpty()) continue
                val existing = bestByWord[e.word]
                if (existing == null || e.rankScore > existing.rankScore) {
                    bestByWord[e.word] = e
                }
            }

            val all = bestByWord.values.toList()
            val sorted = all.sortedWith(compareBy<Entry> { it.folded }.thenByDescending { it.rankScore }).toTypedArray()

            val byScoreDesc = all.sortedByDescending { it.rankScore }

            val top1 = HashMap<Char, ArrayList<Entry>>(32)
            val top2 = HashMap<String, ArrayList<Entry>>(512)
            val buckets = HashMap<Int, ArrayList<Entry>>(512)
            val phoneticExact = HashMap<String, ArrayList<Entry>>(all.size)
            val phoneticBuckets = HashMap<Int, ArrayList<Entry>>(512)

            for (e in byScoreDesc) {
                val c0 = e.folded[0]
                val list1 = top1.getOrPut(c0) { ArrayList(TOP_PER_CHAR) }
                if (list1.size < TOP_PER_CHAR) list1.add(e)

                if (e.folded.length >= 2) {
                    val p2 = e.folded.substring(0, 2)
                    val list2 = top2.getOrPut(p2) { ArrayList(TOP_PER_TWO_CHARS) }
                    if (list2.size < TOP_PER_TWO_CHARS) list2.add(e)
                }

                val bk = bucketKey(c0, e.folded.length)
                val bList = buckets.getOrPut(bk) { ArrayList(32) }
                if (bList.size < MAX_BUCKET_ENTRIES) bList.add(e)

                if (e.phonetic.length >= 3) {
                    val peList = phoneticExact.getOrPut(e.phonetic) { ArrayList(4) }
                    if (peList.size < 8) peList.add(e)

                    val pbk = bucketKey(e.phonetic[0], e.phonetic.length)
                    val pbList = phoneticBuckets.getOrPut(pbk) { ArrayList(32) }
                    if (pbList.size < MAX_BUCKET_ENTRIES) pbList.add(e)
                }
            }

            return OfflineLexiconIndex(
                languageCode = languageCode,
                entryCount = sorted.size,
                sortedByFolded = sorted,
                topByFirstChar = top1,
                topByTwoChars = top2,
                byFirstCharAndLength = buckets,
                byPhoneticExact = phoneticExact,
                byPhoneticFirstAndLength = phoneticBuckets
            )
        }

        /**
         * Reads a gzipped UTF-8 TSV stream (`word\tscore` per line) and merges it with
         * optional high-priority [coreFallbackEntries].
         */
        fun loadFromGzipTsv(
            stream: InputStream,
            languageCode: String,
            coreFallbackEntries: List<Entry> = emptyList()
        ): OfflineLexiconIndex {
            val loaded = ArrayList<Entry>(coreFallbackEntries.size + 20_000)
            loaded.addAll(coreFallbackEntries)

            OfflineAssetStreamOpener.unwrapOptionalGzip(stream).use { decoded ->
                BufferedReader(InputStreamReader(decoded, Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        val tab = line.indexOf('\t')
                        if (tab > 0 && tab < line.length - 1) {
                            val word = line.substring(0, tab)
                            val score = line.substring(tab + 1).toIntOrNull() ?: 100
                            if (SingleWordValidator.isSingleWord(word)) {
                                loaded.add(
                                    Entry(
                                        word = word,
                                        folded = OfflineBilingualPredictionEngine.foldForMatch(word),
                                        rankScore = score,
                                        languageCode = languageCode
                                    )
                                )
                            }
                        }
                        line = reader.readLine()
                    }
                }
            }
            return build(languageCode, loaded)
        }
    }
}
