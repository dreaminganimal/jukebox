package pl.ekim.fm1_flasher

import android.content.Context

/** Reads pre-1.2.2 preferences for migration into shared library metadata. */
internal class LibraryArt(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("libraryArtwork", 0)

    private fun device(key: String) = prefs.getInt("device/$key", 0).coerceIn(deviceNames.indices)
    fun moveDevice(old: String, new: String) {
        if (old != new && prefs.contains("device/$old"))
            prefs.edit().putInt("device/$new", device(old)).remove("device/$old").apply()
    }
    fun removeDevice(key: String) = prefs.edit().remove("device/$key").apply()

    fun device(store: Shelf, profile: Profile): Int {
        val saved = store.deviceArt(profile)
        if (!saved.isNullOrBlank()) return deviceNames.indexOf(saved).coerceAtLeast(0)
        val key = profile.dir.uri.toString()
        val index = device(key)
        if (prefs.contains("device/$key")) {
            store.saveDeviceArt(profile, deviceNames[index])
            removeDevice(key)
        }
        return index
    }

    fun hasLegacyChoices() = prefs.all.isNotEmpty()

    fun migrate(store: Shelf) {
        if (prefs.all.isEmpty()) return
        for (profile in store.profiles()) {
            device(store, profile)
            for (record in store.records(profile)) {
                val index = prefs.getInt("record/${record.id}", -1)
                if (index !in sleeveNames.indices) continue
                if (store.recordArt(record).isNullOrBlank()) {
                    store.saveRecordArt(record, sleeveNames[index])
                }
                prefs.edit().remove("record/${record.id}").apply()
            }
        }
    }

    fun sleeves(store: Shelf, records: List<Record>, scan: RecordLibraryScan? = null): Map<String, Int> {
        val saved = records.associateWith { store.recordArt(it, scan) }
        val unused = (sleeveNames.indices.toSet() - saved.values.map { sleeveNames.indexOf(it) }.toSet())
            .shuffled().toMutableList()
        return saved.map { (record, id) ->
            val known = sleeveNames.indexOf(id)
            val index = when {
                known >= 0 -> known
                !id.isNullOrBlank() -> 0
                unused.isNotEmpty() -> unused.removeAt(unused.lastIndex)
                else -> sleeveNames.indices.random()
            }
            if (id.isNullOrBlank()) store.saveRecordArt(record, sleeveNames[index])
            record.id to index
        }.toMap()
    }

    companion object {
        val deviceNames = listOf("black", "black & green", "white & grey", "white & green", "white & blue", "purple", "orange", "supercolor")
        val sleeveNames = listOf("ribbon", "half moon", "echo", "stairway", "last light", "overpass", "peak", "satellite", "keyhole", "signal", "vinyl", "aperture", "wave", "orbit", "horizon", "pinwheel", "junction", "bandshell")
        val devices = intArrayOf(R.drawable.fm_0, R.drawable.fm_1, R.drawable.fm_2, R.drawable.fm_3, R.drawable.fm_4, R.drawable.fm_5, R.drawable.fm_6, R.drawable.fm_7)
        val sleeves = intArrayOf(R.drawable.sleeve_0, R.drawable.sleeve_1, R.drawable.sleeve_2, R.drawable.sleeve_3, R.drawable.sleeve_4, R.drawable.sleeve_5, R.drawable.sleeve_6, R.drawable.sleeve_7, R.drawable.sleeve_8, R.drawable.sleeve_9, R.drawable.sleeve_10, R.drawable.sleeve_11, R.drawable.sleeve_12, R.drawable.sleeve_13, R.drawable.sleeve_14, R.drawable.sleeve_15, R.drawable.sleeve_16, R.drawable.sleeve_17)
    }
}
