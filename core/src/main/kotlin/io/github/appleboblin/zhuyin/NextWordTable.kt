/*
 * Based on NextWordTable.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package; the table is opened from an
 * InputStream supplier instead of an Android Context.
 */

package io.github.appleboblin.zhuyin

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bundled next-word table derived from McBopomofo phrase frequencies.
 * The table ships at `data/next_word.tsv`, generated upstream by
 * tools/build_next_word_table.py.
 */
internal object NextWordTable {
    private const val MAX_SUGGESTIONS = 8

    @Volatile private var table: Map<String, List<String>>? = null
    private val preloading = AtomicBoolean(false)

    /** Parses the table off the main thread so the first committed candidate does not stall the IME.
     * [openInput] runs on that thread, so it must open the stream itself.
     */
    fun preload(openInput: () -> InputStream) {
        if (table != null || !preloading.compareAndSet(false, true)) return
        Thread({
            try {
                load(openInput)
            } catch (error: Exception) {
                // Leave the table unloaded so the next lookup can retry. Errors
                // such as OutOfMemoryError are not caught.
            } finally {
                preloading.set(false)
            }
        }, "next-word-preload").apply { isDaemon = true }.start()
    }

    /** Continuations for the committed word, falling back to its last two and last character. */
    fun continuations(openInput: () -> InputStream, previous: String): List<String> {
        val loaded = table ?: return emptyList<String>().also { preload(openInput) }
        return lookup(loaded, previous)
    }

    /** Loads the table on the calling thread, for tests and the benchmark that need it now. */
    fun loadNow(openInput: () -> InputStream) {
        load(openInput)
    }

    internal fun lookup(table: Map<String, List<String>>, previous: String): List<String> {
        val results = LinkedHashSet<String>()
        for (size in minOf(previous.length, 3) downTo 1) {
            table[previous.takeLast(size)]?.let(results::addAll)
            if (results.size >= MAX_SUGGESTIONS) break
        }
        return results.take(MAX_SUGGESTIONS)
    }

    internal fun parse(lines: Sequence<String>): Map<String, List<String>> {
        val parsed = HashMap<String, List<String>>()
        for (line in lines) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val key = line.substringBefore('\t')
            val values = line.substringAfter('\t', "").split(' ').filter { it.isNotEmpty() }
            if (key.isNotEmpty() && values.isNotEmpty()) parsed[key] = values
        }
        return parsed
    }

    @Synchronized
    private fun load(openInput: () -> InputStream): Map<String, List<String>> {
        table?.let { return it }
        val loaded = openInput().bufferedReader(Charsets.UTF_8).use { parse(it.lineSequence()) }
        table = loaded
        return loaded
    }
}
