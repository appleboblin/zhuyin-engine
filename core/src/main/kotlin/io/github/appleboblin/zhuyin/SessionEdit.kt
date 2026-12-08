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
 * The host replaces the old composition with [commit] followed by [composing],
 * starting at `compositionStart`: the start of the old composition in the
 * field. [composing] becomes the new preedit. [commit] is empty while the user
 * is only typing Zhuyin. A leading pick while the caret is in the middle
 * commits the picked text and leaves the rest composing, so the host writes
 * both parts and the old composition's text is gone.
 *
 * [selectionStart] and [selectionEnd] are offsets into the new [composing] and
 * default to its end. After applying the edit, the host places its field
 * selection at `compositionStart + commit.length + selectionStart/End`.
 *
 * When the host's own selection leaves the composition, it calls
 * [ZhuyinSession.commitRaw] and applies that edit before moving. A selection
 * spanning outside the composition is the host's problem; finish it first.
 * For ◀ ▶ at the edge of the composition, the host takes the same path: call
 * [ZhuyinSession.commitRaw], apply it, then move its field caret past the edge,
 * as Dynamic's `moveEditingCursor` does. [ZhuyinSession.setSelection] and
 * [ZhuyinSession.moveCaret] stay inside the composition.
 */
data class SessionEdit(
    val commit: String,
    val composing: String,
    val selectionStart: Int = composing.length,
    val selectionEnd: Int = composing.length
)
