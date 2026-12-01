package pl.ekim.fm1_flasher

import android.util.AtomicFile
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

data class Release(
    val name: String,
    val version: String,
    val hash: String,
    val product: String,
    val chip: String,
    val repo: String = "",
    val url: String = "",
    val author: String = "",
    val local: DocumentFile? = null,
    val pickedFile: Boolean = false,
    val hubUrl: String = "",
    val website: String = "",
) {
    val canInstall get() = local != null || url.isNotBlank() || hubUrl.isNotBlank()

    val title
        get() = "$name $version".trim()
}

class Catalog(private val shelf: Shelf, private val fetchHub: (() -> ByteArray)? = null) {
    var needsRetry = false
        private set
    private val cache = AtomicFile(File(shelf.ctx.filesDir, "hub.json"))
    var hubCheckedAt = 0L
        private set
    var status = ""

    private fun download(address: String, limit: Int, binary: Boolean = false): ByteArray {
        val u = URL(address)
        require(
            u.protocol == "https" &&
                u.host in setOf("api.github.com", "raw.githubusercontent.com", "thefirmwarehub.com")
        )
        val c = u.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 16000
            c.setRequestProperty("User-Agent", "jukebox-fm1/${BuildConfig.VERSION_NAME}")
            c.setRequestProperty(
                "Accept",
                if (binary) "application/octet-stream" else "application/json",
            )
            return c.inputStream.bounded(limit)
        } finally {
            c.disconnect()
        }
    }

    private fun online(refresh: Boolean = false): List<Release> {
        val prefs = shelf.ctx.getSharedPreferences("catalog", 0)
        val now = System.currentTimeMillis()
        val cached = runCatching { parse(JSONObject(String(cache.readFully()))) }.getOrNull()
        // v1 stored "attempt" before opening the connection, even when it was offline.
        // Only a complete usable catalog earns the daily refresh interval.
        val lastSuccess = prefs.getLong("success", cache.baseFile.lastModified())
        if (!refresh && !cached.isNullOrEmpty() && now - lastSuccess in 0 until 86_400_000L) {
            hubCheckedAt = lastSuccess
            return cached
        }
        return try {
            val bytes = fetchHub?.invoke() ?: download("https://thefirmwarehub.com/catalog.json", 6 * 1024 * 1024)
            val entries = parse(JSONObject(String(bytes)))
            check(entries.isNotEmpty()) { "Empty catalog" }
            val stream = cache.startWrite()
            try {
                stream.write(bytes)
                cache.finishWrite(stream)
            } catch (e: Exception) {
                cache.failWrite(stream)
                throw e
            }
            prefs.edit().putLong("success", now).remove("attempt").apply()
            hubCheckedAt = now
            entries
        } catch (e: Exception) {
            needsRetry = true
            status = if (cached.isNullOrEmpty()) "Couldn’t load The Firmware Hub. Connect to the internet and tap refresh."
                     else "Couldn’t refresh The Firmware Hub. Showing the saved catalog."
            cached.orEmpty()
        }
    }

    private fun parse(j: JSONObject): List<Release> {
        val rows = j.getJSONArray("firmwares")
        val result = mutableListOf<Release>()
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val repo = row.optString("repo")
            val asset = row.optString("asset").substringBefore(' ')
            val url =
                if (
                    repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
                        asset.matches(Regex("[0-9]+"))
                )
                    "https://api.github.com/repos/$repo/releases/assets/$asset"
                else ""
            val path = row.optString("pkg").removePrefix("/")
            val hubUrl = if (path.matches(Regex("""fw/[A-Za-z0-9_./+-]+\.fwsc""", RegexOption.IGNORE_CASE)) &&
                path.split('/').none { it == "." || it == ".." }
            ) "https://thefirmwarehub.com/$path" else ""
            val website = runCatching { java.net.URI(row.optString("site")) }.getOrNull()
                ?.takeIf { it.scheme.equals("https", true) && it.host != null && it.userInfo == null }
                ?.toString() ?: repo.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) }
                ?.let { "https://github.com/$it" }.orEmpty()
            if (
                row.optString("product").matches(Regex("FM-1_[0-9]+")) &&
                    row.optString("sha256").matches(Regex("[0-9a-f]{64}"))
            )
                result +=
                    Release(
                        row.getString("name"),
                        row.optString("version"),
                        row.getString("sha256"),
                        row.getString("product"),
                        row.optString("chip"),
                        repo,
                        url,
                        row.optString("author"),
                        hubUrl = hubUrl,
                        website = website,
                    )
        }
        j.optJSONObject("stock")?.let { row ->
            if (row.optString("sha256") == FlashWritePlan.STOCK_V15)
                result +=
                    Release(
                        "M-VAVE stock",
                        "015",
                        FlashWritePlan.STOCK_V15,
                        "FM-1_015",
                        "any",
                        "m-vave/fm1_open",
                        row.getString("source")
                            .replace("https://github.com/", "https://raw.githubusercontent.com/")
                            .replace("/blob/", "/"),
                        "M-VAVE",
                        website = "https://github.com/m-vave/fm1_open",
                    )
        }
        return result
    }

    // A catalog label is a display hint. It never authorizes a firmware update or a write.
    private val identityTitles by lazy {
        val bundled = shelf.ctx.assets.open("firmware-identities.json").bufferedReader().use { it.readText() }
        val saved = runCatching { parse(JSONObject(String(cache.readFully()))) }.getOrDefault(emptyList())
        (parse(JSONObject(bundled)) + saved).groupBy { it.product }
    }

    private fun releaseForProduct(product: String): Release? {
        if (product == "FM-1_015" || product == "FM-1_016") return null
        if (!product.matches(Regex("FM-1_[0-9]{4,16}"))) return null
        val matching = identityTitles[product].orEmpty().distinctBy { it.hash to it.title }
        return matching.singleOrNull()?.takeIf { it.name.isNotBlank() && it.version.isNotBlank() }
    }

    fun titleForProduct(product: String): String? = releaseForProduct(product)?.title

    fun nameForProduct(product: String): String? = when (product) {
        "FM-1_015", "FM-1_016" -> "M-VAVE stock"
        else -> releaseForProduct(product)?.name
    }

    fun list(chip: String, refresh: Boolean = false): List<Release> {
        val available = online(refresh).associateBy { it.hash }.toMutableMap()
        var invalid = 0
        for (file in
            shelf.firmware.listFiles().filter { it.name?.endsWith(".fwsc", true) == true }) {
            val item =
                runCatching {
                        val pkg = FirmwarePackage.inspect(shelf.bytes(file))
                        val known =
                            available[pkg.sha256]
                                ?: shelf.ctx
                                    .getSharedPreferences("packages", 0)
                                    .getString(pkg.sha256, null)
                                    ?.let {
                                        val j = JSONObject(it)
                                        Release(
                                            j.getString("name"),
                                            j.getString("version"),
                                            pkg.sha256,
                                            pkg.identity.toString(),
                                            j.getString("chip"),
                                            j.optString("repo"),
                                            website = j.optString("website"),
                                        )
                                    }
                        (known
                                ?: Release(
                                    file.name!!.dropLast(5),
                                    pkg.identity.version,
                                    pkg.sha256,
                                    pkg.identity.toString(),
                                    "unknown",
                                ))
                            .copy(local = file)
                    }
                    .getOrNull()
            if (item != null) available[item.hash] = item else invalid++
        }
        if (invalid > 0) status += " $invalid unreadable package(s)."
        return available.values
            .filter { it.chip != "old" || chip == "old" }
            .sortedBy { it.name.lowercase() }
    }

    // GitHub attests the asset digest. Chip support remains unknown unless the hub indexed these
    // exact bytes.
    fun earlier(current: Release, page: Int): Pair<List<Release>, Boolean> {
        require(page > 0 && Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(current.repo))
        val base = "https://api.github.com/repos/${current.repo}/releases"
        require(current.url.startsWith("$base/assets/"))
        val meta = JSONObject(String(download(current.url, 512 * 1024)))
        fun stem(filename: String) =
            filename
                .lowercase()
                .removeSuffix(".fwsc")
                .replace(Regex("""[-_. ]?v?\d+(?:[._-]\d+)+(?:[-_.]?\d+)*$"""), "")
                .trimEnd('-', '_', '.')
        val filename = meta.getString("name")
        val releases = JSONArray(String(download("$base?per_page=30&page=$page", 4 * 1024 * 1024)))
        val found = mutableListOf<Release>()
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val assets = release.getJSONArray("assets")
            for (a in 0 until assets.length()) {
                val asset = assets.getJSONObject(a)
                val file = asset.optString("name")
                val digest = asset.optString("digest").removePrefix("sha256:")
                if (
                    !file.endsWith(".fwsc", true) ||
                        stem(file) != stem(filename) ||
                        !digest.matches(Regex("[0-9a-f]{64}")) ||
                        asset.optLong("size") !in 960L..FirmwarePackage.MAX_SIZE.toLong()
                )
                    continue
                found +=
                    Release(
                        current.name,
                        release.getString("tag_name"),
                        digest,
                        "",
                        "unknown",
                        current.repo,
                        "$base/assets/${asset.getLong("id")}",
                        current.author,
                    )
            }
        }
        val indexed = online().associateBy { it.hash }
        return found.distinctBy { it.hash }.map { indexed[it.hash] ?: it } to
            (releases.length() == 30)
    }

    fun pickedPackage(file: DocumentFile, chip: String): Release {
        val pkg = FirmwarePackage.inspect(shelf.bytes(file))
        val known = if (pkg.sha256 == FlashWritePlan.STOCK_V15)
            Release("M-VAVE stock", "015", pkg.sha256, pkg.identity.toString(), "any")
        else identityTitles[pkg.identity.toString()].orEmpty().lastOrNull { it.hash == pkg.sha256 }
        val saved = shelf.ctx.getSharedPreferences("packages", 0).getString(pkg.sha256, null)?.let(::JSONObject)
        val release = known ?: Release(
            saved?.optString("name") ?: file.name.orEmpty().substringBeforeLast('.'),
            saved?.optString("version") ?: pkg.identity.version, pkg.sha256, pkg.identity.toString(),
            saved?.optString("chip") ?: "unknown",
        )
        require(release.chip != "old" || chip == "old") { "This firmware requires an old-chip FM-1." }
        return release.copy(local = file, pickedFile = true)
    }

    fun prepare(r: Release): ByteArray =
        prepare(r) { download(it, FirmwarePackage.MAX_SIZE, true) }

    internal fun prepare(r: Release, fetch: (String) -> ByteArray): ByteArray {
        require(r.canInstall) { "No firmware package is available for this version." }
        fun verify(data: ByteArray) = data.also {
            FirmwarePackage.parse(
                data, r.hash, r.product.ifBlank { FirmwarePackage.productPrefix(data) },
            )
        }
        val data = when {
            r.local != null -> verify(shelf.bytes(r.local))
            r.url.isBlank() -> verify(fetch(r.hubUrl))
            r.hubUrl.isBlank() -> verify(fetch(r.url))
            else -> try {
                verify(fetch(r.url))
            } catch (primary: Exception) {
                if (primary is InterruptedException || primary is java.util.concurrent.CancellationException) throw primary
                try {
                    verify(fetch(r.hubUrl))
                } catch (fallback: Exception) {
                    if (fallback !== primary) fallback.addSuppressed(primary)
                    throw fallback
                }
            }
        }
        if (r.local == null || r.pickedFile) {
            val name = safeName(if (r.pickedFile) r.local!!.name!!.substringBeforeLast('.') else r.title)
            val existing = shelf.firmware.findFile("$name.fwsc")
            if (existing == null || !shelf.bytes(existing).contentEquals(data)) {
                val file = if (existing == null) "$name.fwsc" else "$name-${r.hash}.fwsc"
                val same = shelf.firmware.findFile(file)
                if (same == null) shelf.put(shelf.firmware, file, data)
                else check(shelf.bytes(same).contentEquals(data))
            }
        }
        shelf.ctx
            .getSharedPreferences("packages", 0)
            .edit()
            .putString(
                r.hash,
                JSONObject()
                    .put("name", r.name)
                    .put("version", r.version)
                    .put("chip", r.chip)
                    .put("repo", r.repo)
                    .put("website", r.website)
                    .toString(),
            )
            .apply()
        return data
    }
}
