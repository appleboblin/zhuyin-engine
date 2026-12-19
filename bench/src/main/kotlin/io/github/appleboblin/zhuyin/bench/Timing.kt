/*
 * The lookup timing check for the dictionary line search, not ported code.
 *
 * This is not a benchmark with pass/fail thresholds: it prints timings so the
 * same command can be run before and after a lookup change on the same machine.
 */

package io.github.appleboblin.zhuyin.bench

import io.github.appleboblin.zhuyin.ZhuyinDictionary
import io.github.appleboblin.zhuyin.ZhuyinLexicon
import io.github.appleboblin.zhuyin.ZhuyinSession
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Locale

private const val PREFIX_LIMIT = 18
private const val TIMED_PREFIX_COUNT = 1024
private const val LONG_READING =
    "ㄨㄛˇㄇㄣˊㄒㄧㄢˋㄗㄞˋㄘㄜˋㄕˋㄓㄨˋㄧㄣㄕㄨㄖㄨˋㄙㄨˋㄉㄨˋ"
private const val WARMUP_READING = "ㄅㄚㄅㄚㄅㄚ"
private const val SYMBOLS = "ㄅㄆㄇㄈㄉㄊㄋㄌㄍㄎㄏㄐㄑㄒㄓㄔㄕㄖㄗㄘㄙㄧㄨㄩㄚㄛㄜㄝㄞㄟㄠㄡㄢㄣㄤㄥㄦ"
private const val TONES = "ˉ˙ˊˇˋ"

internal fun runTiming(dataDir: Path) {
    val dictionaryBytes = FileChannel.open(
        dataDir.resolve("zhuyin_cedict.tsv"),
        StandardOpenOption.READ
    ).use { channel ->
        channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
    }
    val loadStart = System.nanoTime()
    ZhuyinDictionary.initialize(dictionaryBytes)
    val loadNanos = System.nanoTime() - loadStart
    // The app can answer a prefix lookup on the main thread before the
    // background warmup starts; time that first lookup while walking the file.
    val firstPrefixStart = System.nanoTime()
    ZhuyinDictionary.getPrefixCandidates("ㄓㄨ", PREFIX_LIMIT)
    val firstPrefixNanos = System.nanoTime() - firstPrefixStart
    // Match the app's background warmup, but wait here so the timed lookups
    // measure the ready line index instead of the pre-index fallback.
    var lineIndexNanos = 0L
    val preloadStart = System.nanoTime()
    ZhuyinDictionary.preloadForTyping(PREFIX_LIMIT) { nanos -> lineIndexNanos = nanos }.get()
    val preloadNanos = System.nanoTime() - preloadStart

    val lexicon = object : ZhuyinLexicon {
        override fun candidates(reading: String): List<String>? =
            ZhuyinDictionary.getCandidates(reading)

        override fun prefixCandidates(prefix: String, limit: Int): List<String> =
            ZhuyinDictionary.getPrefixCandidates(prefix, limit)

        override fun isLegalBaseSyllable(syllable: String): Boolean =
            ZhuyinDictionary.isLegalBaseSyllable(syllable)

        override fun nextWords(previous: String): List<String> = emptyList()
    }

    // Match the app's typing warmup: syllable metadata and single-symbol
    // prefix caches, then warm the JIT on a reading whose prefixes differ.
    ZhuyinDictionary.isLegalBaseSyllable(SYMBOLS.substring(0, 1))
    for (symbol in SYMBOLS) {
        ZhuyinDictionary.getPrefixCandidates(symbol.toString(), PREFIX_LIMIT)
    }
    for (tone in TONES) {
        ZhuyinDictionary.getPrefixCandidates(tone.toString(), PREFIX_LIMIT)
    }
    repeat(3) { typeReading(lexicon, WARMUP_READING) }

    val typeStart = System.nanoTime()
    typeReading(lexicon, LONG_READING)
    val typeNanos = System.nanoTime() - typeStart

    val prefixes = sampledPrefixes(
        keys = ZhuyinDictionary.getAllKeys().orEmpty(),
        target = TIMED_PREFIX_COUNT
    )
    // Two untimed passes warm the JIT; each pass inserts more than the
    // dictionary's 256-entry prefix cache, so the timed pass is all misses.
    repeat(2) {
        for (prefix in prefixes) ZhuyinDictionary.getPrefixCandidates(prefix, PREFIX_LIMIT)
    }
    val prefixStart = System.nanoTime()
    for (prefix in prefixes) ZhuyinDictionary.getPrefixCandidates(prefix, PREFIX_LIMIT)
    val prefixNanos = System.nanoTime() - prefixStart

    println(String.format(Locale.ROOT, "load:             %.2f ms", loadNanos / 1_000_000.0))
    println(
        String.format(
            Locale.ROOT,
            "first prefix:     %.2f ms",
            firstPrefixNanos / 1_000_000.0
        )
    )
    println(String.format(Locale.ROOT, "preload:          %.2f ms", preloadNanos / 1_000_000.0))
    println(
        String.format(
            Locale.ROOT,
            "prepareLineIndex: %.2f ms",
            lineIndexNanos / 1_000_000.0
        )
    )
    println(
        String.format(
            Locale.ROOT,
            "long type:        %.2f ms (%d keys, %d unique symbols)",
            typeNanos / 1_000_000.0,
            LONG_READING.length,
            LONG_READING.toSet().size
        )
    )
    println(
        String.format(
            Locale.ROOT,
            "prefix lookups:   %.2f ms total, %.3f ms each (%d cold prefixes)",
            prefixNanos / 1_000_000.0,
            prefixNanos / 1_000_000.0 / prefixes.size,
            prefixes.size
        )
    )
}

private fun typeReading(lexicon: ZhuyinLexicon, reading: String) {
    val session = ZhuyinSession(lexicon, store = null)
    session.personalized = false
    session.learning = false
    for (symbol in reading) {
        checkNotNull(session.type(symbol.toString())) {
            "cannot type '$symbol' in $reading"
        }
    }
}

private fun sampledPrefixes(keys: Set<String>, target: Int): List<String> {
    val sampled = LinkedHashSet<String>()
    var index = 0
    var sampleIndex = 0
    for (key in keys) {
        if (index % 97 == 0) {
            val codePoints = key.codePointCount(0, key.length)
            val wanted = (sampleIndex % 4) + 1
            val prefix = prefixOfCodePoints(key, minOf(wanted, codePoints))
            if (prefix.isNotEmpty()) sampled.add(prefix)
            sampleIndex++
        }
        index++
    }
    val list = sampled.toList()
    if (list.size <= target) return list
    val step = list.size.toDouble() / target
    return (0 until target).map { list[(it * step).toInt()] }
}

private fun prefixOfCodePoints(value: String, codePointCount: Int): String {
    if (codePointCount <= 0) return ""
    var index = 0
    var count = 0
    while (index < value.length && count < codePointCount) {
        index += Character.charCount(value.codePointAt(index))
        count++
    }
    return value.substring(0, index)
}
