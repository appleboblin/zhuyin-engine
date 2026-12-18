/*
 * Based on ZhuyinDictionary.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package; the table is loaded from a ByteBuffer
 * or InputStream instead of an Android asset, and the typing warmup no longer
 * sets an Android thread priority. The memory-mapped asset path is left out.
 */

package io.github.appleboblin.zhuyin

import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/**
 * Zhuyin dictionary backed by the generated CC-CEDICT and McBopomofo table.
 *
 * The table ships at `data/zhuyin_cedict.tsv`, outside the jar. Load it once
 * with [initialize], for example from [readToBuffer].
 *
 * Source data: CC-CEDICT (CC BY-SA 4.0) and McBopomofo phrase data (MIT).
 * See NOTICE and data/zhuyin_cedict_LICENSE.txt for details.
 */
object ZhuyinDictionary {

    @Volatile
    private var dictionary: SortedTsvDictionary? = null
    @Volatile
    private var syllableMetadata: SyllableMetadata? = null
    private val preloadLock = Any()
    private var typingPreload: FutureTask<Unit>? = null

    /** Prepare immutable syllable metadata and single-symbol prefix caches before typing.
     * Call [initialize] first. Queries remain correct when typing begins before this
     * optional warmup completes.
     */
    internal fun preloadForTyping(prefixLimit: Int): Future<Unit> = synchronized(preloadLock) {
        typingPreload ?: FutureTask<Unit> {
            metadata()
            for (symbol in ZHUYIN_CHARS) getPrefixCandidates(symbol.toString(), prefixLimit)
        }.also { task ->
            typingPreload = task
            Thread(task, "zhuyin-typing-preload").apply { isDaemon = true }.start()
        }
    }

    fun initialize(source: ByteBuffer) {
        if (dictionary != null) return

        synchronized(this) {
            if (dictionary == null) {
                dictionary = SortedTsvDictionary(source)
            }
        }
    }

    fun getCandidates(key: String): List<String>? = dictionary?.getCandidates(key)

    fun getPrefixCandidates(prefix: String, limit: Int): List<String> =
        dictionary?.getPrefixCandidates(prefix, limit).orEmpty()

    fun getAllKeys(): Set<String>? = dictionary?.keys ?: emptySet()

    fun isLegalBaseSyllable(key: String): Boolean = key in metadata().legalBaseSyllables

    fun getNextSymbols(prefix: String): Set<String>? = metadata().prefixToNext[prefix]

    private fun metadata(): SyllableMetadata {
        syllableMetadata?.let { return it }
        val source = dictionary ?: return SyllableMetadata.EMPTY

        synchronized(this) {
            syllableMetadata?.let { return it }
            val bases = source.keySequence(maxCodePointLength = 4)
                .map(::stripTones)
                .filter { value ->
                    value.length in 1..3 && value.all { ch -> ch in ZHUYIN_CHARS }
                }
                .toSet()
            val next = mutableMapOf<String, MutableSet<String>>()
            for (syllable in bases) {
                for (index in 1 until syllable.length) {
                    val prefix = syllable.substring(0, index)
                    val symbol = syllable.substring(index, index + 1)
                    next.getOrPut(prefix) { mutableSetOf() }.add(symbol)
                }
            }
            return SyllableMetadata(bases, next).also { syllableMetadata = it }
        }
    }

    private fun stripTones(value: String): String =
        value.filter { it !in TONE_CHARS }

    private data class SyllableMetadata(
        val legalBaseSyllables: Set<String>,
        val prefixToNext: Map<String, Set<String>>
    ) {
        companion object {
            val EMPTY = SyllableMetadata(emptySet(), emptyMap())
        }
    }

    private val TONE_CHARS = setOf('ˉ', '˙', 'ˊ', 'ˇ', 'ˋ')
    private val ZHUYIN_CHARS = setOf(
        'ㄅ', 'ㄆ', 'ㄇ', 'ㄈ', 'ㄉ', 'ㄊ', 'ㄋ', 'ㄌ',
        'ㄍ', 'ㄎ', 'ㄏ', 'ㄐ', 'ㄑ', 'ㄒ',
        'ㄓ', 'ㄔ', 'ㄕ', 'ㄖ', 'ㄗ', 'ㄘ', 'ㄙ',
        'ㄧ', 'ㄨ', 'ㄩ',
        'ㄚ', 'ㄛ', 'ㄜ', 'ㄝ', 'ㄞ', 'ㄟ', 'ㄠ', 'ㄡ',
        'ㄢ', 'ㄣ', 'ㄤ', 'ㄥ', 'ㄦ'
    )
}

