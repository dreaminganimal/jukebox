package pl.ekim.fm1_flasher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class RecordListRow(
    val id: String,
    val name: String,
    val sleeve: String,
    val firmware: String? = null,
    val time: Long? = null,
    val onDevice: Boolean = false,
)

/** A disposable display snapshot. The library and live device still decide every record action. */
internal class RecordListCache(context: Context) {
    private val prefs = context.getSharedPreferences("record-list", Context.MODE_PRIVATE)

    fun read(key: String): List<RecordListRow>? = runCatching {
        val stored = prefs.getString(key, null) ?: return null
        val array = JSONArray(stored)
        List(array.length()) { index ->
            val row = array.getJSONObject(index)
            RecordListRow(row.getString("id"), row.getString("name"), row.getString("sleeve"),
                if (row.has("firmware")) row.getString("firmware") else null,
                if (row.has("time")) row.getLong("time") else null)
        }
    }.getOrNull()

    fun save(key: String, rows: List<RecordListRow>) {
        val cached = rows.map { it.copy(onDevice = false) }
        if (read(key) == cached) return
        val array = JSONArray()
        for (row in cached) {
            array.put(JSONObject().put("id", row.id).put("name", row.name).put("sleeve", row.sleeve)
                .put("firmware", row.firmware).put("time", row.time))
        }
        prefs.edit().putString(key, array.toString()).apply()
    }

    fun forget(key: String) {
        prefs.edit().remove(key).apply()
    }
}
