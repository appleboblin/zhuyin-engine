/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: the store's behaviour is
 * written once here as a contract that both the in-memory store in core and
 * the SQLite store in android run.
 */

package io.github.appleboblin.zhuyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.StringWriter

abstract class UserDictionaryStoreContract {

    /** Returns a fresh, empty store that reads time from [clock]. */
    abstract fun openStore(clock: () -> Long): UserDictionaryStore

    private fun <T> withStore(
        clock: TestClock = TestClock(),
        block: (UserDictionaryStore) -> T
    ): T = openStore(clock::now).use(block)

    @Test
    fun addEntryReplacesTheSameReadingAndWord() {
        val clock = TestClock()
        withStore(clock) { store ->
            val first = store.addEntry("  ㄋㄧˇ  ", "  你  ")
            val firstEntry = store.allEntries().single()
            assertEquals("ㄋㄧˇ", firstEntry.zhuyin)
            assertEquals("你", firstEntry.word)
            assertEquals(1_000L, firstEntry.createdAt)
            assertEquals(1_000L, firstEntry.updatedAt)

            clock.advance(10)
            val second = store.addEntry("ㄋㄧˇ", "你")

            assertNotEquals(first, second)
            assertEquals(1, store.entryCount(""))
            val replaced = store.allEntries().single()
            assertEquals(second, replaced.id)
            assertEquals(1_010L, replaced.createdAt)
            assertEquals(1_010L, replaced.updatedAt)
        }
    }

    @Test
    fun updateEntryChangesTheFieldsAndUpdatedAtOnly() {
        val clock = TestClock()
        withStore(clock) { store ->
            val id = store.addEntry("ㄋㄧˇ", "你")
            clock.advance(10)

            assertTrue(store.updateEntry(id, "  ㄋㄧ  ", "  泥  "))

            val updated = store.allEntries().single()
            assertEquals(id, updated.id)
            assertEquals("ㄋㄧ", updated.zhuyin)
            assertEquals("泥", updated.word)
            assertEquals(1_000L, updated.createdAt)
            assertEquals(1_010L, updated.updatedAt)
            assertFalse(store.updateEntry(9_999L, "ㄅ", "字"))
        }
    }

    @Test
    fun deleteEntryNeedsEveryFieldToStillMatch() {
        val clock = TestClock()
        withStore(clock) { store ->
            val id = store.addEntry("ㄋㄧˇ", "你")
            val original = store.allEntries().single()
            clock.advance(10)
            assertTrue(store.updateEntry(id, "ㄋㄧ", "泥"))
            val current = store.allEntries().single()

            assertFalse(store.deleteEntry(original))
            assertFalse(store.deleteEntry(current.copy(id = current.id + 1)))
            assertFalse(store.deleteEntry(current.copy(word = "你")))
            assertFalse(store.deleteEntry(current.copy(updatedAt = current.updatedAt - 1)))
            assertFalse(store.deleteEntry(current.copy(updatedAt = current.updatedAt + 1)))
            assertEquals(1, store.entryCount(""))

            assertTrue(store.deleteEntry(current))
            assertEquals(0, store.entryCount(""))
        }
    }

    @Test
    fun searchMatchesBothFieldsAndTreatsLikeWildcardsAsText() {
        withStore { store ->
            store.addEntry("ㄋㄧˇ", "你")
            store.addEntry("ㄋㄧ", "泥")
            store.addEntry("abc", "字母")
            store.addEntry("ㄅ", "ABCDEF")
            store.addEntry("100%", "百分")
            store.addEntry("a_b", "下橫")
            store.addEntry("a\\b", "反斜")

            assertEquals(listOf("泥", "你"), store.search("ㄋ").map { it.word })
            assertEquals(listOf("ABCDEF", "字母"), store.search("ABC").map { it.word })
            assertEquals(listOf("百分"), store.search("%").map { it.word })
            assertEquals(listOf("下橫"), store.search("_").map { it.word })
            assertEquals(listOf("反斜"), store.search("\\").map { it.word })

            assertEquals(7, store.entryCount(""))
            assertEquals(7, store.entryCount("   "))
            assertEquals(2, store.entryCount("ㄋ"))
            assertEquals(1, store.entryCount("%"))

            assertEquals(store.allEntries().take(2), store.search("", limit = 2))
            assertThrows(IllegalArgumentException::class.java) {
                store.search("", limit = 0)
            }
        }
    }

