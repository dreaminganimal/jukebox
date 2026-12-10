package pl.ekim.fm1_flasher

import java.io.File
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

class VnlBankTest {
    @Test
    fun vnlFreshInstallLeavesRoomForTheBankAndAnUpdateKeepsAnInstalledBank() {
        val vnlDir = System.getenv("JUKEBOX_VNL_FIXTURES")
        val stockDir = System.getenv("JUKEBOX_FIXTURES")
        assumeNotNull(vnlDir, stockDir)
        val raw = File(vnlDir, "vnl-1-0.9.2.fwsc").readBytes()
        val bytes = File(vnlDir, "vnl-1-0.9.2-bank.bin").readBytes()
        val bank = VnlBank(bytes)
        val stock = FirmwarePackage.inspect(File(stockDir, "stock.fwsc").readBytes())
        val before = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "0011223344556677")
        val hash = platformSha256(raw)
        val fresh = FlashWritePlan.create(FlashOperation.FRESH, before, info, raw, hash).targetImage()
        assertFalse(bank.matches(fresh))
        assertTrue((0x93000 until 0x93000 + 294488).all { fresh[it] == 0xff.toByte() })
        assertTrue((0xe5000 until 0xe5000 + bytes.size - 294488).all { fresh[it] == 0xff.toByte() })
        bytes.copyInto(fresh, 0x93000, 0, 294488)
        bytes.copyInto(fresh, 0xe5000, 294488)
        val update = FlashWritePlan.create(FlashOperation.UPDATE, fresh, info, raw, hash).targetImage()
        assertTrue(bank.matches(update))
    }

    @Test
    fun authorBankUsesThePublishedMidiProtocolAndMustMatchBothFlashAreas() {
        val dir = System.getenv("JUKEBOX_VNL_FIXTURES")
        assumeNotNull(dir)
        val bytes = File(dir, "vnl-1-0.9.2-bank.bin").readBytes()
        val bank = VnlBank(bytes)
        val midi = object : MidiConnection {
            override val endpoint = Endpoint(1, "test", 0)
            val sent = mutableListOf<ByteArray>()
            private fun request(at: Long, length: Int) =
                Protocol.frame(0x30, byteArrayOf(0) + Protocol.little(at, 4) + Protocol.little(length.toLong(), 3))
            private val requests = ArrayDeque(listOf(request(0, 16), request(bytes.size - 5L, 5), request(0xc0000000, 8)))
            override fun receive(timeoutMs: Long) = requests.removeFirstOrNull()
            override fun send(bytes: ByteArray) { sent += bytes }
            override fun close() = Unit
        }
        bank.install(midi, {}, { 0L })
        val begin = Protocol.little(bytes.size.toLong(), 4) + Protocol.little(CRC32().apply { update(bytes) }.value, 4)
        assertArrayEquals(begin, Protocol.payload(midi.sent[0], 0x60))
        assertArrayEquals(bytes.copyOf(16), Protocol.payload(midi.sent[1], 0x30)!!.drop(8).toByteArray())
        assertArrayEquals(bytes.takeLast(5).toByteArray(), Protocol.payload(midi.sent[2], 0x30)!!.drop(8).toByteArray())
        assertArrayEquals("success\u0000".encodeToByteArray(), Protocol.payload(midi.sent[3], 0x30)!!.drop(8).toByteArray())

        val flash = ByteArray(FlashLayout.SIZE)
        val split = 294488
        assertFalse(bank.matches(flash))
        bytes.copyInto(flash, 0x93000, 0, split)
        bytes.copyInto(flash, 0xe5000, split)
        assertTrue(bank.matches(flash))
        flash[0xe5000] = flash[0xe5000].inc()
        assertFalse(bank.matches(flash))
    }
}
