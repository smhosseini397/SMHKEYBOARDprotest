package com.farshekashan.keyfarsi

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Full backup. Also imports the settings-only JSON files created by older releases. */
internal object SettingsBackup {
    const val FILE_MIME = "application/json"
    const val FILE_PREFIX = "SMHKeyboard-PRO-Full-"
    private const val FORMAT_FULL = "smhkeyboard-pro-full"
    private const val FORMAT_OLD_SETTINGS = "smhkeyboard-settings"
    private const val VERSION = 2
    private const val PREFS = "smhkeyboard_ia_v2"

    fun write(context: Context, uri: Uri) {
        val all = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        val settings = JSONObject()
        val learning = JSONObject()
        all.forEach { (key, value) ->
            if (key == "clipboard") return@forEach // clipboard contents are intentionally private
            if (key in LearningProfileBackup.learningKeys) {
                when (value) {
                    is String -> learning.put(key, value)
                    is Int -> learning.put(key, value)
                    is Long -> learning.put(key, value)
                    is Float -> learning.put(key, value.toDouble())
                    is Boolean -> learning.put(key, value)
                }
                return@forEach
            }
            val item = JSONObject()
            when (value) {
                is String -> item.put("type", "string").put("value", value)
                is Int -> item.put("type", "int").put("value", value)
                is Long -> item.put("type", "long").put("value", value)
                is Float -> item.put("type", "float").put("value", value.toDouble())
                is Boolean -> item.put("type", "boolean").put("value", value)
                is Set<*> -> {
                    item.put("type", "string_set")
                    val array = JSONArray()
                    value.filterIsInstance<String>().forEach { array.put(it) }
                    item.put("value", array)
                }
                else -> return@forEach
            }
            settings.put(key, item)
        }
        val root = JSONObject()
            .put("format", FORMAT_FULL)
            .put("version", VERSION)
            .put("created_at", System.currentTimeMillis())
            .put("settings", settings)
            .put("learning_data", learning)
        context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
            it.write(root.toString(2))
        } ?: error("امکان نوشتن فایل پشتیبان وجود ندارد")
    }

    /**
     * Supports new full backups, old settings-only backups, and old learning-profile files.
     * Existing learned words/ngrams are merged, not replaced.
     */
    fun read(context: Context, uri: Uri): Int {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("فایل انتخاب‌شده قابل خواندن نیست")
        require(raw.length <= 8 * 1024 * 1024) { "حجم فایل پشتیبان غیرعادی است" }
        val root = JSONObject(raw)
        val format = root.optString("format")
        if (format == "keyfarsi-learning-profile" || root.has("learning_data") && !root.has("settings")) {
            val result = LearningProfileBackup.mergeData(context, root.optJSONObject("learning_data") ?: root)
            require(result > 0) { "اطلاعات یادگیری معتبری در فایل پیدا نشد" }
            return result
        }
        require(format == FORMAT_OLD_SETTINGS || format == FORMAT_FULL || root.has("settings")) {
            "فرمت فایل پشتیبان شناخته نشد"
        }
        if (format == FORMAT_OLD_SETTINGS || format == FORMAT_FULL) {
            require(root.optInt("version", 1) in 1..VERSION) { "نسخه فایل پشتیبان پشتیبانی نمی‌شود" }
        }
        val values = root.optJSONObject("settings") ?: root.optJSONObject("preferences")
            ?: error("تنظیماتی در فایل پیدا نشد")
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val embeddedLearning = root.optJSONObject("learning_data") ?: JSONObject()
        var count = 0
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "clipboard") continue
            val rawItem = values.opt(key) ?: continue
            if (key in LearningProfileBackup.learningKeys) {
                val typed = rawItem as? JSONObject
                val learningValue = if (typed != null && typed.has("value")) typed.opt("value") else rawItem
                if (learningValue != null && learningValue != JSONObject.NULL) embeddedLearning.put(key, learningValue)
                continue
            }
            val item = rawItem as? JSONObject
            if (item == null) {
                // Older raw preference exports stored primitive values directly.
                when (rawItem) {
                    is String -> editor.putString(key, rawItem)
                    is Int -> editor.putInt(key, rawItem)
                    is Long -> editor.putLong(key, rawItem)
                    is Double -> editor.putFloat(key, rawItem.toFloat())
                    is Boolean -> editor.putBoolean(key, rawItem)
                    else -> continue
                }
                count++
                continue
            }
            if (!item.has("value") || item.isNull("value")) continue
            when (item.optString("type")) {
                "string" -> editor.putString(key, item.getString("value"))
                "int" -> editor.putInt(key, item.getInt("value"))
                "long" -> editor.putLong(key, item.getLong("value"))
                "float" -> editor.putFloat(key, item.getDouble("value").toFloat())
                "boolean" -> editor.putBoolean(key, item.getBoolean("value"))
                "string_set" -> {
                    val array = item.getJSONArray("value")
                    val set = linkedSetOf<String>()
                    for (i in 0 until array.length()) set.add(array.getString(i))
                    editor.putStringSet(key, set)
                }
                else -> continue
            }
            count++
        }
        if (count > 0) check(editor.commit()) { "ذخیره تنظیمات بازیابی‌شده ناموفق بود" }
        if (embeddedLearning.length() > 0) count += LearningProfileBackup.mergeData(context, embeddedLearning)
        require(count > 0) { "هیچ تنظیم یا داده یادگیری معتبری در فایل پیدا نشد" }
        return count
    }
}
