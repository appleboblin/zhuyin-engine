/*
 * Based on ImeBehaviorTest.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package, keeping only the CompositionEditing
 * cases; the EditorSelectionBehavior cases stay out.
 */

package io.github.appleboblin.zhuyin

import org.junit.Assert.assertEquals
import org.junit.Test

class CompositionEditingTest {

    @Test
    fun candidateSelectionKeepsUnconvertedZhuyinSuffix() {
        val raw = "ㄋㄧˇㄐㄧㄚˉㄖㄣˊㄅ"
        val convertedEnd = "ㄋㄧˇㄐㄧㄚˉ".length

        val edit = CompositionEditing.candidateSelection(
            raw = raw,
            start = 0,
            end = convertedEnd,
            candidate = "你家"
        )

        assertEquals("ㄋㄧˇㄐㄧㄚˉ", edit.reading)
        assertEquals("你家", edit.committedText)
        assertEquals("ㄖㄣˊㄅ", edit.remainingText)
        assertEquals(
            "",
            CompositionEditing.candidateSelection(raw, 0, raw.length, "你家人").remainingText
        )
    }

    @Test
    fun suffixStateDistinguishesComposingPlainAndPendingPreservation() {
        assertEquals(
            CompositionEditing.SuffixState.NONE,
            CompositionEditing.suffixState(
                hasSuffix = false,
                composingAccepted = false,
                plainFallbackAccepted = false
            )
        )
        assertEquals(
            CompositionEditing.SuffixState.COMPOSING,
            CompositionEditing.suffixState(
                hasSuffix = true,
                composingAccepted = true,
                plainFallbackAccepted = false
            )
        )
        assertEquals(
            CompositionEditing.SuffixState.PLAIN,
            CompositionEditing.suffixState(
                hasSuffix = true,
                composingAccepted = false,
                plainFallbackAccepted = true
            )
        )
        assertEquals(
            CompositionEditing.SuffixState.PENDING,
            CompositionEditing.suffixState(
                hasSuffix = true,
                composingAccepted = false,
                plainFallbackAccepted = false
            )
        )
    }
}
