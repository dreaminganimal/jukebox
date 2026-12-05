package pl.ekim.fm1_flasher

import java.util.zip.CRC32

/** M-PYRE's published four-slot FSMP format and editor protocol. */
internal class SoundPack(bytes: ByteArray) {
    private data class Slot(val index: Int, val address: Int, val header: ByteArray, val data: ByteArray) {
        fun installed(image: ByteArray) =
            header.indices.all { image[address + it] == header[it] } &&
                data.indices.all { image[address + 512 + it] == data[it] }
    }

    private val slots: List<Slot>

    init {
        require(bytes.size == SIZE) { "The sound pack has an unexpected size." }
        slots = addresses.mapIndexed { index, address ->
            val start = index * SLOT_SIZE
            val header = bytes.copyOfRange(start, start + 480)
            val length = Protocol.uint(header, 16, 4)
            require(header.decodeToString(0, 4) == "FSMP" && Protocol.uint(header, 4, 2) == 1L &&
                header[6] in 1..16 && length in 1..(SLOT_SIZE - 512).toLong()) {
                "The sound pack header for USR${index + 1} is invalid."
            }
            val data = bytes.copyOfRange(start + 512, start + 512 + length.toInt())
            val crc = CRC32().apply { update(data) }.value
            require(crc == Protocol.uint(header, 20, 4)) {
                "The sound pack checksum for USR${index + 1} does not match."
            }
            Slot(index, address, header, data)
        }
    }

    fun checkUpdate(image: ByteArray) {
        require(slots.all { slot ->
            slot.installed(image) || (slot.address until slot.address + SLOT_SIZE).all { image[it] == 0xff.toByte() }
        }) { "Updating the sound pack would replace samples in this record. Create a new record to install it." }
    }

    fun install(midi: EditorMidi, verifiedImage: ByteArray, report: (String) -> Unit) {
        val info = midi.request(1, attempts = 3)
        val end = info.indexOf(0)
        check(end > 0 && info.decodeToString(0, end).contains("M-PYRE", true)) {
            "The FM-1 did not identify itself as M-PYRE for the sound pack."
        }
        val count = midi.request(15).firstOrNull()?.toInt()
        check(count == addresses.size) { "This firmware does not expose the expected four sound pack slots." }
        val remaining = slots.filterNot { it.installed(verifiedImage) }
        val total = remaining.sumOf { it.data.size }
        var written = 0
        for (slot in remaining) {
            val id = slot.index.toByte()
            fun checkStatus(reply: ByteArray) {
                check(reply.lastOrNull() == 0.toByte()) {
                    "The sound pack write for USR${slot.index + 1} returned ${reply.lastOrNull()}."
                }
            }
            checkStatus(midi.request(11, byteArrayOf(id), match = { it.size == 2 && it[0] == id }))
            for (start in slot.data.indices step 256) {
                val offset = start + 512
                val prefix = byteArrayOf(id, (offset and 127).toByte(), (offset shr 7 and 127).toByte(),
                    (offset shr 14).toByte())
                val data = slot.data.copyOfRange(start, minOf(start + 256, slot.data.size))
                checkStatus(midi.request(12, prefix + editorPack7(data), match = { reply ->
                    reply.size == 5 && prefix.indices.all { reply[it] == prefix[it] }
                }))
                val oldPercent = written * 100 / total
                written += data.size
                val percent = written * 100 / total
                if (percent != oldPercent) report("installing sound pack over USB MIDI · $percent%")
            }
            checkStatus(midi.request(13, byteArrayOf(id) + editorPack7(slot.header), timeout = 3000,
                match = { it.size == 2 && it[0] == id }))
        }
    }

    fun verifyFlash(image: ByteArray) {
        check(slots.all { it.installed(image) }) { "The full flash readback did not match the sound pack." }
    }

    companion object {
        private const val SLOT_SIZE = 80 * 1024
        const val SIZE = 4 * SLOT_SIZE
        private val addresses = intArrayOf(0xa0000, 0xb4000, 0xc8000, 0xe7000)
    }
}
