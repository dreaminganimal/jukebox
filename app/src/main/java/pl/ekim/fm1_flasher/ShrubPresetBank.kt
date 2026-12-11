package pl.ekim.fm1_flasher

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import org.json.JSONObject

/** Preset and user wavetable data from Xfer's FjordLead 1 bank. */
internal class ShrubPresetBank(data: ByteArray) {
    private val records: List<ByteArray>
    private val waveBank: ByteArray

    init {
        require(data.size <= MAX_BYTES && platformSha256(data) == SHA256) {
            "Xfer’s FjordLead 1 bank changed or is damaged."
        }
        val bank = JSONObject(data.decodeToString())
        val slots = bank.getJSONArray("slots")
        val waves = bank.getJSONArray("banks")
        require(bank.getString("format") == "shrub-bank" && bank.getInt("version") == 1 &&
            slots.length() == SLOT_COUNT && waves.length() == 3 && waves.isNull(1) &&
            waves.isNull(2) && bank.isNull("drums")) { "This SHRUB bank has an unsupported layout." }
        waveBank = Base64.getDecoder().decode(waves.getString(WAVE_BANK_SLOT))
        require(waveBank.size in (WAVE_DATA_START + 1)..MAX_WAVE_BANK &&
            waveBank.decodeToString(0, 4) == "SHWT" &&
            Protocol.uint(waveBank, 16, 4) == (waveBank.size - WAVE_DATA_START).toLong() &&
            Protocol.uint(waveBank, 20, 4) == CRC32().apply {
                update(waveBank, WAVE_DATA_START, waveBank.size - WAVE_DATA_START)
            }.value) { "The FjordLead 1 wavetables are damaged." }
        records = List(SLOT_COUNT) { index ->
            Base64.getDecoder().decode(slots.getString(index)).also { record ->
                require(record.size in 21..MAX_RECORD && record[0] == 3.toByte() &&
                    Protocol.uint(record, 18, 2) == (record.size - 20).toLong()) {
                    "FjordLead 1 preset ${index + 1} has an invalid record."
                }
            }
        }
    }

    fun install(
        midi: MidiConnection,
        version: String,
        checkConnection: () -> Unit,
        report: (String) -> Unit,
        now: () -> Long = { System.nanoTime() / 1_000_000 },
    ): Int {
        val link = PresetLink(midi, checkConnection, now)
        if (!link.usesWritablePresets(version)) return 0
        val empty = link.emptySlots()
        if (empty.isEmpty()) return 0
        link.installWavetables(waveBank, report)
        var written = 0
        var percent = -1
        for ((index, slot) in empty.withIndex()) {
            val progress = index * 100 / empty.size
            if (progress != percent) report("installing FjordLead 1 presets · $progress%")
            percent = progress
            val expected = records[slot]
            for (attempt in 0..2) {
                try {
                    val previous = link.readSlot(slot)
                    if (previous == null) link.writeSlot(slot, expected)
                    if (previous == null || previous.contentEquals(expected)) {
                        check(link.readSlot(slot)?.contentEquals(expected) == true) {
                            "SHRUB preset ${slot + 1} did not verify."
                        }
                        written++
                    }
                    break
                } catch (e: IllegalStateException) {
                    if (attempt == 2) throw e
                }
            }
        }
        return written
    }

