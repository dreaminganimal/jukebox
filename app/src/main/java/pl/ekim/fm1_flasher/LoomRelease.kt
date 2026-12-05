package pl.ekim.fm1_flasher

internal data class LoomRelease(val label: String, val layout: LoomBank.Layout) {
    val folder get() = "LOOM-8-$label"

    companion object {
        fun parse(identity: FirmwareIdentity): LoomRelease? {
            val version = identity.version
            if (identity.model != "FM-1" || !version.matches(Regex("10[0-9]{6}"))) return null
            val major = version.substring(2, 4).toInt()
            val minor = version.substring(4, 6).toInt()
            val patch = version.substring(6, 8).toInt()
            if (major == 0 && minor < 8) return null
            val layout = if (major == 0 && minor < 19) LoomBank.Layout.EARLY else LoomBank.Layout.CURRENT
            return LoomRelease(if (patch == 0) "$major.$minor" else "$major.$minor.$patch", layout)
        }
    }
}
