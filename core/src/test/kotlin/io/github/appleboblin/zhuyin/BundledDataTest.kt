package io.github.appleboblin.zhuyin

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Test

/** Loads the table that ships in `data/`, so a broken dictionary fails CI. */
class BundledDataTest {
    @Test
    fun bundledDictionaryAnswersCommonReadings() {
        val file = Path.of(
            requireNotNull(System.getProperty("zhuyin.data.dir")) {
                "zhuyin.data.dir is set by core/build.gradle.kts"
            },
            "zhuyin_cedict.tsv"
        )
        val reader = SortedTsvDictionary(readToBuffer(Files.newInputStream(file)))

        assertEquals("你", reader.getCandidates("ㄋㄧˇ")?.first())
        assertEquals("這是", reader.getCandidates("ㄓㄜˋㄕˋ")?.first())
    }
}
