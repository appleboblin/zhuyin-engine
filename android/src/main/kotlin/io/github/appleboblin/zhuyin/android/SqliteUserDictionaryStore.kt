/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved to the
 * io.github.appleboblin.zhuyin.android package, the class is named
 * SqliteUserDictionaryStore and its word-list database starts at version 2,
 * and the import/export, JSON and search-policy code moved to core and their own
 * files. It implements the core UserDictionaryStore interface, keeps the
 * file timestamps on import, takes a clock, and leaves out the legacy "*"
 * reading and mergeLegacyLearning. The learned picks now live in their own
 * database file so a backup of the word list can leave them out; opening an
 * older single-file database moves them and drops the old table.
 */

package io.github.appleboblin.zhuyin.android

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.appleboblin.zhuyin.CandidateLearningEntry
import io.github.appleboblin.zhuyin.UserDictionaryEntry
import io.github.appleboblin.zhuyin.UserDictionaryImportPolicy
import io.github.appleboblin.zhuyin.UserDictionaryStore

class SqliteUserDictionaryStore(
    context: Context,
    name: String = DATABASE_NAME,
    private val clock: () -> Long = System::currentTimeMillis,
    learningName: String = defaultLearningDatabaseName(name)
) : SQLiteOpenHelper(context.applicationContext, name, null, DATABASE_VERSION),
    UserDictionaryStore {

    private val learningHelper = LearningDatabaseHelper(context.applicationContext, learningName)

    init {
        // Open the word-list database now: its upgrade moves any old learning
        // rows before the first learning call can use the new file.
        migrateLearningToOwnDatabase(writableDatabase)
    }

    override fun onCreate(db: SQLiteDatabase) {
        // Two helpers can open a new file at once and both run onCreate, so
        // every create here must be safe to repeat (issue #29).
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_NAME (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_ZHUYIN TEXT NOT NULL,
                $COL_WORD TEXT NOT NULL,
                $COL_CREATED_AT INTEGER NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL,
                UNIQUE($COL_ZHUYIN, $COL_WORD)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_user_dict_zhuyin ON $TABLE_NAME($COL_ZHUYIN)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_user_dict_word ON $TABLE_NAME($COL_WORD)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) migrateLearningToOwnDatabase(db)
    }

    /**
     * Moves any learning rows left in the word-list database, then drops its
     * old table. Copying into a row that already exists keeps the larger count
     * and the later time instead of adding counts, so a crash after the copy
     * but before the drop is safe to retry. The copy and the drop each run in
     * a transaction.
     */
    private fun migrateLearningToOwnDatabase(wordListDb: SQLiteDatabase) {
        if (!tableExists(wordListDb, LEARNING_TABLE_NAME)) return

        val oldRows = readLegacyLearning(wordListDb)
        if (oldRows.isNotEmpty()) {
            val learningDb = learningHelper.writableDatabase
            learningDb.beginTransaction()
            try {
                oldRows.forEach { entry ->
                    mergeLearningEntry(
                        learningDb,
                        entry.reading,
                        entry.word,
                        entry.count,
                        entry.updatedAt
                    )
                }
                learningDb.setTransactionSuccessful()
            } finally {
                learningDb.endTransaction()
            }
        }

        val ownsTransaction = !wordListDb.inTransaction()
        if (ownsTransaction) wordListDb.beginTransaction()
        try {
            wordListDb.execSQL("DROP TABLE IF EXISTS $LEARNING_TABLE_NAME")
            if (ownsTransaction) wordListDb.setTransactionSuccessful()
        } finally {
            if (ownsTransaction) wordListDb.endTransaction()
        }
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table)
        ).use { cursor -> cursor.moveToFirst() }

    private fun readLegacyLearning(db: SQLiteDatabase): List<CandidateLearningEntry> {
        val rows = mutableListOf<CandidateLearningEntry>()
        db.query(
            LEARNING_TABLE_NAME,
            arrayOf(COL_READING, COL_WORD, COL_COUNT, COL_UPDATED_AT),
            null,
            null,
            null,
            null,
            null
        ).use { cursor ->
            val readingIndex = cursor.getColumnIndexOrThrow(COL_READING)
            val wordIndex = cursor.getColumnIndexOrThrow(COL_WORD)
            val countIndex = cursor.getColumnIndexOrThrow(COL_COUNT)
            val updatedIndex = cursor.getColumnIndexOrThrow(COL_UPDATED_AT)
            while (cursor.moveToNext()) {
                rows.add(
                    CandidateLearningEntry(
                        reading = cursor.getString(readingIndex),
                        word = cursor.getString(wordIndex),
                        count = cursor.getInt(countIndex),
                        updatedAt = cursor.getLong(updatedIndex)
                    )
                )
            }
        }
        return rows
    }

    override fun addEntry(zhuyin: String, word: String): Long {
        val (cleanZhuyin, cleanWord) = UserDictionaryImportPolicy.validatedEntry(zhuyin, word)

        val now = clock()
        val values = ContentValues().apply {
            put(COL_ZHUYIN, cleanZhuyin)
            put(COL_WORD, cleanWord)
            put(COL_CREATED_AT, now)
            put(COL_UPDATED_AT, now)
        }
        return writableDatabase.insertWithOnConflict(
            TABLE_NAME,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    override fun updateEntry(id: Long, zhuyin: String, word: String): Boolean {
        val (cleanZhuyin, cleanWord) = UserDictionaryImportPolicy.validatedEntry(zhuyin, word)

        val values = ContentValues().apply {
            put(COL_ZHUYIN, cleanZhuyin)
            put(COL_WORD, cleanWord)
            put(COL_UPDATED_AT, clock())
        }
        return writableDatabase.update(TABLE_NAME, values, "$COL_ID = ?", arrayOf(id.toString())) > 0
    }

    override fun deleteEntry(entry: UserDictionaryEntry): Boolean =
        writableDatabase.delete(
            TABLE_NAME,
            "$COL_ID = ? AND $COL_ZHUYIN = ? AND $COL_WORD = ? AND $COL_UPDATED_AT = ?",
            arrayOf(
                entry.id.toString(),
                entry.zhuyin,
                entry.word,
                entry.updatedAt.toString()
            )
        ) > 0

    override fun search(query: String, limit: Int): List<UserDictionaryEntry> {
        require(limit > 0) { "顯示筆數必須大於 0" }
        val search = UserDictionarySearchPolicy.build(query, COL_ZHUYIN, COL_WORD)
        return readEntries(
            search?.selection,
            search?.args,
            "$COL_UPDATED_AT DESC, $COL_ID DESC",
            limit.toString()
        )
    }

    override fun entryCount(query: String): Int {
        val search = UserDictionarySearchPolicy.build(query, COL_ZHUYIN, COL_WORD)
        val count = if (search == null) {
            DatabaseUtils.queryNumEntries(readableDatabase, TABLE_NAME)
        } else {
            readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM $TABLE_NAME WHERE ${search.selection}",
                search.args
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
        }
        return count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    override fun getCandidates(zhuyin: String): List<String> =
        readEntries("$COL_ZHUYIN = ?", arrayOf(zhuyin), "$COL_UPDATED_AT DESC, $COL_ID DESC")
            .map { it.word }

    override fun getCandidates(keys: List<String>): List<String> {
        val merged = mutableListOf<String>()
        for (key in keys) {
            getCandidates(key).forEach { word ->
                if (word !in merged) merged.add(word)
            }
        }
        return merged
    }

    override fun recordSelection(reading: String, word: String, increment: Int) {
        val cleanReading = reading.trim()
        val cleanWord = word.trim()
        if (cleanReading.isEmpty() || cleanWord.isEmpty() || increment <= 0) return

        val now = clock()
        val db = learningDatabase
        db.beginTransaction()
        try {
            val initialValues = ContentValues().apply {
                put(COL_READING, cleanReading)
                put(COL_WORD, cleanWord)
                put(COL_COUNT, 0)
                put(COL_UPDATED_AT, now)
            }
            db.insertWithOnConflict(
                LEARNING_TABLE_NAME,
                null,
                initialValues,
                SQLiteDatabase.CONFLICT_IGNORE
            )
            db.execSQL(
                "UPDATE $LEARNING_TABLE_NAME " +
                    "SET $COL_COUNT = MIN($COL_COUNT + ?, $MAX_LEARNING_COUNT), " +
                    "$COL_UPDATED_AT = ? " +
                    "WHERE $COL_READING = ? AND $COL_WORD = ?",
                arrayOf<Any>(increment, now, cleanReading, cleanWord)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun unrecordSelection(reading: String, word: String) {
        val cleanReading = reading.trim()
        val cleanWord = word.trim()
        if (cleanReading.isEmpty() || cleanWord.isEmpty()) return

        val db = learningDatabase
        db.beginTransaction()
        try {
            // Remove the last count first; decrementing it first would leave a
            // row at one that this delete then removes.
            db.delete(
                LEARNING_TABLE_NAME,
                "$COL_READING = ? AND $COL_WORD = ? AND $COL_COUNT <= 1",
                arrayOf(cleanReading, cleanWord)
            )
            db.execSQL(
                "UPDATE $LEARNING_TABLE_NAME SET $COL_COUNT = $COL_COUNT - 1 " +
                    "WHERE $COL_READING = ? AND $COL_WORD = ? AND $COL_COUNT > 1",
                arrayOf<Any>(cleanReading, cleanWord)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun getLearning(): List<CandidateLearningEntry> = allLearning()

    override fun getLearningForReadingPrefix(prefix: String): List<CandidateLearningEntry> {
        if (prefix.isBlank()) return emptyList()

        return readLearning(
            "$COL_READING >= ? AND $COL_READING < ? AND $COL_READING NOT LIKE ?",
            arrayOf(
                prefix,
                prefix + '\uFFFF',
                "${UserDictionaryStore.NEXT_WORD_READING_PREFIX}%"
            ),
            "$COL_UPDATED_AT DESC, $COL_READING, $COL_WORD"
        )
    }

    override fun getLearningCounts(readings: List<String>): Map<String, Int> {
        val selectedReadings = readings.filter { it.isNotBlank() }.distinct()
        if (selectedReadings.isEmpty()) return emptyMap()

        val placeholders = selectedReadings.joinToString(",") { "?" }
        val result = mutableMapOf<String, Int>()
        learningDatabase.query(
            LEARNING_TABLE_NAME,
            arrayOf(COL_WORD, COL_COUNT),
            "$COL_READING IN ($placeholders)",
            selectedReadings.toTypedArray(),
            null,
            null,
            null
        ).use { cursor ->
            val wordIndex = cursor.getColumnIndexOrThrow(COL_WORD)
            val countIndex = cursor.getColumnIndexOrThrow(COL_COUNT)
            while (cursor.moveToNext()) {
                val word = cursor.getString(wordIndex)
                val combined = (result[word]?.toLong() ?: 0L) + cursor.getInt(countIndex)
                result[word] = combined.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return result
    }

    override fun getLearnedCandidates(readings: List<String>): List<String> {
        val selectedReadings = readings.filter { it.isNotBlank() }.distinct()
        if (selectedReadings.isEmpty()) return emptyList()

        data class Aggregate(val count: Long, val updatedAt: Long)

        val placeholders = selectedReadings.joinToString(",") { "?" }
        val aggregates = mutableMapOf<String, Aggregate>()
        learningDatabase.query(
            LEARNING_TABLE_NAME,
            arrayOf(COL_WORD, COL_COUNT, COL_UPDATED_AT),
            "$COL_READING IN ($placeholders)",
            selectedReadings.toTypedArray(),
            null,
            null,
            null
        ).use { cursor ->
            val wordIndex = cursor.getColumnIndexOrThrow(COL_WORD)
            val countIndex = cursor.getColumnIndexOrThrow(COL_COUNT)
            val updatedIndex = cursor.getColumnIndexOrThrow(COL_UPDATED_AT)
            while (cursor.moveToNext()) {
                val word = cursor.getString(wordIndex)
                val previous = aggregates[word]
                aggregates[word] = Aggregate(
                    count = ((previous?.count ?: 0L) + cursor.getInt(countIndex))
                        .coerceAtMost(Int.MAX_VALUE.toLong()),
                    updatedAt = maxOf(previous?.updatedAt ?: 0L, cursor.getLong(updatedIndex))
                )
            }
        }
        return aggregates.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Aggregate>> { it.value.count }
                    .thenByDescending { it.value.updatedAt }
                    .thenBy { it.key }
            )
            .map { it.key }
    }

    override fun learningEntryCount(): Int =
        DatabaseUtils.queryNumEntries(learningDatabase, LEARNING_TABLE_NAME)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    override fun clearLearning(): Int = learningDatabase.delete(LEARNING_TABLE_NAME, null, null)

    override fun allEntries(): List<UserDictionaryEntry> =
        readEntries(null, null, "$COL_UPDATED_AT DESC, $COL_ID DESC")

    override fun allLearning(): List<CandidateLearningEntry> =
        readLearning(null, null, "$COL_UPDATED_AT DESC, $COL_READING, $COL_WORD")

    private fun readLearning(
        selection: String?,
        selectionArgs: Array<String>?,
        orderBy: String
    ): List<CandidateLearningEntry> {
        val result = mutableListOf<CandidateLearningEntry>()
        learningDatabase.query(
            LEARNING_TABLE_NAME,
            arrayOf(COL_READING, COL_WORD, COL_COUNT, COL_UPDATED_AT),
            selection,
            selectionArgs,
            null,
            null,
            orderBy
        ).use { cursor ->
            val readingIndex = cursor.getColumnIndexOrThrow(COL_READING)
            val wordIndex = cursor.getColumnIndexOrThrow(COL_WORD)
            val countIndex = cursor.getColumnIndexOrThrow(COL_COUNT)
            val updatedIndex = cursor.getColumnIndexOrThrow(COL_UPDATED_AT)
            while (cursor.moveToNext()) {
                result.add(
                    CandidateLearningEntry(
                        reading = cursor.getString(readingIndex),
                        word = cursor.getString(wordIndex),
                        count = cursor.getInt(countIndex),
                        updatedAt = cursor.getLong(updatedIndex)
                    )
                )
            }
        }
        return result
    }

    override fun applyImport(
        entries: List<UserDictionaryEntry>,
        learning: List<CandidateLearningEntry>
    ) {
        // Check every record before either file changes, so a rejected record
        // leaves both the word list and the learning file as they were.
        val cleanEntries = entries.map { entry ->
            val (zhuyin, word) = UserDictionaryImportPolicy.validatedEntry(
                entry.zhuyin,
                entry.word
            )
            ImportedEntry(zhuyin, word, entry.createdAt, entry.updatedAt)
        }
        val cleanLearning = learning.map { entry ->
            val (reading, word) = UserDictionaryImportPolicy.validatedEntry(
                entry.reading,
                entry.word
            )
            ImportedLearning(reading, word, entry.count, entry.updatedAt)
        }

        val wordListDb = writableDatabase
        wordListDb.beginTransaction()
        try {
            cleanEntries.forEach { entry ->
                insertImportedEntry(
                    wordListDb,
                    entry.zhuyin,
                    entry.word,
                    entry.createdAt,
                    entry.updatedAt
                )
            }
            wordListDb.setTransactionSuccessful()
        } finally {
            wordListDb.endTransaction()
        }

        val learningDb = learningDatabase
        learningDb.beginTransaction()
        try {
            cleanLearning.forEach { entry ->
                mergeLearningEntry(
                    learningDb,
                    entry.reading,
                    entry.word,
                    entry.count,
                    entry.updatedAt
                )
            }
            learningDb.setTransactionSuccessful()
        } finally {
            learningDb.endTransaction()
        }
    }

    private fun insertImportedEntry(
        db: SQLiteDatabase,
        zhuyin: String,
        word: String,
        createdAt: Long,
        updatedAt: Long
    ) {
        val values = ContentValues().apply {
            put(COL_ZHUYIN, zhuyin)
            put(COL_WORD, word)
            put(COL_CREATED_AT, createdAt)
            put(COL_UPDATED_AT, updatedAt)
        }
        db.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun mergeLearningEntry(
        db: SQLiteDatabase,
        reading: String,
        word: String,
        count: Int,
        updatedAt: Long
    ) {
        val initialValues = ContentValues().apply {
            put(COL_READING, reading)
            put(COL_WORD, word)
            put(COL_COUNT, count)
            put(COL_UPDATED_AT, updatedAt)
        }
        db.insertWithOnConflict(
            LEARNING_TABLE_NAME,
            null,
            initialValues,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        db.execSQL(
            "UPDATE $LEARNING_TABLE_NAME " +
                "SET $COL_COUNT = MAX($COL_COUNT, ?), " +
                "$COL_UPDATED_AT = MAX($COL_UPDATED_AT, ?) " +
                "WHERE $COL_READING = ? AND $COL_WORD = ?",
            arrayOf<Any>(count, updatedAt, reading, word)
        )
    }

    private fun readEntries(
        selection: String?,
        selectionArgs: Array<String>?,
        orderBy: String,
        limit: String? = null
    ): List<UserDictionaryEntry> {
        val result = mutableListOf<UserDictionaryEntry>()
        readableDatabase.query(
            TABLE_NAME,
            arrayOf(COL_ID, COL_ZHUYIN, COL_WORD, COL_CREATED_AT, COL_UPDATED_AT),
            selection,
            selectionArgs,
            null,
            null,
            orderBy,
            limit
        ).use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(COL_ID)
            val zhuyinIndex = cursor.getColumnIndexOrThrow(COL_ZHUYIN)
            val wordIndex = cursor.getColumnIndexOrThrow(COL_WORD)
            val createdIndex = cursor.getColumnIndexOrThrow(COL_CREATED_AT)
            val updatedIndex = cursor.getColumnIndexOrThrow(COL_UPDATED_AT)
            while (cursor.moveToNext()) {
                result.add(
                    UserDictionaryEntry(
                        id = cursor.getLong(idIndex),
                        zhuyin = cursor.getString(zhuyinIndex),
                        word = cursor.getString(wordIndex),
                        createdAt = cursor.getLong(createdIndex),
                        updatedAt = cursor.getLong(updatedIndex)
                    )
                )
            }
        }
        return result
    }

    override fun close() {
        try {
            learningHelper.close()
        } finally {
            super.close()
        }
    }

    private val learningDatabase: SQLiteDatabase
        get() = learningHelper.writableDatabase

    private data class ImportedEntry(
        val zhuyin: String,
        val word: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    private data class ImportedLearning(
        val reading: String,
        val word: String,
        val count: Int,
        val updatedAt: Long
    )

    private class LearningDatabaseHelper(
        context: Context,
        name: String
    ) : SQLiteOpenHelper(context, name, null, LEARNING_DATABASE_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            // Safe to run twice, for the same reason as the word-list one.
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $LEARNING_TABLE_NAME (
                    $COL_READING TEXT NOT NULL,
                    $COL_WORD TEXT NOT NULL,
                    $COL_COUNT INTEGER NOT NULL DEFAULT 0,
                    $COL_UPDATED_AT INTEGER NOT NULL,
                    PRIMARY KEY($COL_READING, $COL_WORD)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_candidate_learning_updated " +
                    "ON $LEARNING_TABLE_NAME($COL_UPDATED_AT DESC)"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    companion object {
        const val DATABASE_NAME = "zhuyin_user_dictionary.db"
        const val LEARNING_DATABASE_NAME = "zhuyin_learning.db"

        /**
         * The learning file used when the caller only names the word-list file.
         * The default word list maps to [LEARNING_DATABASE_NAME]; any other name
         * gets "_learning" before its extension, so two word lists never share
         * learning.
         */
        fun defaultLearningDatabaseName(wordListName: String): String =
            if (wordListName == DATABASE_NAME) {
                LEARNING_DATABASE_NAME
            } else {
                wordListName.removeSuffix(".db") + "_learning.db"
            }

        private const val DATABASE_VERSION = 2
        private const val LEARNING_DATABASE_VERSION = 1
        private const val TABLE_NAME = "user_dictionary"
        private const val LEARNING_TABLE_NAME = "candidate_learning"
        private const val COL_ID = "_id"
        private const val COL_ZHUYIN = "zhuyin"
        private const val COL_READING = "reading"
        private const val COL_WORD = "word"
        private const val COL_COUNT = "selection_count"
        private const val COL_CREATED_AT = "created_at"
        private const val COL_UPDATED_AT = "updated_at"
        private const val MAX_LEARNING_COUNT = Int.MAX_VALUE
    }
}
