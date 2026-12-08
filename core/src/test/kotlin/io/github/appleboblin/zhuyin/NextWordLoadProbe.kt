/*
 * Runs in a fresh JVM from NextWordLoadTest: NextWordTable's table is
 * process-wide, so loading it here cannot affect the other tests. This is a
 * test helper, not part of the engine.
 */

package io.github.appleboblin.zhuyin

import java.io.ByteArrayInputStream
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
            else -> error("usage: NextWordLoadProbe table|bundled [data-dir]")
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
        val preloading = NextWordTable::class.java.getDeclaredField("preloading")
            .apply { isAccessible = true }
            .get(null) as AtomicBoolean
        check(preloading.compareAndSet(false, true)) { "next-word preload was already running" }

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
}
