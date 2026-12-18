/*
 * Equivalence test for the line-start index in SortedTsvDictionary.
 *
 * The private LegacySortedTsvDictionary below keeps the previous byte-walking
 * line search (from SortedTsvDictionary before the line-start index) as a
 * reference. Every lookup on the bundled dictionary must give the same result
 * in both implementations.
 */

package io.github.appleboblin.zhuyin

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryLineIndexEquivalenceTest {

    private val dictionaryFile: Path = Path.of(
        requireNotNull(System.getProperty("zhuyin.data.dir")) {
            "zhuyin.data.dir is set by core/build.gradle.kts"
        },
        "zhuyin_cedict.tsv"
    )

    @Test
    fun indexedLookupsMatchLegacyByteWalkingOnBundledDictionary() {
        val source = readToBuffer(Files.newInputStream(dictionaryFile))
        val indexed = SortedTsvDictionary(source)
        indexed.prepareLineIndex()
        assertTrue(indexed.isLineIndexReady)
        val legacy = LegacySortedTsvDictionary(source)

        val rangeEdges = lengthRangeEdges(indexed.keys)
        val sampledKeys = sampledKeys(indexed.keys)
        val readings = linkedSetOf<String>()
        val prefixes = linkedSetOf<String>()

        for ((_, first, last) in rangeEdges) {
            readings += first
            readings += last
            addPrefixes(first, prefixes, maxPrefixLength = 4)
            addPrefixes(last, prefixes, maxPrefixLength = 4)
        }
        for (key in sampledKeys) {
            readings += key
            addPrefixes(key, prefixes, maxPrefixLength = 3)
        }

        readings += listOf(
            "ㄋㄧˇ",
            "ㄓㄜˋㄕˋ",
            "ㄗㄨㄛˋㄔㄨㄌㄞˊ",
            "ㄙㄨㄛˇㄧˇ",
            "ㄒㄧㄢˋㄗㄞˋ",
            "ㄉㄨㄥˋㄊㄞˋ",
            "ㄐㄧㄢˋㄆㄢˊ",
            "ㄨㄛˇㄇㄣˊ",
            "",
            "ˉ",
            "ㄆ",
            "ㄈㄚ",
            "ㄅㄚˉ",
            "missing",
            "zz",
            "😀",
            "ㄅㄆㄇㄈㄉㄊㄋㄌ",
            "ㄓㄜˋㄕˋㄇㄧㄥˊ"
        )
        prefixes += listOf(
            "ㄅ",
            "ㄇ",
            "ㄋ",
            "ㄓ",
            "ㄨ",
            "ㄧ",
            "ㄅㄚ",
            "ㄋㄧ",
            "ㄋㄧˇ",
            "ㄓㄜˋ",
            "ㄓㄜˋㄕ",
            "ㄨㄛˇ",
            "ㄨㄛˇㄇ",
            "ㄗㄨㄛ",
            "",
            "ˉ",
            "ㄆ",
            "ㄈㄚ",
            "missing",
            "zz",
            "😀",
            "ㄅㄆㄇㄈㄉㄊㄋㄌ",
            "ㄓㄜˋㄕˋㄇㄧㄥˊ"
        )

        for (reading in readings) {
            assertEquals(
                "getCandidates($reading)",
                legacy.getCandidates(reading),
                indexed.getCandidates(reading)
            )
        }
        for (prefix in prefixes) {
            assertEquals(
                "getPrefixCandidates($prefix, 18)",
                legacy.getPrefixCandidates(prefix, 18),
                indexed.getPrefixCandidates(prefix, 18)
            )
        }
        for (limit in listOf(0, 1, 3, 9, 200)) {
            for (prefix in listOf("ㄅ", "ㄋㄧ", "ㄋㄧˇ", "ㄨㄛˇㄇ", "ㄓㄜˋㄕ", "missing")) {
                assertEquals(
                    "getPrefixCandidates($prefix, $limit)",
                    legacy.getPrefixCandidates(prefix, limit),
                    indexed.getPrefixCandidates(prefix, limit)
                )
            }
        }
    }

    private data class RangeEdge(
        val codePointLength: Int,
        val first: String,
        val last: String
    )

    private fun lengthRangeEdges(keys: Set<String>): List<RangeEdge> {
        val edges = mutableListOf<RangeEdge>()
        var currentLength = -1
        var first = ""
        var last = ""
        for (key in keys) {
            val length = key.codePointCount(0, key.length)
            if (length != currentLength) {
                if (currentLength >= 0) edges += RangeEdge(currentLength, first, last)
                currentLength = length
                first = key
            }
            last = key
        }
        if (currentLength >= 0) edges += RangeEdge(currentLength, first, last)
        return edges
    }

    private fun sampledKeys(keys: Set<String>): List<String> =
        keys.filterIndexed { index, _ -> index % 1_000 == 0 }

    private fun addPrefixes(key: String, prefixes: MutableSet<String>, maxPrefixLength: Int) {
        val length = key.codePointCount(0, key.length)
        var index = 0
        var count = 0
        while (index < key.length && count < minOf(length, maxPrefixLength)) {
            index += Character.charCount(key.codePointAt(index))
            count++
            prefixes += key.substring(0, index)
        }
    }
}

/**
 * The previous byte-walking search, copied here unchanged in behaviour so the
 * bundled-dictionary equivalence test has an independent oracle.
 */
