/*
 * Tests for ZhuyinSession's ported rules, on a made-up ZhuyinLexicon so each
 * rule can be seen on its own.
 */

package io.github.appleboblin.zhuyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZhuyinSessionTest {

    private class FakeLexicon(
        private val readings: MutableMap<String, List<String>> = mutableMapOf(),
        private val prefixes: MutableMap<String, List<String>> = mutableMapOf(),
        private val legalBases: Set<String> = emptySet(),
        next: Map<String, List<String>> = emptyMap()
    ) : ZhuyinLexicon {
        var lastPrefix = ""
            private set
        var lastPrefixLimit = 0
            private set
        val lookups = mutableListOf<String>()
        val prefixLookups = mutableListOf<String>()
        private val nextByPrevious = next.toMutableMap()

        fun setCandidates(reading: String, values: List<String>) {
            readings[reading] = values
        }

        fun setNext(previous: String, values: List<String>) {
            nextByPrevious[previous] = values
        }

        override fun candidates(reading: String): List<String>? {
            lookups += reading
            return readings[reading]
        }

        override fun prefixCandidates(prefix: String, limit: Int): List<String> {
            lastPrefix = prefix
            lastPrefixLimit = limit
            prefixLookups += prefix
            return prefixes[prefix].orEmpty().take(limit)
        }

        override fun isLegalBaseSyllable(syllable: String): Boolean = syllable in legalBases

        override fun nextWords(previous: String): List<String> = nextByPrevious[previous].orEmpty()
    }

    private class LearningReadCountingStore(
        private val delegate: InMemoryUserDictionaryStore = InMemoryUserDictionaryStore()
    ) : UserDictionaryStore by delegate {
        var getLearningCalls = 0
            private set

        override fun getLearning(): List<CandidateLearningEntry> {
            getLearningCalls++
            return delegate.getLearning()
        }
    }

    private class ThrowingStore(
        private val delegate: InMemoryUserDictionaryStore = InMemoryUserDictionaryStore()
    ) : UserDictionaryStore by delegate {
        override fun getCandidates(zhuyin: String): List<String> = fail()

        override fun getCandidates(keys: List<String>): List<String> = fail()

        override fun getLearningCounts(readings: List<String>): Map<String, Int> = fail()

        override fun getLearnedCandidates(readings: List<String>): List<String> = fail()

        override fun recordSelection(reading: String, word: String, increment: Int) = fail()

        private fun fail(): Nothing = throw IllegalStateException("store unavailable")
    }

    private fun session(
        lexicon: ZhuyinLexicon,
        store: UserDictionaryStore? = null,
        personalized: Boolean = false,
        learning: Boolean = false,
        onError: (Throwable) -> Unit = {}
    ): ZhuyinSession = ZhuyinSession(lexicon, store, onError).apply {
        this.personalized = personalized
        this.learning = learning
    }

    private fun ZhuyinSession.typeReading(reading: String) {
        for (symbol in reading) {
            val edit = if (symbol == 'ˉ') space() else type(symbol.toString())
            assertTrue("could not type '$symbol' in '$reading'", edit != null)
        }
    }

    private fun ZhuyinSession.pickText(text: String): SessionEdit {
        val index = candidates.indexOfFirst { it.text == text }
        assertTrue("no candidate '$text' in ${candidates.map { it.text }}", index >= 0)
        return pick(index)
    }

    @Test
    fun typesSymbolsAndShowsCandidatesForTheReading() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你", "妳")))
        val session = session(lexicon)

        assertEquals(SessionEdit("", "ㄋ"), session.type("ㄋ"))
        assertEquals(SessionEdit("", "ㄋㄧ"), session.type("ㄧ"))
        assertEquals(SessionEdit("", "ㄋㄧˇ"), session.type("ˇ"))

        assertEquals("ㄋㄧˇ", session.composing)
        assertEquals(
            listOf(
                Candidate("你", "ㄋㄧˇ", 0, 3, provisional = false),
                Candidate("妳", "ㄋㄧˇ", 0, 3, provisional = false)
            ),
            session.candidates
        )
        assertEquals(0, session.selectedIndex)
    }

    @Test
    fun toneReplacesTheToneAlreadyThere() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅˇ" to listOf("甲"),
                "ㄅˊ" to listOf("乙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅˇ")

        assertEquals(SessionEdit("", "ㄅˊ"), session.type("ˊ"))

        assertEquals("ㄅˊ", session.composing)
        assertEquals(listOf("乙"), session.candidates.map { it.text })
    }

    @Test
    fun toneAppliesToTheLastSyllableOfALongerReading() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄓㄜˋㄕˋ" to listOf("這是")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄓㄜˋ")
        assertEquals(SessionEdit("", "ㄓㄜˋㄕ"), session.type("ㄕ"))
        assertEquals(SessionEdit("", "ㄓㄜˋㄕˋ"), session.type("ˋ"))

        assertEquals(listOf("這是"), session.candidates.map { it.text })
    }

    @Test
    fun toneWithNothingComposingIsIgnored() {
        val session = session(FakeLexicon())

        assertNull(session.type("ˊ"))
        assertEquals("", session.composing)
    }

    @Test
    fun spaceTypesFirstToneWhenTheLastSyllableHasNone() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅ" to listOf("甲"),
                "ㄅˉ" to listOf("甲")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄅ")
        assertEquals(SessionEdit("", "ㄅˉ"), session.space())

        assertEquals("ㄅˉ", session.composing)
        assertEquals(listOf("甲"), session.candidates.map { it.text })
    }

    @Test
    fun spaceCyclesCandidatesOnceTheSyllableHasATone() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˇ" to listOf("甲", "乙", "丙")))
        val session = session(lexicon)
        session.typeReading("ㄅˇ")
        assertEquals(0, session.selectedIndex)

        session.space()
        assertEquals(1, session.selectedIndex)
        assertEquals("ㄅˇ", session.composing)
        session.space()
        assertEquals(2, session.selectedIndex)
        session.space()
        assertEquals(0, session.selectedIndex)
    }

    @Test
    fun spaceWithNothingComposingReturnsNullAndClearsNextWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄋㄧˇ" to listOf("你")),
            next = mapOf("你" to listOf("好"))
        )
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertTrue(session.nextWords.isNotEmpty())

        assertNull(session.space())

        assertEquals("", session.composing)
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun spaceWithOnlyConvertedTextLeftCommitsItAndRecordsThePick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        session.typeReading("ㄏ")
        repeat(3) { session.backspace() }
        assertEquals("這", session.composing)

        assertEquals(SessionEdit("這", "", 0, 0), session.space())

        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertTrue(session.candidates.isEmpty())
        val learned = store.getLearning().single()
        assertEquals("ㄓㄜˋ", learned.reading)
        assertEquals("這", learned.word)
    }

    @Test
    fun confirmWithNothingComposingClearsNextWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄋㄧˇ" to listOf("你")),
            next = mapOf("你" to listOf("好"))
        )
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertTrue(session.nextWords.isNotEmpty())

        assertNull(session.confirm())

        assertEquals("", session.composing)
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun backspaceDeletesOneCharacterAndRefreshesFirstToneState() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅ" to listOf("甲"),
                "ㄅˉ" to listOf("甲")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅ")
        session.space()
        assertEquals("ㄅˉ", session.composing)

        assertEquals(SessionEdit("", "ㄅ"), session.backspace())
        assertEquals("ㄅ", session.composing)

        // The syllable has no tone again, so space types first tone once more.
        assertEquals(SessionEdit("", "ㄅˉ"), session.space())
        assertEquals(SessionEdit("", "ㄅ"), session.backspace())
        assertEquals(SessionEdit("", ""), session.backspace())
        assertNull(session.backspace())
        assertEquals("", session.composing)
        assertTrue(session.candidates.isEmpty())
        assertEquals(-1, session.selectedIndex)
    }

    @Test
    fun backspaceWithNothingComposingReturnsNull() {
        val session = session(FakeLexicon())

        assertNull(session.backspace())
    }

    @Test
    fun partialPickKeepsTheConvertedTextUntilTheRemainingReadingIsPicked() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄐㄧ" to listOf("機")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄋㄧˇㄐㄧ")
        assertEquals(listOf("你"), session.candidates.map { it.text })

        assertEquals(SessionEdit("", "你ㄐㄧ", 3, 3, 1), session.pick(0))

        assertEquals("你ㄐㄧ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals(listOf("機"), session.candidates.map { it.text })
        assertEquals(SessionEdit("你機", ""), session.pick(0))
        assertEquals("", session.composing)
    }

    @Test
    fun partialPickThenTheLastPickCommitsEverythingOnce() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")

        val first = session.pickText("這")
        assertEquals("", first.commit)
        assertEquals("這ㄕˋ", first.composing)
        assertEquals(1, first.convertedLength)
        assertEquals("這ㄕˋ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals(listOf("是"), session.candidates.map { it.text })
        assertEquals(1, session.candidates.single().start)
        assertEquals(3, session.candidates.single().end)

        assertEquals(SessionEdit("這是", "", 0, 0), session.pickText("是"))
        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertEquals(-1, session.selectedIndex)
    }

    @Test
    fun backspaceUndoesPartialPicksNewestFirstThenDeletesSymbols() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是"),
                "ㄇㄚˋ" to listOf("嗎")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋㄇㄚˋ")

        assertEquals("", session.pickText("這").commit)
        assertEquals("", session.pickText("是").commit)
        assertEquals("這是ㄇㄚˋ", session.composing)
        assertEquals(2, session.convertedLength)

        val undoShi = session.backspace()
        assertEquals("", undoShi?.commit)
        assertEquals("這ㄕˋㄇㄚˋ", undoShi?.composing)
        assertEquals(1, undoShi?.convertedLength)
        assertEquals("這ㄕˋㄇㄚˋ", session.composing)

        val undoZhe = session.backspace()
        assertEquals("", undoZhe?.commit)
        assertEquals("ㄓㄜˋㄕˋㄇㄚˋ", undoZhe?.composing)
        assertEquals(0, undoZhe?.convertedLength)
        assertEquals("ㄓㄜˋㄕˋㄇㄚˋ", session.composing)

        assertEquals(SessionEdit("", "ㄓㄜˋㄕˋㄇㄚ", 7, 7), session.backspace())
        assertEquals("ㄓㄜˋㄕˋㄇㄚ", session.composing)
        assertEquals(SessionEdit("", "ㄓㄜˋㄕˋㄇ", 6, 6), session.backspace())
        assertEquals("ㄓㄜˋㄕˋㄇ", session.composing)
    }

    @Test
    fun backspaceAtTheReadingStartUndoesTheNewestPick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是"),
                "ㄇㄚˋ" to listOf("嗎")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋㄇㄚˋ")
        assertEquals("", session.pickText("這").commit)
        assertEquals("", session.pickText("是").commit)
        assertEquals("這是ㄇㄚˋ", session.composing)

        assertNull(session.setSelection(2, 2))
        val undo = session.backspace()
        assertEquals("", undo?.commit)
        assertEquals("這ㄕˋㄇㄚˋ", undo?.composing)
        assertEquals(1, undo?.convertedLength)
        assertEquals("這ㄕˋㄇㄚˋ", session.composing)

        assertNull(session.setSelection(1, 1))
        val olderUndo = session.backspace()
        assertEquals("", olderUndo?.commit)
        assertEquals("ㄓㄜˋㄕˋㄇㄚˋ", olderUndo?.composing)
        assertEquals(0, olderUndo?.convertedLength)
        assertEquals("ㄓㄜˋㄕˋㄇㄚˋ", session.composing)
    }

    @Test
    fun backspaceAtTheStartOfAnEmptyReadingAfterTypingUndoesThePick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        session.typeReading("ㄏ")
        assertEquals("這ㄕˋㄏ", session.composing)

        repeat(3) { session.backspace() }
        assertEquals("這", session.composing)
        assertEquals(1, session.convertedLength)
        assertTrue(session.candidates.isEmpty())

        val undo = session.backspace()
        assertEquals("", undo?.commit)
        assertEquals("ㄓㄜˋ", undo?.composing)
        assertEquals(0, undo?.convertedLength)
        assertEquals("ㄓㄜˋ", session.composing)
        assertEquals(0, session.convertedLength)
        assertEquals(3, session.selectionStart)

        // The next Backspace deletes a reading symbol, not another pick.
        assertEquals(SessionEdit("", "ㄓㄜ", 2, 2), session.backspace())
    }

    @Test
    fun confirmWithOnlyConvertedTextLeftCommitsItAndRecordsThePick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        session.typeReading("ㄏ")
        repeat(3) { session.backspace() }
        assertEquals("這", session.composing)

        assertEquals(SessionEdit("這", "", 0, 0), session.confirm())

        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertTrue(session.candidates.isEmpty())
        assertEquals(-1, session.selectedIndex)
        val learned = store.getLearning().single()
        assertEquals("ㄓㄜˋ", learned.reading)
        assertEquals("這", learned.word)
    }

    @Test
    fun finishWithOnlyConvertedTextLeftCommitsItAndRecordsThePick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        session.typeReading("ㄏ")
        repeat(3) { session.backspace() }
        assertEquals("這", session.composing)

        assertEquals(SessionEdit("這", "", 0, 0), session.finish())

        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertTrue(session.candidates.isEmpty())
        val learned = store.getLearning().single()
        assertEquals("ㄓㄜˋ", learned.reading)
        assertEquals("這", learned.word)
    }

    @Test
    fun finishWithoutLearningStillRecordsEarlierPicksWhenOnlyConvertedTextIsLeft() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        session.typeReading("ㄏ")
        repeat(3) { session.backspace() }
        assertEquals("這", session.composing)

        assertEquals(SessionEdit("這", "", 0, 0), session.finish(learn = false))

        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertTrue(session.candidates.isEmpty())
        // The explicit pick keeps its own learning flag; focus loss still records it.
        val learned = store.getLearning().single()
        assertEquals("ㄓㄜˋ", learned.reading)
        assertEquals("這", learned.word)
    }

    @Test
    fun confirmCommitsPendingConvertedTextWithTheRest() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)

        assertEquals(SessionEdit("這是", "", 0, 0), session.confirm())
        assertEquals("", session.composing)
    }

    @Test
    fun finishCommitsPendingConvertedTextWithTheRest() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)

        assertEquals(SessionEdit("這是", "", 0, 0), session.finish())
        assertEquals("", session.composing)
    }

    @Test
    fun commitRawCommitsPendingConvertedTextAndTheRawRest() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)

        assertEquals(SessionEdit("這ㄕˋ", "", 0, 0), session.commitRaw())
        assertEquals("", session.composing)
    }

    @Test
    fun partialPicksLearnOnlyWhenTheLastPickCommits() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是"),
                "ㄇㄚˋ" to listOf("嗎")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋㄇㄚˋ")

        assertEquals("", session.pickText("這").commit)
        assertEquals(0, store.learningEntryCount())
        assertEquals("", session.pickText("是").commit)
        assertEquals(0, store.learningEntryCount())

        assertEquals(SessionEdit("這是嗎", "", 0, 0), session.pickText("嗎"))

        val learned = store.getLearning().associate { it.reading to it.word }
        assertEquals("這", learned["ㄓㄜˋ"])
        assertEquals("是", learned["ㄕˋ"])
        assertEquals("嗎", learned["ㄇㄚˋ"])
        assertEquals("是", learned["@next:這"])
        assertEquals("嗎", learned["@next:是"])
    }

    @Test
    fun anUndonePartialPickIsNotLearned() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")

        assertEquals("", session.pickText("這").commit)
        assertEquals(0, store.learningEntryCount())

        val undo = session.backspace()
        assertEquals("", undo?.commit)
        assertEquals("ㄓㄜˋㄕˋ", undo?.composing)
        assertEquals(0, store.learningEntryCount())

        assertEquals(SessionEdit("ㄓㄜˋㄕˋ", "", 0, 0), session.commitRaw())
        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun aPickMadeWhilePrivateIsNotLearnedWhenPersonalizationTurnsOnBeforeCommit() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄕˋ" to listOf("是"),
                "ㄓㄜˋ" to listOf("這")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = false, learning = true)
        session.typeReading("ㄕˋㄓㄜˋ")

        assertEquals("", session.pickText("是").commit)
        assertEquals(0, store.learningEntryCount())

        session.personalized = true
        assertEquals(SessionEdit("是ㄓㄜˋ", "", 0, 0), session.commitRaw())

        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun aWordPickedInPrivateIsNotTheFirstHalfOfALearnedNextWordPair() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄕˋ" to listOf("是"),
                "ㄓㄜˋ" to listOf("這")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = false, learning = true)
        session.typeReading("ㄕˋㄓㄜˋ")

        assertEquals("", session.pickText("是").commit)
        session.personalized = true
        assertEquals(SessionEdit("是這", "", 0, 0), session.pickText("這"))

        val learned = store.getLearning().map { it.reading to it.word }
        assertEquals(listOf("ㄓㄜˋ" to "這"), learned)
    }

    @Test
    fun aPickMadeWhileOnIsNotLearnedWhenEitherFlagTurnsOffBeforeCommit() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄕˋ" to listOf("是"),
                "ㄓㄜˋ" to listOf("這")
            )
        )

        val privateStore = InMemoryUserDictionaryStore()
        val privateSession = session(lexicon, privateStore, personalized = true, learning = true)
        privateSession.typeReading("ㄕˋㄓㄜˋ")
        assertEquals("", privateSession.pickText("是").commit)
        privateSession.personalized = false
        assertEquals(SessionEdit("是ㄓㄜˋ", "", 0, 0), privateSession.commitRaw())
        assertEquals(0, privateStore.learningEntryCount())

        val learningOffStore = InMemoryUserDictionaryStore()
        val learningOffSession =
            session(lexicon, learningOffStore, personalized = true, learning = true)
        learningOffSession.typeReading("ㄕˋㄓㄜˋ")
        assertEquals("", learningOffSession.pickText("是").commit)
        learningOffSession.learning = false
        assertEquals(SessionEdit("是ㄓㄜˋ", "", 0, 0), learningOffSession.commitRaw())
        assertEquals(0, learningOffStore.learningEntryCount())
    }

    @Test
    fun aPickMadeWhileOnIsLearnedWhenBothFlagsStayOnUntilCommit() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄕˋ" to listOf("是"),
                "ㄓㄜˋ" to listOf("這")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄕˋㄓㄜˋ")

        assertEquals("", session.pickText("是").commit)
        assertEquals(0, store.learningEntryCount())

        assertEquals(SessionEdit("是ㄓㄜˋ", "", 0, 0), session.commitRaw())

        val learned = store.getLearning().single()
        assertEquals("ㄕˋ", learned.reading)
        assertEquals("是", learned.word)
    }

    @Test
    fun aFullPickStillCommitsAtOnceAndKeepsTheNextWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄋㄧˇ" to listOf("你")),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")

        assertEquals(SessionEdit("你", "", 0, 0), session.pick(0))
        assertEquals("", session.composing)
        assertEquals(0, session.convertedLength)
        assertEquals("好", session.nextWords.first())
    }

    @Test
    fun pickRecordsLearningOnlyWhenPersonalizedAndLearning() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))

        val off = InMemoryUserDictionaryStore()
        val offSession = session(lexicon, off, personalized = true, learning = false)
        offSession.typeReading("ㄋㄧˇ")
        offSession.pick(0)
        assertEquals(0, off.learningEntryCount())
        assertTrue(offSession.nextWords.isNotEmpty())

        val private = InMemoryUserDictionaryStore()
        val privateSession = session(lexicon, private, personalized = false, learning = true)
        privateSession.typeReading("ㄋㄧˇ")
        privateSession.pick(0)
        assertEquals(0, private.learningEntryCount())
        assertTrue(privateSession.nextWords.isEmpty())

        val on = InMemoryUserDictionaryStore()
        val onSession = session(lexicon, on, personalized = true, learning = true)
        onSession.typeReading("ㄋㄧˇ")
        onSession.pick(0)
        val learned = on.getLearning().single()
        assertEquals("ㄋㄧˇ", learned.reading)
        assertEquals("你", learned.word)
        assertEquals(1, learned.count)
    }

    @Test
    fun provisionalChoicesAreNotLearned() {
        val lexicon = FakeLexicon(prefixes = mutableMapOf("ㄅ" to listOf("甲")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)

        session.typeReading("ㄅ")
        assertTrue(session.candidates.single().provisional)
        assertEquals(SessionEdit("甲", ""), session.pick(0))

        assertEquals(0, store.learningEntryCount())
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun rawCommitClearsTheNextWordContext() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄅˇ" to listOf("甲"),
                "ㄏㄠˇ" to listOf("好")
            ),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertEquals("好", session.nextWords.first())

        session.typeReading("ㄅˇ")
        assertEquals(SessionEdit("ㄅˇ", ""), session.commitRaw())

        assertEquals(emptyList<String>(), session.nextWords)
        session.typeReading("ㄏㄠˇ")
        session.pick(0)
        assertFalse(store.getLearning().any { it.reading == "@next:你" })
    }

    @Test
    fun provisionalCommitClearsTheNextWordContext() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄏㄠˇ" to listOf("好")
            ),
            prefixes = mutableMapOf("ㄅ" to listOf("甲")),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertEquals("好", session.nextWords.first())

        session.typeReading("ㄅ")
        assertTrue(session.candidates.single().provisional)
        assertEquals(SessionEdit("甲", ""), session.pick(0))

        assertEquals(emptyList<String>(), session.nextWords)
        session.typeReading("ㄏㄠˇ")
        session.pick(0)
        assertFalse(store.getLearning().any { it.reading == "@next:你" })
    }

    @Test
    fun pickClearsTheSortedCandidateCache() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅ" to listOf("甲", "乙")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄅ")
        assertEquals(listOf("甲", "乙"), session.candidates.map { it.text })

        lexicon.setCandidates("ㄅ", listOf("丙"))
        session.pick(0)

        session.typeReading("ㄅ")
        assertTrue(session.candidates.map { it.text }.contains("丙"))
    }

    @Test
    fun personalizedFalseUsesOnlyBundledCandidates() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅ" to listOf("甲")))
        val store = InMemoryUserDictionaryStore()
        store.addEntry("ㄅ", "自訂")
        store.recordSelection("ㄅ", "乙")

        val privateSession = session(lexicon, store, personalized = false)
        privateSession.typeReading("ㄅ")
        assertEquals(listOf("甲"), privateSession.candidates.map { it.text })

        val personalized = session(lexicon, store, personalized = true)
        personalized.typeReading("ㄅ")
        assertEquals(listOf("自訂", "乙", "甲"), personalized.candidates.map { it.text })
    }

    @Test
    fun personalizedSetterClearsTheCandidateCaches() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅ" to listOf("甲")))
        val store = InMemoryUserDictionaryStore()
        store.addEntry("ㄅ", "自訂")
        val session = session(lexicon, store, personalized = true)

        session.typeReading("ㄅ")
        assertEquals(listOf("自訂", "甲"), session.candidates.map { it.text })

        session.personalized = false
        assertEquals(listOf("甲"), session.candidates.map { it.text })

        // Added while personalization was off; the cached user lookup must not hide it.
        store.addEntry("ㄅ", "新")
        session.personalized = true
        assertEquals(listOf("新", "自訂", "甲"), session.candidates.map { it.text })
    }

    @Test
    fun confirmPicksTheHighlightedCandidateOrCommitsRaw() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˇ" to listOf("甲", "乙")))
        val session = session(lexicon)
        session.typeReading("ㄅˇ")
        session.space()
        assertEquals(1, session.selectedIndex)

        assertEquals(SessionEdit("乙", ""), session.confirm())
        assertEquals("", session.composing)
        assertEquals(-1, session.selectedIndex)

        val rawSession = session(FakeLexicon())
        rawSession.typeReading("ㄅˇ")
        assertEquals(SessionEdit("ㄅˇ", ""), rawSession.confirm())
        assertNull(rawSession.confirm())
    }

    @Test
    fun commitRawCommitsTheZhuyinAsTyped() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˇ" to listOf("甲", "乙")))
        val session = session(lexicon)
        session.typeReading("ㄅˇ")
        session.space()
        assertEquals(1, session.selectedIndex)

        assertEquals(SessionEdit("ㄅˇ", ""), session.commitRaw())

        assertEquals("", session.composing)
        assertTrue(session.candidates.isEmpty())
        assertNull(session.commitRaw())
    }

    @Test
    fun finishDrainsCompositionInSeveralPieces() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅㄧ" to listOf("甲"),
                "ㄆㄛ" to listOf("乙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅㄧㄆㄛ")
        assertEquals(listOf("甲"), session.candidates.map { it.text })

        assertEquals(SessionEdit("甲乙", ""), session.finish())

        assertEquals("", session.composing)
        assertTrue(session.candidates.isEmpty())
        assertNull(session.finish())
    }

    @Test
    fun finishWithoutLearningRecordsNothing() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅㄧ" to listOf("甲"),
                "ㄆㄛ" to listOf("乙")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄅㄧㄆㄛ")

        assertEquals(SessionEdit("甲乙", ""), session.finish(learn = false))

        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun finishWithoutLearningClearsTheNextWordContext() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄏㄠˇ" to listOf("好")
            ),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertEquals("好", session.nextWords.first())

        session.typeReading("ㄏㄠˇ")
        assertEquals(SessionEdit("好", ""), session.finish(learn = false))

        assertEquals(emptyList<String>(), session.nextWords)
        assertFalse(store.getLearning().any { it.reading == "@next:你" })
    }

    @Test
    fun finishLearnsEachCommittedWordAndItsContinuation() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅㄧ" to listOf("甲"),
                "ㄆㄛ" to listOf("乙")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄅㄧㄆㄛ")

        assertEquals(SessionEdit("甲乙", ""), session.finish())

        val learned = store.getLearning().associate { it.reading to it.word }
        assertEquals("甲", learned["ㄅㄧ"])
        assertEquals("乙", learned["ㄆㄛ"])
        assertEquals("乙", learned["@next:甲"])
    }

    @Test
    fun finishCommitsTheHighlightedProvisionalChoice() {
        val lexicon = FakeLexicon(prefixes = mutableMapOf("ㄅ" to listOf("甲")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄅ")
        assertTrue(session.candidates.single().provisional)

        assertEquals(SessionEdit("甲", ""), session.finish())

        assertEquals("", session.composing)
        assertEquals(0, store.learningEntryCount())
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun forgetContextStopsContinuationLearning() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄏㄠˇ" to listOf("好")
            )
        )

        val continued = InMemoryUserDictionaryStore()
        val learning = session(lexicon, continued, personalized = true, learning = true)
        learning.typeReading("ㄋㄧˇ")
        learning.pick(0)
        learning.typeReading("ㄏㄠˇ")
        learning.pick(0)
        assertTrue(continued.getLearning().any { it.reading == "@next:你" && it.word == "好" })

        val forgotten = InMemoryUserDictionaryStore()
        val forgetting = session(lexicon, forgotten, personalized = true, learning = true)
        forgetting.typeReading("ㄋㄧˇ")
        forgetting.pick(0)
        forgetting.forgetContext()
        assertTrue(forgetting.nextWords.isEmpty())
        forgetting.typeReading("ㄏㄠˇ")
        forgetting.pick(0)
        assertFalse(forgotten.getLearning().any { it.reading == "@next:你" })
    }

    @Test
    fun nextWordsFollowTheCommittedWordAndPunctuationClearsThem() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄏㄠˇ" to listOf("好")
            ),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertEquals("好", session.nextWords.first())

        assertEquals(SessionEdit("好", ""), session.pickNextWord(0))
        assertTrue(store.getLearning().any { it.reading == "@next:你" && it.word == "好" })
        assertEquals(NextWordSuggestions.PUNCTUATION_FALLBACK, session.nextWords)

        assertEquals(SessionEdit("，", ""), session.pickNextWord(0))
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun nextWordsRefreshOnceTheLexiconHasMore() {
        val lexicon = FakeLexicon(readings = mutableMapOf("ㄗㄠˇ" to listOf("早")))
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄗㄠˇ")
        session.pick(0)
        assertEquals(NextWordSuggestions.PUNCTUATION_FALLBACK, session.nextWords)

        // The bundled table finished loading and now has a continuation.
        lexicon.setNext("早", listOf("安"))

        assertEquals(listOf("安"), session.nextWords)
    }

    @Test
    fun personalizedFalseHidesNextWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄋㄧˇ" to listOf("你")),
            next = mapOf("你" to listOf("好"))
        )
        val session = session(lexicon, personalized = false)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)

        assertTrue(session.nextWords.isEmpty())
        assertEquals(SessionEdit("", ""), session.pickNextWord(0))
    }

    @Test
    fun ineligibleCommittedWordsDoNotBecomeNextWordContexts() {
        for (word in listOf("abc", "😀")) {
            val lexicon = FakeLexicon(mutableMapOf("ㄅ" to listOf(word)))
            val session = session(lexicon, personalized = true)
            session.typeReading("ㄅ")

            assertEquals(SessionEdit(word, ""), session.pick(0))
            assertTrue("next words for '$word': ${session.nextWords}", session.nextWords.isEmpty())
        }
    }

    @Test
    fun throwingStoreIsTreatedAsEmpty() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val delegate = InMemoryUserDictionaryStore()
        val errors = mutableListOf<Throwable>()
        val session = ZhuyinSession(lexicon, ThrowingStore(delegate)) { errors += it }
        session.personalized = true
        session.learning = true

        session.typeReading("ㄋㄧˇ")
        assertEquals(listOf("你"), session.candidates.map { it.text })
        assertTrue(errors.isNotEmpty())

        assertEquals(SessionEdit("你", ""), session.pick(0))

        assertEquals(0, delegate.learningEntryCount())
        assertTrue(errors.size >= 3)
    }

    @Test
    fun invalidateCachesRecomputesCandidates() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅ" to listOf("甲")))
        val session = session(lexicon)
        session.typeReading("ㄅ")
        assertEquals(listOf("甲"), session.candidates.map { it.text })

        lexicon.setCandidates("ㄅ", listOf("乙"))
        session.invalidateCaches()

        assertEquals(listOf("乙"), session.candidates.map { it.text })
    }

    @Test
    fun invalidateCachesRefreshesShownNextWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄗㄠˇ" to listOf("早")),
            next = mapOf("早" to listOf("安"))
        )
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄗㄠˇ")
        session.pick(0)
        assertEquals(listOf("安"), session.nextWords)

        lexicon.setNext("早", listOf("上"))
        session.invalidateCaches()

        assertEquals(listOf("上"), session.nextWords)
    }

    @Test
    fun resetDropsTheComposition() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄋㄧˇ" to listOf("你")),
            next = mapOf("你" to listOf("好"))
        )
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄋㄧˇ")

        session.reset()

        assertEquals("", session.composing)
        assertTrue(session.candidates.isEmpty())
        assertEquals(-1, session.selectedIndex)
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun resetDoesNotLearnAContinuationFromTheOldField() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄏㄠˇ" to listOf("好")
            ),
            next = mapOf("你" to listOf("好"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        session.pick(0)
        assertEquals("好", session.nextWords.first())

        session.reset()
        assertEquals(emptyList<String>(), session.nextWords)

        session.typeReading("ㄏㄠˇ")
        session.pick(0)
        assertEquals(
            emptyList<String>(),
            store.getLearning().filter { it.reading == "@next:你" }.map { it.word }
        )
    }

    @Test
    fun resetClearsTheCandidateCaches() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true)
        session.typeReading("ㄋㄧˇ")
        assertEquals(listOf("你"), session.candidates.map { it.text })

        session.reset()
        store.addEntry("ㄋㄧˇ", "妳")
        session.typeReading("ㄋㄧˇ")

        assertEquals(listOf("妳", "你"), session.candidates.map { it.text })
    }

    @Test
    fun unknownKeysAreNotHandled() {
        val session = session(FakeLexicon())

        assertNull(session.type("a"))
        assertNull(session.type(""))
        assertNull(session.type("ㄅㄧ"))
        assertEquals("", session.composing)
    }

    @Test
    fun partialPickKeepsWordByWordUntilAKeyIsTyped() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄅㄧ" to listOf("甲"),
                "ㄅㄧˇ" to listOf("甲"),
                "ㄆㄛ" to listOf("乙"),
                "ㄆㄛˋ" to listOf("乙"),
                "ㄇㄛ" to listOf("丙")
            ),
            prefixes = mutableMapOf("ㄇㄛ" to listOf("丙"))
        )
        val session = session(lexicon)
        session.typeReading("ㄅㄧˇㄆㄛˋㄇㄛ")
        assertEquals(listOf("甲乙丙", "甲"), session.candidates.map { it.text })

        assertEquals(SessionEdit("", "甲ㄆㄛˋㄇㄛ", 6, 6, 1), session.pick(1))
        // Word-by-word correction offers the next word, not another sentence.
        assertEquals(listOf("乙"), session.candidates.map { it.text })
        assertFalse(session.candidates[0].provisional)

        // Any key ends word-by-word correction, and backspace keeps it ended.
        session.type("ㄅ")
        session.backspace()
        assertEquals("甲ㄆㄛˋㄇㄛ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals(listOf("乙丙", "乙"), session.candidates.map { it.text })
        assertTrue(session.candidates[0].provisional)
    }

    @Test
    fun typingResetsSelectionToTheFirstCandidate() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅˇ" to listOf("甲", "乙"),
                "ㄅˇㄆ" to listOf("丙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅˇ")
        session.space()
        assertEquals(1, session.selectedIndex)

        session.type("ㄆ")

        assertEquals(listOf("丙", "甲", "乙"), session.candidates.map { it.text })
        assertEquals(0, session.selectedIndex)
    }

    @Test
    fun multiSyllableCandidatesKeepTodaysThenAddMoreWordsAndFirstSyllableCharacters() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們", "我", "我們的", "我們倆"),
                "ㄨㄛˇ" to listOf("我很", "我呢", "我")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            listOf("我們", "我", "婐", "我們的", "我們倆", "我很", "我呢"),
            session.candidates.map { it.text }
        )
        assertEquals(
            listOf(
                "ㄨㄛˇㄇㄣˊ", "ㄨㄛˇ", "ㄨㄛˇ", "ㄨㄛˇㄇㄣˊ",
                "ㄨㄛˇㄇㄣˊ", "ㄨㄛˇ", "ㄨㄛˇ"
            ),
            session.candidates.map { it.reading }
        )
        assertEquals(listOf(6, 3, 3, 6, 6, 3, 3), session.candidates.map { it.end })
        assertEquals(
            session.candidates.size,
            session.candidates.map { it.text }.distinct().size
        )
    }

    @Test
    fun multiSyllableTypingDoesNotReadTheWholeLearningTable() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們的"),
                "ㄨㄛˇ" to listOf("我很", "我呢")
            )
        )
        val store = LearningReadCountingStore()
        store.recordSelection("ㄨㄛˇㄋㄜ˙", "我呢")
        store.recordSelection("@next:你", "好")
        val session = session(lexicon, store, personalized = true, learning = true)

        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(0, store.getLearningCalls)
        assertTrue(session.candidates.any { it.text == "我呢" })
    }

    @Test
    fun pickingAFirstSyllableWordConvertsOnlyThatSyllableAndIsLearned() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們的"),
                "ㄨㄛˇ" to listOf("我很", "我呢")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(SessionEdit("", "我很ㄇㄣˊ", 5, 5, 2), session.pickText("我很"))
        assertEquals("我很ㄇㄣˊ", session.composing)
        assertEquals(2, session.convertedLength)
        assertEquals("們", session.candidates.first().text)

        assertEquals(SessionEdit("我很們", "", 0, 0), session.pickText("們"))

        val learned = store.getLearning().first { it.reading == "ㄨㄛˇ" }
        assertEquals("我很", learned.word)
    }

    @Test
    fun learnedFirstSyllableWordsRankFirstAmongTheFirstSyllableWords() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄨㄛˇ" to listOf("我很", "我媽媽")
            )
        )
        val store = InMemoryUserDictionaryStore()
        store.recordSelection("ㄨㄛˇㄋㄜ˙", "我呢")
        val session = session(lexicon, store, personalized = true, learning = false)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            listOf("我呢", "我很", "我媽媽"),
            session.candidates
                .filter { it.reading == "ㄨㄛˇ" }
                .map { it.text }
                .filter { it.codePointCount(0, it.length) > 1 }
        )
    }

    @Test
    fun pickingAFirstSyllableCharacterConvertsOnlyThatSyllable() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf("ㄨㄛˇㄇㄣˊ" to listOf("我們"))
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            SessionEdit("", "婐ㄇㄣˊ", 4, 4, 1),
            session.pickText("婐")
        )
        assertEquals("婐ㄇㄣˊ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals(SessionEdit("婐們", "", 0, 0), session.pickText("們"))
    }

    @Test
    fun pickingAMoreWordsCandidateCoversTheWholeReadingAndIsLearned() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們")
            ),
            prefixes = mutableMapOf("ㄨㄛˇㄇㄣˊ" to listOf("我們的"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(SessionEdit("我們的", ""), session.pickText("我們的"))

        val learned = store.getLearning().single()
        assertEquals("ㄨㄛˇㄇㄣˊ", learned.reading)
        assertEquals("我們的", learned.word)
    }

    @Test
    fun multiSyllableCandidatesAreCappedAtTwoHundred() {
        val words = (0 until 300).map { "詞$it" }
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們")
            ),
            prefixes = mutableMapOf("ㄨㄛˇㄇㄣˊ" to words)
        )
        val session = session(lexicon)

        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(200, session.candidates.size)
        assertEquals(
            listOf("我們", "我", "婐") + words.take(197),
            session.candidates.map { it.text }
        )
    }

    @Test
    fun spaceCyclesThroughTheExpandedListAndWraps() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們")
            ),
            prefixes = mutableMapOf("ㄨㄛˇㄇㄣˊ" to listOf("我們的", "我們倆"))
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄇㄣˊ")
        assertEquals(5, session.candidates.size)

        for (index in 1 until session.candidates.size) {
            session.space()
            assertEquals(index, session.selectedIndex)
        }
        session.space()
        assertEquals(0, session.selectedIndex)
    }

    @Test
    fun nearMatchesComeLastAfterEveryAddedGroupAndReplaceOnlyTheFirstSyllable() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們的"),
                "ㄨㄛˇ" to listOf("我很", "我呢"),
                "ㄨ" to listOf("無", "無以", "為", "外", "我", "我們")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(
            listOf("我們", "我", "婐", "我們的", "我很", "我呢", "無", "無以", "為", "外"),
            session.candidates.map { it.text }
        )
        assertEquals(
            listOf("無", "無以", "為", "外"),
            session.candidates.takeLast(4).map { it.text }
        )
        assertTrue(
            session.candidates.takeLast(4).all {
                it.nearMatch && it.reading == "ㄨㄛˇ" && it.start == 0 && it.end == 3
            }
        )
        assertTrue(session.candidates.dropLast(4).none { it.nearMatch })
        assertTrue(
            "expected a ㄨ prefix lookup, got ${lexicon.prefixLookups}",
            "ㄨ" in lexicon.prefixLookups
        )

        assertEquals(SessionEdit("", "無ㄇㄣˊ", 4, 4, 1), session.pickText("無"))
        assertEquals("ㄇㄣˊ", session.composing.drop(session.convertedLength))
        assertEquals("們", session.candidates.first().text)
    }

    @Test
    fun pickingANearMatchIsNeverLearned() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            ),
            prefixes = mutableMapOf(
                "ㄨㄛˇㄇㄣˊ" to listOf("我們的"),
                "ㄨㄛˇ" to listOf("我很", "我呢"),
                "ㄨ" to listOf("無", "無以", "為", "外")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        session.pickText("無")
        assertEquals(SessionEdit("無們", "", 0, 0), session.pickText("們"))

        assertEquals(
            listOf("ㄇㄣˊ" to "們"),
            store.getLearning().map { it.reading to it.word }
        )
        assertTrue(store.getLearning().none { it.word == "無" })
        assertTrue(store.getLearning().none { it.reading.startsWith("@next:無") })
    }

    @Test
    fun nearMatchesAndTheAddedGroupsShareTheTwoHundredCapWithoutRepeats() {
        val nearWords = (0 until 300).map { "近$it" }
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我", "婐"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們")
            ),
            prefixes = mutableMapOf("ㄨ" to listOf("我", "我們") + nearWords)
        )
        val session = session(lexicon)

        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertEquals(200, session.candidates.size)
        assertEquals(
            listOf("我們", "我", "婐") + nearWords.take(197),
            session.candidates.map { it.text }
        )
        assertEquals(
            session.candidates.size,
            session.candidates.map { it.text }.distinct().size
        )
        assertTrue(session.candidates.takeLast(197).all { it.start == 0 && it.end == 3 })
    }

    @Test
    fun prefixLookupsUseTheLimitOfEighteen() {
        val lexicon = FakeLexicon(prefixes = mutableMapOf("ㄅ" to listOf("甲")))
        val session = session(lexicon)

        session.typeReading("ㄅ")

        assertEquals("ㄅ", lexicon.lastPrefix)
        assertEquals(18, lexicon.lastPrefixLimit)
    }

    @Test
    fun untonedLookupAlsoTriesTheFirstTone() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˉ" to listOf("甲")))
        val session = session(lexicon)

        session.typeReading("ㄅ")

        assertEquals(listOf("甲"), session.candidates.map { it.text })
    }

    @Test
    fun fullyTonedReadingDoesNotLookUpTheTonelessKey() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧ" to emptyList(),
                "ㄨ" to emptyList(),
                "ㄋㄧㄨ" to listOf("泥污")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄋㄧˇㄨˋ")

        // Typing the last symbol without its tone legitimately tries the toneless
        // key; only the final, fully toned lookup must not.
        lexicon.lookups.clear()
        session.invalidateCaches()

        assertFalse("looked up ${lexicon.lookups}", "ㄋㄧㄨ" in lexicon.lookups)
        assertEquals(emptyList<String>(), session.candidates.map { it.text })
    }

    @Test
    fun firstToneFallbackOnlyAppliesToASingleSyllable() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅㄨ" to emptyList(),
                "ㄕ" to emptyList(),
                "ㄅㄨㄕ" to listOf("不是")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄅㄨˊㄕˋ")

        assertEquals(emptyList<String>(), session.candidates.map { it.text })
    }

    @Test
    fun tonedLookupAlsoTriesTheNeutralTone() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅ˙" to listOf("甲")))
        val session = session(lexicon)

        session.typeReading("ㄅˇ")

        assertEquals(listOf("甲"), session.candidates.map { it.text })
    }

    @Test
    fun commonNeutralToneParticleMovesUpTheList() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄇㄚ" to listOf("嗎"),
                "ㄇㄚˋ" to listOf("甲", "乙", "丙", "嗎")
            )
        )
        val session = session(lexicon)

        session.typeReading("ㄇㄚˋ")

        assertEquals(listOf("甲", "乙", "嗎", "丙"), session.candidates.map { it.text })
    }

    @Test
    fun editsDefaultTheSelectionToTheEndOfTheNewComposition() {
        val edit = SessionEdit("你", "ㄋㄧˇ")
        assertEquals(3, edit.selectionStart)
        assertEquals(3, edit.selectionEnd)

        val empty = SessionEdit("ㄅ", "")
        assertEquals(0, empty.selectionStart)
        assertEquals(0, empty.selectionEnd)
    }

    @Test
    fun typingInsertsAtTheCaretAndCollapsesAfterTheSymbol() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆ")
        session.setSelection(1, 1)

        assertEquals(SessionEdit("", "ㄅㄇㄆ", 2, 2), session.type("ㄇ"))

        assertEquals("ㄅㄇㄆ", session.composing)
        assertEquals(2, session.selectionStart)
        assertEquals(2, session.selectionEnd)
    }

    @Test
    fun typingReplacesTheSelection() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆ")
        session.setSelection(0, 1)

        assertEquals(SessionEdit("", "ㄇㄆ", 1, 1), session.type("ㄇ"))

        assertEquals("ㄇㄆ", session.composing)
        assertEquals(1, session.selectionStart)
    }

    @Test
    fun toneInTheMiddleReplacesTheToneBeforeTheCaret() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅˇ" to listOf("甲"),
                "ㄅˊ" to listOf("乙"),
                "ㄆ" to listOf("丙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅˇㄆ")
        session.setSelection(2, 2)

        assertEquals(SessionEdit("", "ㄅˊㄆ", 2, 2), session.type("ˊ"))

        assertEquals("ㄅˊㄆ", session.composing)
        assertEquals(2, session.selectionStart)
    }

    @Test
    fun toneWithANonCollapsedSelectionKeepsTheRestOfTheReading() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅˇ" to listOf("甲"),
                "ㄅˊ" to listOf("乙"),
                "ㄆ" to listOf("丙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅˇㄆ")
        session.setSelection(0, 2)

        assertEquals(SessionEdit("", "ㄅˊㄆ", 2, 2), session.type("ˊ"))

        assertEquals("ㄅˊㄆ", session.composing)
        assertEquals(2, session.selectionStart)
        assertEquals(2, session.selectionEnd)
    }

    @Test
    fun toneAfterALegalBaseInsertsBeforeTheRestOfTheSegment() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄔㄕ" to listOf("甲")),
            legalBases = setOf("ㄔ")
        )
        val session = session(lexicon)
        session.typeReading("ㄔㄕ")
        session.setSelection(1, 1)

        assertEquals(SessionEdit("", "ㄔˊㄕ", 2, 2), session.type("ˊ"))

        assertEquals("ㄔˊㄕ", session.composing)
        assertEquals(2, session.selectionEnd)
    }

    @Test
    fun backspaceDeletesTheSelectionOrTheCharacterBeforeTheCaret() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆㄇ")

        session.setSelection(1, 2)
        assertEquals(SessionEdit("", "ㄅㄇ", 1, 1), session.backspace())

        session.setSelection(2, 2)
        assertEquals(SessionEdit("", "ㄅ", 1, 1), session.backspace())

        session.setSelection(0, 1)
        assertEquals(SessionEdit("", "", 0, 0), session.backspace())
        assertNull(session.backspace())
    }

    @Test
    fun backspaceAtTheStartOfTheCompositionIsANoOpEdit() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆ")
        session.setSelection(0, 0)

        assertEquals(SessionEdit("", "ㄅㄆ", 0, 0), session.backspace())

        assertEquals("ㄅㄆ", session.composing)
        assertEquals(0, session.selectionStart)
    }

    @Test
    fun spaceUsesThePrefixBeforeTheCaretForFirstToneAndCycling() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅ" to listOf("甲"),
                "ㄅˉ" to listOf("甲"),
                "ㄅˇ" to listOf("甲", "乙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅˇㄆ")

        // The prefix before the caret ends in a toned syllable, so space cycles.
        session.setSelection(2, 2)
        session.space()
        assertEquals(1, session.selectedIndex)
        assertEquals("ㄅˇㄆ", session.composing)
        assertEquals(2, session.selectionStart)

        // The prefix before the caret now ends in an untoned symbol, so space
        // types first tone there instead of touching the toned syllable after.
        session.setSelection(1, 1)
        session.space()
        assertEquals("ㄅˉㄆ", session.composing)
        assertEquals(2, session.selectionStart)
    }

    @Test
    fun spaceFirstToneWithANonCollapsedSelectionKeepsTheRestOfTheReading() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄅ" to listOf("甲"),
                "ㄅˉ" to listOf("乙")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄅㄆ")
        session.setSelection(1, 2)

        assertEquals(SessionEdit("", "ㄅˉㄆ", 2, 2), session.space())

        assertEquals("ㄅˉㄆ", session.composing)
        assertEquals(2, session.selectionStart)
        assertEquals(2, session.selectionEnd)
    }

    @Test
    fun spaceCycleWithANonCollapsedSelectionKeepsIt() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅㄆ" to listOf("甲", "乙")))
        val session = session(lexicon)
        session.typeReading("ㄅㄆ")
        session.setSelection(0, 1)

        assertEquals(SessionEdit("", "ㄅㄆ", 0, 1), session.space())

        assertEquals(1, session.selectedIndex)
        assertEquals("ㄅㄆ", session.composing)
        assertEquals(0, session.selectionStart)
        assertEquals(1, session.selectionEnd)
    }

    @Test
    fun movingTheCaretDoesNotResetTheCandidateChoice() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˇ" to listOf("甲", "乙")))
        val session = session(lexicon)
        session.typeReading("ㄅˇ")
        session.space()
        assertEquals(1, session.selectedIndex)

        session.setSelection(1, 1)
        assertEquals(1, session.selectedIndex)

        session.moveCaret(-1)
        assertEquals(1, session.selectedIndex)
    }

    @Test
    fun moveCaretClampsAndCollapsesTheSelection() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆㄇ")

        session.setSelection(1, 2)
        session.moveCaret(0)
        assertEquals(1, session.selectionStart)
        assertEquals(2, session.selectionEnd)

        session.moveCaret(-1)
        assertEquals(1, session.selectionStart)
        assertEquals(1, session.selectionEnd)

        session.setSelection(1, 2)
        session.moveCaret(1)
        assertEquals(2, session.selectionStart)
        assertEquals(2, session.selectionEnd)

        session.moveCaret(-100)
        assertEquals(0, session.selectionStart)
        session.moveCaret(100)
        assertEquals(3, session.selectionStart)

        session.setSelection(99, -5)
        assertEquals(0, session.selectionStart)
        assertEquals(3, session.selectionEnd)
    }

    @Test
    fun moveCaretWithARangeAppliesTheRemainingSteps() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆㄇ")

        session.setSelection(0, 1)
        session.moveCaret(2)
        assertEquals(2, session.selectionStart)
        assertEquals(2, session.selectionEnd)

        session.setSelection(1, 3)
        session.moveCaret(-2)
        assertEquals(0, session.selectionStart)
        assertEquals(0, session.selectionEnd)
    }

    @Test
    fun selectionCallsOnAnEmptyCompositionStayAtZero() {
        val session = session(FakeLexicon())

        session.setSelection(5, -3)
        assertEquals(0, session.selectionStart)
        assertEquals(0, session.selectionEnd)

        session.moveCaret(2)
        assertEquals(0, session.selectionStart)
        assertEquals(0, session.selectionEnd)

        session.moveCaret(-1)
        assertEquals(0, session.selectionStart)
        assertEquals(0, session.selectionEnd)
        assertEquals("", session.composing)
    }

    @Test
    fun pickWithTheCaretInTheMiddleKeepsTheLeadingCandidateConverted() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄐㄧ" to listOf("機")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄋㄧˇㄐㄧ")
        assertEquals(listOf("你"), session.candidates.map { it.text })

        session.setSelection(1, 2)

        assertEquals(SessionEdit("", "你ㄐㄧ", 3, 3, 1), session.pick(0))
        assertEquals(3, session.selectionStart)
        assertEquals(3, session.selectionEnd)
        assertEquals(1, session.convertedLength)
        assertEquals(listOf("機"), session.candidates.map { it.text })
    }

    @Test
    fun movingTheCaretIntoConvertedTextUndoesPicksBackToIt() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是"),
                "ㄇㄚˋ" to listOf("嗎")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋㄇㄚˋ")
        assertEquals("", session.pickText("這").commit)
        assertEquals("", session.pickText("是").commit)
        assertEquals("這是ㄇㄚˋ", session.composing)
        assertEquals(2, session.convertedLength)

        // Inside the reading, or at its start, the caret moves without undo.
        assertNull(session.setSelection(3, 3))
        assertEquals("這是ㄇㄚˋ", session.composing)
        assertEquals(2, session.convertedLength)
        assertNull(session.setSelection(2, 2))
        assertEquals("這是ㄇㄚˋ", session.composing)
        assertEquals(2, session.convertedLength)

        // Moving into converted text undoes the newest pick first.
        assertEquals(
            SessionEdit("", "這ㄕˋㄇㄚˋ", 1, 1, 1),
            session.setSelection(1, 1)
        )
        assertEquals("這ㄕˋㄇㄚˋ", session.composing)
        assertEquals(1, session.convertedLength)
        assertEquals(1, session.selectionStart)

        assertEquals(
            SessionEdit("", "ㄓㄜˋㄕˋㄇㄚˋ", 0, 0, 0),
            session.setSelection(0, 0)
        )
        assertEquals("ㄓㄜˋㄕˋㄇㄚˋ", session.composing)
        assertEquals(0, session.convertedLength)
        assertEquals(0, session.selectionStart)
    }

    @Test
    fun movingTheCaretIntoConvertedTextWithMoveCaretUndoesThePick() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        assertEquals(3, session.selectionStart)

        // Two steps inside the reading, then one more undoes the pick.
        assertNull(session.moveCaret(-1))
        assertEquals(2, session.selectionStart)
        assertNull(session.moveCaret(-1))
        assertEquals(1, session.selectionStart)
        assertEquals(
            SessionEdit("", "ㄓㄜˋㄕˋ", 0, 0, 0),
            session.moveCaret(-1)
        )
        assertEquals("ㄓㄜˋㄕˋ", session.composing)
        assertEquals(0, session.convertedLength)
        assertEquals(0, session.selectionStart)
    }

    @Test
    fun caretMovementAndBackspaceKeepWordByWordCorrection() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄅㄧ" to listOf("甲"),
                "ㄅㄧˇ" to listOf("甲"),
                "ㄆㄛ" to listOf("乙"),
                "ㄆㄛˋ" to listOf("乙"),
                "ㄇ" to listOf("丁"),
                "ㄇㄛ" to listOf("丙")
            ),
            prefixes = mutableMapOf("ㄇㄛ" to listOf("丙"))
        )
        val session = session(lexicon)
        session.typeReading("ㄅㄧˇㄆㄛˋㄇㄛ")
        assertEquals(listOf("甲乙丙", "甲"), session.candidates.map { it.text })

        assertEquals(SessionEdit("", "甲ㄆㄛˋㄇㄛ", 6, 6, 1), session.pick(1))
        assertEquals(listOf("乙"), session.candidates.map { it.text })

        session.setSelection(2, 2)
        assertEquals(listOf("乙"), session.candidates.map { it.text })

        session.moveCaret(-1)
        assertEquals(listOf("乙"), session.candidates.map { it.text })

        session.setSelection(6, 6)
        assertEquals(SessionEdit("", "甲ㄆㄛˋㄇ", 5, 5, 1), session.backspace())
        assertEquals(listOf("乙"), session.candidates.map { it.text })

        session.type("ㄛ")
        assertEquals("甲ㄆㄛˋㄇㄛ", session.composing)
        assertEquals(listOf("乙丙", "乙"), session.candidates.map { it.text })
    }

    @Test
    fun commitConfirmFinishAndResetClearTheSelection() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅˇ" to listOf("甲")))
        val session = session(lexicon)

        session.typeReading("ㄅˇ")
        session.setSelection(1, 1)
        assertEquals(SessionEdit("甲", "", 0, 0), session.confirm())
        assertEquals(0, session.selectionStart)

        session.typeReading("ㄅˇ")
        session.setSelection(1, 1)
        assertEquals(SessionEdit("ㄅˇ", "", 0, 0), session.commitRaw())
        assertEquals(0, session.selectionStart)

        session.typeReading("ㄅˇ")
        session.setSelection(1, 1)
        assertEquals(SessionEdit("甲", "", 0, 0), session.finish())
        assertEquals(0, session.selectionStart)

        session.typeReading("ㄅˇ")
        session.setSelection(1, 1)
        session.reset()
        assertEquals("", session.composing)
        assertEquals(0, session.selectionStart)
        assertEquals(0, session.selectionEnd)
    }

    @Test
    fun invalidKeysLeaveTheSelectionAlone() {
        val session = session(FakeLexicon())
        session.typeReading("ㄅㄆ")
        session.setSelection(1, 1)

        assertNull(session.type("a"))
        assertNull(session.type(""))
        assertNull(session.type("ㄅㄧ"))

        assertEquals(1, session.selectionStart)
        assertEquals(1, session.selectionEnd)
        assertEquals("ㄅㄆ", session.composing)
    }

    @Test
    fun contextAndCacheUpdatesLeaveTheSelectionAlone() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf("ㄅˇ" to listOf("甲")),
            next = mapOf("甲" to listOf("乙"))
        )
        val session = session(lexicon, personalized = true)
        session.typeReading("ㄅˇ")
        session.setSelection(1, 1)

        session.invalidateCaches()
        assertEquals(1, session.selectionStart)

        session.forgetContext()
        assertEquals(1, session.selectionStart)

        session.personalized = false
        assertEquals(1, session.selectionStart)
        assertEquals(1, session.selectionEnd)
    }

    @Test
    fun unlearnLastCommitTakesOneCountBackAndOnlyOnce() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你", "妳")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)

        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("妳", ""), session.pickText("妳"))
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("妳", ""), session.pickText("妳"))

        val before = store.getLearning().associate { (it.reading to it.word) to it.count }
        assertEquals(2, before["ㄋㄧˇ" to "妳"])
        assertEquals(1, before["@next:妳" to "妳"])

        assertTrue(session.unlearnLastCommit())

        val after = store.getLearning().single()
        assertEquals("ㄋㄧˇ", after.reading)
        assertEquals("妳", after.word)
        assertEquals(1, after.count)

        // The record is gone after one undo, so a second press changes nothing.
        assertFalse(session.unlearnLastCommit())
        assertEquals(1, store.getLearning().single().count)
    }

    @Test
    fun unlearnLastCommitRemovesTheRowAndPairButKeepsEarlierLearning() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧˇ" to listOf("你", "妳"),
                "ㄏㄠˇ" to listOf("好")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)

        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("你", ""), session.pickText("你"))
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("妳", ""), session.pickText("妳"))
        assertEquals(
            setOf("ㄋㄧˇ" to "你", "ㄋㄧˇ" to "妳", "@next:你" to "妳"),
            store.getLearning().map { it.reading to it.word }.toSet()
        )

        assertTrue(session.unlearnLastCommit())

        assertEquals(
            mapOf(("ㄋㄧˇ" to "你") to 1),
            store.getLearning().associate { (it.reading to it.word) to it.count }
        )

        // The context goes back to the word before the commit, not 妳.
        session.typeReading("ㄏㄠˇ")
        assertEquals(SessionEdit("好", ""), session.pickText("好"))
        val learned = store.getLearning().map { it.reading to it.word }.toSet()
        assertTrue(("@next:你" to "好") in learned)
        assertFalse(("@next:妳" to "好") in learned)
    }

    @Test
    fun unlearnLastCommitUndoesEveryPickAndContinuationFromOneCommit() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄓㄜˋ" to listOf("這"),
                "ㄕˋ" to listOf("是")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄓㄜˋㄕˋ")
        assertEquals("", session.pickText("這").commit)
        assertEquals(SessionEdit("這是", ""), session.pickText("是"))
        assertEquals(
            setOf("ㄓㄜˋ" to "這", "@next:這" to "是", "ㄕˋ" to "是"),
            store.getLearning().map { it.reading to it.word }.toSet()
        )

        assertTrue(session.unlearnLastCommit())

        assertEquals(0, store.learningEntryCount())
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun aKeyTypedAfterTheCommitForgetsTheUnlearnRecord() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("你", ""), session.pick(0))
        val before = store.getLearning()

        assertEquals(SessionEdit("", "ㄅ"), session.type("ㄅ"))

        assertFalse(session.unlearnLastCommit())
        assertEquals(before, store.getLearning())
    }

    @Test
    fun everyStateChangingCallForgetsTheUnlearnRecord() {
        val actions: List<Pair<String, (ZhuyinSession) -> Unit>> = listOf(
            "type" to { it.type("ㄅ") },
            "space" to { it.space() },
            "backspace" to { it.backspace() },
            "pick" to { it.pick(0) },
            "confirm" to { it.confirm() },
            "commitRaw" to { it.commitRaw() },
            "finish" to { it.finish() },
            "setSelection" to { it.setSelection(0, 0) },
            "moveCaret" to { it.moveCaret(-1) },
            "pickNextWord" to { it.pickNextWord(0) },
            "forgetContext" to { it.forgetContext() },
            "invalidateCaches" to { it.invalidateCaches() },
            "reset" to { it.reset() },
            "personalized setter" to { it.personalized = false },
            "learning setter" to { it.learning = false }
        )
        for ((name, action) in actions) {
            val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
            val store = InMemoryUserDictionaryStore()
            val session = session(lexicon, store, personalized = true, learning = true)
            session.typeReading("ㄋㄧˇ")
            assertEquals(SessionEdit("你", ""), session.pick(0))

            action(session)

            // The action may learn something of its own (a next-word pick
            // does); unlearning must still leave that alone.
            val beforeUnlearn = store.getLearning()
            assertFalse("$name should forget the last commit", session.unlearnLastCommit())
            assertEquals("$name let unlearning change the store", beforeUnlearn, store.getLearning())
        }
    }

    @Test
    fun aPrivateCommitHasNothingToUnlearn() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = false, learning = true)
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("你", ""), session.pick(0))

        assertFalse(session.unlearnLastCommit())
        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun aCommitWithLearningOffHasNothingToUnlearn() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = false)
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("你", ""), session.pick(0))

        assertFalse(session.unlearnLastCommit())
        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun aProvisionalCommitHasNothingToUnlearn() {
        val lexicon = FakeLexicon(prefixes = mutableMapOf("ㄅ" to listOf("甲")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄅ")
        assertTrue(session.candidates.single().provisional)
        assertEquals(SessionEdit("甲", ""), session.pick(0))

        assertFalse(session.unlearnLastCommit())
        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun aRawCommitHasNothingToUnlearn() {
        val lexicon = FakeLexicon(mutableMapOf("ㄋㄧˇ" to listOf("你")))
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄋㄧˇ")
        assertEquals(SessionEdit("ㄋㄧˇ", ""), session.commitRaw())

        assertFalse(session.unlearnLastCommit())
        assertEquals(0, store.learningEntryCount())
    }

    @Test
    fun alternativesComeFromTheLastSymbolsNeighboursTonesAndDroppedSymbol() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄏㄣ" to emptyList(),
                "ㄏㄣˇ" to listOf("很"),
                "ㄏㄟˇ" to listOf("黑"),
                "ㄏㄤˇ" to listOf("航"),
                "ㄏㄢˇ" to listOf("喊"),
                "ㄏㄣˋ" to listOf("恨"),
                "ㄏㄠ" to emptyList(),
                "ㄏㄠˇ" to listOf("好")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄏㄣˇㄏㄠˇ")

        val first = requireNotNull(session.alternativeReadings())
        assertEquals("ㄨㄛˇ", first.reading)
        assertEquals(0, first.start)
        assertEquals(3, first.end)
        assertEquals("ㄨㄛˇ", first.readings.first())

        val second = requireNotNull(session.alternativeReadings(1))
        assertEquals("ㄏㄣˇ", second.reading)
        assertEquals(3, second.start)
        assertEquals(6, second.end)
        assertEquals(
            listOf("ㄏㄣˇ", "ㄏㄟˇ", "ㄏㄤˇ", "ㄏㄢˇ", "ㄏㄣˋ"),
            second.readings
        )

        assertNull(session.alternativeReadings(3))
    }

    @Test
    fun theSyllableAsTypedComesFirstAndToOneSymbolDroppedComesFromTheLastSymbol() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄨ" to listOf("無", "五")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇ")

        assertEquals(
            listOf("ㄨㄛˇ", "ㄨ"),
            requireNotNull(session.alternativeReadings()).readings
        )
    }

    @Test
    fun choosingAnAlternativeShowsOnlyThatSyllablesCandidates() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄨ" to listOf("無", "五"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄇㄣˊ")

        assertTrue(session.chooseAlternative(0, "ㄨ"))
        assertEquals("ㄨ", session.chosenAlternative)
        assertEquals(listOf("無", "五"), session.candidates.map { it.text })
        assertTrue(
            session.candidates.all {
                it.reading == "ㄨ" && it.start == 0 && it.end == 3 && it.alternative
            }
        )

        assertEquals(SessionEdit("", "無ㄇㄣˊ", 4, 4, 1), session.pick(0))
        assertEquals("無ㄇㄣˊ", session.composing)
        assertEquals(1, session.convertedLength)
        assertNull(session.chosenAlternative)
    }

    @Test
    fun aPickUnderAnAlternativeIsNeverLearned() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄨ" to listOf("無"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄇㄣˊ")
        assertTrue(session.chooseAlternative(0, "ㄨ"))

        session.pick(0)
        assertEquals(SessionEdit("無們", "", 0, 0), session.pick(0))

        assertEquals(
            listOf("ㄇㄣˊ" to "們"),
            store.getLearning().map { it.reading to it.word }
        )
        assertTrue(store.getLearning().none { it.word == "無" })
        assertTrue(store.getLearning().none { it.reading.startsWith("@next:無") })
    }

    @Test
    fun aFullPickUnderAnAlternativeIsNotLearnedAndLeavesNoNextWord() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄨ" to listOf("無")
            ),
            next = mapOf("無" to listOf("線"))
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇ")
        assertTrue(session.chooseAlternative(0, "ㄨ"))

        assertEquals(SessionEdit("無", "", 0, 0), session.pick(0))

        assertEquals(0, store.learningEntryCount())
        assertTrue(session.nextWords.isEmpty())
    }

    @Test
    fun singleCharactersOnlyFiltersTheCandidatesAndKeepsPicksAligned() {
        val lexicon = FakeLexicon(mutableMapOf("ㄅㄧˇ" to listOf("比", "比較", "筆")))
        val session = session(lexicon)
        session.typeReading("ㄅㄧˇ")
        assertEquals(listOf("比", "比較", "筆"), session.candidates.map { it.text })

        session.singleCharactersOnly = true

        assertEquals(listOf("比", "筆"), session.candidates.map { it.text })
        assertEquals(SessionEdit("筆", ""), session.pick(1))
        assertEquals("", session.composing)
    }

    @Test
    fun clearingOrChangingTheReadingDropsTheAlternative() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄨ" to listOf("無"),
                "ㄇㄣ" to emptyList(),
                "ㄨㄛˇㄇㄣˊ" to listOf("我們"),
                "ㄇㄣˊ" to listOf("們")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄇㄣˊ")
        val normal = session.candidates.map { it.text }

        assertTrue(session.chooseAlternative(0, "ㄨ"))
        assertTrue(session.candidates.map { it.text } != normal)

        session.clearAlternative()
        assertNull(session.chosenAlternative)
        assertEquals(normal, session.candidates.map { it.text })

        assertTrue(session.chooseAlternative(0, "ㄨ"))
        assertTrue(session.chooseAlternative(0, "ㄨㄛˇ"))
        assertNull(session.chosenAlternative)
        assertEquals(normal, session.candidates.map { it.text })

        assertTrue(session.chooseAlternative(0, "ㄨ"))
        session.type("ㄏ")
        assertNull(session.chosenAlternative)

        session.backspace()
        assertTrue(session.chooseAlternative(0, "ㄨ"))
        session.backspace()
        assertNull(session.chosenAlternative)
    }

    @Test
    fun theDefaultSyllableIsTheFirstNotYetConvertedAndACallCanChooseAnother() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄏㄣ" to emptyList(),
                "ㄏㄣˇ" to listOf("很"),
                "ㄏㄠ" to emptyList(),
                "ㄏㄠˇ" to listOf("好")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄨㄛˇㄏㄣˇㄏㄠˇ")

        assertEquals("ㄨㄛˇ", requireNotNull(session.alternativeReadings()).reading)
        assertEquals("ㄏㄣˇ", requireNotNull(session.alternativeReadings(1)).reading)

        assertEquals("", session.pickText("我").commit)
        assertEquals("我ㄏㄣˇㄏㄠˇ", session.composing)
        val next = requireNotNull(session.alternativeReadings())
        assertEquals("ㄏㄣˇ", next.reading)
        assertEquals(1, next.start)
        assertEquals(4, next.end)
    }

    @Test
    fun pickingAnAlternativeForALaterSyllableConvertsOnlyThatSyllable() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄏㄣ" to emptyList(),
                "ㄏㄣˇ" to listOf("很"),
                "ㄏㄟˇ" to listOf("黑"),
                "ㄏㄠ" to emptyList(),
                "ㄏㄠˇ" to listOf("好")
            )
        )
        val store = InMemoryUserDictionaryStore()
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄏㄣˇㄏㄠˇ")
        assertTrue(session.chooseAlternative(1, "ㄏㄟˇ"))

        assertEquals(SessionEdit("ㄨㄛˇ黑", "ㄏㄠˇ", 3, 3), session.pick(0))
        assertEquals("ㄏㄠˇ", session.composing)
        assertEquals(0, session.convertedLength)

        assertEquals(SessionEdit("好", "", 0, 0), session.pick(0))
        assertEquals(
            setOf("ㄏㄠˇ" to "好"),
            store.getLearning().map { it.reading to it.word }.toSet()
        )
    }

    @Test
    fun alternativesDoNotReadTheWholeLearningTableOrUsePrefixLookups() {
        val lexicon = FakeLexicon(
            readings = mutableMapOf(
                "ㄨㄛ" to emptyList(),
                "ㄨㄛˇ" to listOf("我"),
                "ㄏㄣ" to emptyList(),
                "ㄏㄣˇ" to listOf("很"),
                "ㄏㄟˇ" to listOf("黑"),
                "ㄏㄠ" to emptyList(),
                "ㄏㄠˇ" to listOf("好")
            )
        )
        val store = LearningReadCountingStore()
        store.recordSelection("ㄨㄛˇㄋㄜ˙", "我呢")
        val session = session(lexicon, store, personalized = true, learning = true)
        session.typeReading("ㄨㄛˇㄏㄣˇㄏㄠˇ")
        lexicon.prefixLookups.clear()

        session.alternativeReadings(0)
        session.alternativeReadings(1)
        assertTrue(session.chooseAlternative(1, "ㄏㄟˇ"))
        session.candidates

        assertEquals(0, store.getLearningCalls)
        assertTrue("prefix lookups: ${lexicon.prefixLookups}", lexicon.prefixLookups.isEmpty())
    }
}
