/*
 * Based on IOSZhuyinIME.kt and ZhuyinDictionary.kt from Dynamic Zhuyin
 * Keyboard v1.4.0 (commit f68e9e88a9f4cd27e21344e901505997ca58afde),
 * © 2026 Rainbow Sky, Apache License 2.0. Changed for zhuyin-engine: the
 * dictionary lookups the typing session needs are named as a small interface,
 * so tests and the benchmark can supply their own readings and next words.
 */

package io.github.appleboblin.zhuyin

/**
 * The readings and next words [ZhuyinSession] uses.
 *
 * [BundledLexicon] wraps the tables that ship in `data/`. A test or a host with
 * another data source can implement this directly.
 */
interface ZhuyinLexicon {
    /** The characters and words for one reading, best first, or `null` when it is unknown. */
    fun candidates(reading: String): List<String>?

    /** Words whose readings begin with [prefix], at most [limit]. */
    fun prefixCandidates(prefix: String, limit: Int): List<String>

    /** Whether [syllable] can stand alone as an untoned syllable. */
    fun isLegalBaseSyllable(syllable: String): Boolean

    /** Bundled continuations for the committed word [previous]. */
    fun nextWords(previous: String): List<String>
}
