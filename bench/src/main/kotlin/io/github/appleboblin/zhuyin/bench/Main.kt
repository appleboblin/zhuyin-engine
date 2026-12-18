/*
 * The Zhuyin benchmark: a Kotlin/JVM application, not ported code.
 *
 * Reads a TSV of `zhuyin<TAB>expected` lines, types each reading through a
 * fresh ZhuyinSession on the bundled dictionary, and reports how often the
 * expected text is the first candidate or in the first three or nine.
 */

package io.github.appleboblin.zhuyin.bench

import io.github.appleboblin.zhuyin.BundledLexicon
import io.github.appleboblin.zhuyin.InMemoryUserDictionaryStore
import io.github.appleboblin.zhuyin.ZhuyinSession
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.system.exitProcess

private const val FIRST_TONE = 'ˉ'

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--timing") {
        runTiming(args.getOrNull(1)?.let(Path::of) ?: defaultDataDir())
        return
    }
    val phrasesFile = args.getOrNull(0)?.let(Path::of)
    if (phrasesFile == null) {
        System.err.println("usage: bench <phrases.tsv> [data-dir]")
        System.err.println("       bench --timing [data-dir]")
        exitProcess(2)
    }
    val dataDir = args.getOrNull(1)?.let(Path::of) ?: defaultDataDir()

    val phrases = readPhrases(phrasesFile)
    val lexicon = BundledLexicon(
        dictionary = ByteBuffer.wrap(Files.readAllBytes(dataDir.resolve("zhuyin_cedict.tsv")))
            .asReadOnlyBuffer(),
        openNextWords = { Files.newInputStream(dataDir.resolve("next_word.tsv")) }
    )
    // The benchmark measures typing; load next words up front so no fresh
    // session waits on the background warmup.
    lexicon.loadNextWordsNow()

    var first = 0
    var firstThree = 0
    var firstNine = 0
    val misses = mutableListOf<Miss>()

    for (phrase in phrases) {
        val session = ZhuyinSession(lexicon, InMemoryUserDictionaryStore())
        session.personalized = false
        session.learning = false
        for (symbol in phrase.reading) {
            val edit = if (symbol == FIRST_TONE) session.space() else session.type(symbol.toString())
            checkNotNull(edit) {
                "${phrase.fileLine}: cannot type '${phrase.reading}', stopped at '$symbol'"
            }
        }
        val top = session.candidates.take(9).map { it.text }
        if (top.getOrNull(0) == phrase.expected) {
            first++
        } else {
            misses += Miss(phrase, top.take(3))
        }
        if (phrase.expected in top.take(3)) firstThree++
        if (phrase.expected in top.take(9)) firstNine++
    }

    println("phrases: ${phrases.size}")
    println("top 1:   ${count(first, phrases.size)}")
    println("top 3:   ${count(firstThree, phrases.size)}")
    println("top 9:   ${count(firstNine, phrases.size)}")
    if (misses.isEmpty()) {
        println("misses:  none")
    } else {
        println("misses:  ${misses.size}")
        for (miss in misses) {
            val top = miss.firstThree.joinToString(", ").ifEmpty { "(no candidates)" }
            println("  ${miss.phrase.reading} -> ${miss.phrase.expected}; top: $top")
        }
    }
}

private fun defaultDataDir(): Path =
    System.getProperty("zhuyin.data.dir")?.let(Path::of) ?: Path.of("data")

private fun readPhrases(file: Path): List<Phrase> =
    Files.readAllLines(file, Charsets.UTF_8).mapIndexedNotNull { index, raw ->
        val line = raw.removePrefix("\uFEFF").trimEnd()
        if (line.isBlank() || line.trimStart().startsWith("#")) return@mapIndexedNotNull null
        val parts = line.split('\t')
        require(parts.size >= 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            "${file}:${index + 1}: expected zhuyin<TAB>text"
        }
        val reading = parts[0].filterNot(Char::isWhitespace)
        Phrase(reading, parts[1].trim(), index + 1)
    }

private fun count(value: Int, total: Int): String =
    if (total == 0) "$value/$total" else
        String.format(Locale.ROOT, "%d/%d (%.1f%%)", value, total, 100.0 * value / total)

private data class Phrase(
    val reading: String,
    val expected: String,
    val fileLine: Int
)

private data class Miss(
    val phrase: Phrase,
    val firstThree: List<String>
)
