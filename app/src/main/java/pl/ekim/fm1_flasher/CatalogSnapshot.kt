package pl.ekim.fm1_flasher

import android.util.AtomicFile
import androidx.documentfile.provider.DocumentFile
import android.net.Uri
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal val firmwareCategories = linkedMapOf(
    "synth" to "synths", "groove" to "grooveboxes", "drums" to "drums & samplers",
    "chords" to "chords", "tracker" to "trackers", "other" to "other",
)

internal data class FirmwareFilters(
    val offline: Boolean = false,
    val favorites: Boolean = false,
    val category: String? = null,
) {
    val count get() = listOf(offline, favorites, category != null).count { it }

    fun accepts(releases: List<Release>, favorite: Boolean) =
        (!offline || releases.any { it.offlineReady }) && (!favorites || favorite) &&
            (category == null || releases.any { category in it.categories })
}

internal fun firmwareTags(vararg fields: Any?): Set<String> = buildSet {
    for (field in fields) {
        val array = when (field) {
            is JSONArray -> field
            is String -> if (field.trimStart().startsWith("[")) runCatching { JSONArray(field) }.getOrNull() else null
            else -> null
        }
        val entries = if (array != null) List(array.length()) { array.opt(it) } else listOf(field)
        for (entry in entries) {
            if (entry is String && entry.isNotBlank()) add(entry.trim().lowercase(java.util.Locale.ROOT))
        }
    }
}

internal fun readFirmwareTags(row: JSONObject) = firmwareTags(row.opt("categories"), row.opt("category"))

/** A display cache scoped to a library. An install still validates the selected package. */
internal class CatalogSnapshot(private val shelf: Shelf) {
    private companion object { val lock = Any() }
    private val file = AtomicFile(File(shelf.ctx.filesDir,
        "catalog-grouped-${platformSha256(shelf.root.uri.toString().encodeToByteArray())}.json"))

    fun read(): List<Release>? = synchronized(lock) { readRows() }

    private fun readRows(): List<Release>? = runCatching {
        val items = JSONArray(file.readFully().decodeToString())
        List(items.length()) { index ->
            val row = items.getJSONObject(index)
            Release(row.getString("name"), row.getString("version"), row.getString("hash"),
                row.getString("product"), row.getString("chip"), row.optString("repo"), row.optString("url"),
                row.optString("author"), local = row.optString("local").takeIf { it.isNotEmpty() }?.let {
                    DocumentFile.fromSingleUri(shelf.ctx, Uri.parse(it))
                }, hubUrl = row.optString("hubUrl"), website = row.optString("website"),
                categories = readFirmwareTags(row), offlineReady = row.optBoolean("offline"),
                description = row.optString("description"))
        }
    }.getOrNull()

    fun update(transform: (List<Release>) -> List<Release>) = synchronized(lock) {
        transform(readRows().orEmpty()).also(::writeRows)
    }

    fun putInstaller(release: Release) = update { rows ->
        val known = rows.firstOrNull { it.hash == release.hash }
        rows.filterNot { it.hash == release.hash } + if (known == null) release
            else known.copy(local = release.local, offlineReady = release.offlineReady)
    }

    fun save(releases: List<Release>) = synchronized(lock) { writeRows(releases) }

    private fun writeRows(releases: List<Release>) {
        val items = JSONArray()
        for (release in releases) items.put(JSONObject()
            .put("name", release.name).put("version", release.version).put("hash", release.hash)
            .put("product", release.product).put("chip", release.chip).put("repo", release.repo)
            .put("url", release.url).put("author", release.author).put("local", release.local?.uri?.toString())
            .put("hubUrl", release.hubUrl).put("website", release.website).put("categories", JSONArray(release.categories))
            .put("description", release.description)
            .put("offline", release.offlineReady))
        val bytes = items.toString().encodeToByteArray()
        if (runCatching { file.readFully().contentEquals(bytes) }.getOrDefault(false)) return
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}
