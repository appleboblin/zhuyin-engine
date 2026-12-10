/*
 * The candidate column's alternative readings: the Da Qian neighbour table and
 * the value the session returns for one syllable.
 *
 * The rows are HeliBoard's Zhuyin layout,
 * app/src/main/assets/layouts/main/zhuyin.json, top to bottom. The engine's
 * keyboard uses that layout, so its neighbours are the engine's too.
 */

package io.github.appleboblin.zhuyin

/**
 * One syllable of the unconverted reading and the readings the candidate
 * column offers for it.
 *
 * [start] and [end] are offsets into [ZhuyinSession.composing], so the host
 * can highlight the syllable. [readings] starts with the syllable as typed,
 * then up to [MAX_ALTERNATIVES] alternatives that have candidates.
 */
data class SyllableAlternatives(
    val reading: String,
    val start: Int,
    val end: Int,
    val readings: List<String>
) {
    companion object {
        /** How many alternatives follow the syllable as typed. */
        const val MAX_ALTERNATIVES = 4
    }
}

/**
 * The Da Qian layout's neighbouring keys, as a fixed table.
 *
 * Each row is one keyboard row in column order, exactly as HeliBoard's
 * `layouts/main/zhuyin.json` has it. A key's neighbours are the keys directly
 * left and right in its row, then directly below and above in its column; the
 * layout does not wrap, and the edges have no neighbour there. Tone keys sit in
 * the top row for the columns to line up, but they are never offered as
 * neighbours: tones are offered separately, so a symbol is only swapped for
 * another Zhuyin symbol.
 */
internal object DaQianLayout {
    private val ROWS = listOf(
        "ㄅㄉˇˋㄓˊ˙ㄚㄞㄢ",
        "ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ",
        "ㄇㄋㄎㄑㄕㄘㄨㄜㄠㄤ",
        "ㄈㄌㄏㄒㄖㄙㄩㄝㄡㄥ"
    )

    private val TONE_CHARS = setOf('ˉ', '˙', 'ˊ', 'ˇ', 'ˋ')

    private val NEIGHBOURS: Map<Char, List<Char>> = buildMap {
        for (row in ROWS.indices) {
            for (column in ROWS[row].indices) {
                val symbol = ROWS[row][column]
                if (symbol in TONE_CHARS) continue
                val neighbours = buildList {
                    if (column > 0) add(ROWS[row][column - 1])
                    if (column + 1 < ROWS[row].length) add(ROWS[row][column + 1])
                    if (row + 1 < ROWS.size) add(ROWS[row + 1][column])
                    if (row > 0) add(ROWS[row - 1][column])
                }.filter { it !in TONE_CHARS }
                put(symbol, neighbours)
            }
        }
    }

    /** The Zhuyin keys left, right, below and above [symbol], in that order. */
    fun neighboursOf(symbol: Char): List<Char> = NEIGHBOURS[symbol].orEmpty()
}