private class LegacySortedTsvDictionary(source: ByteBuffer) {

    private val bytes: ByteBuffer = source.slice().asReadOnlyBuffer()
    private val byteCount: Int = bytes.limit()
    private val dataStart: Int = findDataStart()
    private val lengthRanges: List<LengthRange> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildLengthRanges()
    }

    fun getCandidates(key: String): List<String>? {
        if (key.isEmpty()) return null
        val line = findLine(key) ?: return null
        return candidatesInLine(line.start, line.end).takeIf { it.isNotEmpty() }
    }

    fun getPrefixCandidates(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()

        val prefixLength = prefix.codePointCount(0, prefix.length)
        val scores = linkedMapOf<String, PrefixCandidateScore>()
        var matchingRows = 0
        var firstSeen = 0

        for (range in lengthRanges) {
            if (range.codePointLength < prefixLength) continue
            var start = findFirstPrefixLine(prefix, range) ?: continue
            while (start < range.endExclusive && matchingRows < MAX_PREFIX_MATCHING_ROWS) {
                val end = findLineEnd(start)
                val tab = findTab(start, end)
                if (tab <= start) break
                val key = decode(start, tab)
                if (!key.startsWith(prefix)) break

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
                start = nextLineStart(end)
            }
            if (matchingRows >= MAX_PREFIX_MATCHING_ROWS) break
        }

        return scores.entries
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
    }

    private fun findLine(target: String): LineBounds? {
        var low = dataStart
        var high = byteCount
        while (low < high) {
            val middle = low + (high - low) / 2
            val lineStart = findLineStart(middle, low)
            val lineEnd = findLineEnd(lineStart)
            val tab = findTab(lineStart, lineEnd)
            if (tab <= lineStart) return null

            val lineKey = decode(lineStart, tab)
            val comparison = compareKeys(lineKey, target)
            when {
                comparison < 0 -> low = nextLineStart(lineEnd)
                comparison > 0 -> high = lineStart
                else -> return LineBounds(lineStart, lineEnd)
            }
        }
        return null
    }

    private fun buildLengthRanges(): List<LengthRange> {
        val result = mutableListOf<LengthRange>()
        var start = dataStart
        while (start < byteCount) {
            val end = findLineEnd(start)
            val tab = findTab(start, end)
            if (tab <= start) break
            val key = decode(start, tab)
            val length = key.codePointCount(0, key.length)
            var low = nextLineStart(end)
            var high = byteCount
            while (low < high) {
                val lineStart = findLineStart(low + (high - low) / 2, low)
                val lineEnd = findLineEnd(lineStart)
                val lineTab = findTab(lineStart, lineEnd)
                check(lineTab > lineStart) { "Malformed dictionary row" }
                val middleKey = decode(lineStart, lineTab)
                if (middleKey.codePointCount(0, middleKey.length) <= length) {
                    low = nextLineStart(lineEnd)
                } else {
                    high = lineStart
                }
            }
            result.add(LengthRange(length, start, low))
            start = low
        }
        return result
    }

    private fun findFirstPrefixLine(prefix: String, range: LengthRange): Int? {
        var low = range.start
        var high = range.endExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            val lineStart = findLineStart(middle, low)
            val lineEnd = findLineEnd(lineStart)
            val tab = findTab(lineStart, lineEnd)
            if (tab <= lineStart) return null

            val key = decode(lineStart, tab)
            if (compareKeyToPrefix(key, prefix) < 0) {
                low = nextLineStart(lineEnd)
            } else {
                high = lineStart
            }
        }
        return low.takeIf { it < range.endExclusive }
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

    private fun findLineStart(index: Int, floor: Int): Int {
        var cursor = index.coerceAtMost(byteCount - 1)
        while (cursor > floor && byteAt(cursor - 1) != LINE_FEED) cursor--
        return cursor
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

    private fun byteAt(index: Int): Int = bytes.get(index).toInt() and 0xFF

    private data class LineBounds(val start: Int, val end: Int)

    private data class LengthRange(
        val codePointLength: Int,
        val start: Int,
        val endExclusive: Int
    )

    private data class PrefixCandidateScore(
        var shortestReadingLength: Int,
        var bestRank: Int,
        val firstSeen: Int,
        var appearances: Int = 0
    )

    companion object {
        private const val COMMENT = '#'.code
        private const val SPACE = ' '.code
        private const val TAB = '\t'.code
        private const val CARRIAGE_RETURN = '\r'.code
        private const val LINE_FEED = '\n'.code
        private const val MAX_PREFIX_MATCHING_ROWS = 64
        private const val MAX_PREFIX_CANDIDATES_PER_ROW = 4

        private fun compareKeyToPrefix(key: String, prefix: String): Int {
            var keyIndex = 0
            var prefixIndex = 0
            while (keyIndex < key.length && prefixIndex < prefix.length) {
                val keyCodePoint = key.codePointAt(keyIndex)
                val prefixCodePoint = prefix.codePointAt(prefixIndex)
                if (keyCodePoint != prefixCodePoint) {
                    return keyCodePoint.compareTo(prefixCodePoint)
                }
                keyIndex += Character.charCount(keyCodePoint)
                prefixIndex += Character.charCount(prefixCodePoint)
            }
            return if (prefixIndex == prefix.length) 0 else -1
        }

        private fun compareKeys(left: String, right: String): Int {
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
