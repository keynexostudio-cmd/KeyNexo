package com.androidremote.domain.keyboard

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/**
 * Separate offline contextual next-word resource (bigrams & trigrams) decoupled from the 48k
 * lexical dictionary (Phase D.4.3 Checkpoint E).
 *
 * Strictly enforces [SingleWordValidator.isSingleWord] on every predicted next word.
 * Asset format (gzipped UTF-8 TSV): `contextKey\tword:score,word:score,...`
 * where `contextKey` is 1 folded word (bigram) or 2 space-separated folded words (trigram).
 */
class OfflineContextGraph private constructor(
    val languageCode: String,
    private val bigrams: Map<String, List<Entry>>,
    private val trigrams: Map<String, List<Entry>>
) {
    data class Entry(
        val word: String,
        val languageCode: String,
        val score: Int
    )

    val bigramKeyCount: Int get() = bigrams.size
    val trigramKeyCount: Int get() = trigrams.size

    fun lookupTrigram(foldedPair: String): List<Entry> = trigrams[foldedPair].orEmpty()
    fun lookupBigram(foldedWord: String): List<Entry> = bigrams[foldedWord].orEmpty()

    companion object {
        const val ASSET_CONTEXT_ES = "dict/context_es.tsv.gz"
        const val ASSET_CONTEXT_EN = "dict/context_en.tsv.gz"

        fun empty(languageCode: String): OfflineContextGraph =
            OfflineContextGraph(languageCode, emptyMap(), emptyMap())

        fun loadFromGzipTsv(stream: InputStream, languageCode: String): OfflineContextGraph {
            val bi = HashMap<String, List<Entry>>(256)
            val tri = HashMap<String, List<Entry>>(128)
            OfflineAssetStreamOpener.unwrapOptionalGzip(stream).use { decoded ->
                BufferedReader(InputStreamReader(decoded, Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        if (line.isNotBlank() && !line.startsWith("#")) {
                            val tab = line.indexOf('\t')
                            if (tab > 0 && tab < line.length - 1) {
                                val key = OfflineBilingualPredictionEngine.foldForMatch(line.substring(0, tab).trim())
                                val rawList = line.substring(tab + 1).trim()
                                val entries = rawList.split(',')
                                    .mapNotNull { token ->
                                        val colon = token.lastIndexOf(':')
                                        val w = (if (colon > 0) token.substring(0, colon) else token).trim()
                                        val s = if (colon > 0) token.substring(colon + 1).toIntOrNull() ?: 850 else 850
                                        if (SingleWordValidator.isSingleWord(w)) {
                                            Entry(word = w, languageCode = languageCode, score = s)
                                        } else {
                                            null
                                        }
                                    }
                                if (key.isNotEmpty() && entries.isNotEmpty()) {
                                    if (key.contains(' ')) {
                                        tri[key] = entries
                                    } else {
                                        bi[key] = entries
                                    }
                                }
                            }
                        }
                        line = reader.readLine()
                    }
                }
            }
            return OfflineContextGraph(languageCode, bi, tri)
        }

        fun loadFromAssets(assets: AssetManager, assetPath: String, languageCode: String): OfflineContextGraph? = try {
            OfflineAssetStreamOpener.openAssetAutoDecompressed(assets, assetPath)?.use { stream ->
                loadFromGzipTsv(stream, languageCode)
            }
        } catch (_: Exception) {
            null
        }
    }
}
