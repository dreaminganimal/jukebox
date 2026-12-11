package pl.ekim.fm1_flasher

import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

class PackageInstallTest {
    private fun fixture(name: String): ByteArray {
        val directory = System.getenv("JUKEBOX_RESOURCE_FIXTURES")
        assumeNotNull(directory)
        return File(directory, name).readBytes()
    }

    @Test
    fun publishedResourcesAreIncludedInTheDirectFlashPlan() {
        val source = System.getenv("JUKEBOX_FIXTURES")
        assumeNotNull(source)
        val stock = FirmwarePackage.inspect(File(source, "stock.fwsc").readBytes())
        val before = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }.also { stock.flashImage.copyInto(it) }
        val info = DeviceDiagnostics(0xb36014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        for ((name, address) in listOf("polly-0-polly-0.6.5.fwsc" to 0xab000, "melodee-0-melodee-1.6.1.fwsc" to 0xcb000)) {
            val raw = fixture(name)
            val pkg = FirmwarePackage.inspect(raw)
            val install = PackageInstall(pkg)
            assertFalse(install.needsMidi)
            val resource = install.resources.single()
            assertEquals(address, resource.start)
            val plan = FlashWritePlan.create(FlashOperation.FRESH, before, info, raw, pkg.sha256)
            assertArrayEquals(resource.bytes, plan.targetImage().copyOfRange(resource.start, resource.end))
            val update = FlashWritePlan.create(FlashOperation.UPDATE, plan.targetImage(), info, raw, pkg.sha256)
            assertArrayEquals(plan.targetImage(), update.targetImage())
        }
    }

    @Test
    fun shrubWritesItsDeclaredSoundsRegionAndRestoresAsARecord() {
        val directory = System.getenv("JUKEBOX_SHRUB_FIXTURES")
        val stockDir = System.getenv("JUKEBOX_FIXTURES")
        assumeNotNull(directory, stockDir)
        val raw = File(directory, "official.fwsc").readBytes()
        val pkg = FirmwarePackage.inspect(raw)
        val install = PackageInstall(pkg)
        assertFalse(install.needsMidi)
        val resource = install.resources.single()
        assertEquals(0xea000, resource.start)
        assertEquals(0xfc000, resource.end)
        val stock = FirmwarePackage.inspect(File(stockDir, "stock.fwsc").readBytes())
        val before = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }.also {
            stock.flashImage.copyInto(it)
            it[FlashLayout.FACTORY] = 42
        }
        for (chip in listOf(0x856014L, 0xb36014L)) {
            val info = DeviceDiagnostics(chip, 0x980f, FlashLayout.SIZE, "0011223344556677")
            val plan = FlashWritePlan.create(FlashOperation.FRESH, before, info, raw, pkg.sha256)
            val target = plan.targetImage()
            assertArrayEquals(resource.bytes, target.copyOfRange(resource.start, resource.end))
            assertArrayEquals(before.copyOf(FlashLayout.BOOT_END), target.copyOf(FlashLayout.BOOT_END))
            assertArrayEquals(before.copyOfRange(FlashLayout.FACTORY, before.size),
                target.copyOfRange(FlashLayout.FACTORY, target.size))
            assertArrayEquals(target, FlashWritePlan.create(FlashOperation.RESTORE, before, info, target,
                FirmwarePackage.sha256(target), info).targetImage())
        }
        val damaged = raw.copyOf().also { it[0xa8c00 + 20] = (it[0xa8c00 + 20].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { PackageInstall(FirmwarePackage.inspect(damaged)) }
    }

    @Test
    fun jiantRequiresBothExtraPartsInTheVerification() {
        val install = PackageInstall(FirmwarePackage.inspect(fixture("jiant-V10.8.82.fwsc")))
        assertTrue(install.needsMidi)
        assertEquals(listOf("bt.bin", "c2.bin"), install.midiParts.map { it.name })
        val flash = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }
        assertThrows(IllegalStateException::class.java) { install.checkMidiComponents(flash, true) }
        install.midiParts[1].bytes.copyInto(flash, 0xd0000)
        assertThrows(IllegalStateException::class.java) { install.checkMidiComponents(flash, false) }
        install.checkMidiComponents(flash, true)
    }