    private class PresetLink(
        val midi: MidiConnection,
        val checkConnection: () -> Unit,
        val clock: () -> Long,
    ) {
        private var sequence = 0

        private fun request(command: Int, payload: ByteArray = byteArrayOf(), timeout: Long = 2500): ByteArray {
            checkConnection()
            sequence = (sequence + 1) and 127
            midi.send(PREFIX + byteArrayOf(command.toByte(), sequence.toByte()) + payload + END)
            val deadline = clock() + timeout
            while (true) {
                val remaining = deadline - clock()
                val reply = if (remaining > 0) midi.receive(remaining) else null
                checkNotNull(reply) { "SHRUB did not reply while loading presets." }
                if (reply.size !in 8..600 || reply.last() != END ||
                    !PREFIX.indices.all { reply[it] == PREFIX[it] } ||
                    reply[4].toInt() != command + 0x10 || reply[5].toInt() != sequence ||
                    (4 until reply.lastIndex).any { reply[it].toInt() < 0 }) continue
                checkConnection()
                check(reply[6].toInt() == 0) { "SHRUB rejected the preset request (status ${reply[6]})." }
                return reply.copyOfRange(7, reply.lastIndex)
            }
        }

        fun usesWritablePresets(version: String): Boolean {
            val data = request(0x20)
            check(data.size >= 18 && read14(data, 0) >= 2 && read14(data, 11) == SLOT_COUNT) {
                "The running SHRUB build does not support this preset bank."
            }
            val end = data.indexOf(0, 16)
            val running = if (end > 16) data.decodeToString(16, end) else ""
            check(running.isNotBlank() && (version.isBlank() ||
                running.trimStart('v', 'V').equals(version.trimStart('v', 'V'), true))) {
                "The running SHRUB version does not match the selected installer."
            }
            if (read14(data, 9) > 0) return false
            check(data[15].toInt() == 0) { "SHRUB cannot save presets on this flash chip." }
            return true
        }

        fun emptySlots(): List<Int> = buildList {
            var index = 0
            while (index < SLOT_COUNT) {
                val page = request(0x25, encode7(index.toLong(), 2) + 12.toByte())
                check(page.size > 4 && (page.size - 4) % 18 == 0 &&
                    read14(page, 2) == SLOT_COUNT) { "SHRUB returned an invalid preset list." }
                for (offset in 4 until page.size step 18) {
                    check(index < SLOT_COUNT) { "SHRUB returned too many preset slots." }
                    if (page[offset + 1].toInt() and 1 == 0) add(index)
                    index++
                }
            }
        }

        fun installWavetables(image: ByteArray, report: (String) -> Unit) {
            report("installing wavetables")
            val existing = readWavetables()
            if (existing?.contentEquals(image) == true) return
            check(existing == null) { "The SHRUB wavetable slot is occupied." }

            var lastProgress = -1
            for (offset in WAVE_DATA_START until image.size step WAVE_CHUNK) {
                val progress = (offset - WAVE_DATA_START) * 100 / (image.size - WAVE_DATA_START)
                if (progress != lastProgress) report("installing wavetables · $progress%")
                lastProgress = progress
                val chunk = image.copyOfRange(offset, minOf(offset + WAVE_CHUNK, image.size))
                request(0x29, byteArrayOf(WAVE_BANK_SLOT.toByte()) + encode7(offset.toLong(), 5) + pack(chunk),
                    timeout = 10_000)
            }
            // Publish the header only after all of the wave data is in place.
            request(0x2a, byteArrayOf(WAVE_BANK_SLOT.toByte()) + pack(image.copyOf(WAVE_HEADER_SIZE)),
                timeout = 10_000)

            report("verifying wavetables")
            check(readWavetables()?.contentEquals(image) == true) {
                "The FjordLead 1 wavetables did not verify."
            }
        }

        private fun readWavetables(): ByteArray? {
            val bytes = ByteArrayOutputStream()
            var total = -1
            do {
                val offset = bytes.size()
                val reply = request(0x2e, byteArrayOf(WAVE_BANK_SLOT.toByte()) + encode7(offset.toLong(), 5))
                check(reply.size >= 11 && reply[0].toInt() == WAVE_BANK_SLOT) {
                    "SHRUB returned the wrong wavetable bank."
                }
                val length = read7(reply, 6, 5)
                if (length == 0L && total < 0) return null
                check(length in (WAVE_DATA_START + 1).toLong()..MAX_WAVE_BANK.toLong() &&
                    (total < 0 || length == total.toLong())) { "SHRUB returned an invalid wavetable length." }
                total = length.toInt()
                val chunk = unpack(reply.copyOfRange(11, reply.size))
                check(chunk.isNotEmpty() && offset + chunk.size <= total) {
                    "SHRUB returned incomplete wavetable data."
                }
                bytes.write(chunk)
            } while (bytes.size() < total)
            // SHRUB may return erased bytes in the unused part of the header sector.
            return bytes.toByteArray().apply { fill(0, WAVE_HEADER_SIZE, WAVE_DATA_START) }
        }

        fun readSlot(slot: Int): ByteArray? {
            val bytes = ByteArrayOutputStream()
            var total = -1
            do {
                val offset = bytes.size()
                val reply = request(0x2c, byteArrayOf(0, slot.toByte()) + encode7(offset.toLong(), 2))
                check(reply.size >= 24 && reply[0].toInt() == 0 && reply[1].toInt() == slot) {
                    "SHRUB returned the wrong preset slot."
                }
                val length = read14(reply, 20)
                check(length in 0..MAX_RECORD && (total < 0 || total == length)) {
                    "SHRUB returned an invalid preset length."
                }
                total = length
                if (total == 0) {
                    check(reply[2].toInt() and 1 == 0) { "SHRUB preset slot ${slot + 1} is occupied." }
                    return null
                }
                val piece = unpack(reply.copyOfRange(24, reply.size))
                check(piece.isNotEmpty() && offset + piece.size <= total) { "SHRUB returned incomplete preset data." }
                bytes.write(piece)
            } while (bytes.size() < total)
            return bytes.toByteArray()
        }

        fun writeSlot(slot: Int, record: ByteArray) {
            val crc = CRC32().apply { update(record) }.value
            request(0x2c, byteArrayOf(1, slot.toByte()) + encode7(record.size.toLong(), 2) + encode7(crc, 5))
            for (offset in record.indices step 200) {
                val chunk = record.copyOfRange(offset, minOf(offset + 200, record.size))
                request(0x2c, byteArrayOf(2) + encode7(offset.toLong(), 2) + pack(chunk))
            }
            request(0x2c, byteArrayOf(3), 10_000)
        }
    }

