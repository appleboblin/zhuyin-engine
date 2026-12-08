/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package and made public so the SQLite store
 * in the android module shares it; no behaviour changes.
 */

package io.github.appleboblin.zhuyin

object UserDictionaryImportPolicy {
    const val MAX_IMPORT_BYTES = 16 * 1024 * 1024
    const val MAX_IMPORT_RECORDS = 50_000
    const val MAX_READING_LENGTH = 256
    const val MAX_WORD_LENGTH = 256
    const val FILE_TOO_LARGE_MESSAGE = "匯入檔案不可超過 16 MB"

    fun normalizeForImport(text: String): String =
        text.removePrefix("\uFEFF").trim()

    fun requireValidTextSize(text: String, maxBytes: Int = MAX_IMPORT_BYTES) {
        require(maxBytes >= 0)
        require(text.length <= maxBytes && text.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            FILE_TOO_LARGE_MESSAGE
        }
    }

    fun requireValidRecordCount(entries: Int, learning: Int) {
        require(entries >= 0 && learning >= 0 && entries.toLong() + learning <= MAX_IMPORT_RECORDS) {
            "匯入內容不可超過 $MAX_IMPORT_RECORDS 筆"
        }
    }

    fun validatedEntry(zhuyin: String, word: String): Pair<String, String> {
        val cleanZhuyin = zhuyin.trim()
        val cleanWord = word.trim()
        require(cleanZhuyin.isNotEmpty()) { "請輸入注音" }
        require(cleanWord.isNotEmpty()) { "請輸入詞彙" }
        require(cleanZhuyin.length <= MAX_READING_LENGTH) {
            "注音不可超過 $MAX_READING_LENGTH 個字元"
        }
        require(cleanWord.length <= MAX_WORD_LENGTH) {
            "詞彙不可超過 $MAX_WORD_LENGTH 個字元"
        }
        return cleanZhuyin to cleanWord
    }
}
