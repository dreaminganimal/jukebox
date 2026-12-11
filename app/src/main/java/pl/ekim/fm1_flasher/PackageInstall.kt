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
        val sectorTables = mutableListOf<FirmwarePackage.Part>()
        for (part in firmware.parts) {
            val format = part.magic
            when {
                part.address == 0L && part.name in vendorMetadata[part.type].orEmpty() -> Unit
                part.type == 102 && part.name == "crcs.bin" && part.address == 0L -> sectorTables += part
                part.type == 101 && (format == "MRS1" || format == "RES1" && part.address != 0L) ->
                    direct += resource(part)
                else -> {
                    // Keep the existing integrity checks for these known formats.
                    // Other embedded sections can use the same updater path.
                    if (format == "JBT1" || format == "JBC2") {
                        val bytes = part.bytes
                        require(bytes.size > 32 && Protocol.uint(bytes, 4, 4) == (bytes.size - 32).toLong() &&
                            CRC32().apply { update(bytes, 32, bytes.size - 32) }.value == Protocol.uint(bytes, 8, 4)) {
                            "The ${part.name} checksum is invalid."
                        }
                    }
                    midi += part
                }
            }
        }
        require(direct.size <= 1) { "The firmware package has duplicate direct resources." }
        if (sectorTables.isNotEmpty()) {
            // The updater can use these checksums to skip unchanged sectors. A direct write
            // compares the actual bytes and verifies its readback, so the table stays off flash.
            val appSize = firmware.flashImage.size - FlashLayout.BOOT_END
            val resourceSize = direct.sumOf { it.bytes.size }
            require(sectorTables.size == 1 && appSize > 0 && appSize % FlashLayout.SECTOR == 0 &&
                sectorTables.single().bytes.size == (appSize + resourceSize) / FlashLayout.SECTOR * 4) {
                "The package has an invalid sector checksum table."
            }
        }
        if (midi.isNotEmpty()) {
            require(isFeluccaUpdater(firmware.updater)) {
                "The package needs an unsupported MIDI updater for ${midi.joinToString { it.name }}."
            }
        }
        resources = direct
        midiParts = midi
    }

    val needsBluetoothCheck get() = midiParts.any { it.magic == "JBT1" }

    private val FirmwarePackage.Part.magic
        get() = if (bytes.size >= 4) bytes.decodeToString(0, 4) else ""

    // The Felucca-family stage-one loader validates both headers and the family
    // signature. FlashSession also checks the identity on the actual MIDI connection.
    private fun isFeluccaUpdater(updater: ByteArray): Boolean {
        if (updater.size < 0x88 ||
            Protocol.uint(updater, 4, 4) != 0x20L ||
            Protocol.uint(updater, 8, 4) != (updater.size - 0x20).toLong() ||
            updater[12] != 0x41.toByte() ||
            Protocol.uint(updater, 0x28, 4) != 0x01c0a800L ||
            Protocol.uint(updater, 0x24, 4) !in 1L..0x14000L) return false
        return FirmwarePackage.crc16(updater, 2, 32) == Protocol.uint(updater, 0, 2).toInt() &&
            FirmwarePackage.crc16(updater, 34, 64) == Protocol.uint(updater, 32, 2).toInt() &&
            updater.decodeToString(0x48, 0x88).contains("FELUCCA-LOADER-1")
    }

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
        require(length != null) { "The embedded resource header or checksum is invalid." }
        require(address % FlashLayout.SECTOR == 0L && address >= firmware.flashImage.size) {
            "The embedded resource overlaps the firmware or is not sector-aligned."
        }
        val end = (length + FlashLayout.SECTOR - 1) / FlashLayout.SECTOR * FlashLayout.SECTOR
        require(address + end <= FlashLayout.FACTORY) { "Embedded resources extend into protected factory flash." }
        return FlashResource(address.toInt(), ByteArray(end) { i -> if (i < length) bytes[i] else 0xff.toByte() })
    }

    fun applyResources(before: ByteArray, target: ByteArray, key: Int, update: Boolean): List<IntRange> {
        if (resources.isEmpty()) return emptyList()
        val layout = FlashLayout.analyze(target, key)
        return resources.map { resource ->
            require(layout.regions.any {
                resource.fits(it) && (it.name == "tools_region_sounds" ||
                    it.name in setOf("tools_region_unknown", "tools_region_settings") &&
                    resource.start >= 0x97000 && resource.end <= 0xe0000)
            }) {
                "The embedded resource destination is outside a supported data region."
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
            if (part.magic == "JBT1" && bluetoothVerified) continue
            check(image.containsInstalledPart(part.bytes)) {
                "The updater finished but jukebox could not verify ${part.name} in the full flash."
            }
        }
    }

    private fun ByteArray.containsInstalledPart(part: ByteArray): Boolean {
        for (offset in FlashLayout.BOOT_END..FlashLayout.FACTORY - part.size) {
            if (this[offset] == part[0] && part.indices.all { this[offset + it] == part[it] }) return true
        }
        return false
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
