/*
 * Tests for UserDictionaryTransfer's default timestamps.
 */

package io.github.appleboblin.zhuyin

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDictionaryTransferClockTest {

    @Test
    fun importUsesTheGivenClockForDefaultTimes() {
        val jsonStore = InMemoryUserDictionaryStore()
        UserDictionaryTransfer.importText(
            jsonStore,
            """
            {
              "entries": [{"zhuyin": "ㄅ", "word": "字"}],
              "learning": [{"reading": "ㄅ", "word": "字", "count": 2}]
            }
            """.trimIndent(),
            clock = { 5_000L }
        )
        assertEquals(5_000L, jsonStore.allEntries().single().createdAt)
        assertEquals(5_000L, jsonStore.allEntries().single().updatedAt)
        assertEquals(5_000L, jsonStore.allLearning().single().updatedAt)

        val lineStore = InMemoryUserDictionaryStore()
        UserDictionaryTransfer.importText(lineStore, "ㄆ\t詞", clock = { 7_000L })
        assertEquals(7_000L, lineStore.allEntries().single().createdAt)
        assertEquals(7_000L, lineStore.allEntries().single().updatedAt)

        val streamStore = InMemoryUserDictionaryStore()
        UserDictionaryTransfer.import(
            streamStore,
            ByteArrayInputStream("[{\"zhuyin\": \"ㄇ\", \"word\": \"文\"}]".toByteArray()),
            clock = { 9_000L }
        )
        assertEquals(9_000L, streamStore.allEntries().single().createdAt)
        assertEquals(9_000L, streamStore.allEntries().single().updatedAt)
    }

    @Test
    fun importDefaultsToTheSystemClock() {
        val store = InMemoryUserDictionaryStore()

        val before = System.currentTimeMillis()
        UserDictionaryTransfer.importText(store, "ㄅ\t字")
        val after = System.currentTimeMillis()

        val entry = store.allEntries().single()
        assertTrue(entry.createdAt in before..after)
        assertTrue(entry.updatedAt in before..after)
    }
}
