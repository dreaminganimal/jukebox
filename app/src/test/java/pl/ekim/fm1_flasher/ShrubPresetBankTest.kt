package pl.ekim.fm1_flasher

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.CRC32
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ShrubPresetBankTest {
    @Test
    fun installsFjordLeadWavetablesBeforePresetsAndKeepsAnOccupiedSlot() {
        val data = fixture()
        val contents = JSONObject(data.decodeToString())
        val slots = contents.getJSONArray("slots")
        val expectedWaves = Base64.getDecoder().decode(contents.getJSONArray("banks").getString(0))
        val bank = ShrubPresetBank(data)
        val saved = byteArrayOf(3, 99)
        val device = PresetDevice(mapOf(59 to saved))
        assertEquals(127, bank.install(device, "2.07", {}, {}))
        assertEquals((0 until 128).toSet(), device.records.keys)
        assertArrayEquals(saved, device.records[59])
        assertArrayEquals(expectedWaves, device.waveBank?.copyOf()?.apply { fill(0, 224, 512) })
        for (slot in (0 until 128).filter { it != 59 }) {
            assertArrayEquals(Base64.getDecoder().decode(slots.getString(slot)), device.records[slot])
        }
        assertEquals(0, bank.install(device, "2.07", {}, {}))
        assertThrows(IllegalStateException::class.java) { bank.install(device, "3.0", {}, {}) }
    }

    @Test
    fun skipsPresetWritesWhenWavetableReadbackDiffers() {
        val bank = ShrubPresetBank(fixture())
        val device = PresetDevice(emptyMap(), corruptWavetable = true)
        val failure = assertThrows(IllegalStateException::class.java) { bank.install(device, "2.07", {}, {}) }
        assertTrue(failure.message.orEmpty().contains("wavetables did not verify"))
        assertTrue(device.records.isEmpty())
    }

    private fun fixture(): ByteArray {
        val fixture = System.getenv("JUKEBOX_SHRUB_BANK_FIXTURE")
        assumeNotNull(fixture)
        return File(requireNotNull(fixture)).readBytes()
    }

    private class PresetDevice(initial: Map<Int, ByteArray>, private val corruptWavetable: Boolean = false) :
        MidiConnection {
        override val endpoint = Endpoint(1, "test", 1)
        val records = initial.toMutableMap()
        private var reply = byteArrayOf()
        private var slot = -1
        private var length = 0
        private var crc = 0L
        private val record = ByteArrayOutputStream()
        private val waveData = ByteArrayOutputStream()
        private var wavesRead = false
        var waveBank: ByteArray? = null
            private set

        override fun send(bytes: ByteArray) {
            val data = bytes.copyOfRange(6, bytes.lastIndex)
            val payload = when (val command = bytes[4].toInt()) {
                0x20 -> ByteArray(16).apply { this[0] = 3; this[12] = 1 } + "2.07\u0000".encodeToByteArray()
                0x25 -> {
                    val first = number(data, 0, 2).toInt()
                    val count = minOf(data[2].toInt(), 128 - first)
                    byteArrayOf(0, 0, 0, 1) + ByteArray(count * 18) { i ->
                        if (i % 18 == 1 && first + i / 18 in records) 1 else 0
                    }
                }
                0x29 -> {
                    assertEquals(0, data[0].toInt())
                    assertEquals((512 + waveData.size()).toLong(), number(data, 1, 5))
                    val chunk = unpack(data.copyOfRange(6, data.size))
                    assertTrue(chunk.size in 1..256)
                    waveData.write(chunk)
                    byteArrayOf()
                }
                0x2a -> {
                    assertEquals(0, data[0].toInt())
                    val header = unpack(data.copyOfRange(1, data.size))
                    assertEquals(224, header.size)
                    val image = header + ByteArray(288) { -1 } + waveData.toByteArray()
                    if (corruptWavetable) image[512] = (image[512].toInt() xor 1).toByte()
                    waveBank = image
                    byteArrayOf()
                }
                0x2e -> {
                    assertEquals(0, data[0].toInt())
                    val image = waveBank ?: byteArrayOf()
                    val offset = number(data, 1, 5).toInt()
                    val end = minOf(offset + 256, image.size)
                    if (image.isNotEmpty() && end == image.size) wavesRead = true
                    byteArrayOf(0) + encode(offset) + encode(image.size) + pack(image.copyOfRange(offset, end))
                }
                0x2c -> when (val operation = data[0].toInt()) {
                    0 -> {
                        val index = data[1].toInt()
                        val stored = records[index] ?: byteArrayOf()
                        val offset = number(data, 2, 2).toInt()
                        ByteArray(24).apply {
                            this[1] = index.toByte()
                            this[2] = if (stored.isEmpty()) 0 else 1
                            this[20] = (stored.size and 127).toByte()
                            this[21] = (stored.size shr 7).toByte()
                        } + pack(stored.drop(offset).take(200).toByteArray())
                    }
                    1 -> {
                        assertTrue(wavesRead)
                        slot = data[1].toInt()
                        check(slot !in records)
                        length = number(data, 2, 2).toInt()
                        crc = number(data, 4, 5)
                        record.reset()
                        byteArrayOf()
                    }
                    2 -> {
                        assertEquals(record.size().toLong(), number(data, 1, 2))
                        record.write(unpack(data.copyOfRange(3, data.size)))
                        byteArrayOf()
                    }
                    3 -> {
                        assertEquals(length, record.size())
                        val contents = record.toByteArray()
                        assertEquals(crc, CRC32().apply { update(contents) }.value)
                        records[slot] = contents
                        byteArrayOf()
                    }
                    else -> error("Unexpected preset operation $operation")
                }
                else -> error("Unexpected MIDI command $command")
            }
            reply = bytes.copyOfRange(0, 6).apply { this[4] = (this[4] + 0x10).toByte() } +
                0.toByte() + payload + 0xf7.toByte()
        }

        private fun encode(value: Int) = ByteArray(5) { ((value ushr (7 * it)) and 127).toByte() }

        private fun unpack(bytes: ByteArray) = bytes.toList().chunked(8).flatMap { group ->
            group.drop(1).mapIndexed { bit, low ->
                (low.toInt() or ((group.first().toInt() and (1 shl bit)) shl (7 - bit))).toByte()
            }
        }.toByteArray()

        private fun pack(bytes: ByteArray) = bytes.toList().chunked(7).flatMap { group ->
            val mask = group.withIndex().sumOf { (i, byte) -> if (byte < 0) 1 shl i else 0 }
            listOf(mask.toByte()) + group.map { (it.toInt() and 127).toByte() }
        }.toByteArray()

        private fun number(bytes: ByteArray, start: Int, count: Int) =
            (0 until count).sumOf { bytes[start + it].toLong() shl (it * 7) }

        override fun receive(timeoutMs: Long): ByteArray = reply
        override fun close() = Unit
    }
}
