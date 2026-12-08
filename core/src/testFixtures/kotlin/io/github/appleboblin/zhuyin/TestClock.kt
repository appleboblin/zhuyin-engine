package io.github.appleboblin.zhuyin

/** A clock a test can move forward; stores take it through a lambda. */
class TestClock(private var time: Long = 1_000L) {
    fun now(): Long = time

    fun advance(millis: Long = 1L) {
        time += millis
    }
}
