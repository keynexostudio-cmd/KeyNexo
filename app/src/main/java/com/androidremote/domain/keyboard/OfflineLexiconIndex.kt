package com.androidremote.domain.keyboard

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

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
class OfflineLexiconIndex private constructor(
    val languageCode: String,
    val entryCount: Int,
    private val sortedByFolded: Array<Entry>,
    private val topByFirstChar: Map<Char, List<Entry>>,
    private val topByTwoChars: Map<String, List<Entry>>,
    private val byFirstCharAndLength: Map<Int, List<Entry>>
) {
    data class Entry(
        val word: String,
        val folded: String,
        val rankScore: Int,
        val languageCode: String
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
     * Returns bounded candidate buckets for Damerau-Levenshtein correction:
     * - For length 3..4 (maxDist = 1): checks same first char AND adjacent-QWERTY first chars
     *   in length range `len-1..len+1`.
     * - For length >= 5 (maxDist = 2): checks same first char in length range `len-2..len+2`.
     */
    fun fuzzyCandidatesFor(folded: String, maxDist: Int, neighborChars: String): List<Entry> {
        if (folded.isEmpty() || maxDist <= 0) return emptyList()
        val len = folded.length
        val minLen = maxOf(2, len - maxDist)
        val maxLen = len + maxDist
        val result = ArrayList<Entry>(256)

        val firstChars = if (maxDist == 1 && neighborChars.isNotEmpty()) {
            // Check exact first char + up to 4 nearest QWERTY neighbors for 1-edit first-letter typos
            buildString(1 + neighborChars.length) {
                append(folded[0])
                append(neighborChars)
            }
        } else {
            folded[0].toString()
        }

        val seenChars = HashSet<Char>(8)
        for (fc in firstChars) {
            if (!seenChars.add(fc)) continue
            for (l in minLen..maxLen) {
                val bucket = byFirstCharAndLength[bucketKey(fc, l)] ?: continue
                result.addAll(bucket)
            }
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
        private const val MAX_BUCKET_ENTRIES = 160

        private fun bucketKey(firstChar: Char, length: Int): Int =
            (firstChar.code shl 8) or (length and 0xFF)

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
            }

            return OfflineLexiconIndex(
                languageCode = languageCode,
                entryCount = sorted.size,
                sortedByFolded = sorted,
                topByFirstChar = top1,
                topByTwoChars = top2,
                byFirstCharAndLength = buckets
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

            GZIPInputStream(stream).use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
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
