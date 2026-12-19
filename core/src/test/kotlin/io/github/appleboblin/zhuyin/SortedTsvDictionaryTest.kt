/*
 * Based on SortedTsvDictionaryTest.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package, and the two tests that read the real
 * dictionary load this repository's data/zhuyin_cedict.tsv through
 * readToBuffer instead of the Android asset.
 */

package io.github.appleboblin.zhuyin

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SortedTsvDictionaryTest {

    private val dictionaryFile: Path = Path.of(
        requireNotNull(System.getProperty("zhuyin.data.dir")) {
            "zhuyin.data.dir is set by core/build.gradle.kts"
        },
        "zhuyin_cedict.tsv"
    )

    @Test
    fun unknownPhraseCanSelectLeadingCharacterAndKeepKnownSuffix() {
        val reader = SortedTsvDictionary(readToBuffer(Files.newInputStream(dictionaryFile)))
        val syllables = listOf("ㄢˋ", "ㄅㄨˋ", "ㄉㄠˋ")
        val raw = syllables.joinToString("")
        var offset = 0
        val segments = syllables.map { syllable ->
            val start = offset
            offset += syllable.length
            ZhuyinSegment(syllable, start, offset, hasTone = true)
        }

        val match = ZhuyinComposition.resolveLeadingCandidates(raw, segments) { reading ->
            reader.getCandidates(reading).orEmpty()
        }

        assertEquals(raw, match?.reading)
        assertTrue("按" in match?.candidates.orEmpty())
        assertEquals(raw.length, match?.choices?.first()?.end)
        val leadingChoice = match?.choices?.first { it.text == "按" }
        assertEquals("ㄢˋ", leadingChoice?.reading)
        assertEquals("ㄅㄨˋㄉㄠˋ", raw.substring(leadingChoice?.end ?: 0))

        val edit = requireNotNull(leadingChoice).let { choice ->
            CompositionEditing.candidateSelection(
                raw = raw,
                start = choice.start,
                end = choice.end,
                candidate = choice.text
            )
        }
        assertEquals("按", edit.committedText)
        assertEquals("ㄅㄨˋㄉㄠˋ", edit.remainingText)
    }

    @Test
    fun bundledDictionaryContainsCommonTaiwanPhraseReadings() {
        val reader = SortedTsvDictionary(readToBuffer(Files.newInputStream(dictionaryFile)))

        assertEquals("這是", reader.getCandidates("ㄓㄜˋㄕˋ")?.first())
        assertEquals("這是", reader.getCandidates("ㄓㄜㄕ")?.first())
        assertEquals("做出來", reader.getCandidates("ㄗㄨㄛˋㄔㄨㄌㄞˊ")?.first())
        assertEquals("所以", reader.getCandidates("ㄙㄨㄛˇㄧˇ")?.first())
        assertEquals("現在", reader.getCandidates("ㄒㄧㄢˋㄗㄞˋ")?.first())
        assertEquals("動態", reader.getCandidates("ㄉㄨㄥˋㄊㄞˋ")?.first())
        assertEquals("鍵盤", reader.getCandidates("ㄐㄧㄢˋㄆㄢˊ")?.first())

        val syllables = listOf("ㄙㄨㄛˇ", "ㄧˇ", "ㄨㄛˇ", "ㄒㄧㄢˋ", "ㄗㄞˋ")
        val raw = syllables.joinToString("")
        var offset = 0
        val segments = syllables.map { syllable ->
            val start = offset
            offset += syllable.length
            ZhuyinSegment(syllable, start, offset, hasTone = true)
        }
        val match = ZhuyinComposition.resolveLeadingCandidates(raw, segments) { reading ->
            reader.getCandidates(reading).orEmpty()
        }

        assertEquals(raw, match?.reading)
        assertEquals("所以我現在", match?.candidates?.first())
        assertEquals("", raw.substring(match?.end ?: 0))
    }

    @Test
    fun binarySearchFindsFirstMiddleAndLastRows() {
        val reader = readerOf(
            "ㄅ" to "不 八",
            "ㄇ" to "嗎 媽",
            "ㄅㄚ" to "八 巴",
            "ㄇㄚ" to "嗎 媽",
            "ㄅㄚˉ" to "八",
            "ㄅㄚˋ" to "爸"
        )

        assertEquals(listOf("不", "八"), reader.getCandidates("ㄅ"))
        assertEquals(listOf("八", "巴"), reader.getCandidates("ㄅㄚ"))
        assertEquals(listOf("爸"), reader.getCandidates("ㄅㄚˋ"))
    }

    @Test
    fun binarySearchReturnsNullAroundMissingKeys() {
        val reader = readerOf(
            "ㄅ" to "不",
            "ㄇ" to "嗎",
            "ㄅㄚ" to "八",
            "ㄇㄚ" to "媽"
        )

        assertNull(reader.getCandidates("ˉ"))
        assertNull(reader.getCandidates("ㄆ"))
        assertNull(reader.getCandidates("ㄈㄚ"))
        assertNull(reader.getCandidates("ㄅㄚˉ"))
        assertNull(reader.getCandidates(""))
    }

    @Test
    fun lookupWorksWithoutTrailingLineFeed() {
        for (separator in listOf("\n", "\r\n")) {
            val content = dictionaryText(
                listOf(
                    "ㄅ" to "不 八",
                    "ㄇ" to "嗎 媽",
                    "ㄅㄚ" to "八 巴"
                ),
                lineSeparator = separator
            ).removeSuffix(separator)
            val reader = SortedTsvDictionary(content.toByteArray(Charsets.UTF_8))

            assertEquals(listOf("八", "巴"), reader.getCandidates("ㄅㄚ"))
            assertEquals(listOf("不", "八"), reader.getCandidates("ㄅ"))
            assertNull(reader.getCandidates("ㄇㄚ"))
            assertEquals(listOf("八", "巴"), reader.getPrefixCandidates("ㄅㄚ", 5))
            assertEquals(3, reader.keys.size)
        }
    }

    @Test
    fun directByteBufferAndCrLfDecodeOnlyMatchedCandidates() {
        val content = dictionaryText(
            listOf(
                "ㄅ" to "不  不 八",
                "ㄇ" to "嗎 媽",
                "ㄅㄚ" to "八 巴"
            ),
            lineSeparator = "\r\n"
        ).toByteArray(Charsets.UTF_8)
        val direct = ByteBuffer.allocateDirect(content.size).apply {
            put(content)
            flip()
        }
        val reader = SortedTsvDictionary(direct)

        assertEquals(listOf("不", "八"), reader.getCandidates("ㄅ"))
        assertEquals(listOf("八", "巴"), reader.getCandidates("ㄅㄚ"))
    }

    @Test
    fun comparatorMatchesGeneratorCodePointLengthThenUnicodeOrder() {
        val keys = listOf("ㄅㄆㄇ", "ˉˊˇˋ", "😀", "ㄅ", "ˉ")
        val expected = keys.sortedWith { left, right ->
            val byLength = left.codePointCount(0, left.length)
                .compareTo(right.codePointCount(0, right.length))
            if (byLength != 0) byLength else compareCodePoints(left, right)
        }

        assertEquals(expected, keys.sortedWith(SortedTsvDictionary::compareKeys))
        assertTrue(SortedTsvDictionary.compareKeys("ㄅㄆㄇ", "ˉˊˇˋ") < 0)
    }

    @Test
    fun keySetIsAStreamingViewWithContainsSizeAndIteration() {
        val entries = listOf(
            "ㄅ" to "不",
            "ㄇ" to "嗎",
            "ㄅㄚ" to "八",
            "ㄇㄚ" to "媽"
        )
        val reader = readerOf(*entries.toTypedArray())

        assertEquals(entries.size, reader.keys.size)
        assertTrue("ㄅㄚ" in reader.keys)
        assertFalse("ㄆㄚ" in reader.keys)
        assertEquals(sortedEntries(entries).map { it.first }, reader.keys.toList())
    }

    @Test
    fun prefixLookupIsBoundedDeduplicatedAndPrefersShorterReadings() {
        val reader = readerOf(
            "ㄋㄚ" to "那 南",
            "ㄋㄚˋ" to "那",
            "ㄋㄧ" to "你 呢",
            "ㄋㄧˇ" to "你 妳",
            "ㄋㄧˇㄏㄜˊ" to "擬合",
            "ㄋㄧˇㄏㄠˇ" to "你好"
        )

        assertEquals(
            listOf("那", "你", "南", "呢", "妳"),
            reader.getPrefixCandidates("ㄋ", limit = 5)
        )
        assertEquals(
            listOf("擬合", "你好"),
            reader.getPrefixCandidates("ㄋㄧˇㄏ", limit = 9)
        )
        assertEquals(emptyList<String>(), reader.getPrefixCandidates("ㄇ", limit = 9))
        assertEquals(emptyList<String>(), reader.getPrefixCandidates("ㄋ", limit = 0))
    }

    @Test
    fun repeatedLookupsPreserveMissingRowsAndIndependentPrefixLimits() {
        val reader = readerOf(
            "aa" to "A B",
            "ab" to "B C",
            "aaa" to "D"
        )

        assertNull(reader.getCandidates("missing"))
        assertNull(reader.getCandidates("missing"))
        assertEquals(listOf("B"), reader.getPrefixCandidates("a", limit = 1))
        assertEquals(listOf("B", "A", "C"), reader.getPrefixCandidates("a", limit = 3))
        assertEquals(listOf("B"), reader.getPrefixCandidates("a", limit = 1))
    }

    @Test
    fun binarySearchHandlesThousandsOfVariableLengthRows() {
        val entries = (0 until 2_048).map { index ->
            val key = "ㄅ".repeat(index % 5 + 1) + index.toString().padStart(4, '0')
            key to "詞$index ${"長".repeat(index % 37 + 1)}"
        }
        val reader = readerOf(*entries.toTypedArray())

        for ((key, candidates) in entries) {
            assertEquals(candidates.split(' '), reader.getCandidates(key))
        }
        assertNull(reader.getCandidates("ㄅ9999"))
        assertNull(reader.getCandidates("ㄅㄅ0000x"))
    }

    @Test
    fun unpairedSurrogatesReturnNoMatchesBeforeAndAfterLineIndex() {
        val entries = arrayOf(
            "?" to "問",
            "??" to "問問",
            "ㄅ" to "不",
            "ㄅ?" to "不問",
            "\uD83D\uDE00" to "笑"
        )
        fun assertValidSurrogatePair(reader: SortedTsvDictionary) {
            val emoji = "\uD83D\uDE00"
            assertEquals(listOf("笑"), reader.getCandidates(emoji))
            assertEquals(listOf("笑"), reader.getPrefixCandidates(emoji, 5))
            assertTrue(emoji in reader.keys)
        }
        fun assertRejected(reader: SortedTsvDictionary) {
            for (query in listOf(
                "\uD800",
                "\uDC00",
                "ㄅ\uD800",
                "\uD800\uD83D\uDE00"
            )) {
                assertNull("getCandidates($query)", reader.getCandidates(query))
                assertEquals(
                    "getPrefixCandidates($query)",
                    emptyList<String>(),
                    reader.getPrefixCandidates(query, 5)
                )
                assertFalse("keys.contains($query)", query in reader.keys)
            }
            assertValidSurrogatePair(reader)
        }

        val unprepared = readerOf(*entries)
        assertFalse(unprepared.isLineIndexReady)
        assertRejected(unprepared)
        assertFalse(unprepared.isLineIndexReady)

        val promoted = readerOf(*entries)
        assertRejected(promoted)
        promoted.prepareLineIndex()
        assertTrue(promoted.isLineIndexReady)
        assertRejected(promoted)

        val indexed = readerOf(*entries)
        indexed.prepareLineIndex()
        assertTrue(indexed.isLineIndexReady)
        assertRejected(indexed)
    }

    @Test
    fun constructionDoesNotBuildLineIndexAndLookupsMatchAfterItIsReady() {
        val content = dictionaryText(
            listOf(
                "ㄅ" to "不 八",
                "ㄇ" to "嗎 媽",
                "ㄅㄚ" to "八 巴",
                "ㄇㄚ" to "嗎 媽",
                "ㄅㄚˋ" to "爸",
                "ㄇㄚˋ" to "罵"
            )
        ).toByteArray(Charsets.UTF_8)

        val reader = SortedTsvDictionary(content)
        assertFalse(reader.isLineIndexReady)
        val before = lookups(reader)
        assertFalse(reader.isLineIndexReady)
        reader.prepareLineIndex()
        assertTrue(reader.isLineIndexReady)
        assertEquals(before, lookups(reader))

        val indexedReader = SortedTsvDictionary(content)
        indexedReader.prepareLineIndex()
        assertEquals(before, lookups(indexedReader))
    }

    @Test
    fun trailingBlankCrLfAndCommentLinesAreIgnored() {
        val entries = listOf(
            "ㄅ" to "不 八",
            "ㄇ" to "嗎 媽",
            "ㄅㄚ" to "八 巴",
            "ㄇㄚ" to "嗎 媽"
        )
        val baseLf = dictionaryText(entries)
        val baseCrLf = dictionaryText(entries, lineSeparator = "\r\n")
        val contents = listOf(
            "trailing blank line" to baseLf + "\n",
            "trailing CRLF blank line" to baseCrLf + "\r\n",
            "trailing comment line" to baseLf + "# note\n",
            "trailing comment without newline" to baseLf + "# note"
        )
        for ((label, content) in contents) {
            val reader = SortedTsvDictionary(content.toByteArray(Charsets.UTF_8))
            assertFalse(label, reader.isLineIndexReady)
            val before = lookups(reader)
            assertEquals(label, 4, reader.keys.size)
            reader.prepareLineIndex()
            assertTrue(label, reader.isLineIndexReady)
            assertEquals(label, before, lookups(reader))
            assertEquals(label, listOf("八", "巴"), reader.getCandidates("ㄅㄚ"))
            assertEquals(label, listOf("不", "八"), reader.getCandidates("ㄅ"))
            assertNull(label, reader.getCandidates("missing"))

            val indexed = SortedTsvDictionary(content.toByteArray(Charsets.UTF_8))
            indexed.prepareLineIndex()
            assertEquals(label, before, lookups(indexed))
        }
    }

    @Test
    fun chunkedLineIndexMatchesByteScanAcrossChunkBoundaries() {
        val entries = listOf(
            "ㄅ" to "不 八",
            "ㄇ" to "嗎 嗎",
            "😀" to "笑 𠀀",
            "ㄅㄚ" to "八 巴",
            "ㄇㄚ" to "嗎 媽",
            "ㄅㄚˋ" to "爸",
            "ㄇㄚˋ" to "罵"
        )
        val baseLf = dictionaryText(entries)
        val baseCrLf = dictionaryText(entries, lineSeparator = "\r\n")
        val contents = listOf(
            "LF" to baseLf,
            "CRLF" to baseCrLf,
            "trailing blank line" to baseLf + "\n",
            "trailing CRLF blank line" to baseCrLf + "\r\n",
            "trailing comment line" to baseLf + "# note\n",
            "trailing comment without line feed" to baseLf + "# note",
            "last line without line feed" to baseLf.removeSuffix("\n"),
            "CRLF last line without line feed" to baseCrLf.removeSuffix("\r\n")
        )
        for ((label, content) in contents) {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val expectedStarts = referenceLineStarts(bytes)
            val walkingReference = SortedTsvDictionary(bytes)
            val expectedLookups = lookups(walkingReference)
            val indexedReference = SortedTsvDictionary(bytes)
            indexedReference.prepareLineIndex()
            assertArrayEquals(
                label,
                expectedStarts,
                indexedReference.lineStartsSnapshot()
            )
            assertEquals(label, expectedLookups, lookups(indexedReference))
            val maxLengths = listOf(1, 2, 4, Int.MAX_VALUE)
            val expectedKeys = maxLengths.associateWith { max ->
                referenceKeys(bytes, max)
            }

            for (chunkSize in 1..bytes.size) {
                val reader = SortedTsvDictionary(bytes, chunkSize)
                assertFalse("$label chunk $chunkSize", reader.isLineIndexReady)
                assertEquals(
                    "$label chunk $chunkSize walking",
                    expectedLookups,
                    lookups(reader)
                )
                for (max in maxLengths) {
                    assertEquals(
                        "$label chunk $chunkSize walking keys max $max",
                        expectedKeys.getValue(max),
                        reader.keySequence(max).toList()
                    )
                }
                reader.prepareLineIndex()
                assertTrue("$label chunk $chunkSize", reader.isLineIndexReady)
                assertArrayEquals(
                    "$label chunk $chunkSize line starts",
                    expectedStarts,
                    reader.lineStartsSnapshot()
                )
                for (max in maxLengths) {
                    assertEquals(
                        "$label chunk $chunkSize indexed keys max $max",
                        expectedKeys.getValue(max),
                        reader.keySequence(max).toList()
                    )
                }

                val indexed = SortedTsvDictionary(bytes, chunkSize)
                indexed.prepareLineIndex()
                assertArrayEquals(
                    "$label chunk $chunkSize fresh line starts",
                    expectedStarts,
                    indexed.lineStartsSnapshot()
                )
                assertEquals(
                    "$label chunk $chunkSize indexed",
                    expectedLookups,
                    lookups(indexed)
                )
            }
        }
    }

    private fun referenceLineStarts(bytes: ByteArray): IntArray {
        fun byteAt(index: Int): Int = bytes[index].toInt() and 0xFF
        fun findLineEnd(start: Int): Int {
            var cursor = start
            while (cursor < bytes.size && byteAt(cursor) != '\n'.code) cursor++
            return cursor
        }
        fun nextLineStart(lineEnd: Int): Int =
            if (lineEnd < bytes.size) lineEnd + 1 else bytes.size
        fun findTab(start: Int, end: Int): Int {
            for (index in start until end) {
                if (byteAt(index) == '\t'.code) return index
            }
            return -1
        }
        fun isHeaderOrBlank(start: Int, end: Int): Boolean {
            if (start >= end) return true
            if (byteAt(start) == '#'.code) return true
            for (index in start until end) {
                when (byteAt(index)) {
                    ' '.code, '\t'.code, '\r'.code -> Unit
                    else -> return false
                }
            }
            return true
        }
        var start = 0
        while (start < bytes.size) {
            val end = findLineEnd(start)
            if (!isHeaderOrBlank(start, end)) break
            start = nextLineStart(end)
        }
        val starts = mutableListOf<Int>()
        while (start < bytes.size) {
            val end = findLineEnd(start)
            if (findTab(start, end) <= start) break
            starts += start
            start = nextLineStart(end)
        }
        return starts.toIntArray()
    }

    private fun referenceKeys(bytes: ByteArray, maxCodePointLength: Int): List<String> {
        fun byteAt(index: Int): Int = bytes[index].toInt() and 0xFF
        fun findLineEnd(start: Int): Int {
            var cursor = start
            while (cursor < bytes.size && byteAt(cursor) != '\n'.code) cursor++
            return cursor
        }
        fun nextLineStart(lineEnd: Int): Int =
            if (lineEnd < bytes.size) lineEnd + 1 else bytes.size
        fun findTab(start: Int, end: Int): Int {
            for (index in start until end) {
                if (byteAt(index) == '\t'.code) return index
            }
            return -1
        }
        fun isHeaderOrBlank(start: Int, end: Int): Boolean {
            if (start >= end) return true
            if (byteAt(start) == '#'.code) return true
            for (index in start until end) {
                when (byteAt(index)) {
                    ' '.code, '\t'.code, '\r'.code -> Unit
                    else -> return false
                }
            }
            return true
        }
        var start = 0
        while (start < bytes.size) {
            val end = findLineEnd(start)
            if (!isHeaderOrBlank(start, end)) break
            start = nextLineStart(end)
        }
        val keys = mutableListOf<String>()
        while (start < bytes.size) {
            val end = findLineEnd(start)
            val tab = findTab(start, end)
            if (tab <= start) break
            val key = String(bytes, start, tab - start, Charsets.UTF_8)
            if (key.codePointCount(0, key.length) > maxCodePointLength) break
            keys += key
            start = nextLineStart(end)
        }
        return keys
    }

    private fun lookups(reader: SortedTsvDictionary): List<Any?> = listOf(
        reader.getCandidates("ㄅ"),
        reader.getCandidates("ㄅㄚ"),
        reader.getCandidates("ㄅㄚˋ"),
        reader.getCandidates("missing"),
        reader.getCandidates(""),
        reader.getPrefixCandidates("ㄅ", 5),
        reader.getPrefixCandidates("ㄅㄚ", 5),
        reader.getPrefixCandidates("ㄇ", 5),
        reader.getPrefixCandidates("", 5),
        reader.keys.toList(),
        reader.keys.size,
        reader.keySequence().toList()
    )

    private fun readerOf(vararg entries: Pair<String, String>): SortedTsvDictionary =
        SortedTsvDictionary(dictionaryText(entries.toList()).toByteArray(Charsets.UTF_8))

    private fun dictionaryText(
        entries: List<Pair<String, String>>,
        lineSeparator: String = "\n"
    ): String = buildString {
        append("# generated fixture")
        append(lineSeparator)
        append("# key<TAB>candidates")
        append(lineSeparator)
        for ((key, candidates) in sortedEntries(entries)) {
            append(key)
            append('\t')
            append(candidates)
            append(lineSeparator)
        }
    }

    private fun sortedEntries(entries: List<Pair<String, String>>): List<Pair<String, String>> =
        entries.sortedWith { left, right ->
            SortedTsvDictionary.compareKeys(left.first, right.first)
        }

    private fun compareCodePoints(left: String, right: String): Int {
        val leftPoints = left.codePoints().toArray()
        val rightPoints = right.codePoints().toArray()
        for (index in 0 until minOf(leftPoints.size, rightPoints.size)) {
            if (leftPoints[index] != rightPoints[index]) {
                return leftPoints[index].compareTo(rightPoints[index])
            }
        }
        return leftPoints.size.compareTo(rightPoints.size)
    }
}
