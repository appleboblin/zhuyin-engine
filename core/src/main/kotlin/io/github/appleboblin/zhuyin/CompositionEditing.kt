/*
 * Based on ImeBehavior.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package and keeps only [CompositionEditing],
 * which has no Android dependencies; the rest of ImeBehavior.kt is left out.
 */

package io.github.appleboblin.zhuyin

internal object CompositionEditing {
    enum class SuffixState {
        NONE,
        COMPOSING,
        PLAIN,
        PENDING
    }

    data class CandidateSelection(
        val reading: String,
        val committedText: String,
        val remainingText: String
    )

    fun candidateSelection(
        raw: String,
        start: Int,
        end: Int,
        candidate: String
    ): CandidateSelection {
        val safeStart = start.coerceIn(0, raw.length)
        val safeEnd = end.coerceIn(safeStart, raw.length)
        return CandidateSelection(
            reading = raw.substring(safeStart, safeEnd),
            committedText = candidate,
            remainingText = raw.removeRange(safeStart, safeEnd)
        )
    }

    fun suffixState(
        hasSuffix: Boolean,
        composingAccepted: Boolean,
        plainFallbackAccepted: Boolean
    ): SuffixState = when {
        !hasSuffix -> SuffixState.NONE
        composingAccepted -> SuffixState.COMPOSING
        plainFallbackAccepted -> SuffixState.PLAIN
        else -> SuffixState.PENDING
    }
}
