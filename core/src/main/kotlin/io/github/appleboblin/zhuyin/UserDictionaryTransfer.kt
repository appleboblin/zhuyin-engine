/*
 * Based on UserDictionaryStore.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package and split from the store. The Android
 * JSON writer, ContentResolver, Uri and org.json code is replaced by
 * kotlinx-serialization-json's tree API and plain Writer/InputStream. The
 * output gains updatedAt on learning rows; everything else keeps Dynamic's
 * import and export format so files move both ways.
 */

package io.github.appleboblin.zhuyin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Dynamic's JSON import and export, without the Android file picker. */
object UserDictionaryTransfer {
    private val json = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    fun export(store: UserDictionaryStore, writer: Writer, includeLearning: Boolean = false) {
        val root = buildJsonObject {
            put("version", 2)
            putJsonArray("entries") {
                store.allEntries().forEach { entry ->
                    addJsonObject {
                        put("zhuyin", entry.zhuyin)
                        put("word", entry.word)
                        put("createdAt", entry.createdAt)
                        put("updatedAt", entry.updatedAt)
                    }
                }
            }
            if (includeLearning) {
                putJsonArray("learning") {
                    store.allLearning().forEach { entry ->
                        addJsonObject {
                            put("reading", entry.reading)
                            put("word", entry.word)
                            put("count", entry.count)
                            put("updatedAt", entry.updatedAt)
                        }
                    }
                }
            }
        }
        writer.write(json.encodeToString(JsonElement.serializer(), root))
        writer.flush()
    }

    fun import(
        store: UserDictionaryStore,
        input: InputStream,
        clock: () -> Long = System::currentTimeMillis
    ): DictionaryImportResult {
        val text = readBoundedUtf8(input)
        return importNormalized(store, text, clock)
    }

    fun importText(
        store: UserDictionaryStore,
        text: String,
        clock: () -> Long = System::currentTimeMillis
    ): DictionaryImportResult {
        UserDictionaryImportPolicy.requireValidTextSize(text)
        return importNormalized(store, text, clock)
    }

    private fun importNormalized(
        store: UserDictionaryStore,
        text: String,
        clock: () -> Long
    ): DictionaryImportResult {
        val trimmed = UserDictionaryImportPolicy.normalizeForImport(text)
        if (trimmed.isEmpty()) return DictionaryImportResult(entries = 0, learning = 0)
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            importJson(store, trimmed, clock)
        } else {
            importTextLines(store, trimmed, clock)
        }
    }

    private fun importJson(
        store: UserDictionaryStore,
        text: String,
        clock: () -> Long
    ): DictionaryImportResult {
        val root = Json.parseToJsonElement(text)
        val entries: JsonArray
        val learning: JsonArray
        when (root) {
            is JsonArray -> {
                entries = root
                learning = JsonArray(emptyList())
            }
            is JsonObject -> {
                entries = root["entries"] as? JsonArray ?: JsonArray(emptyList())
                learning = root["learning"] as? JsonArray ?: JsonArray(emptyList())
            }
            else -> return DictionaryImportResult(entries = 0, learning = 0)
        }
        UserDictionaryImportPolicy.requireValidRecordCount(entries.size, learning.size)

        val now = clock()
        val importedEntries = buildList {
            entries.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val rawZhuyin = obj.optString("zhuyin")
                val rawWord = obj.optString("word")
                if (rawZhuyin.isBlank() || rawWord.isBlank()) return@forEach
                val (zhuyin, word) = UserDictionaryImportPolicy.validatedEntry(rawZhuyin, rawWord)
                val createdAt = obj.optLong("createdAt", now)
                val updatedAt = obj.optLong("updatedAt", createdAt)
                add(
                    UserDictionaryEntry(
                        id = 0L,
                        zhuyin = zhuyin,
                        word = word,
                        createdAt = createdAt,
                        updatedAt = updatedAt
                    )
                )
            }
        }
        val importedLearning = buildList {
            learning.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val rawReading = obj.optString("reading")
                val rawWord = obj.optString("word")
                val selectionCount = obj.optInt("count", 0)
                if (rawReading.isBlank() || rawWord.isBlank() || selectionCount <= 0) {
                    return@forEach
                }
                val (reading, word) = UserDictionaryImportPolicy.validatedEntry(rawReading, rawWord)
                add(
                    CandidateLearningEntry(
                        reading = reading,
                        word = word,
                        count = selectionCount,
                        updatedAt = obj.optLong("updatedAt", now)
                    )
                )
            }
        }

        store.applyImport(importedEntries, importedLearning)
        return DictionaryImportResult(
            entries = importedEntries.size,
            learning = importedLearning.size
        )
    }

    private fun importTextLines(
        store: UserDictionaryStore,
        text: String,
        clock: () -> Long
    ): DictionaryImportResult {
        val now = clock()
        val importedEntries = buildList {
            text.lineSequence().forEach { line ->
                val cleanLine = line.trim()
                if (cleanLine.isEmpty() || cleanLine.startsWith("#")) return@forEach
                val parts = cleanLine.split('\t', ',', limit = 2)
                if (parts.size < 2) return@forEach
                UserDictionaryImportPolicy.requireValidRecordCount(size + 1, 0)
                val (zhuyin, word) = UserDictionaryImportPolicy.validatedEntry(parts[0], parts[1])
                add(
                    UserDictionaryEntry(
                        id = 0L,
                        zhuyin = zhuyin,
                        word = word,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }

        store.applyImport(importedEntries, emptyList())
        return DictionaryImportResult(entries = importedEntries.size, learning = 0)
    }

    private fun readBoundedUtf8(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) {
                val singleByte = input.read()
                if (singleByte < 0) break
                total++
                require(total <= UserDictionaryImportPolicy.MAX_IMPORT_BYTES) {
                    UserDictionaryImportPolicy.FILE_TOO_LARGE_MESSAGE
                }
                output.write(singleByte)
                continue
            }
            total += read
            require(total <= UserDictionaryImportPolicy.MAX_IMPORT_BYTES) {
                UserDictionaryImportPolicy.FILE_TOO_LARGE_MESSAGE
            }
            output.write(buffer, 0, read)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(output.toByteArray()))
                .toString()
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("匯入檔案不是有效的 UTF-8", error)
        }
    }

    /**
     * org.json's optString returns numbers and booleans as text; objects,
     * arrays and null count as missing.
     */
    private fun JsonObject.optString(name: String): String {
        val element = this[name] ?: return ""
        if (element is JsonNull) return ""
        val primitive = element as? JsonPrimitive ?: return ""
        return primitive.content
    }

    private fun JsonObject.optLong(name: String, fallback: Long): Long {
        val element = this[name] ?: return fallback
        if (element is JsonNull) return fallback
        val primitive = element as? JsonPrimitive ?: return fallback
        return primitive.longOrNull ?: fallback
    }

    private fun JsonObject.optInt(name: String, fallback: Int): Int {
        val element = this[name] ?: return fallback
        if (element is JsonNull) return fallback
        val primitive = element as? JsonPrimitive ?: return fallback
        return primitive.intOrNull ?: fallback
    }
}
