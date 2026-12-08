/*
 * Based on ZhuyinComposition.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: Dynamic's internal
 * CandidateChoice is exposed as the public Candidate for the keyboard's
 * candidate strip, and SessionEdit replaces the editor writes the IME service
 * used to make itself.
 */

package io.github.appleboblin.zhuyin

/**
 * One entry of the candidate strip.
 *
 * [start] and [end] are offsets into the session's [ZhuyinSession.composing]
 * reading. Picking the candidate replaces that span with [text].
 */
data class Candidate(
    val text: String,
    val reading: String,
    val start: Int,
    val end: Int,
    /** True when the dictionary had no exact reading and the text is a best guess. */
    val provisional: Boolean
)

/**
 * What the session did to the text field.
 *
 * The host commits [commit] at the cursor, then shows [composing] as the new
 * preedit. [commit] is empty while the user is only typing Zhuyin.
 */
data class SessionEdit(
    val commit: String,
    val composing: String
)
