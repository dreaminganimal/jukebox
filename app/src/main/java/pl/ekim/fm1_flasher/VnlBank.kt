package pl.ekim.fm1_flasher

import android.os.SystemClock
import java.util.zip.CRC32

/** Published VNL-1 releases with the same VNLB format, sample data, and flash layout. */
internal object VnlReleases {
    const val REPO = "pianomansam/fm1-vnl"
    const val BANK_HASH = "b78ed9b97c4466a4fc8e25c657bd42daea26a2cac528588cf5693d66fa0e5733"
    private val versions = mapOf(
        "bf7f959f0aeac9a0cb4718a61d3f59314c52ff63ea557fd8e591ef6300957caf" to "0.9.0",
        "f1eb3d76b085087ae6d737083af92414e6342b2385b6f79cc30a74c93d1900cf" to "0.9.1",
        "1f065557fe696da781606e3428d535b7dcd37fdf02ce5577713534c3360f0232" to "0.9.2",
    )
    private val identity = Regex("FM-1_2200[0-9]{4}")

    fun version(firmware: FirmwarePackage, repo: String): String? =
        version(firmware.sha256, firmware.identity.toString(), repo)

    fun version(hash: String, product: String, repo: String): String? {
        val version = versions[hash]
        require(version != null || !identity.matches(product) && !repo.equals(REPO, true)) {
            "This VNL-1 release has no verified sample-bank installer in jukebox."
        }
        return version
    }
}

/** VNL-1 uses the regular firmware read-request framing for its separate bank upload. */
internal class VnlBank(private val bytes: ByteArray) {
    companion object {
        const val SIZE = 339281
        private const val HEADER = 16
        private const val SPLIT = HEADER + 294472
        private const val FIRST = 0x93000
        private const val SECOND = 0xE5000
        private const val SUCCESS = 0xC0000000L
        private const val FAILURE = 0xCF000000L
    }

    init {
        require(bytes.size == SIZE && bytes.decodeToString(0, 4) == "VNLB" &&
            Protocol.uint(bytes, 4, 4) == 2L && Protocol.uint(bytes, 8, 4) == (SIZE - HEADER).toLong() &&
            Protocol.uint(bytes, 12, 4) == CRC32().apply { update(bytes, HEADER, SIZE - HEADER) }.value) {
            "The VNL-1 sample bank is invalid."
        }
    }

    fun matches(flash: ByteArray): Boolean =
        flash.size == FlashLayout.SIZE &&
            (0 until SPLIT).all { bytes[it] == flash[FIRST + it] } &&
            (SPLIT until bytes.size).all { bytes[it] == flash[SECOND + it - SPLIT] }

    fun install(link: MidiConnection, report: (String) -> Unit, now: () -> Long = SystemClock::elapsedRealtime) {
        report("installing the VNL-1 sample bank")
        val crc = CRC32().apply { update(bytes) }.value
        link.send(Protocol.frame(0x60, Protocol.little(bytes.size.toLong(), 4) + Protocol.little(crc, 4)))
        val until = now() + 180_000L
        var sentData = false
        var progress = -1
        while (now() < until) {
            val packet = link.receive(minOf(15_000L, (until - now()).coerceAtLeast(1)))
                ?: error("VNL-1 stopped responding during the sample bank install.")
            val request = Protocol.request(packet) ?: continue
            val address = request.address
            if (address == SUCCESS || address and 0xff000000L == FAILURE) {
                check(request.length == 8) { "VNL-1 returned an invalid sample bank result." }
                link.send(Protocol.response(request, "success\u0000".encodeToByteArray()))
                if (address and 0xff000000L == FAILURE) {
                    error(when (val code = address and 0xffffL) {
                        3L -> "VNL-1 refused a sample bank that does not match its firmware."
                        10L -> "Stop playback on the FM-1 before installing the VNL-1 sample bank."
                        else -> "VNL-1 could not install the sample bank (error $code)."
                    })
                }
                check(sentData) { "VNL-1 reported success without requesting the sample bank." }
                return
            }
            check(request.length in 1..Protocol.MAX_DATA && address + request.length <= bytes.size) {
                "VNL-1 requested data outside the sample bank."
            }
            val start = address.toInt()
            val end = start + request.length
            link.send(Protocol.response(request, bytes.copyOfRange(start, end)))
            sentData = true
            val percent = end * 100 / bytes.size
            if (percent > progress) {
                progress = percent
                report("installing the VNL-1 sample bank · $percent%")
            }
        }
        error("The VNL-1 sample bank install timed out.")
    }
}