/**
 * Reads [input] to its end into a read-only buffer for [ZhuyinDictionary.initialize],
 * then closes it.
 */
internal fun readToBuffer(input: InputStream): ByteBuffer =
    input.use { ByteBuffer.wrap(it.readBytes()).asReadOnlyBuffer() }

/**
 * Low-memory reader for TSV rows sorted by `(Unicode code-point count, key)`.
 *
 * A line-start offset index is built once from the read-only [ByteBuffer], and
 * lookups binary-search row indices rather than scanning bytes for line
 * boundaries. Keys are compared as UTF-8 bytes without decoding them; only
 * matched rows are decoded into candidate strings. Keys and values are not
 * retained as a process-wide object graph. Absolute buffer reads keep
 * concurrent lookups safe.
 */
internal class SortedTsvDictionary(source: ByteBuffer) {

    constructor(bytes: ByteArray) : this(ByteBuffer.wrap(bytes))

    private val bytes: ByteBuffer = source.slice().asReadOnlyBuffer()
    private val byteCount: Int = bytes.limit()
    private val dataStart: Int = findDataStart()
    private val lineStarts: IntArray = buildLineStarts()
    private val lengthRanges: List<LengthRange> = buildLengthRanges()
    private val lookupCacheLock = Any()
    private val candidateCache = object : LinkedHashMap<String, List<String>>(
        LOOKUP_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<String>>?
        ): Boolean = size > LOOKUP_CACHE_CAPACITY
    }
    private val prefixCandidateCache = object : LinkedHashMap<PrefixCacheKey, List<String>>(
        LOOKUP_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<PrefixCacheKey, List<String>>?
        ): Boolean = size > LOOKUP_CACHE_CAPACITY
    }

    val keys: Set<String> = object : AbstractSet<String>() {
        override val size: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
            countEntries()
        }

        override fun contains(element: String): Boolean = findLine(element) != null

        override fun iterator(): Iterator<String> = keySequence().iterator()
    }

    fun getCandidates(key: String): List<String>? {
        if (key.isEmpty()) return null
        synchronized(lookupCacheLock) {
            candidateCache[key]?.let { cached ->
                return cached.takeIf { it.isNotEmpty() }
            }
        }
        val line = findLine(key)
        val candidates = if (line == null) {
            emptyList()
        } else {
            candidatesInLine(line.start, line.end)
        }
        synchronized(lookupCacheLock) {
            candidateCache[key] = candidates
        }
        return candidates.takeIf { it.isNotEmpty() }
    }

    /**
     * Returns a bounded set of candidates whose readings begin with [prefix].
     *
     * The TSV is grouped by code-point length, so a tiny range index plus a
     * binary search over row indices per length avoids scanning or retaining
     * the whole dictionary.
     */
    fun getPrefixCandidates(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()

        val cacheKey = PrefixCacheKey(prefix, limit)
        synchronized(lookupCacheLock) {
            prefixCandidateCache[cacheKey]?.let { return it }
        }

        val prefixLength = prefix.codePointCount(0, prefix.length)
        val prefixBytes = prefix.toByteArray(Charsets.UTF_8)
        val scores = linkedMapOf<String, PrefixCandidateScore>()
        var matchingRows = 0
        var firstSeen = 0

        for (range in lengthRanges) {
            if (range.codePointLength < prefixLength) continue
            var lineIndex = findFirstPrefixLine(prefixBytes, range) ?: continue
            while (lineIndex < range.endLineExclusive && matchingRows < MAX_PREFIX_MATCHING_ROWS) {
                val start = lineStarts[lineIndex]
                val end = lineEnd(lineIndex)
                val tab = findTab(start, end)
                if (tab <= start) break
                if (!keyStartsWith(start, tab, prefixBytes)) break

                candidatesInLine(start, end)
                    .take(MAX_PREFIX_CANDIDATES_PER_ROW)
                    .forEachIndexed { rank, candidate ->
                        val score = scores.getOrPut(candidate) {
                            PrefixCandidateScore(
                                shortestReadingLength = range.codePointLength,
                                bestRank = rank,
                                firstSeen = firstSeen++
                            )
                        }
                        score.appearances++
                        score.shortestReadingLength = minOf(
                            score.shortestReadingLength,
                            range.codePointLength
                        )
                        score.bestRank = minOf(score.bestRank, rank)
                    }
                matchingRows++
                lineIndex++
            }
            if (matchingRows >= MAX_PREFIX_MATCHING_ROWS) break
        }

        val candidates = scores.entries
            .sortedWith(
                compareBy<Map.Entry<String, PrefixCandidateScore>> {
                    it.value.shortestReadingLength
                }.thenByDescending {
                    it.value.appearances
                }.thenBy {
                    it.value.bestRank
                }.thenBy {
                    it.value.firstSeen
                }
            )
            .asSequence()
            .map { it.key }
            .take(limit)
            .toList()
        synchronized(lookupCacheLock) {
            prefixCandidateCache[cacheKey] = candidates
        }
        return candidates
    }

    fun keySequence(maxCodePointLength: Int = Int.MAX_VALUE): Sequence<String> = sequence {
        for (lineIndex in lineStarts.indices) {
            val start = lineStarts[lineIndex]
            val end = lineEnd(lineIndex)
            val tab = findTab(start, end)
            if (tab > start) {
                val key = decode(start, tab)
                if (key.codePointCount(0, key.length) > maxCodePointLength) break
                yield(key)
            }
        }
    }

    private fun findLine(target: String): LineBounds? {
        val targetLength = target.codePointCount(0, target.length)
        val range = lengthRanges.firstOrNull { it.codePointLength == targetLength }
            ?: return null
        val targetBytes = target.toByteArray(Charsets.UTF_8)
        var low = range.firstLine
        var high = range.endLineExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            val comparison = compareLineKey(middle, targetBytes)
            when {
                comparison < 0 -> low = middle + 1
                comparison > 0 -> high = middle
                else -> return LineBounds(lineStarts[middle], lineEnd(middle))
            }
        }
        return null
    }

    private fun buildLineStarts(): IntArray {
        var starts = IntArray(1024)
        var count = 0
        var start = dataStart
        while (start < byteCount) {
            if (count == starts.size) {
                starts = starts.copyOf(starts.size * 2)
            }
            starts[count++] = start
            start = nextLineStart(findLineEnd(start))
        }
        return if (count == starts.size) starts else starts.copyOf(count)
    }

    private fun buildLengthRanges(): List<LengthRange> {
        val result = mutableListOf<LengthRange>()
        var first = 0
        while (first < lineStarts.size) {
            val length = lineKeyCodePointLength(first)
            check(length > 0) { "Malformed dictionary row" }
            var low = first + 1
            var high = lineStarts.size
            while (low < high) {
                val middle = low + (high - low) / 2
                val middleLength = lineKeyCodePointLength(middle)
                check(middleLength > 0) { "Malformed dictionary row" }
                if (middleLength <= length) {
                    low = middle + 1
                } else {
                    high = middle
                }
            }
            result.add(LengthRange(length, first, low))
            first = low
        }
        return result
    }

    private fun findFirstPrefixLine(prefixBytes: ByteArray, range: LengthRange): Int? {
        var low = range.firstLine
        var high = range.endLineExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            if (compareLineKey(middle, prefixBytes) < 0) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        return low.takeIf { it < range.endLineExclusive }
    }

    /**
     * Compares the key of [lineIndex] with [key] as UTF-8 bytes. UTF-8 byte
     * order matches code-point order, and the length range is checked first, so
     * this gives the same ordering as [compareKeys] without decoding the row.
     * A row key that starts with [key] compares greater than [key] here.
     */
    private fun compareLineKey(lineIndex: Int, key: ByteArray): Int {
        val start = lineStarts[lineIndex]
        val end = lineEnd(lineIndex)
        var position = start
        var keyIndex = 0
        while (position < end) {
            val byte = byteAt(position)
            if (byte == TAB) {
                return if (keyIndex < key.size) -1 else 0
            }
            if (keyIndex >= key.size) return 1
            val keyByte = key[keyIndex].toInt() and 0xFF
            if (byte != keyByte) return byte.compareTo(keyByte)
            position++
            keyIndex++
        }
        return if (keyIndex < key.size) -1 else 0
    }

    private fun keyStartsWith(start: Int, tab: Int, prefix: ByteArray): Boolean {
        if (tab - start < prefix.size) return false
        for (index in prefix.indices) {
            if (byteAt(start + index) != (prefix[index].toInt() and 0xFF)) return false
        }
        return true
    }

    private fun lineEnd(lineIndex: Int): Int {
        if (lineIndex + 1 < lineStarts.size) return lineStarts[lineIndex + 1] - 1
        val lastStart = lineStarts[lineIndex]
        return if (byteCount > lastStart && byteAt(byteCount - 1) == LINE_FEED) {
            byteCount - 1
        } else {
            byteCount
        }
    }

    private fun lineKeyCodePointLength(lineIndex: Int): Int {
        val start = lineStarts[lineIndex]
        val end = lineEnd(lineIndex)
        var count = 0
        for (index in start until end) {
            val byte = byteAt(index)
            if (byte == TAB) return if (index <= start) -1 else count
            if ((byte and 0xC0) != 0x80) count++
        }
        return -1
    }

    private fun candidatesInLine(start: Int, end: Int): List<String> {
        val tab = findTab(start, end)
        if (tab <= start || tab >= end - 1) return emptyList()
        return decode(tab + 1, contentEnd(start, end))
            .split(' ')
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun findDataStart(): Int {
        var start = 0
        while (start < byteCount) {
            val end = findLineEnd(start)
            if (!isHeaderOrBlank(start, end)) return start
            start = nextLineStart(end)
        }
        return byteCount
    }

    private fun isHeaderOrBlank(start: Int, end: Int): Boolean {
        if (start >= end) return true
        if (byteAt(start) == COMMENT) return true
        for (index in start until end) {
            when (byteAt(index)) {
                SPACE, TAB, CARRIAGE_RETURN -> Unit
                else -> return false
            }
        }
        return true
    }

    private fun findLineEnd(start: Int): Int {
        var cursor = start
        while (cursor < byteCount && byteAt(cursor) != LINE_FEED) cursor++
        return cursor
    }

    private fun nextLineStart(lineEnd: Int): Int =
        if (lineEnd < byteCount) lineEnd + 1 else byteCount

    private fun findTab(start: Int, end: Int): Int {
        for (index in start until end) {
            if (byteAt(index) == TAB) return index
        }
        return -1
    }

    private fun contentEnd(start: Int, end: Int): Int =
        if (end > start && byteAt(end - 1) == CARRIAGE_RETURN) end - 1 else end

    private fun decode(start: Int, end: Int): String {
        if (end <= start) return ""
        val result = ByteArray(end - start)
        for (index in result.indices) result[index] = bytes.get(start + index)
        return result.toString(Charsets.UTF_8)
    }

    private fun countEntries(): Int {
        var count = 0
        for (lineIndex in lineStarts.indices) {
            val start = lineStarts[lineIndex]
            if (findTab(start, lineEnd(lineIndex)) > start) count++
        }
        return count
    }

    private fun byteAt(index: Int): Int = bytes.get(index).toInt() and 0xFF

    private data class LineBounds(val start: Int, val end: Int)

    private data class LengthRange(
        val codePointLength: Int,
        val firstLine: Int,
        val endLineExclusive: Int
    )

    private data class PrefixCandidateScore(
        var shortestReadingLength: Int,
        var bestRank: Int,
        val firstSeen: Int,
        var appearances: Int = 0
    )

    private data class PrefixCacheKey(
        val prefix: String,
        val limit: Int
    )

    companion object {
        private const val COMMENT = '#'.code
        private const val SPACE = ' '.code
        private const val TAB = '\t'.code
        private const val CARRIAGE_RETURN = '\r'.code
        private const val LINE_FEED = '\n'.code
        private const val MAX_PREFIX_MATCHING_ROWS = 64
        private const val MAX_PREFIX_CANDIDATES_PER_ROW = 4
        private const val LOOKUP_CACHE_CAPACITY = 256

        internal fun compareKeys(left: String, right: String): Int {
            val lengthComparison = left.codePointCount(0, left.length)
                .compareTo(right.codePointCount(0, right.length))
            if (lengthComparison != 0) return lengthComparison

            var leftIndex = 0
            var rightIndex = 0
            while (leftIndex < left.length && rightIndex < right.length) {
                val leftCodePoint = left.codePointAt(leftIndex)
                val rightCodePoint = right.codePointAt(rightIndex)
                if (leftCodePoint != rightCodePoint) {
                    return leftCodePoint.compareTo(rightCodePoint)
                }
                leftIndex += Character.charCount(leftCodePoint)
                rightIndex += Character.charCount(rightCodePoint)
            }
            return 0
        }
    }
}
