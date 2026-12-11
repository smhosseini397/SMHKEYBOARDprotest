package com.farshekashan.keyfarsi

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/** Portable, versioned backup of the user's learned typing profile. */
internal object LearningProfileBackup {
    const val FILE_MIME = "application/json"
    const val FILE_PREFIX = "KeyFarsi-Learning-"
    private const val FORMAT = "keyfarsi-learning-profile"
    private const val SCHEMA_VERSION = 2
    private const val PREFS = "smhkeyboard_ia_v2"

    val learningKeys = setOf(
        "trigrams", "bigrams", "correction_memory", "learned_words",
        "fa_neural_context_mlp_v1", "fa_neural_context_examples_v1"
    )

    data class ImportResult(val importedKeys: Int, val learnedExamples: Int)

    fun write(context: Context, uri: Uri) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val values = JSONObject()
        learningKeys.forEach { key ->
            val value = prefs.all[key] ?: return@forEach
            when (value) {
                is String -> values.put(key, value)
                is Int -> values.put(key, value)
                is Long -> values.put(key, value)
                is Float -> values.put(key, value.toDouble())
                is Boolean -> values.put(key, value)
            }
        }
        val root = JSONObject()
            .put("format", FORMAT)
            .put("schema_version", SCHEMA_VERSION)
            .put("app", "SMHKEYBOARD PRO")
            .put("created_at_utc", System.currentTimeMillis())
            .put("learning_data", values)
        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
            it.write(root.toString(2))
        } ?: error("امکان نوشتن فایل پشتیبان وجود ندارد")
    }

    fun read(context: Context, uri: Uri): ImportResult {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("فایل انتخاب‌شده قابل خواندن نیست")
        require(raw.length <= 8 * 1024 * 1024) { "حجم فایل پشتیبان غیرعادی است" }
        val root = JSONObject(raw)
        val data = when {
            root.optString("format") == FORMAT -> {
                require(root.optInt("schema_version", 1) in 1..SCHEMA_VERSION) { "نسخه فایل یادگیری پشتیبانی نمی‌شود" }
                root.optJSONObject("learning_data")
            }
            root.optString("format") == "smhkeyboard-pro-full" -> root.optJSONObject("learning_data")
            root.has("learning_data") -> root.optJSONObject("learning_data") // legacy exports without a format tag
            else -> root // legacy raw preference JSON
        } ?: error("اطلاعات یادگیری در فایل پیدا نشد")
        val count = mergeData(context, data)
        require(count > 0) { "این فایل هیچ داده یادگیری معتبری ندارد" }
        val examples = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt("fa_neural_context_examples_v1", 0)
        return ImportResult(count, examples)
    }

    /** Merge imported learning with the current profile; never erase newer local data. */
    fun mergeData(context: Context, imported: JSONObject): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var importedCount = 0
        for (key in learningKeys) {
            if (!imported.has(key) || imported.isNull(key)) continue
            val incoming = imported.opt(key) ?: continue
            when (key) {
                "learned_words", "bigrams", "trigrams", "correction_memory" -> {
                    val incomingJson = when (incoming) {
                        is JSONObject -> incoming
                        is String -> runCatching { JSONObject(incoming) }.getOrNull()
                        else -> null
                    }
                    if (incomingJson == null) continue
                    val existing = runCatching { JSONObject(prefs.getString(key, "{}") ?: "{}") }.getOrElse { JSONObject() }
                    editor.putString(key, mergeCountTree(key, existing, incomingJson).toString())
                    importedCount++
                }
                "fa_neural_context_examples_v1" -> {
                    val incomingCount = when (incoming) {
                        is Number -> incoming.toInt()
                        is String -> incoming.toIntOrNull() ?: 0
                        else -> 0
                    }
                    editor.putInt(key, maxOf(prefs.getInt(key, 0), incomingCount).coerceAtLeast(0))
                    importedCount++
                }
                "fa_neural_context_mlp_v1" -> {
                    val incomingText = incoming as? String
                    if (incomingText.isNullOrBlank()) continue
                    // Model snapshots are not safely additive. Keep the model with the larger
                    // example count; when tied, retain the already-installed model.
                    val existingText = prefs.getString(key, null)
                    val incomingExamples = imported.optInt("fa_neural_context_examples_v1", 0)
                    val existingExamples = prefs.getInt("fa_neural_context_examples_v1", 0)
                    if (existingText.isNullOrBlank() || incomingExamples > existingExamples) editor.putString(key, incomingText)
                    importedCount++
                }
            }
        }
        check(editor.commit()) { "ادغام اطلاعات یادگیری ناموفق بود" }
        return importedCount
    }

    private fun mergeCountTree(key: String, existing: JSONObject, incoming: JSONObject): JSONObject {
        val result = JSONObject(existing.toString())
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val itemKey = keys.next()
            val newValue = incoming.opt(itemKey) ?: continue
            when (key) {
                "bigrams", "trigrams" -> {
                    val oldChild = result.optJSONObject(itemKey) ?: JSONObject()
                    val newChild = newValue as? JSONObject
                        ?: (newValue as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (newChild == null) continue
                    result.put(itemKey, mergeNumericObject(oldChild, newChild))
                }
                "correction_memory" -> {
                    val newEntry = newValue as? JSONObject
                    if (newEntry == null) continue
                    val oldEntry = result.optJSONObject(itemKey)
                    if (oldEntry == null || newEntry.optInt("count", 0) > oldEntry.optInt("count", 0)) {
                        result.put(itemKey, JSONObject(newEntry.toString()))
                    }
                }
                else -> {
                    val newCount = when (newValue) {
                        is Number -> newValue.toInt()
                        is String -> newValue.toIntOrNull() ?: 0
                        else -> 0
                    }
                    val oldCount = result.optInt(itemKey, 0)
                    if (newCount > oldCount) result.put(itemKey, newCount)
                }
            }
        }
        return result
    }

    private fun mergeNumericObject(existing: JSONObject, incoming: JSONObject): JSONObject {
        val result = JSONObject(existing.toString())
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val newCount = incoming.optInt(key, 0)
            if (newCount > result.optInt(key, 0)) result.put(key, newCount)
        }
        return result
    }
}
