/*
 * End-to-end ZhuyinSession tests on the bundled dictionary.
 *
 * Every reading and result here is checked by Dynamic Zhuyin Keyboard's own
 * tests (ZhuyinCompositionTest) or by step 1's BundledDataTest. The data files
 * are read from zhuyin.data.dir, set by core/build.gradle.kts.
 */

package io.github.appleboblin.zhuyin

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Test

class ZhuyinSessionBundledTest {

    private fun session(): ZhuyinSession =
        ZhuyinSession(sharedLexicon, InMemoryUserDictionaryStore())

    private fun ZhuyinSession.typeReading(reading: String) {
        for (symbol in reading) {
            if (symbol == 'ˉ') space() else type(symbol.toString())
        }
    }

    @Test
    fun typesProvenReadingsFromTheBundledDictionary() {
        val readings = listOf(
            "ㄋㄧˇ" to "你",
            "ㄓㄜˋㄕˋ" to "這是",
            "ㄓㄨㄥˉㄏㄨㄚˊ" to "中華",
            "ㄅㄨˊㄕˋ" to "不是"
        )

        for ((reading, expected) in readings) {
            val session = session()
            session.typeReading(reading)

            assertEquals("typing $reading", expected, session.candidates.first().text)
            assertEquals(reading, session.composing)
            assertEquals(0, session.selectedIndex)
        }
    }

    @Test
    fun spaceTypesFirstToneWithTheBundledData() {
        val session = session()
        session.type("ㄓ")
        session.type("ㄨ")
        session.type("ㄥ")

        session.space()

        assertEquals("ㄓㄨㄥˉ", session.composing)
        assertEquals("中", session.candidates.first().text)
    }

    @Test
    fun confirmCommitsTheBundledPhrase() {
        val session = session()
        session.typeReading("ㄓㄜˋㄕˋ")

        assertEquals(SessionEdit("這是", ""), session.confirm())

        assertEquals("", session.composing)
    }

    @Test
    fun movingBackFixesTheLastToneWithTheBundledData() {
        val session = session()
        session.typeReading("ㄓㄜˋㄕˊ")
        assertEquals("這時", session.candidates.first().text)

        session.moveCaret(-1)
        assertEquals(
            SessionEdit("", "ㄓㄜˋㄕˋ", 5, 5),
            session.type("ˋ")
        )

        assertEquals("這是", session.candidates.first().text)
        assertEquals(SessionEdit("這是", "", 0, 0), session.confirm())
    }

    @Test
    fun pickingTheLeadingPhraseKeepsTheRestComposingWithTheBundledData() {
        val session = session()
        session.typeReading("ㄓㄨㄥˉㄏㄨㄚˊㄖㄣˊ")
        assertEquals(
            listOf("中華人", "中華", "中"),
            session.candidates.take(3).map { it.text }
        )

        // The full sentence is first; the leading phrase keeps 人 composing, as
        // Dynamic's fallsBackToLongestConvertiblePhrasePrefixAndLeavesSuffix.
        // The caret does not change which span a pick commits.
        session.setSelection(5, 5)
        assertEquals(SessionEdit("", "中華ㄖㄣˊ", 5, 5, 2), session.pick(1))

        assertEquals("中華ㄖㄣˊ", session.composing)
        assertEquals(2, session.convertedLength)
        assertEquals("人", session.candidates.first().text)
        assertEquals(SessionEdit("中華人", "", 0, 0), session.pick(0))
    }

    @Test
    fun leavingOutAMiddleToneStillFindsThePhrase() {
        val session = session()
        session.typeReading("ㄨㄛˇㄞㄋㄧˇ")

        assertEquals("我愛你", session.candidates.first().text)
    }

    @Test
    fun fullyTonedPhraseKeepsItsFirstCandidate() {
        val session = session()
        session.typeReading("ㄨㄛˇㄞˋㄋㄧˇ")

        assertEquals("我愛你", session.candidates.first().text)
    }

    @Test
    fun fullyTonelessPhraseKeepsItsFirstCandidate() {
        val session = session()
        session.typeReading("ㄨㄛㄞㄋㄧ")

        assertEquals("我愛你", session.candidates.first().text)
    }

    private companion object {
        val sharedLexicon: BundledLexicon by lazy {
            val directory = Path.of(
                requireNotNull(System.getProperty("zhuyin.data.dir")) {
                    "zhuyin.data.dir is set by core/build.gradle.kts"
                }
            )
            BundledLexicon(
                dictionary = readToBuffer(Files.newInputStream(directory.resolve("zhuyin_cedict.tsv"))),
                openNextWords = { Files.newInputStream(directory.resolve("next_word.tsv")) }
            ).apply { loadNextWordsNow() }
        }
    }
}
