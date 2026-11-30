package pl.ekim.fm1_flasher

import android.content.Context

/** Cosmetic choices live apart from the flash library and its verification metadata. */
internal class LibraryArt(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("libraryArtwork", 0)

    fun device(key: String) = prefs.getInt("device/$key", 0).coerceIn(deviceNames.indices)
    fun setDevice(key: String, index: Int) {
        require(index in deviceNames.indices)
        prefs.edit().putInt("device/$key", index).apply()
    }
    fun moveDevice(old: String, new: String) {
        if (old != new && prefs.contains("device/$old"))
            prefs.edit().putInt("device/$new", device(old)).remove("device/$old").apply()
    }
    fun removeDevice(key: String) = prefs.edit().remove("device/$key").apply()

    fun setSleeve(id: String, index: Int) {
        require(index in sleeveNames.indices)
        prefs.edit().putInt("record/$id", index).apply()
    }

    // Reserve all existing assignments first, including user-selected duplicates.
    fun sleeves(ids: List<String>): Map<String, Int> {
        val result = ids.associateWith { prefs.getInt("record/$it", -1) }.toMutableMap()
        val unused = (sleeveNames.indices.toSet() - result.values.toSet()).shuffled().toMutableList()
        val edit = prefs.edit()
        for ((id, index) in result.toMap()) {
            if (index in sleeveNames.indices) continue
            val assigned = if (unused.isEmpty()) sleeveNames.indices.random() else unused.removeAt(unused.lastIndex)
            edit.putInt("record/$id", assigned)
            result[id] = assigned
        }
        edit.apply()
        return result
    }

    companion object {
        val deviceNames = listOf("black", "black & green", "white & grey", "white & green", "white & blue", "purple", "orange", "supercolor")
        val sleeveNames = listOf("ribbon", "half moon", "echo", "stairway", "last light", "overpass", "peak", "satellite", "keyhole", "signal", "vinyl", "aperture", "wave", "orbit", "horizon", "pinwheel", "junction", "bandshell")
        val devices = intArrayOf(R.drawable.fm_0, R.drawable.fm_1, R.drawable.fm_2, R.drawable.fm_3, R.drawable.fm_4, R.drawable.fm_5, R.drawable.fm_6, R.drawable.fm_7)
        val sleeves = intArrayOf(R.drawable.sleeve_0, R.drawable.sleeve_1, R.drawable.sleeve_2, R.drawable.sleeve_3, R.drawable.sleeve_4, R.drawable.sleeve_5, R.drawable.sleeve_6, R.drawable.sleeve_7, R.drawable.sleeve_8, R.drawable.sleeve_9, R.drawable.sleeve_10, R.drawable.sleeve_11, R.drawable.sleeve_12, R.drawable.sleeve_13, R.drawable.sleeve_14, R.drawable.sleeve_15, R.drawable.sleeve_16, R.drawable.sleeve_17)
    }
}