    companion object {
        const val FILE = "fjordlead-1.shrubbank"
        const val URL = "https://shrub.audio/editor/banks/$FILE"
        const val MAX_BYTES = 128 * 1024
        private const val SHA256 = "555a6268d6d680ff92ae9b344f4f2a639bd4d6a098fa775e1ad1120657df41f8"
        private const val SLOT_COUNT = 128
        private const val WAVE_BANK_SLOT = 0
        private const val WAVE_CHUNK = 256
        private const val WAVE_HEADER_SIZE = 224
        private const val WAVE_DATA_START = 512
        private const val MAX_WAVE_BANK = 128 * 1024
        private const val MAX_RECORD = 1024
        private val PREFIX = byteArrayOf(0xf0.toByte(), 0x22, 0x24, 0x35)
        private const val END = 0xf7.toByte()

        private fun ByteArray.indexOf(value: Byte, from: Int): Int =
            (from until size).firstOrNull { this[it] == value } ?: -1

        private fun read14(bytes: ByteArray, offset: Int) =
            bytes[offset].toInt() or (bytes[offset + 1].toInt() shl 7)

        private fun read7(bytes: ByteArray, offset: Int, size: Int): Long =
            (0 until size).sumOf { bytes[offset + it].toLong() shl (it * 7) }

        private fun encode7(value: Long, size: Int) = ByteArray(size) { ((value shr (it * 7)) and 127).toByte() }

        private fun pack(bytes: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            for (start in bytes.indices step 7) {
                val length = minOf(7, bytes.size - start)
                var high = 0
                for (i in 0 until length) high = high or ((bytes[start + i].toInt() and 128) shr (7 - i))
                write(high)
                for (i in 0 until length) write(bytes[start + i].toInt() and 127)
            }
        }.toByteArray()

        private fun unpack(wire: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            check(wire.size % 8 != 1) { "SHRUB returned invalid packed preset data." }
            for (start in wire.indices step 8) {
                val high = wire[start].toInt()
                for (i in 1..minOf(7, wire.lastIndex - start)) {
                    write(wire[start + i].toInt() or (((high shr (i - 1)) and 1) shl 7))
                }
            }
        }.toByteArray()
    }
}
