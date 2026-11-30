package pl.ekim.fm1_flasher

import com.workeffortwaste.protocol.ScsiTransport
import java.io.Closeable
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class AndroidLoaderTest {
    private val loader = File("src/main/assets/mflr-loader-a.bin").readBytes()

    private class Session(
        val rom: Boolean,
        val lostJump: Boolean = false,
        val invalidSample: Boolean = false,
    ) : ScsiTransport, Closeable {
        val queries = mutableListOf<Int>()
        var uidByte: Byte = 1
        var closed = false

        override fun close() {
            closed = true
        }

        override fun execute(cdb: ByteArray, inputLength: Int, output: ByteArray): ByteArray {
            check(!closed)
            val op =
                if (cdb.size == 6) 0x12
                else ((cdb[0].toInt() and 255) shl 8) or (cdb[1].toInt() and 255)
            queries += op
            if (rom) check(op in setOf(0x12, 0xFB06, 0xFB08)) { "Loader probe reached bare ROM" }
            val data = ByteArray(inputLength)
            if (op != 0x12 && inputLength == 16) cdb.copyInto(data, 0, 0, 2)
            when (op) {
                0x12 -> {
                    "WL82    ".toByteArray().copyInto(data, 8)
                    "UBOOT1.00       ".toByteArray().copyInto(data, 16)
                }
                0xFB06 -> check(output.size in 1..512)
                0xFB08 -> if (lostJump) throw IOException("jump status missing")
                0xFC40 -> {
                    "MFLR".toByteArray().copyInto(data, 2)
                    java.nio.ByteBuffer.wrap(data, 10, 4).putInt(0x01C20000)
                    data[14] = 2
                }
                0xFC0A -> {
                    data[2] = 3
                    Protocol.little(0xB36014, 4).copyInto(data, 4)
                }
                0xFD05 -> {
                    assertEquals(256, inputLength)
                    if (invalidSample) return ByteArray(0)
                }
                0xFC09 -> Unit
                0xFC42 -> data[2] = uidByte
                else -> error("Unexpected opcode $op")
            }
            return data
        }
    }

    @Test
    fun recoveryLibraryHandsTheSameConnectionToTheSwitch() {
        val bus = Session(false)
        val flash = UsbBootConnection(bus, 12)
        flash.verifyLoader()
        flash.read(0, 256)
        val library = RecoveryUnit(flash, "inspected image")
        val uid = requireNotNull(library.info.uid)
        val inspection = bus.queries.size
        assertThrows(IllegalArgumentException::class.java) { library.claim(13, uid) }
        assertThrows(IllegalArgumentException::class.java) { library.claim(12, "different unit") }
        assertEquals(inspection, bus.queries.size)
        library.claim(12, uid).use { transfer ->
            assertSame(flash, transfer)
            library.close()
            transfer.read(0, 256)
            assertFalse(bus.closed)
            assertEquals(listOf(0xFC42, 0xFD05), bus.queries.drop(inspection))
            assertThrows(IllegalStateException::class.java) { library.claim(12, uid) }
        }
        assertTrue(bus.closed)
    }

    @Test
    fun changedPhysicalUidClosesHandleBeforeAnyWrite() {
        val bus = Session(false)
        val flash = UsbBootConnection(bus, 12)
        flash.verifyLoader()
        val library = RecoveryUnit(flash, "inspected image")
        bus.uidByte = 2
        val inspection = bus.queries.size
        assertThrows(IllegalStateException::class.java) { library.claim(12, library.info.uid) }
        assertEquals(listOf(0xFC42), bus.queries.drop(inspection))
        assertTrue(bus.closed)
    }

    @Test
    fun leavingRecoveryLibraryClosesUnclaimedHandle() {
        val bus = Session(false)
        val flash = UsbBootConnection(bus, 12)
        flash.verifyLoader()
        val library = RecoveryUnit(flash, "inspected image")
        library.close()
        assertTrue(bus.closed)
        assertThrows(IllegalStateException::class.java) { library.claim(12, library.info.uid) }
    }

    @Test
    fun bareRomNeverReceivesLoaderQueriesEvenWhenJumpReplyIsLost() {
        for (lost in listOf(false, true)) {
            val initial = Session(true)
            val upload = Session(true, lost)
            val post = Session(false)
            val rom = listOf(initial, upload).iterator()
            connectAfterMidiReboot(
                    loader,
                    { UsbBootConnection(rom.next()) },
                    {
                        assertTrue(upload.closed)
                        UsbBootConnection(post)
                    },
                    {},
                    {},
                )
                .use { assertEquals(0xB36014L, it.flashId) }
            assertTrue(initial.closed && post.closed)
            assertEquals(listOf(0x12), initial.queries)
            assertEquals(1, upload.queries.count { it == 0xFB08 })
            assertEquals((loader.size + 511) / 512, upload.queries.count { it == 0xFB06 })
            assertEquals(listOf(0x12, 0xFC40, 0xFC0A, 0xFD05, 0xFC09, 0xFC42), post.queries)
        }
    }

    @Test
    fun failedPostJumpSampleReopensWithoutUploadingAgain() {
        val initial = Session(true)
        val upload = Session(true)
        val bad = Session(false, invalidSample = true)
        val good = Session(false)
        val before = listOf(initial, upload).iterator()
        val after = listOf(bad, good).iterator()
        connectAfterMidiReboot(
                loader,
                { UsbBootConnection(before.next()) },
                { UsbBootConnection(after.next()) },
                {},
                {},
            )
            .close()
        assertTrue(bad.closed && good.closed)
        assertFalse(0xFC09 in bad.queries)
        assertEquals(1, upload.queries.count { it == 0xFB08 })
    }
}
