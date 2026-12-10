/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package and split into a storage interface;
 * the Android code, the legacy "*" reading and mergeLegacyLearning are left
 * out, and the store takes a clock so tests control time.
 */

package io.github.appleboblin.zhuyin

import java.io.Closeable

data class UserDictionaryEntry(
    val id: Long,
    val zhuyin: String,
    val word: String,
    val createdAt: Long,
    val updatedAt: Long
)

data class CandidateLearningEntry(
    val reading: String,
    val word: String,
    val count: Int,
    val updatedAt: Long
)

data class DictionaryImportResult(
    val entries: Int,
    val learning: Int
)

/**
 * Storage for the user's own word list and for what the keyboard learns from
 * their picks. Calls are synchronous, as in Dynamic.
 */
interface UserDictionaryStore : Closeable {
    fun addEntry(zhuyin: String, word: String): Long

    fun updateEntry(id: Long, zhuyin: String, word: String): Boolean

    fun deleteEntry(entry: UserDictionaryEntry): Boolean

    fun search(query: String, limit: Int = DEFAULT_SEARCH_LIMIT): List<UserDictionaryEntry>

    fun entryCount(query: String): Int

    fun getCandidates(zhuyin: String): List<String>

    fun getCandidates(keys: List<String>): List<String>

    fun recordSelection(reading: String, word: String, increment: Int = 1)

    /**
     * Takes one count back from a learned selection, as [recordSelection] would
     * add it: the count floors at zero and the row that reaches it is removed.
     * A missing row or a blank reading or word changes nothing. The row keeps
     * its [CandidateLearningEntry.updatedAt] so an undo does not look like a
     * newer pick when counts tie.
     */
    fun unrecordSelection(reading: String, word: String)

    fun getLearning(): List<CandidateLearningEntry>

    /**
     * The learning rows whose reading starts with [prefix], newest first.
     * Rows that record what follows a word (the `@next:` readings) never
     * match, and a blank prefix returns nothing.
     */
    fun getLearningForReadingPrefix(prefix: String): List<CandidateLearningEntry>

    fun getLearningCounts(readings: List<String>): Map<String, Int>

    fun getLearnedCandidates(readings: List<String>): List<String>

    fun learningEntryCount(): Int

    fun clearLearning(): Int

    /** Every word-list entry, newest first: Dynamic's export order. */
    fun allEntries(): List<UserDictionaryEntry>

    /** Every learning row, newest first: Dynamic's export order. */
    fun allLearning(): List<CandidateLearningEntry>

    /**
     * Writes all records in one transaction, or none if anything fails.
     * Imported entries replace one with the same reading and word and keep
     * the file's timestamps; learning keeps the larger count and the later
     * [CandidateLearningEntry.updatedAt].
     */
    fun applyImport(
        entries: List<UserDictionaryEntry>,
        learning: List<CandidateLearningEntry>
    )

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 500

        /** Prefix of the learning rows that record the word after another word. */
        const val NEXT_WORD_READING_PREFIX = "@next:"
    }
}
