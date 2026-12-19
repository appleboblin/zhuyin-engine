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
import java.nio.Buffer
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
    internal fun preloadForTyping(
        prefixLimit: Int,
        onLineIndexPrepared: ((Long) -> Unit)? = null
    ): Future<Unit> = synchronized(preloadLock) {
        typingPreload ?: FutureTask<Unit> {
            val lineIndexStart = System.nanoTime()
            dictionary?.prepareLineIndex()
            onLineIndexPrepared?.invoke(System.nanoTime() - lineIndexStart)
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
 * A line-start offset index is built on demand off the calling thread by
 * [prepareLineIndex]. Until it is ready, lookups fall back to the previous
 * byte-walking line search without waiting. Once ready, lookups binary-search
 * row indices rather than scanning bytes for line boundaries. Keys are compared
 * as UTF-8 bytes without decoding them; only matched rows are decoded into
 * candidate strings. Keys and values are not retained as a process-wide object
 * graph. Per-thread buffer views keep concurrent lookups safe.
 */
internal class SortedTsvDictionary(
    source: ByteBuffer,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE
) {

    constructor(bytes: ByteArray) : this(ByteBuffer.wrap(bytes))

    constructor(bytes: ByteArray, chunkSize: Int) : this(ByteBuffer.wrap(bytes), chunkSize)

    init {
        require(chunkSize > 0) { "chunkSize must be positive" }
    }

    private val bytes: ByteBuffer = source.slice().asReadOnlyBuffer()
    private val byteCount: Int = bytes.limit()
    private val dataStart: Int = findDataStart()
    @Volatile
    private var lineIndex: LineIndex? = null
    private val lineIndexLock = Any()
    private val walkingLengthRanges: List<WalkingLengthRange> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildWalkingLengthRanges()
    }
    private val lookupCacheLock = Any()
    private val lineScratch: ThreadLocal<LineScratch> =
        object : ThreadLocal<LineScratch>() {
            override fun initialValue(): LineScratch = LineScratch(bytes.duplicate())
        }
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

    internal val isLineIndexReady: Boolean
        get() = lineIndex != null

    internal fun lineStartsSnapshot(): IntArray? = lineIndex?.lineStarts?.copyOf()

    /**
     * Builds the line-start index on the calling thread. Call it from a
     * background thread: lookups use the byte-walking search until it is ready
     * and never wait for it.
     */
    internal fun prepareLineIndex() {
        if (lineIndex != null) return
        synchronized(lineIndexLock) {
            if (lineIndex == null) {
                lineIndex = buildLineIndex()
            }
        }
    }

    val keys: Set<String> = object : AbstractSet<String>() {
        override val size: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
            countEntries()
        }

        override fun contains(element: String): Boolean = findLine(element) != null

        override fun iterator(): Iterator<String> = keySequence().iterator()
    }

    fun getCandidates(key: String): List<String>? {
        if (key.isEmpty() || hasUnpairedSurrogate(key)) return null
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
     * the whole dictionary. Before the index is ready, the previous byte search
     * answers without waiting.
     */
    fun getPrefixCandidates(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0 || hasUnpairedSurrogate(prefix)) return emptyList()

        val cacheKey = PrefixCacheKey(prefix, limit)
        synchronized(lookupCacheLock) {
            prefixCandidateCache[cacheKey]?.let { return it }
        }

        val index = lineIndex
        val candidates = if (index != null) {
            prefixCandidatesIndexed(prefix, limit, index)
        } else {
            prefixCandidatesWalking(prefix, limit)
        }
        synchronized(lookupCacheLock) {
            prefixCandidateCache[cacheKey] = candidates
        }
        return candidates
    }

    fun keySequence(maxCodePointLength: Int = Int.MAX_VALUE): Sequence<String> = sequence {
        val view = bytes.duplicate()
        val buffer: Buffer = view
        val chunk = ByteArray(chunkSize)
        var keyBytes = ByteArray(64)
        var keyLength = 0
        var offset = dataStart
        var lineStart = dataStart
        var firstTab = -1
        var keyCodePointLength = 0
        var done = false
        while (offset < byteCount && !done) {
            val length = minOf(chunkSize, byteCount - offset)
            // Through Buffer, because ByteBuffer.position(int) only has the
            // covariant ByteBuffer return type on newer Android releases.
            buffer.position(offset)
            view.get(chunk, 0, length)
            var index = 0
            while (index < length) {
                val byte = chunk[index].toInt() and 0xFF
                val position = offset + index
                if (byte == LINE_FEED) {
                    if (firstTab <= lineStart) {
                        done = true
                        break
                    }
                    if (keyCodePointLength > maxCodePointLength) {
                        done = true
                        break
                    }
                    yield(String(keyBytes, 0, keyLength, Charsets.UTF_8))
                    lineStart = position + 1
                    firstTab = -1
                    keyCodePointLength = 0
                    keyLength = 0
                } else if (firstTab < 0) {
                    if (byte == TAB) {
                        firstTab = position
                    } else {
                        if (keyLength == keyBytes.size) {
                            keyBytes = keyBytes.copyOf(keyBytes.size * 2)
                        }
                        keyBytes[keyLength++] = byte.toByte()
                        if ((byte and 0xC0) != 0x80) {
                            keyCodePointLength++
                        }
                    }
                }
                index++
            }
            offset += length
        }
        if (!done && lineStart < byteCount && firstTab > lineStart &&
            keyCodePointLength <= maxCodePointLength
        ) {
            yield(String(keyBytes, 0, keyLength, Charsets.UTF_8))
        }
    }

    private fun findLine(target: String): LineBounds? {
        if (hasUnpairedSurrogate(target)) return null
        val index = lineIndex
        return if (index != null) findLineIndexed(target, index) else findLineWalking(target)
    }

    private fun findLineIndexed(target: String, index: LineIndex): LineBounds? {
        val targetLength = target.codePointCount(0, target.length)
        val range = index.lengthRanges.firstOrNull { it.codePointLength == targetLength }
            ?: return null
        // findLine rejects unpaired surrogates, so UTF-8 encoding is one-to-one
        // and preserves code-point order.
        val targetBytes = target.toByteArray(Charsets.UTF_8)
        var low = range.firstLine
        var high = range.endLineExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            val comparison = compareLineKey(index, middle, targetBytes)
            when {
                comparison < 0 -> low = middle + 1
                comparison > 0 -> high = middle
                else -> return LineBounds(index.lineStarts[middle], lineEnd(index, middle))
            }
        }
        return null
    }

    private fun findLineWalking(target: String): LineBounds? {
        var low = dataStart
        var high = byteCount
        while (low < high) {
            val middle = low + (high - low) / 2
            val lineStart = findLineStart(middle, low)
            val lineEnd = findLineEnd(lineStart)
            val tab = findTab(lineStart, lineEnd)
            if (tab <= lineStart) {
                high = lineStart
                continue
            }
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

    private fun buildLineIndex(): LineIndex {
        var starts = IntArray(1024)
        var count = 0
        var lastEnd = 0
        forEachDataLine { start, end, firstTab, _ ->
            if (firstTab <= start) return@forEachDataLine false
            if (count == starts.size) {
                starts = starts.copyOf(starts.size * 2)
            }
            starts[count++] = start
            lastEnd = end
            true
        }
        val lineStarts = if (count == starts.size) starts else starts.copyOf(count)
        return LineIndex(lineStarts, lastEnd, buildLengthRanges(lineStarts, lastEnd))
    }

    private inline fun forEachDataLine(
        visit: (start: Int, end: Int, firstTab: Int, keyCodePointLength: Int) -> Boolean
    ) {
        if (dataStart >= byteCount) return
        val view = bytes.duplicate()
        val buffer: Buffer = view
        val chunk = ByteArray(chunkSize)
        var offset = dataStart
        var lineStart = dataStart
        var firstTab = -1
        var keyCodePointLength = 0
        while (offset < byteCount) {
            val length = minOf(chunkSize, byteCount - offset)
            // Through Buffer, because ByteBuffer.position(int) only has the
            // covariant ByteBuffer return type on newer Android releases.
            buffer.position(offset)
            view.get(chunk, 0, length)
            var index = 0
            while (index < length) {
                val byte = chunk[index].toInt() and 0xFF
                val position = offset + index
                if (byte == LINE_FEED) {
                    if (!visit(lineStart, position, firstTab, keyCodePointLength)) return
                    lineStart = position + 1
                    firstTab = -1
                    keyCodePointLength = 0
                } else if (firstTab < 0) {
                    if (byte == TAB) {
                        firstTab = position
                    } else if ((byte and 0xC0) != 0x80) {
                        keyCodePointLength++
                    }
                }
                index++
            }
            offset += length
        }
        if (lineStart < byteCount) {
            visit(lineStart, byteCount, firstTab, keyCodePointLength)
        }
    }

    private fun buildLengthRanges(lineStarts: IntArray, lastLineEnd: Int): List<LengthRange> {
        val result = mutableListOf<LengthRange>()
        var first = 0
        while (first < lineStarts.size) {
            val length = lineKeyCodePointLength(lineStarts, lastLineEnd, first)
            check(length > 0) { "Malformed dictionary row" }
            var low = first + 1
            var high = lineStarts.size
            while (low < high) {
                val middle = low + (high - low) / 2
                val middleLength = lineKeyCodePointLength(lineStarts, lastLineEnd, middle)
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

    private fun buildWalkingLengthRanges(): List<WalkingLengthRange> {
        // Built lazily on the first pre-index prefix lookup, possibly on the
        // main thread during start-up, so binary-search the length boundaries
        // instead of scanning the whole file.
        val result = mutableListOf<WalkingLengthRange>()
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
                val middle = low + (high - low) / 2
                val lineStart = findLineStart(middle, low)
                val lineEnd = findLineEnd(lineStart)
                val lineTab = findTab(lineStart, lineEnd)
                if (lineTab <= lineStart) {
                    high = lineStart
                    continue
                }
                val middleKey = decode(lineStart, lineTab)
                if (middleKey.codePointCount(0, middleKey.length) <= length) {
                    low = nextLineStart(lineEnd)
                } else {
                    high = lineStart
                }
            }
            result.add(WalkingLengthRange(length, start, low))
            start = low
        }
        return result
    }

    private fun prefixCandidatesIndexed(
        prefix: String,
        limit: Int,
        index: LineIndex
    ): List<String> {
        val prefixLength = prefix.codePointCount(0, prefix.length)
        // getPrefixCandidates rejects unpaired surrogates, so UTF-8 encoding is
        // one-to-one and preserves code-point order.
        val prefixBytes = prefix.toByteArray(Charsets.UTF_8)
        val scorer = PrefixScorer(MAX_PREFIX_CANDIDATES_PER_ROW)
        var matchingRows = 0

        for (range in index.lengthRanges) {
            if (range.codePointLength < prefixLength) continue
            var lineIndex = findFirstPrefixLine(index, prefixBytes, range) ?: continue
            while (lineIndex < range.endLineExclusive && matchingRows < MAX_PREFIX_MATCHING_ROWS) {
                val start = index.lineStarts[lineIndex]
                val end = lineEnd(index, lineIndex)
                val tab = findTab(start, end)
                if (tab <= start) break
                if (!keyStartsWith(start, tab, prefixBytes)) break

                scorer.addRow(candidatesInLine(start, end), range.codePointLength)
                matchingRows++
                lineIndex++
            }
            if (matchingRows >= MAX_PREFIX_MATCHING_ROWS) break
        }
        return scorer.result(limit)
    }

    private fun prefixCandidatesWalking(prefix: String, limit: Int): List<String> {
        val prefixLength = prefix.codePointCount(0, prefix.length)
        val scorer = PrefixScorer(MAX_PREFIX_CANDIDATES_PER_ROW)
        var matchingRows = 0

        for (range in walkingLengthRanges) {
            if (range.codePointLength < prefixLength) continue
            var start = findFirstPrefixLineWalking(prefix, range) ?: continue
            while (start < range.endExclusive && matchingRows < MAX_PREFIX_MATCHING_ROWS) {
                val end = findLineEnd(start)
                val tab = findTab(start, end)
                if (tab <= start) break
                val key = decode(start, tab)
                if (!key.startsWith(prefix)) break

                scorer.addRow(candidatesInLine(start, end), range.codePointLength)
                matchingRows++
                start = nextLineStart(end)
            }
            if (matchingRows >= MAX_PREFIX_MATCHING_ROWS) break
        }
        return scorer.result(limit)
    }

    private fun findFirstPrefixLine(
        index: LineIndex,
        prefixBytes: ByteArray,
        range: LengthRange
    ): Int? {
        var low = range.firstLine
        var high = range.endLineExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            if (compareLineKey(index, middle, prefixBytes) < 0) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        return low.takeIf { it < range.endLineExclusive }
    }

    private fun findFirstPrefixLineWalking(prefix: String, range: WalkingLengthRange): Int? {
        var low = range.start
        var high = range.endExclusive
        while (low < high) {
            val middle = low + (high - low) / 2
            val lineStart = findLineStart(middle, low)
            val lineEnd = findLineEnd(lineStart)
            val tab = findTab(lineStart, lineEnd)
            if (tab <= lineStart) {
                high = lineStart
                continue
            }
            val key = decode(lineStart, tab)
            if (compareKeyToPrefix(key, prefix) < 0) {
                low = nextLineStart(lineEnd)
            } else {
                high = lineStart
            }
        }
        return low.takeIf { it < range.endExclusive }
    }

    /**
     * Compares the key of [lineIndex] with [key] as UTF-8 bytes. UTF-8 byte
     * order matches code-point order, and the length range is checked first, so
     * this gives the same ordering as [compareKeys] without decoding the row.
     * A row key that starts with [key] compares greater than [key] here.
     */
    private fun compareLineKey(index: LineIndex, lineIndex: Int, key: ByteArray): Int {
        val start = index.lineStarts[lineIndex]
        val end = lineEnd(index, lineIndex)
        val length = end - start
        if (length <= 0) return if (key.isEmpty()) 0 else -1
        val line = copyBytes(start, length)
        var keyIndex = 0
        var linePosition = 0
        while (linePosition < length) {
            val byte = line[linePosition].toInt() and 0xFF
            if (byte == TAB) {
                return if (keyIndex < key.size) -1 else 0
            }
            if (keyIndex >= key.size) return 1
            val keyByte = key[keyIndex].toInt() and 0xFF
            if (byte != keyByte) return byte.compareTo(keyByte)
            linePosition++
            keyIndex++
        }
        return if (keyIndex < key.size) -1 else 0
    }

    private fun keyStartsWith(start: Int, tab: Int, prefix: ByteArray): Boolean {
        val keyLength = tab - start
        if (keyLength < prefix.size) return false
        if (prefix.isEmpty()) return true
        val key = copyBytes(start, prefix.size)
        for (index in prefix.indices) {
            if (key[index] != prefix[index]) return false
        }
        return true
    }

    private fun copyBytes(start: Int, length: Int): ByteArray {
        val scratch = lineScratch.get()
        if (scratch.bytes.size < length) {
            scratch.bytes = ByteArray(maxOf(length, scratch.bytes.size * 2))
        }
        // Through Buffer, because ByteBuffer.position(int) only has the
        // covariant ByteBuffer return type on newer Android releases.
        scratch.buffer.position(start)
        scratch.view.get(scratch.bytes, 0, length)
        return scratch.bytes
    }

    private fun lineEnd(index: LineIndex, lineIndex: Int): Int =
        lineEnd(index.lineStarts, index.lastLineEnd, lineIndex)

    private fun lineEnd(lineStarts: IntArray, lastLineEnd: Int, lineIndex: Int): Int =
        if (lineIndex + 1 < lineStarts.size) lineStarts[lineIndex + 1] - 1 else lastLineEnd

    private fun lineKeyCodePointLength(
        lineStarts: IntArray,
        lastLineEnd: Int,
        lineIndex: Int
    ): Int {
        val start = lineStarts[lineIndex]
        val end = lineEnd(lineStarts, lastLineEnd, lineIndex)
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
        val length = end - start
        if (length <= 0) return -1
        val line = copyBytes(start, length)
        for (index in 0 until length) {
            if ((line[index].toInt() and 0xFF) == TAB) return start + index
        }
        return -1
    }

    private fun contentEnd(start: Int, end: Int): Int =
        if (end > start && byteAt(end - 1) == CARRIAGE_RETURN) end - 1 else end

    private fun decode(start: Int, end: Int): String {
        val length = end - start
        if (length <= 0) return ""
        val source = copyBytes(start, length)
        return String(source, 0, length, Charsets.UTF_8)
    }

    private fun countEntries(): Int {
        val index = lineIndex
        if (index != null) return index.lineStarts.size
        var count = 0
        var start = dataStart
        while (start < byteCount) {
            val end = findLineEnd(start)
            if (findTab(start, end) <= start) break
            count++
            start = nextLineStart(end)
        }
        return count
    }

    private fun byteAt(index: Int): Int = bytes.get(index).toInt() and 0xFF

    private class LineScratch(view: ByteBuffer) {
        val view: ByteBuffer = view
        val buffer: Buffer = view
        var bytes: ByteArray = ByteArray(64)
    }

    private data class LineBounds(val start: Int, val end: Int)

    private class LineIndex(
        val lineStarts: IntArray,
        val lastLineEnd: Int,
        val lengthRanges: List<LengthRange>
    )

    private data class LengthRange(
        val codePointLength: Int,
        val firstLine: Int,
        val endLineExclusive: Int
    )

    private data class WalkingLengthRange(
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

    private data class PrefixCacheKey(
        val prefix: String,
        val limit: Int
    )

    private class PrefixScorer(private val maxPerRow: Int) {
        private val scores = linkedMapOf<String, PrefixCandidateScore>()
        private var firstSeen = 0

        fun addRow(candidates: List<String>, readingLength: Int) {
            candidates.take(maxPerRow).forEachIndexed { rank, candidate ->
                val score = scores.getOrPut(candidate) {
                    PrefixCandidateScore(
                        shortestReadingLength = readingLength,
                        bestRank = rank,
                        firstSeen = firstSeen++
                    )
                }
                score.appearances++
                score.shortestReadingLength = minOf(score.shortestReadingLength, readingLength)
                score.bestRank = minOf(score.bestRank, rank)
            }
        }

        fun result(limit: Int): List<String> = scores.entries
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

    companion object {
        private const val COMMENT = '#'.code
        private const val SPACE = ' '.code
        private const val TAB = '\t'.code
        private const val CARRIAGE_RETURN = '\r'.code
        private const val LINE_FEED = '\n'.code
        private const val MAX_PREFIX_MATCHING_ROWS = 64
        private const val MAX_PREFIX_CANDIDATES_PER_ROW = 4
        private const val LOOKUP_CACHE_CAPACITY = 256
        private const val DEFAULT_CHUNK_SIZE = 64 * 1024

        private fun hasUnpairedSurrogate(value: String): Boolean {
            var index = 0
            while (index < value.length) {
                val char = value[index]
                if (char.isHighSurrogate()) {
                    if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) {
                        return true
                    }
                    index += 2
                } else if (char.isLowSurrogate()) {
                    return true
                } else {
                    index++
                }
            }
            return false
        }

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
