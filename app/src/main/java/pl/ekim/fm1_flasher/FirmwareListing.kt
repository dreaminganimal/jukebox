package pl.ekim.fm1_flasher

import java.util.Locale

internal fun firmwareNameKey(name: String) =
    name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

internal val Release.groupKey get() = "${repo.lowercase(Locale.ROOT)}|${firmwareNameKey(name)}"

internal val Release.versionKey get() = version.lowercase(Locale.ROOT).removePrefix("v")

private val filenameVersion = Regex(
    """^(.+?)[ _-]+(v?\d+(?:\.\d+)+(?:[a-z]\d*)?(?:[-+][a-z0-9][a-z0-9.-]*)?)$""",
    RegexOption.IGNORE_CASE,
)

internal fun installerNameAndVersion(filename: String, hash: String = ""): Pair<String, String> {
    val stem = filename.substringBeforeLast('.').let { if (hash.isEmpty()) it else it.removeSuffix("-$hash") }
    val match = filenameVersion.matchEntire(stem.trim()) ?: return stem to ""
    return match.groupValues[1] to match.groupValues[2]
}

private val releaseNumber = Regex("""^(\d+(?:\.\d+)*)(.*)$""")
private val suffixTokens = Regex("""\d+|[a-z]+""")

private fun compareVersions(left: String, right: String): Int {
    val a = releaseNumber.matchEntire(left) ?: return if (releaseNumber.matches(right)) -1 else left.compareTo(right)
    val b = releaseNumber.matchEntire(right) ?: return 1
    val first = a.groupValues[1].split('.')
    val second = b.groupValues[1].split('.')
    repeat(maxOf(first.size, second.size)) { index ->
        val difference = first.getOrNull(index).orEmpty().compareNumeric(second.getOrNull(index).orEmpty())
        if (difference != 0) return difference
    }
    val aSuffix = a.groupValues[2].substringBefore('+')
    val bSuffix = b.groupValues[2].substringBefore('+')
    if (aSuffix.isBlank() != bSuffix.isBlank()) return if (aSuffix.isBlank()) 1 else -1
    val aTokens = suffixTokens.findAll(aSuffix).map { it.value }.toList()
    val bTokens = suffixTokens.findAll(bSuffix).map { it.value }.toList()
    for ((x, y) in aTokens.zip(bTokens)) {
        val difference = if (x.first().isDigit() && y.first().isDigit()) x.compareNumeric(y) else x.compareTo(y)
        if (difference != 0) return difference
    }
    return aTokens.size.compareTo(bTokens.size)
}

private fun String.compareNumeric(other: String): Int {
    val a = trimStart('0')
    val b = other.trimStart('0')
    return if (a.length == b.length) a.compareTo(b) else a.length.compareTo(b.length)
}

internal val newestFirmwareFirst = Comparator<Release> { a, b -> compareVersions(b.versionKey, a.versionKey) }
    .thenByDescending { it.offlineReady }
    .thenByDescending { it.canInstall }
    .thenByDescending { it.local != null }

internal fun List<Release>.displayVersions(): List<Release> = sortedWith(newestFirmwareFirst)
    .distinctBy { it.versionKey.ifBlank { it.hash } }

internal fun Release.isEarlierThan(current: Release) =
    hash != current.hash && compareVersions(versionKey, current.versionKey) < 0

internal fun Release.offlineVersionLabel() =
    version.ifBlank { "version unknown" } + if (offlineReady) " · offline" else ""
