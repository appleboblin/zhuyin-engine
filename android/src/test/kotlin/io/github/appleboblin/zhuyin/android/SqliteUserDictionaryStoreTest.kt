package io.github.appleboblin.zhuyin.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.github.appleboblin.zhuyin.CandidateLearningEntry
import io.github.appleboblin.zhuyin.UserDictionaryEntry
import io.github.appleboblin.zhuyin.UserDictionaryStore
import io.github.appleboblin.zhuyin.UserDictionaryStoreContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteUserDictionaryStoreTest : UserDictionaryStoreContract() {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun removeMigratedDatabaseFiles() {
        context.deleteDatabase(SqliteUserDictionaryStore.DATABASE_NAME)
        context.deleteDatabase(LEARNING_DATABASE_NAME)
    }

    override fun openStore(clock: () -> Long): UserDictionaryStore {
        // The contract opens more than one store in a test, so every store
        // gets its own database file.
        val name = "user-dictionary-contract-${UUID.randomUUID()}.db"
        return SqliteUserDictionaryStore(context, name, clock)
    }

    @Test
    fun usesTheDatabaseNamesTheHostChooses() {
        val wordListName = "chosen-word-list-${UUID.randomUUID()}.db"
        val learningName = "chosen-learning-${UUID.randomUUID()}.db"

        SqliteUserDictionaryStore(
            context,
            wordListName,
            { 1_000L },
            learningName
        ).use { store ->
            store.addEntry("ㄋㄧˇ", "你")
            store.recordSelection("ㄋㄧˇ", "你", 4)

            assertEquals(1, store.entryCount(""))
            assertEquals(4, store.getLearning().single().count)
        }

        assertEquals(4, readLearningRows(learningName).single().count)
        assertFalse("candidate_learning" in tablesIn(wordListName))
    }

    @Test
    fun migratesLearningFromTheOldSingleFileDatabase() {
        val entry = UserDictionaryEntry(
            id = 1,
            zhuyin = "ㄋㄧˇ",
            word = "你",
            createdAt = 1_000L,
            updatedAt = 1_000L
        )
        val learning = listOf(
            CandidateLearningEntry("ㄋㄧˇ", "你", count = 3, updatedAt = 1_500L),
            CandidateLearningEntry("@next:你", "好", count = 7, updatedAt = 2_500L)
        )
        createOldSingleFileDatabase(entries = listOf(entry), learning = learning)

        SqliteUserDictionaryStore(
            context,
            SqliteUserDictionaryStore.DATABASE_NAME,
            { 9_000L }
        ).use { store ->
            assertEquals(listOf(entry.word), store.allEntries().map { it.word })
            assertEquals(listOf("好", "你"), store.allLearning().map { it.word })
            assertEquals(
                learning.sortedByDescending { it.updatedAt },
                store.allLearning()
            )
            assertEquals(2, store.learningEntryCount())
            assertEquals(
                mapOf("你" to 3, "好" to 7),
                store.getLearningCounts(listOf("ㄋㄧˇ", "@next:你"))
            )
        }

        assertEquals(
            learning.sortedByDescending { it.updatedAt },
            readLearningRows(LEARNING_DATABASE_NAME)
        )
    }

    @Test
    fun retryingAnInterruptedMigrationDoesNotDuplicateTheCount() {
        val learning = listOf(
            CandidateLearningEntry("ㄋㄧˇ", "你", count = 3, updatedAt = 1_500L)
        )
        createOldSingleFileDatabase(learning = learning)
        // As if the copy committed but the process stopped before the drop.
        createLearningDatabase(learning)

        SqliteUserDictionaryStore(
            context,
            SqliteUserDictionaryStore.DATABASE_NAME,
            { 9_000L }
        ).use { store ->
            val row = store.getLearning().single()
            assertEquals(3, row.count)
            assertEquals(1_500L, row.updatedAt)
        }

        assertEquals(learning, readLearningRows(LEARNING_DATABASE_NAME))
        assertFalse(
            "candidate_learning" in tablesIn(SqliteUserDictionaryStore.DATABASE_NAME)
        )
    }

    @Test
    fun migrationRemovesTheLearningTableFromTheWordListFile() {
        createOldSingleFileDatabase(
            learning = listOf(
                CandidateLearningEntry("ㄋㄧˇ", "你", count = 3, updatedAt = 1_500L)
            )
        )

        SqliteUserDictionaryStore(
            context,
            SqliteUserDictionaryStore.DATABASE_NAME,
            { 9_000L }
        ).use { store ->
            assertEquals(1, store.learningEntryCount())
        }

        assertFalse(
            "candidate_learning" in tablesIn(SqliteUserDictionaryStore.DATABASE_NAME)
        )
    }

    @Test
    fun openingTheStoreAgainDoesNotMigrateTwice() {
        createOldSingleFileDatabase(
            learning = listOf(
                CandidateLearningEntry("ㄋㄧˇ", "你", count = 3, updatedAt = 1_500L)
            )
        )

        SqliteUserDictionaryStore(
            context,
            SqliteUserDictionaryStore.DATABASE_NAME,
            { 9_000L }
        ).use { store ->
            assertEquals(3, store.getLearning().single().count)
        }

        SqliteUserDictionaryStore(
            context,
            SqliteUserDictionaryStore.DATABASE_NAME,
            { 9_000L }
        ).use { store ->
            val row = store.getLearning().single()
            assertEquals(3, row.count)
            assertEquals(1_500L, row.updatedAt)
            assertEquals(1, store.learningEntryCount())
        }

        val migrated = readLearningRows(LEARNING_DATABASE_NAME)
        assertEquals(1, migrated.size)
        assertEquals(3, migrated.single().count)
        assertEquals(1_500L, migrated.single().updatedAt)
        assertFalse(
            "candidate_learning" in tablesIn(SqliteUserDictionaryStore.DATABASE_NAME)
        )
    }

    private fun createOldSingleFileDatabase(
        entries: List<UserDictionaryEntry> = emptyList(),
        learning: List<CandidateLearningEntry> = emptyList()
    ) {
        val file = context.getDatabasePath(SqliteUserDictionaryStore.DATABASE_NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE user_dictionary (
                    _id INTEGER PRIMARY KEY AUTOINCREMENT,
                    zhuyin TEXT NOT NULL,
                    word TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    UNIQUE(zhuyin, word)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_user_dict_zhuyin ON user_dictionary(zhuyin)")
            db.execSQL("CREATE INDEX idx_user_dict_word ON user_dictionary(word)")
            db.execSQL(
                """
                CREATE TABLE candidate_learning (
                    reading TEXT NOT NULL,
                    word TEXT NOT NULL,
                    selection_count INTEGER NOT NULL DEFAULT 0,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY(reading, word)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX idx_candidate_learning_updated " +
                    "ON candidate_learning(updated_at DESC)"
            )
            entries.forEach { entry ->
                db.execSQL(
                    "INSERT INTO user_dictionary (zhuyin, word, created_at, updated_at) " +
                        "VALUES (?, ?, ?, ?)",
                    arrayOf<Any>(entry.zhuyin, entry.word, entry.createdAt, entry.updatedAt)
                )
            }
            learning.forEach { row ->
                db.execSQL(
                    "INSERT INTO candidate_learning (reading, word, selection_count, updated_at) " +
                        "VALUES (?, ?, ?, ?)",
                    arrayOf<Any>(row.reading, row.word, row.count, row.updatedAt)
                )
            }
            db.version = 1
        }
    }

    private fun createLearningDatabase(learning: List<CandidateLearningEntry>) {
        val file = context.getDatabasePath(LEARNING_DATABASE_NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE candidate_learning (
                    reading TEXT NOT NULL,
                    word TEXT NOT NULL,
                    selection_count INTEGER NOT NULL DEFAULT 0,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY(reading, word)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX idx_candidate_learning_updated " +
                    "ON candidate_learning(updated_at DESC)"
            )
            learning.forEach { row ->
                db.execSQL(
                    "INSERT INTO candidate_learning (reading, word, selection_count, updated_at) " +
                        "VALUES (?, ?, ?, ?)",
                    arrayOf<Any>(row.reading, row.word, row.count, row.updatedAt)
                )
            }
            db.version = 1
        }
    }

    private fun readLearningRows(name: String): List<CandidateLearningEntry> {
        val file = context.getDatabasePath(name)
        assertTrue("missing learning database $name", file.exists())
        val rows = mutableListOf<CandidateLearningEntry>()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.query(
                "candidate_learning",
                arrayOf("reading", "word", "selection_count", "updated_at"),
                null,
                null,
                null,
                null,
                "updated_at DESC, reading, word"
            ).use { cursor ->
                val readingIndex = cursor.getColumnIndexOrThrow("reading")
                val wordIndex = cursor.getColumnIndexOrThrow("word")
                val countIndex = cursor.getColumnIndexOrThrow("selection_count")
                val updatedIndex = cursor.getColumnIndexOrThrow("updated_at")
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
        }
        return rows
    }

    private fun tablesIn(name: String): Set<String> {
        val file = context.getDatabasePath(name)
        assertTrue("missing database $name", file.exists())
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val tables = mutableSetOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                while (cursor.moveToNext()) {
                    tables.add(cursor.getString(0))
                }
            }
            tables
        }
    }

    private companion object {
        const val LEARNING_DATABASE_NAME = "zhuyin_learning.db"
    }
}
