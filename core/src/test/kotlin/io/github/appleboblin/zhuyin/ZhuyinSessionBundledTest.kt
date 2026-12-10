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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun longerReadingAddsMoreWordsAfterTodaysCandidates() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        val candidates = session.candidates
        val texts = candidates.map { it.text }
        assertEquals(
            listOf("我們", "我", "婐", "我們的", "我們倆", "我們這一班"),
            texts.take(6)
        )
        assertTrue("expected more than 6 candidates, got $texts", texts.size > 6)
        assertEquals(
            listOf(0, 0, 0, 0, 0, 0),
            candidates.take(6).map { it.start }
        )
        assertEquals(
            listOf(6, 3, 3, 6, 6, 6),
            candidates.take(6).map { it.end }
        )
        assertEquals(texts.size, texts.distinct().size)

        val firstSyllableWords = candidates.filter {
            it.reading == "ㄨㄛˇ" && !it.nearMatch &&
                it.text.codePointCount(0, it.text.length) > 1
        }
        assertTrue("expected first-syllable words, got $texts", firstSyllableWords.isNotEmpty())
        assertTrue(firstSyllableWords.all { it.text.startsWith("我") })
        assertTrue(firstSyllableWords.all { it.start == 0 && it.end == 3 })
        val firstWordIndex = candidates.indexOf(firstSyllableWords.first())
        assertTrue(firstWordIndex > texts.indexOf("我"))
        assertTrue(firstWordIndex > texts.indexOf("婐"))
    }

    @Test
    fun incompleteLongerReadingKeepsItsCandidatesWithoutRepeats() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇ")

        val candidates = session.candidates
        val texts = candidates.map { it.text }
        assertEquals(
            listOf(
                "我媽", "我", "婐", "我們", "我嗎", "我沒",
                "我媽媽", "我們的", "我沒有", "我們倆", "我們這一班"
            ),
            texts.take(11)
        )
        assertTrue("expected more than 11 candidates, got $texts", texts.size > 11)
        assertEquals(texts.size, texts.distinct().size)
        assertTrue(
            "expected first-syllable words, got $texts",
            candidates.any {
                it.reading == "ㄨㄛˇ" && it.text.codePointCount(0, it.text.length) > 1
            }
        )
    }

    @Test
    fun pickingAFirstSyllableCharacterFromTheLongerListKeepsTheRest() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            SessionEdit("", "婐ㄇㄣˊ", 4, 4, 1),
            session.pick(session.candidates.indexOfFirst { it.text == "婐" })
        )
        assertEquals("婐ㄇㄣˊ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals("門", session.candidates.first().text)
        assertEquals("婐門", session.pick(0).commit)
    }

    @Test
    fun pickingTheFirstSyllableCharacterAloneLeavesTheRestComposing() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            SessionEdit("", "婐ㄇㄣˊ", 4, 4, 1),
            session.pick(session.candidates.indexOfFirst { it.text == "婐" })
        )
        assertEquals("婐ㄇㄣˊ", session.composing)
        assertEquals("ㄇㄣˊ", session.composing.drop(session.convertedLength))
    }

    @Test
    fun longerReadingEndsWithNearMatchesAfterEveryAddedGroup() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        val candidates = session.candidates
        val texts = candidates.map { it.text }
        assertEquals(texts.size, texts.distinct().size)
        assertTrue("expected near matches after the groups, got $texts", texts.size > 73)

        val firstNear = candidates.indexOfFirst { it.text == "於" }
        assertTrue("expected 於 among the near matches, got $texts", firstNear >= 0)
        assertTrue(
            "near matches must follow the last first-syllable word",
            firstNear > texts.indexOf("我不餓")
        )

        val near = candidates.drop(firstNear)
        val nearTexts = near.map { it.text }
        val prefixWords = sharedLexicon.prefixCandidates("ㄨ", 200).toSet()
        assertTrue(candidates.take(firstNear).none { it.nearMatch })
        assertTrue(near.all {
            it.nearMatch && it.reading == "ㄨㄛˇ" && it.start == 0 && it.end == 3
        })
        assertTrue(near.all { it.text in prefixWords })
        for (nearText in nearTexts) {
            assertEquals(nearText, texts.indexOf(nearText), texts.lastIndexOf(nearText))
        }
        assertTrue("expected near-match words, got $nearTexts", near.any {
            it.text.codePointCount(0, it.text.length) > 1
        })
        assertTrue(
            listOf("無", "為", "外", "無知").all { it in nearTexts }
        )
    }

    @Test
    fun pickingANearMatchLeavesTheRestComposingAndIsNotLearned() {
        val store = InMemoryUserDictionaryStore()
        val session = ZhuyinSession(sharedLexicon, store).apply {
            personalized = true
            learning = true
        }
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        val index = session.candidates.indexOfFirst { it.text == "無" }
        assertTrue("expected 無 among the candidates", index >= 0)
        assertEquals(0, session.candidates[index].start)
        assertEquals(3, session.candidates[index].end)

        assertEquals(SessionEdit("", "無ㄇㄣˊ", 4, 4, 1), session.pick(index))
        assertEquals("ㄇㄣˊ", session.composing.drop(session.convertedLength))
        assertEquals(SessionEdit("無門", "", 0, 0), session.pick(0))

        assertEquals(
            listOf("ㄇㄣˊ" to "門"),
            store.getLearning().map { it.reading to it.word }
        )
    }

    @Test
    fun pickingTheFirstSyllableCharacterLeavesTheRestWhenNearMatchesAreOffered() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertTrue("expected near matches in the list", session.candidates.any { it.text == "無" })
        assertEquals(
            SessionEdit("", "婐ㄇㄣˊ", 4, 4, 1),
            session.pick(session.candidates.indexOfFirst { it.text == "婐" })
        )
        assertEquals("ㄇㄣˊ", session.composing.drop(session.convertedLength))
    }

    @Test
    fun pickingAMoreWordsCandidateFromTheBundledListCommitsTheWholeReading() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            "我們的",
            session.pick(session.candidates.indexOfFirst { it.text == "我們的" }).commit
        )
        assertEquals("", session.composing)
    }

    @Test
    fun bundledAlternativesForTheSyllableAsTyped() {
        val session = session()
        session.typeReading("ㄨㄛˇㄏㄣˇㄏㄠˇ")

        val first = requireNotNull(session.alternativeReadings())
        assertEquals("ㄨㄛˇ", first.reading)
        assertEquals("ㄨㄛˇ", first.readings.first())
        assertTrue("expected ㄨ among ${first.readings}", "ㄨ" in first.readings)

        val second = requireNotNull(session.alternativeReadings(1))
        assertEquals("ㄏㄣˇ", second.reading)
        assertEquals("ㄏㄣˇ", second.readings.first())
        assertTrue("expected ㄏㄟˇ among ${second.readings}", "ㄏㄟˇ" in second.readings)
        assertTrue("expected ㄏㄤˇ among ${second.readings}", "ㄏㄤˇ" in second.readings)
        assertEquals(second.readings.size, second.readings.distinct().size)
        assertTrue("too many alternatives: ${second.readings}", second.readings.size <= 5)
    }

    @Test
    fun pickingTheDroppedSymbolsCandidatesConvertsOnlyThatSyllableAndIsNotLearned() {
        val store = InMemoryUserDictionaryStore()
        val session = ZhuyinSession(sharedLexicon, store).apply {
            personalized = true
            learning = true
        }
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        val alternatives = requireNotNull(session.alternativeReadings(0))
        assertTrue("expected ㄨ among ${alternatives.readings}", "ㄨ" in alternatives.readings)
        assertTrue(session.chooseAlternative(0, "ㄨ"))
        assertEquals("ㄨ", session.chosenAlternative)

        val candidates = session.candidates
        assertTrue(candidates.isNotEmpty())
        assertTrue(candidates.all { it.start == 0 && it.end == 3 && it.alternative })
        assertTrue("expected 無 among ${candidates.map { it.text }}",
            candidates.any { it.text == "無" })

        val wu = candidates.indexOfFirst { it.text == "無" }
        assertEquals(SessionEdit("", "無ㄇㄣˊ", 4, 4, 1), session.pick(wu))
        assertEquals("無ㄇㄣˊ", session.composing)
        assertEquals(1, session.convertedLength)
        assertNull(session.chosenAlternative)

        assertEquals(SessionEdit("無門", "", 0, 0), session.pick(0))
        assertEquals(
            listOf("ㄇㄣˊ" to "門"),
            store.getLearning().map { it.reading to it.word }
        )
    }

    @Test
    fun singleCharactersOnlyLimitsTheBundledCandidates() {
        val session = session()
        session.typeReading("ㄨㄛˇㄇㄣˊ")
        assertTrue(
            "expected a multi-character candidate, got ${session.candidates.map { it.text }}",
            session.candidates.any { it.text.codePointCount(0, it.text.length) > 1 }
        )

        session.singleCharactersOnly = true

        val single = session.candidates
        assertTrue("expected single-character candidates", single.isNotEmpty())
        assertTrue(single.all { it.text.codePointCount(0, it.text.length) == 1 })
        assertEquals(SessionEdit("", "我ㄇㄣˊ", 4, 4, 1), session.pick(0))
        assertEquals(SessionEdit("我門", "", 0, 0), session.pick(0))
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
