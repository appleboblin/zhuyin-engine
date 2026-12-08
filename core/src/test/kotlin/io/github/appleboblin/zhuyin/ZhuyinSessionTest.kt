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
            return prefixes[prefix].orEmpty().take(limit)
        }

        override fun isLegalBaseSyllable(syllable: String): Boolean = syllable in legalBases

        override fun nextWords(previous: String): List<String> = nextByPrevious[previous].orEmpty()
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
    fun pickCommitsTheCandidateAndKeepsTheRemainingReading() {
        val lexicon = FakeLexicon(
            mutableMapOf(
                "ㄋㄧˇ" to listOf("你"),
                "ㄐㄧ" to listOf("機")
            )
        )
        val session = session(lexicon)
        session.typeReading("ㄋㄧˇㄐㄧ")
        assertEquals(listOf("你"), session.candidates.map { it.text })

        assertEquals(SessionEdit("你", "ㄐㄧ"), session.pick(0))

        assertEquals("ㄐㄧ", session.composing)
        assertEquals(listOf("機"), session.candidates.map { it.text })
        assertEquals(SessionEdit("機", ""), session.pick(0))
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
    fun finishCommitsRawWhenTheOnlyChoiceIsProvisional() {
        val lexicon = FakeLexicon(prefixes = mutableMapOf("ㄅ" to listOf("甲")))
        val session = session(lexicon)
        session.typeReading("ㄅ")
        assertTrue(session.candidates.single().provisional)

        assertEquals(SessionEdit("ㄅ", ""), session.finish())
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

        assertEquals(SessionEdit("甲", "ㄆㄛˋㄇㄛ"), session.pick(1))
        // Word-by-word correction offers the next word, not another sentence.
        assertEquals(listOf("乙"), session.candidates.map { it.text })
        assertFalse(session.candidates[0].provisional)

        // Any key ends word-by-word correction, and backspace keeps it ended.
        session.type("ㄅ")
        session.backspace()
        assertEquals("ㄆㄛˋㄇㄛ", session.composing)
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
}
