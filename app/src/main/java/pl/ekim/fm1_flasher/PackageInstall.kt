package pl.ekim.fm1_flasher

import java.util.zip.CRC32

internal data class FlashResource(val start: Int, val bytes: ByteArray) {
    val end = start + bytes.size

    fun fits(region: FlashLayout.Region) = start >= region.start && end <= region.end
}

internal class PackageInstall(val firmware: FirmwarePackage, externalResource: FlashResource? = null) {
    val resources: List<FlashResource>
    val midiParts: List<FirmwarePackage.Part>
    val needsMidi get() = midiParts.isNotEmpty()

    init {
        val direct = listOfNotNull(externalResource).toMutableList()
        val midi = mutableListOf<FirmwarePackage.Part>()
        for (part in firmware.parts) {
            when {
                part.type == 101 && part.name == "res.bin" -> direct += resource(part)
                (part.type == 200 || part.type == 201) && part.address == 0L && (
                    part.type == 200 && part.isNamed("bt.bin", "JBT1") ||
                        part.type == 201 && part.isNamed("c2.bin", "JBC2")
                    ) -> {
                    val length = Protocol.uint(part.bytes, 4, 4)
                    val crc = CRC32().apply { update(part.bytes, 32, part.bytes.size - 32) }.value
                    require(length == (part.bytes.size - 32).toLong() &&
                        Protocol.uint(part.bytes, 8, 4) == crc) { "The ${part.name} checksum is invalid." }
                    midi += part
                }
                part.address == 0L && part.name in vendorMetadata[part.type].orEmpty() -> Unit
                else -> error("This package contains an unsupported section: ${part.name} (type ${part.type}).")
            }
        }
        require(direct.size <= 1 && midi.distinctBy { it.type }.size == midi.size) {
            "The firmware package has duplicate resource sections."
        }
        resources = direct
        midiParts = midi
    }

    private fun FirmwarePackage.Part.isNamed(file: String, magic: String) =
        name == file && bytes.size > 32 && bytes.decodeToString(0, 4) == magic

    internal fun resource(part: FirmwarePackage.Part): FlashResource {
        val bytes = part.bytes
        val magic = bytes.take(4).toByteArray().decodeToString()
        // FM1Kit's RES1 layout and SloppyLoops' MRS1 mapping.
        val address = when {
            magic == "RES1" -> part.address
            magic == "MRS1" && part.address == 0L -> 0xcb000L
            else -> error("This firmware’s resource format or destination is unsupported.")
        }
        val length = resourceLength(bytes, 0)
        require(length != null && address % FlashLayout.SECTOR == 0L &&
            address >= maxOf(0x97000, firmware.flashImage.size) && address < 0xe0000) {
            "The embedded resource header, checksum or destination is invalid."
        }
        val end = (length + FlashLayout.SECTOR - 1) / FlashLayout.SECTOR * FlashLayout.SECTOR
        require(address + end <= 0xe0000) { "Embedded resources extend beyond their flash area." }
        return FlashResource(address.toInt(), ByteArray(end) { i -> if (i < length) bytes[i] else 0xff.toByte() })
    }

    fun applyResources(before: ByteArray, target: ByteArray, key: Int, update: Boolean): List<IntRange> {
        if (resources.isEmpty()) return emptyList()
        val layout = FlashLayout.analyze(target, key)
        return resources.map { resource ->
            // The stock-style app table reserves a wide VM region for vendor storage.
            // These formats explicitly place resources inside that region on supported packages.
            require(layout.regions.any {
                it.name in setOf("tools_region_unknown", "tools_region_settings") && resource.fits(it)
            }) {
                "Embedded resources overlap a reserved flash area."
            }
            if (update) {
                val occupied = resourceLength(before, resource.start)
                val oldSectors = ((occupied ?: 0) + FlashLayout.SECTOR - 1) / FlashLayout.SECTOR
                val knownEnd = resource.start + oldSectors * FlashLayout.SECTOR
                require((knownEnd until resource.end).all { before[it] == 0xff.toByte() }) {
                    "The new resources overlap data in this record. Create a new record instead."
                }
            }
            resource.bytes.copyInto(target, resource.start)
            resource.start until resource.end
        }
    }

    fun checkMidiComponents(image: ByteArray, bluetoothVerified: Boolean) {
        for (part in midiParts) {
            // The firmware's INFO check verifies the Bluetooth segment's own build and CRC.
            // Other sections must appear in the verified full readback.
            if (part.type == 200 && bluetoothVerified) continue
            val found = image.indexOfBytes(part.bytes)
            check(found >= FlashLayout.BOOT_END && found + part.bytes.size <= FlashLayout.FACTORY) {
                "The updater finished but jukebox could not verify ${part.name} in the full flash."
            }
        }
    }

    private fun ByteArray.indexOfBytes(needle: ByteArray): Int {
        for (offset in FlashLayout.BOOT_END..FlashLayout.FACTORY - needle.size) {
            if (needle.indices.all { this[offset + it] == needle[it] }) return offset
        }
        return -1
    }

    private companion object {
        val vendorMetadata = mapOf(
            2 to setOf("info.log"), 50 to setOf("USR"), 52 to setOf("isd_config.ini"),
            161 to setOf("blimit.bin"), 251 to setOf("script.ver", "farg.cfg"), 255 to setOf("tail.bin"),
        )

        fun resourceLength(bytes: ByteArray, start: Int): Int? {
            if (start + 32 > bytes.size || bytes.decodeToString(start, start + 4) !in setOf("RES1", "MRS1")) return null
            val length = Protocol.uint(bytes, start + 4, 4)
            if (length > bytes.size - start - 32) return null
            fun crc(offset: Int, size: Int) = CRC32().apply { update(bytes, offset, size) }.value
            if (crc(start, 28) != Protocol.uint(bytes, start + 28, 4) ||
                crc(start + 32, length.toInt()) != Protocol.uint(bytes, start + 8, 4)) return null
            return 32 + length.toInt()
        }
    }
}
