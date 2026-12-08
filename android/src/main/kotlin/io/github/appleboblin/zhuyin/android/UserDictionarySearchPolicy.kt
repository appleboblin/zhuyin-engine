/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved out of the store into
 * the io.github.appleboblin.zhuyin.android package; no behaviour changes.
 */

package io.github.appleboblin.zhuyin.android

internal data class UserDictionarySearch(
    val selection: String,
    val args: Array<String>
)

internal object UserDictionarySearchPolicy {
    private const val LIKE_ESCAPE = '\\'

    fun build(query: String, readingColumn: String, wordColumn: String): UserDictionarySearch? {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return null

        val pattern = "%${escapeLikeLiteral(cleanQuery)}%"
        return UserDictionarySearch(
            selection = "$readingColumn LIKE ? ESCAPE '\\' OR $wordColumn LIKE ? ESCAPE '\\'",
            args = arrayOf(pattern, pattern)
        )
    }

    private fun escapeLikeLiteral(value: String): String = buildString(value.length) {
        value.forEach { character ->
            if (character == LIKE_ESCAPE || character == '%' || character == '_') {
                append(LIKE_ESCAPE)
            }
            append(character)
        }
    }
}