    @Test
    fun choralRootUsesTheSameMidiRouteAndRequiresTheExtraInReadback() {
        val raw = fixture("choralroot-0.46.fwsc")
        val pkg = FirmwarePackage.inspect(raw)
        val install = PackageInstall(pkg)
        assertTrue(install.needsMidi)
        assertFalse(install.needsBluetoothCheck)
        val extra = install.midiParts.single()
        assertEquals("res2.bin", extra.name)
        val source = System.getenv("JUKEBOX_FIXTURES")
        assumeNotNull(source)
        val stock = FirmwarePackage.inspect(File(source, "stock.fwsc").readBytes())
        val before = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }.also { stock.flashImage.copyInto(it) }
        val info = DeviceDiagnostics(0x856014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        val partial = FlashWritePlan.create(FlashOperation.FRESH, before, info, raw, pkg.sha256).targetImage()
        assertArrayEquals(before.copyOf(FlashLayout.BOOT_END), partial.copyOf(FlashLayout.BOOT_END))
        assertThrows(IllegalStateException::class.java) { install.checkMidiComponents(partial, true) }
        extra.bytes.copyInto(partial, 0xdc000)
        install.checkMidiComponents(partial, false)
    }

    @Test
    fun midiUpdaterFinishesAfterRepeatedReadsAndLongAndroidPrompts() {
        val packageImage = FirmwarePackage.inspect(fixture("jiant-V10.8.82.fwsc"))
        var time = 0L
        var switches = 0
        val updates = mutableListOf<String>()
        val finishing = "finishing MIDI install…"
        fun link(id: Int, product: String, terminal: Long?) = object : MidiConnection {
            override val endpoint = Endpoint(id, "USB-$id", id.toLong())
            private val replies = ArrayDeque<ByteArray>()
            override fun send(bytes: ByteArray) {
                if (bytes.contentEquals(Protocol.identityQuery)) {
                    replies.add(Protocol.frame(0x11, product.encodeToByteArray().copyOf(27)))
                } else if (bytes.contentEquals(Protocol.upgrade)) {
                    requireNotNull(terminal)
                    fun request(address: Long, length: Int) = Protocol.frame(
                        0x30, byteArrayOf(0) + Protocol.little(address, 4) + Protocol.little(length.toLong(), 3),
                    )
                    if (terminal == Protocol.FINISHED) {
                        val firstPassBytes = packageImage.logical.size * 99 / 100
                        for (start in 0 until firstPassBytes step Protocol.MAX_DATA) {
                            replies.add(request(start.toLong(), minOf(Protocol.MAX_DATA, firstPassBytes - start)))
                        }
                        repeat(1000) { replies.add(request(0, Protocol.MAX_DATA)) }
                        replies.add(request(firstPassBytes.toLong(), Protocol.MAX_DATA))
                    } else {
                        replies.add(request(0, 32))
                    }
                    replies.add(request(terminal, 8))
                }
            }
            override fun receive(timeoutMs: Long) = replies.removeFirstOrNull().also {
                if (it == null) time += timeoutMs
            }
            override fun close() = Unit
        }
        val session = FlashSession(
            reconnect = { previous, loader ->
                assertEquals(++switches, previous.id)
                time += 2 * 60_000L
                if (loader) link(2, "ota-FM-1_900", Protocol.FINISHED)
                else link(3, "FM-1_909", null)
            },
            report = { updates.add(it) },
            pause = { time += it },
            now = { time },
            expectedLoaderVersion = "900",
        )
        assertEquals(packageImage.identity,
            session.flash(packageImage, link(1, "FM-1_909", Protocol.VERIFIED), packageImage.identity))
        assertEquals(2, switches)
        assertTrue(updates.contains("installing components over MIDI · 97%"))
        assertFalse(updates.any { it.endsWith("98%") || it.endsWith("99%") })
        assertEquals(1, updates.count { it == finishing })
        assertEquals(finishing, updates.last())
    }

    @Test
    fun publishedSoundPackValidatesAndProtectsOccupiedUpdateSlots() {
        val pack = SoundPack(fixture("mpyre-1-soundpack.bin"))
        val flash = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }
        pack.checkUpdate(flash)
        flash[0xa0000] = 0
        assertThrows(IllegalArgumentException::class.java) { pack.checkUpdate(flash) }
        assertThrows(IllegalStateException::class.java) { pack.verifyFlash(flash) }
    }

    @Test
    fun loomWithSeparateSampleBankUsesTheCurrentLayout() {
        val install = PackageInstall(FirmwarePackage.inspect(fixture("loom-0-loom-0.25.fwsc")))
        assertEquals(1, install.resources.size)
        assertEquals(LoomBank.Layout.CURRENT, LoomRelease.parse(install.firmware.identity)?.layout)
    }
}