    @Test
    fun getCandidatesIsNewestFirstAndMergesKeysWithoutDuplicates() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.addEntry("ㄋㄧˇ", "你")
            clock.advance()
            store.addEntry("ㄋㄧˇ", "擬")
            clock.advance()
            store.addEntry("ㄋㄧ", "泥")
            clock.advance()
            store.addEntry("ㄋㄧ", "你")

            assertEquals(listOf("擬", "你"), store.getCandidates("ㄋㄧˇ"))
            assertEquals(listOf("你", "泥"), store.getCandidates("ㄋㄧ"))
            assertEquals(
                listOf("你", "泥", "擬"),
                store.getCandidates(listOf("ㄋㄧ", "ㄋㄧˇ", "ㄋㄧ"))
            )
            assertEquals(emptyList<String>(), store.getCandidates(emptyList()))
        }
    }

    @Test
    fun recordSelectionAddsCountsTrimsAndIgnoresInvalidCalls() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.recordSelection("  ㄋㄧˇ  ", "  你  ", 2)
            clock.advance()
            store.recordSelection("ㄋㄧˇ", "你", 3)

            val learning = store.getLearning().single()
            assertEquals("ㄋㄧˇ", learning.reading)
            assertEquals("你", learning.word)
            assertEquals(5, learning.count)
            assertEquals(1_001L, learning.updatedAt)

            store.recordSelection(" ", "你")
            store.recordSelection("ㄋㄧˇ", " ")
            store.recordSelection("ㄋㄧˇ", "你", 0)
            store.recordSelection("ㄋㄧˇ", "你", -1)
            assertEquals(1, store.learningEntryCount())
            assertEquals(5, store.getLearning().single().count)
        }
    }

    @Test
    fun unrecordSelectionDecrementsOneCountAndRemovesTheRowAtZero() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.recordSelection("  ㄋㄧˇ  ", "  妳  ", 2)
            val recorded = store.getLearning().single()
            assertEquals(2, recorded.count)

            clock.advance(10)
            store.unrecordSelection("ㄋㄧˇ", "妳")
            val decremented = store.getLearning().single()
            assertEquals(1, decremented.count)
            // Undoing the last record leaves the row's time alone: a decrement
            // must not look like a fresh pick when counts are compared.
            assertEquals(recorded.updatedAt, decremented.updatedAt)

            store.unrecordSelection(" ㄋㄧˇ ", " 妳 ")
            assertEquals(0, store.learningEntryCount())
        }
    }

    @Test
    fun unrecordSelectionIgnoresMissingRowsAndBlankKeys() {
        withStore { store ->
            store.recordSelection("ㄋㄧˇ", "妳")
            store.recordSelection("@next:你", "妳")

            store.unrecordSelection("ㄋㄧ", "妳")
            store.unrecordSelection(" ", "妳")
            store.unrecordSelection("ㄋㄧˇ", " ")
            assertEquals(2, store.learningEntryCount())

            store.unrecordSelection("ㄋㄧˇ", "妳")
            val remaining = store.getLearning().single()
            assertEquals("@next:你", remaining.reading)
            assertEquals("妳", remaining.word)
            assertEquals(1, remaining.count)

            // A row that is already gone stays gone.
            store.unrecordSelection("ㄋㄧˇ", "妳")
            assertEquals(1, store.learningEntryCount())
        }
    }

    @Test
    fun learningCountsSumAcrossReadings() {
        withStore { store ->
            store.recordSelection("ㄋㄧˇ", "你", 2)
            store.recordSelection("ㄋㄧ", "你", 3)
            store.recordSelection("ㄋㄧˇ", "泥", 1)

            assertEquals(
                mapOf("你" to 5, "泥" to 1),
                store.getLearningCounts(listOf("ㄋㄧˇ", "ㄋㄧ"))
            )
            assertEquals(
                mapOf("你" to 2, "泥" to 1),
                store.getLearningCounts(listOf("ㄋㄧˇ"))
            )
            assertEquals(
                mapOf("你" to 2, "泥" to 1),
                store.getLearningCounts(listOf("ㄋㄧˇ", "ㄋㄧˇ"))
            )
            assertEquals(emptyMap<String, Int>(), store.getLearningCounts(emptyList()))
            assertEquals(emptyMap<String, Int>(), store.getLearningCounts(listOf(" ", "")))
        }
    }

    @Test
    fun learnedCandidatesSortBySummedCountThenUpdatedAtThenWord() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.recordSelection("r1", "你", 1)
            clock.advance(100)
            store.recordSelection("r2", "你", 4)
            store.recordSelection("r2", "泥", 5)
            clock.advance(100)
            store.recordSelection("r1", "好", 5)

            assertEquals(listOf("好", "你", "泥"), store.getLearnedCandidates(listOf("r1", "r2")))
            assertEquals(listOf("泥", "你"), store.getLearnedCandidates(listOf("r2")))
            assertEquals(emptyList<String>(), store.getLearnedCandidates(emptyList()))
            assertEquals(emptyList<String>(), store.getLearnedCandidates(listOf(" ")))
        }
    }

    @Test
    fun learningForReadingPrefixReturnsOnlyThatPrefixAndNeverNextWordKeys() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.recordSelection("ㄨㄛˇ", "我", 2)
            clock.advance()
            store.recordSelection("ㄨㄛˇㄇㄣˊ", "我們", 3)
            clock.advance()
            store.recordSelection("ㄨㄛ", "窩", 4)
            clock.advance()
            store.recordSelection("ㄋㄧˇ", "你", 5)
            clock.advance()
            store.recordSelection("@next:你", "好", 6)
            clock.advance()
            store.recordSelection("@next:我", "想", 7)

            val wo = store.getLearningForReadingPrefix("ㄨㄛ")
            assertEquals(listOf("窩", "我們", "我"), wo.map { it.word })
            assertEquals(listOf(4, 3, 2), wo.map { it.count })
            assertEquals(
                listOf("我們"),
                store.getLearningForReadingPrefix("ㄨㄛˇㄇ").map { it.word }
            )
            assertEquals(
                emptyList<CandidateLearningEntry>(),
                store.getLearningForReadingPrefix("@next:")
            )
            assertEquals(
                emptyList<CandidateLearningEntry>(),
                store.getLearningForReadingPrefix("@")
            )
            assertEquals(
                emptyList<CandidateLearningEntry>(),
                store.getLearningForReadingPrefix("")
            )
            assertEquals(
                emptyList<CandidateLearningEntry>(),
                store.getLearningForReadingPrefix("   ")
            )
            assertEquals(
                emptyList<CandidateLearningEntry>(),
                store.getLearningForReadingPrefix("ㄅ")
            )
        }
    }

    @Test
    fun clearLearningEmptiesLearningButKeepsEntries() {
        withStore { store ->
            store.addEntry("ㄋㄧˇ", "你")
            store.recordSelection("ㄋㄧˇ", "你")
            store.recordSelection("ㄋㄧ", "泥")

            assertEquals(2, store.clearLearning())
            assertEquals(0, store.learningEntryCount())
            assertEquals(1, store.entryCount(""))
        }
    }

    @Test
    fun allEntriesAndLearningUseNewestFirstOrder() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.addEntry("ㄅ", "字")
            clock.advance()
            store.addEntry("ㄆ", "詞")
            assertEquals(listOf("詞", "字"), store.allEntries().map { it.word })

            clock.advance()
            store.recordSelection("ㄅ", "字")
            clock.advance()
            store.recordSelection("ㄆ", "詞")
            assertEquals(listOf("詞", "字"), store.allLearning().map { it.word })
        }
    }

    @Test
    fun applyImportReplacesEntriesMergesLearningAndKeepsFileTimes() {
        withStore { store ->
            store.applyImport(
                entries = listOf(
                    UserDictionaryEntry(0, "ㄋㄧˇ", "你", createdAt = 100, updatedAt = 200)
                ),
                learning = listOf(
                    CandidateLearningEntry("ㄋㄧˇ", "你", count = 3, updatedAt = 300)
                )
            )

            val entry = store.allEntries().single()
            assertEquals("ㄋㄧˇ", entry.zhuyin)
            assertEquals("你", entry.word)
            assertEquals(100L, entry.createdAt)
            assertEquals(200L, entry.updatedAt)
            val learning = store.getLearning().single()
            assertEquals(3, learning.count)
            assertEquals(300L, learning.updatedAt)

            store.applyImport(
                entries = listOf(
                    UserDictionaryEntry(0, "ㄋㄧˇ", "你", createdAt = 50, updatedAt = 150)
                ),
                // The larger count comes first, so a last-row-wins merge would lower it.
                learning = listOf(
                    CandidateLearningEntry("ㄋㄧˇ", "你", count = 5, updatedAt = 400),
                    CandidateLearningEntry("ㄋㄧˇ", "你", count = 2, updatedAt = 250)
                )
            )

            assertEquals(1, store.entryCount(""))
            val replaced = store.allEntries().single()
            assertEquals(50L, replaced.createdAt)
            assertEquals(150L, replaced.updatedAt)
            val merged = store.getLearning().single()
            assertEquals(5, merged.count)
            assertEquals(400L, merged.updatedAt)
        }
    }

    @Test
    fun applyImportWritesNothingWhenAnEntryFailsPartway() {
        withStore { store ->
            store.addEntry("ㄅ", "字")
            store.recordSelection("ㄅ", "字", 2)
            val entriesBefore = store.allEntries()
            val learningBefore = store.allLearning()

            assertThrows(IllegalArgumentException::class.java) {
                store.applyImport(
                    entries = listOf(
                        UserDictionaryEntry(0, "ㄋㄧˇ", "你", 10, 20),
                        UserDictionaryEntry(0, "ㄅ".repeat(257), "字", 10, 20)
                    ),
                    learning = listOf(
                        CandidateLearningEntry("ㄋㄧˇ", "你", 3, 30)
                    )
                )
            }

            assertEquals(entriesBefore, store.allEntries())
            assertEquals(learningBefore, store.allLearning())
        }
    }

    @Test
    fun exportWritesDynamicShapeWithIndentAndOptionalLearning() {
        val clock = TestClock()
        withStore(clock) { store ->
            store.addEntry("ㄋㄧˇ", "你")
            clock.advance(1_000)
            store.recordSelection("ㄋㄧˇ", "你", 3)

            val withLearning = StringWriter()
            UserDictionaryTransfer.export(store, withLearning, includeLearning = true)
            assertEquals(
                """
                {
                  "version": 2,
                  "entries": [
                    {
                      "zhuyin": "ㄋㄧˇ",
                      "word": "你",
                      "createdAt": 1000,
                      "updatedAt": 1000
                    }
                  ],
                  "learning": [
                    {
                      "reading": "ㄋㄧˇ",
                      "word": "你",
                      "count": 3,
                      "updatedAt": 2000
                    }
                  ]
                }
                """.trimIndent(),
                withLearning.toString()
            )

            val withoutLearning = StringWriter()
            UserDictionaryTransfer.export(store, withoutLearning)
            assertEquals(
                """
                {
                  "version": 2,
                  "entries": [
                    {
                      "zhuyin": "ㄋㄧˇ",
                      "word": "你",
                      "createdAt": 1000,
                      "updatedAt": 1000
                    }
                  ]
                }
                """.trimIndent(),
                withoutLearning.toString()
            )
        }
    }

    @Test
    fun exportImportRoundTripKeepsEntriesAndLearning() {
        val clock = TestClock()
        withStore(clock) { source ->
            source.addEntry("ㄋㄧˇ", "你")
            clock.advance()
            source.addEntry("ㄅ", "字")
            clock.advance()
            source.recordSelection("ㄋㄧˇ", "你", 3)
            clock.advance()
            source.recordSelection("ㄅ", "字", 1)

            val exported = StringWriter()
            UserDictionaryTransfer.export(source, exported, includeLearning = true)

            openStore(TestClock()::now).use { target ->
                val result = UserDictionaryTransfer.importText(target, exported.toString())

                assertEquals(2, result.entries)
                assertEquals(2, result.learning)
                assertEquals(
                    source.allEntries().map { it.copy(id = 0) },
                    target.allEntries().map { it.copy(id = 0) }
                )
                assertEquals(source.allLearning(), target.allLearning())

                val reExported = StringWriter()
                UserDictionaryTransfer.export(target, reExported, includeLearning = true)
                assertEquals(exported.toString(), reExported.toString())
            }
        }
    }

    @Test
    fun exportImportRoundTripWithoutLearningCopiesOnlyEntries() {
        withStore { source ->
            source.addEntry("ㄋㄧˇ", "你")
            source.recordSelection("ㄋㄧˇ", "你", 3)

            val exported = StringWriter()
            UserDictionaryTransfer.export(source, exported, includeLearning = false)

            openStore(TestClock()::now).use { target ->
                val result = UserDictionaryTransfer.importText(target, exported.toString())

                assertEquals(1, result.entries)
                assertEquals(0, result.learning)
                assertEquals(0, target.learningEntryCount())
                assertEquals(
                    source.allEntries().map { it.copy(id = 0) },
                    target.allEntries().map { it.copy(id = 0) }
                )
            }
        }
    }

    @Test
    fun importReadsDynamicExportShapeIncludingLearningWithoutUpdatedAt() {
        withStore { store ->
            val fixture = """
                {
                  "version": 2,
                  "entries": [
                    {"zhuyin": "ㄋㄧˇ", "word": "你", "createdAt": 1000, "updatedAt": 2000},
                    {"zhuyin": "ㄅ", "word": "字"}
                  ],
                  "learning": [
                    {"reading": "ㄋㄧˇ", "word": "你", "count": 4},
                    {"reading": "ㄅ", "word": "字", "count": 0},
                    {"reading": "ㄅ", "word": "字", "count": -1}
                  ]
                }
            """.trimIndent()

            val result = UserDictionaryTransfer.importText(store, fixture)

            assertEquals(2, result.entries)
            assertEquals(1, result.learning)
            val entries = store.allEntries().associateBy { it.word }
            assertEquals(1_000L, entries.getValue("你").createdAt)
            assertEquals(2_000L, entries.getValue("你").updatedAt)
            assertTrue(entries.getValue("字").createdAt > 0)
            assertEquals(entries.getValue("字").createdAt, entries.getValue("字").updatedAt)
            val learning = store.allLearning().single()
            assertEquals("ㄋㄧˇ", learning.reading)
            assertEquals("你", learning.word)
            assertEquals(4, learning.count)
            assertTrue(learning.updatedAt > 0)
        }
    }

    @Test
    fun importReadsBareArrayAndConvertsNumbersAndBooleansToText() {
        withStore { store ->
            val result = UserDictionaryTransfer.importText(
                store,
                """
                [
                  {"zhuyin": 123, "word": true},
                  {"zhuyin": {"x": 1}, "word": "字"},
                  {"zhuyin": "ㄅ", "word": [1]},
                  {"zhuyin": null, "word": "字"},
                  {"zhuyin": "ㄆ", "word": "詞", "createdAt": 10, "updatedAt": 20}
                ]
                """.trimIndent()
            )

            assertEquals(2, result.entries)
            val entries = store.allEntries().associateBy { it.zhuyin }
            assertEquals("true", entries.getValue("123").word)
            assertEquals(10L, entries.getValue("ㄆ").createdAt)
            assertEquals(20L, entries.getValue("ㄆ").updatedAt)
        }
    }

    @Test
    fun importReadsTextLinesWithCommentsTabsAndCommas() {
        withStore { store ->
            val result = UserDictionaryTransfer.importText(
                store,
                """
                # comment with a tab	and a comma,
                ㄋㄧˇ	你

                ㄅ,字
                ㄆ,詞,更多
                line without a separator
                """.trimIndent()
            )

            assertEquals(3, result.entries)
            assertEquals(
                listOf("ㄋㄧˇ" to "你", "ㄅ" to "字", "ㄆ" to "詞,更多"),
                store.allEntries().sortedBy { it.id }.map { it.zhuyin to it.word }
            )
        }
    }

    @Test
    fun importStripsOneBomAndRejectsInvalidUtf8() {
        withStore { store ->
            UserDictionaryTransfer.importText(
                store,
                "\uFEFF[{\"zhuyin\": \"ㄅ\", \"word\": \"字\", \"createdAt\": 1, \"updatedAt\": 2}]"
            )
            assertEquals(1, store.entryCount(""))

            UserDictionaryTransfer.import(
                store,
                "\uFEFF[{\"zhuyin\": \"ㄆ\", \"word\": \"詞\", \"createdAt\": 1, \"updatedAt\": 2}]"
                    .byteInputStream()
            )
            assertEquals(2, store.entryCount(""))

            val failure = assertThrows(IllegalArgumentException::class.java) {
                UserDictionaryTransfer.import(
                    store,
                    ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28))
                )
            }
            assertTrue(failure.message.orEmpty().contains("UTF-8"))
            assertEquals(2, store.entryCount(""))
        }
    }

    @Test
    fun importRejectsAStreamOverSixteenMegabytes() {
        withStore { store ->
            val bytes = ByteArray(16 * 1024 * 1024 + 1) { 'a'.code.toByte() }

            val failure = assertThrows(IllegalArgumentException::class.java) {
                UserDictionaryTransfer.import(store, ByteArrayInputStream(bytes))
            }

            assertTrue(failure.message.orEmpty().contains("16 MB"))
            assertEquals(0, store.entryCount(""))
        }
    }

    @Test
    fun importRejectsOverTheRecordLimitWithoutWriting() {
        withStore { store ->
            val lines = buildString {
                repeat(50_001) { append("ㄅ\t字\n") }
            }
            assertThrows(IllegalArgumentException::class.java) {
                UserDictionaryTransfer.importText(store, lines)
            }
            assertEquals(0, store.entryCount(""))

            val json = buildString {
                append("{\"entries\":[")
                repeat(50_001) { index ->
                    if (index > 0) append(',')
                    append("{}")
                }
                append("]}")
            }
            assertThrows(IllegalArgumentException::class.java) {
                UserDictionaryTransfer.importText(store, json)
            }
            assertEquals(0, store.entryCount(""))
        }
    }

    @Test
    fun importRollsBackEverythingWhenAFieldIsTooLong() {
        withStore { store ->
            store.addEntry("ㄅ", "字")
            val entriesBefore = store.allEntries()
            val tooLong = "ㄅ".repeat(257)

            val failure = assertThrows(IllegalArgumentException::class.java) {
                UserDictionaryTransfer.importText(
                    store,
                    """
                    {
                      "entries": [
                        {"zhuyin": "ㄋㄧˇ", "word": "你"},
                        {"zhuyin": "$tooLong", "word": "字"}
                      ]
                    }
                    """.trimIndent()
                )
            }

            assertTrue(failure.message.orEmpty().contains("注音"))
            assertEquals(entriesBefore, store.allEntries())
            assertEquals(0, store.learningEntryCount())
        }
    }

    @Test
    fun importOfEmptyTextDoesNothing() {
        withStore { store ->
            assertEquals(
                DictionaryImportResult(0, 0),
                UserDictionaryTransfer.importText(store, "   ")
            )
            assertEquals(
                DictionaryImportResult(0, 0),
                UserDictionaryTransfer.importText(store, "\uFEFF\n")
            )
            assertEquals(0, store.entryCount(""))
        }
    }
}
