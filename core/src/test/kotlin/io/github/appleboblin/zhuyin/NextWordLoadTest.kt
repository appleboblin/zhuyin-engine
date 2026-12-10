/*
 * Tests the synchronous next-word load path in a fresh JVM, because
 * NextWordTable's table is process-wide and otherwise already loaded by the
 * other tests. A no-op load leaves the table empty, so these tests fail.
 */

package io.github.appleboblin.zhuyin

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NextWordLoadTest {

    @Test
    fun nextWordTableLoadNowLoadsTheTableSynchronously() {
        val output = runProbe("table")
        assertTrue(output, output.contains("嗎"))
    }

    @Test
    fun bundledLexiconLoadNextWordsNowLoadsTheTableSynchronously() {
        val dataDir = requireNotNull(System.getProperty("zhuyin.data.dir")) {
            "zhuyin.data.dir is set by core/build.gradle.kts"
        }
        val output = runProbe("bundled", dataDir)
        assertTrue(output, output.contains("嗎"))
    }

    @Test
    fun nextWordTableRetriesAfterAFailedLoad() {
        val output = runProbe("retry")
        assertTrue(output, output.contains("嗎"))
    }

    @Test
    fun nextWordTableDoesNotSwallowErrors() {
        val output = runProbe("error")
        assertTrue(output, output.contains("propagated"))
    }

    @Test
    fun nextWordTablePreloadRetriesAfterAFailedLoad() {
        val output = runProbe("preload-retry")
        assertTrue(output, output.contains("嗎"))
    }

    private fun runProbe(vararg args: String): String {
        val classpath = requireNotNull(System.getProperty("zhuyin.test.classpath")) {
            "zhuyin.test.classpath is set by core/build.gradle.kts"
        }
        val executable = if (System.getProperty("os.name").startsWith("Windows")) {
            "java.exe"
        } else {
            "java"
        }
        val java = Path.of(System.getProperty("java.home"), "bin", executable)
        val command = listOf(
            java.toString(),
            "-cp",
            classpath,
            NextWordLoadProbe::class.java.name
        ) + args
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("the next-word load probe timed out")
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, process.exitValue())
        return output
    }
}
