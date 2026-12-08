/*
 * Based on IOSZhuyinIME.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: the loading order that lived
 * in the IME service's onCreate is a small class. The dictionary is loaded from
 * a ByteBuffer before its typing warmup starts, and next words load from an
 * InputStream supplier. A synchronous load path is added for tests and the
 * benchmark; the lazy background path is unchanged.
 */

package io.github.appleboblin.zhuyin

import java.io.InputStream
import java.nio.ByteBuffer

/**
 * The lexicons that ship with the engine: [ZhuyinDictionary] and
 * [NextWordTable].
 *
 * Constructing one loads the dictionary and starts both warmups. The files are
 * not in the jar; the host opens them, for example with
 * `ByteBuffer.wrap(bytes).asReadOnlyBuffer()` for the dictionary and
 * `{ Files.newInputStream(path) }` for the next words.
 *
 * @param dictionary the bytes of `zhuyin_cedict.tsv`, read to its end.
 * @param openNextWords opens `next_word.tsv`; called on the loading thread.
 */
class BundledLexicon(
    dictionary: ByteBuffer,
    private val openNextWords: () -> InputStream
) : ZhuyinLexicon {

    init {
        ZhuyinDictionary.initialize(dictionary)
        ZhuyinDictionary.preloadForTyping(PREFIX_CANDIDATE_LIMIT)
        NextWordTable.preload(openNextWords)
    }

    override fun candidates(reading: String): List<String>? =
        ZhuyinDictionary.getCandidates(reading)

    override fun prefixCandidates(prefix: String, limit: Int): List<String> =
        ZhuyinDictionary.getPrefixCandidates(prefix, limit)

    override fun isLegalBaseSyllable(syllable: String): Boolean =
        ZhuyinDictionary.isLegalBaseSyllable(syllable)

    override fun nextWords(previous: String): List<String> =
        NextWordTable.continuations(openNextWords, previous)

    /**
     * Loads the next-word table on the calling thread instead of waiting for
     * the background warmup. Tests and the benchmark use it so the same input
     * gives the same suggestions.
     */
    fun loadNextWordsNow() {
        NextWordTable.loadNow(openNextWords)
    }

    companion object {
        /** Dynamic's prefix limit for the syllable typing warmup and prefix lookups. */
        const val PREFIX_CANDIDATE_LIMIT = 18
    }
}
