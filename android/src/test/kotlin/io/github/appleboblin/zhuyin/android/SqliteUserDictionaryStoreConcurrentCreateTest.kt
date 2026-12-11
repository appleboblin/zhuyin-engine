package io.github.appleboblin.zhuyin.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

/**
 * Two helpers on the same new database file can both see version 0 and both
 * run onCreate. The second plain CREATE TABLE then fails with "table ...
 * already exists" (issue #29). The hosts do open the same file twice, so
 * onCreate has to cope with that.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteUserDictionaryStoreConcurrentCreateTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun twoStoresOpeningTheSameNewWordListAtOnce() {
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        repeat(WORD_LIST_RUNS) { run ->
            val name = "concurrent-word-list-$run-${UUID.randomUUID()}.db"
            runTogether(
                first = {
                    SqliteUserDictionaryStore(context, name, { 1_000L }).close()
                },
                second = {
                    SqliteUserDictionaryStore(context, name, { 1_000L }).close()
                },
                failures = failures
            )
            context.deleteDatabase(name)
        }

        assertNoFailures("opening two stores on the same new word-list file", WORD_LIST_RUNS, failures)
    }

    @Test
    fun twoStoresOpeningTheSameNewLearningDatabaseAtOnce() {
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        repeat(RUNS) { run ->
            val wordListName = "concurrent-learning-word-$run-${UUID.randomUUID()}.db"
            val learningName = "concurrent-learning-$run-${UUID.randomUUID()}.db"
            // Create both stores one after the other, so the word list already
            // exists; only the first learning call opens the new learning file.
            SqliteUserDictionaryStore(context, wordListName, { 1_000L }, learningName).use { first ->
                SqliteUserDictionaryStore(context, wordListName, { 1_000L }, learningName).use { second ->
                    runTogether(
                        first = { first.getLearning() },
                        second = { second.getLearning() },
                        failures = failures
                    )
                }
            }
            context.deleteDatabase(wordListName)
            context.deleteDatabase(learningName)
        }

        assertNoFailures("opening two stores on the same new learning file", RUNS, failures)
    }

    private fun runTogether(
        first: () -> Unit,
        second: () -> Unit,
        failures: MutableList<Throwable>
    ) {
        val barrier = CyclicBarrier(3)
        val threads = listOf(first, second).mapIndexed { index, action ->
            Thread({
                barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                try {
                    action()
                } catch (failure: Throwable) {
                    failures.add(failure)
                }
            }, "concurrent-open-$index")
        }

        threads.forEach(Thread::start)
        barrier.await(BARRIER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(BARRIER_TIMEOUT_SECONDS)) }
        assertTrue(
            "a worker did not finish in time",
            threads.none { it.isAlive }
        )
    }

    private fun assertNoFailures(what: String, runs: Int, failures: List<Throwable>) {
        if (failures.isEmpty()) return

        val firstFailure = failures.first()
        throw AssertionError(
            "$what crashed in ${failures.size} of ${runs * 2} opens " +
                "over $runs runs; first failure: $firstFailure",
            firstFailure
        )
    }

    private companion object {
        const val WORD_LIST_RUNS = 300
        const val RUNS = 50
        const val BARRIER_TIMEOUT_SECONDS = 10L
    }
}
