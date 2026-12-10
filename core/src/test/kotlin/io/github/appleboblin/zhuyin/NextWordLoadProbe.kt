/*
 * Runs in a fresh JVM from NextWordLoadTest: NextWordTable's table is
 * process-wide, so loading it here cannot affect the other tests. This is a
 * test helper, not part of the engine.
 */

package io.github.appleboblin.zhuyin

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

object NextWordLoadProbe {
    private const val TABLE = "你好\t嗎\n"

    @JvmStatic
    fun main(args: Array<String>) {
        when (args.getOrNull(0)) {
            "table" -> loadTable()
            "bundled" -> loadBundled(Path.of(args[1]))
            "retry" -> loadTableAgainAfterFailure()
            "error" -> errorIsNotSwallowed()
            "preload-retry" -> preloadAgainAfterFailure()
            else -> error("usage: NextWordLoadProbe table|bundled|retry|error|preload-retry [data-dir]")
        }
    }

    private fun loadTable() {
        NextWordTable.loadNow { ByteArrayInputStream(TABLE.toByteArray()) }
        val words = NextWordTable.continuations(
            { ByteArrayInputStream(TABLE.toByteArray()) },
            "你好"
        )
        check(words == listOf("嗎")) { "NextWordTable.loadNow did not load the table: $words" }
        println(words.joinToString(","))
    }

    private fun loadBundled(dataDir: Path) {
        // Stop the constructor's background preload so this test checks
        // loadNextWordsNow rather than racing the warmup. The field is private,
        // hence reflection; nothing outside this probe changes.
        check(preloading().compareAndSet(false, true)) { "next-word preload was already running" }

        val lexicon = BundledLexicon(
            dictionary = readToBuffer(Files.newInputStream(dataDir.resolve("zhuyin_cedict.tsv"))),
            openNextWords = { ByteArrayInputStream(TABLE.toByteArray()) }
        )
        lexicon.loadNextWordsNow()
        val words = lexicon.nextWords("你好")
        check(words == listOf("嗎")) {
            "BundledLexicon.loadNextWordsNow did not load the table: $words"
        }
        println(words.joinToString(","))
    }

    private fun loadTableAgainAfterFailure() {
        val failed = try {
            NextWordTable.loadNow { throw IOException("probe load failure") }
            false
        } catch (expected: IOException) {
            true
        }
        check(failed) { "NextWordTable.loadNow swallowed a failed load" }

        NextWordTable.loadNow { ByteArrayInputStream(TABLE.toByteArray()) }
        val words = NextWordTable.continuations(
            { ByteArrayInputStream(TABLE.toByteArray()) },
            "你好"
        )
        check(words == listOf("嗎")) { "NextWordTable did not retry after a failed load: $words" }
        println(words.joinToString(","))
    }

    private class ProbeError : Error()

    private fun errorIsNotSwallowed() {
        val propagated = try {
            NextWordTable.loadNow { throw ProbeError() }
            false
        } catch (expected: ProbeError) {
            true
        }
        check(propagated) { "NextWordTable.loadNow swallowed an Error" }
        println("propagated")
    }

    private fun preloadAgainAfterFailure() {
        NextWordTable.preload { throw IOException("probe preload failure") }
        check(waitUntil(2_000) { !preloading().get() }) {
            "the failed preload never gave up its in-progress flag"
        }

        NextWordTable.preload { ByteArrayInputStream(TABLE.toByteArray()) }
        check(waitUntil(5_000) { !preloading().get() }) { "the retried preload did not finish" }
        val words = NextWordTable.continuations(
            { ByteArrayInputStream(TABLE.toByteArray()) },
            "你好"
        )
        check(words == listOf("嗎")) { "NextWordTable did not retry the preload: $words" }
        println(words.joinToString(","))
    }

    private fun preloading(): AtomicBoolean =
        NextWordTable::class.java.getDeclaredField("preloading")
            .apply { isAccessible = true }
            .get(null) as AtomicBoolean

    private fun waitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }
}
