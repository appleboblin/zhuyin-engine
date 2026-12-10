/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: reimplemented without
 * Android as an in-memory store with the same behaviour, for tests and the
 * PC benchmark.
 */

package io.github.appleboblin.zhuyin

/**
 * A [UserDictionaryStore] that keeps everything in memory. It follows the
 * SQLite store's rules closely, including the id order and the rollback of
 * [applyImport].
 */
class InMemoryUserDictionaryStore(
    private val clock: () -> Long = System::currentTimeMillis
) : UserDictionaryStore {

    private val entries = LinkedHashMap<Long, UserDictionaryEntry>()
    private val entryIdsByKey = HashMap<Pair<String, String>, Long>()

    private val learning = HashMap<Pair<String, String>, CandidateLearningEntry>()

    private var nextId = 1L

    override fun addEntry(zhuyin: String, word: String): Long {
        val (cleanZhuyin, cleanWord) = UserDictionaryImportPolicy.validatedEntry(zhuyin, word)

        val now = clock()
        val key = cleanZhuyin to cleanWord
        entryIdsByKey[key]?.let { entries.remove(it) }

        val id = nextId++
        entries[id] = UserDictionaryEntry(
            id = id,
            zhuyin = cleanZhuyin,
            word = cleanWord,
            createdAt = now,
            updatedAt = now
        )
        entryIdsByKey[key] = id
        return id
    }

    override fun updateEntry(id: Long, zhuyin: String, word: String): Boolean {
        val (cleanZhuyin, cleanWord) = UserDictionaryImportPolicy.validatedEntry(zhuyin, word)

        val existing = entries[id] ?: return false
        val newKey = cleanZhuyin to cleanWord
        val oldKey = existing.zhuyin to existing.word
        val owner = entryIdsByKey[newKey]
        require(owner == null || owner == id) { "注音和詞彙已存在" }

        entryIdsByKey.remove(oldKey)
        entryIdsByKey[newKey] = id
        entries[id] = existing.copy(
            zhuyin = cleanZhuyin,
            word = cleanWord,
            updatedAt = clock()
        )
        return true
    }

    override fun deleteEntry(entry: UserDictionaryEntry): Boolean {
        val stored = entries[entry.id] ?: return false
        if (stored != entry) return false

        entries.remove(entry.id)
        entryIdsByKey.remove(stored.zhuyin to stored.word)
        return true
    }

    override fun search(query: String, limit: Int): List<UserDictionaryEntry> {
        require(limit > 0) { "顯示筆數必須大於 0" }
        val cleanQuery = query.trim()
        return entries.values
            .filter { entry ->
                cleanQuery.isEmpty() ||
                    likeContains(entry.zhuyin, cleanQuery) ||
                    likeContains(entry.word, cleanQuery)
            }
            .sortedWith(NEWEST_FIRST)
            .take(limit)
    }

    override fun entryCount(query: String): Int {
        val cleanQuery = query.trim()
        return entries.values.count { entry ->
            cleanQuery.isEmpty() ||
                likeContains(entry.zhuyin, cleanQuery) ||
                likeContains(entry.word, cleanQuery)
        }
    }

    override fun getCandidates(zhuyin: String): List<String> =
        entries.values
            .filter { it.zhuyin == zhuyin }
            .sortedWith(NEWEST_FIRST)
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

        val key = cleanReading to cleanWord
        val previous = learning[key]
        learning[key] = CandidateLearningEntry(
            reading = cleanReading,
            word = cleanWord,
            count = ((previous?.count ?: 0).toLong() + increment)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt(),
            updatedAt = clock()
        )
    }

    override fun unrecordSelection(reading: String, word: String) {
        val cleanReading = reading.trim()
        val cleanWord = word.trim()
        if (cleanReading.isEmpty() || cleanWord.isEmpty()) return

        val key = cleanReading to cleanWord
        val previous = learning[key] ?: return
        if (previous.count <= 1) {
            learning.remove(key)
        } else {
            learning[key] = previous.copy(count = previous.count - 1)
        }
    }

    override fun getLearning(): List<CandidateLearningEntry> = allLearning()

    override fun getLearningForReadingPrefix(prefix: String): List<CandidateLearningEntry> {
        if (prefix.isBlank()) return emptyList()

        return learning.values
            .filter {
                it.reading.startsWith(prefix) &&
                    !it.reading.startsWith(UserDictionaryStore.NEXT_WORD_READING_PREFIX)
            }
            .sortedWith(LEARNING_NEWEST_FIRST)
    }

    override fun getLearningCounts(readings: List<String>): Map<String, Int> {
        val selectedReadings = readings.filter { it.isNotBlank() }.distinct()
        if (selectedReadings.isEmpty()) return emptyMap()

        val selected = selectedReadings.toSet()
        val result = mutableMapOf<String, Int>()
        learning.values.forEach { entry ->
            if (entry.reading in selected) {
                val combined = (result[entry.word]?.toLong() ?: 0L) + entry.count
                result[entry.word] = combined.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        return result
    }

    override fun getLearnedCandidates(readings: List<String>): List<String> {
        val selectedReadings = readings.filter { it.isNotBlank() }.distinct()
        if (selectedReadings.isEmpty()) return emptyList()

        val selected = selectedReadings.toSet()
        data class Aggregate(val count: Long, val updatedAt: Long)

        val aggregates = mutableMapOf<String, Aggregate>()
        learning.values.forEach { entry ->
            if (entry.reading in selected) {
                val previous = aggregates[entry.word]
                aggregates[entry.word] = Aggregate(
                    count = ((previous?.count ?: 0L) + entry.count)
                        .coerceAtMost(Int.MAX_VALUE.toLong()),
                    updatedAt = maxOf(previous?.updatedAt ?: 0L, entry.updatedAt)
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

    override fun learningEntryCount(): Int = learning.size

    override fun clearLearning(): Int {
        val removed = learning.size
        learning.clear()
        return removed
    }

    override fun allEntries(): List<UserDictionaryEntry> =
        entries.values.sortedWith(NEWEST_FIRST)

    override fun allLearning(): List<CandidateLearningEntry> =
        learning.values.sortedWith(LEARNING_NEWEST_FIRST)

    override fun applyImport(
        entries: List<UserDictionaryEntry>,
        learning: List<CandidateLearningEntry>
    ) {
        val entriesBackup = this.entries.toMap()
        val entryIdsBackup = entryIdsByKey.toMap()
        val learningBackup = this.learning.toMap()
        val nextIdBackup = nextId

        try {
            entries.forEach { entry ->
                val (zhuyin, word) = UserDictionaryImportPolicy.validatedEntry(
                    entry.zhuyin,
                    entry.word
                )
                val key = zhuyin to word
                entryIdsByKey[key]?.let { this.entries.remove(it) }

                val id = nextId++
                this.entries[id] = UserDictionaryEntry(
                    id = id,
                    zhuyin = zhuyin,
                    word = word,
                    createdAt = entry.createdAt,
                    updatedAt = entry.updatedAt
                )
                entryIdsByKey[key] = id
            }

            learning.forEach { entry ->
                val (reading, word) = UserDictionaryImportPolicy.validatedEntry(
                    entry.reading,
                    entry.word
                )
                val key = reading to word
                val previous = this.learning[key]
                this.learning[key] = CandidateLearningEntry(
                    reading = reading,
                    word = word,
                    count = maxOf(previous?.count ?: 0, entry.count),
                    updatedAt = maxOf(previous?.updatedAt ?: 0L, entry.updatedAt)
                )
            }
        } catch (error: Throwable) {
            this.entries.clear()
            this.entries.putAll(entriesBackup)
            entryIdsByKey.clear()
            entryIdsByKey.putAll(entryIdsBackup)
            this.learning.clear()
            this.learning.putAll(learningBackup)
            nextId = nextIdBackup
            throw error
        }
    }

    override fun close() = Unit

    private companion object {
        val NEWEST_FIRST: Comparator<UserDictionaryEntry> =
            compareByDescending<UserDictionaryEntry> { it.updatedAt }
                .thenByDescending { it.id }
        val LEARNING_NEWEST_FIRST: Comparator<CandidateLearningEntry> =
            compareByDescending<CandidateLearningEntry> { it.updatedAt }
                .thenBy { it.reading }
                .thenBy { it.word }
    }
}

/**
 * SQLite's `LIKE` compares ASCII letters without case and everything else
 * exactly, so a literal substring search folds only ASCII letters.
 */
private fun likeContains(value: String, literal: String): Boolean =
    value.asciiLowercase().contains(literal.asciiLowercase())

private fun String.asciiLowercase(): String = buildString(length) {
    this@asciiLowercase.forEach { character ->
        append(if (character in 'A'..'Z') character + ('a' - 'A') else character)
    }
}
