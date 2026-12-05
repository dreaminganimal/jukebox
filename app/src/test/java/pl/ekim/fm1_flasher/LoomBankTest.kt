package pl.ekim.fm1_flasher

import androidx.documentfile.provider.DocumentFile
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LoomBankTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun registry() = context.assets.open("loom/releases.tsv").bufferedReader().readLines().map { it.split('\t') }

    private fun fixture(name: String): ByteArray {
        val directory = System.getenv("JUKEBOX_LOOM_FIXTURES")
        assumeNotNull(directory)
        return File(directory, name).readBytes()
    }

    private fun factoryBank(version: String): ByteArray =
        fixture("deployed-${registry().single { it[0] == version }[3]}.bin")
    private fun emptyFlash() = ByteArray(FlashLayout.SIZE) { 0xff.toByte() }

    private fun image(bytes: ByteArray, layout: LoomBank.Layout): ByteArray = emptyFlash().apply {
        layout.windows.forEachIndexed { i, window ->
            val from = layout.starts[i]
            val until = minOf(bytes.size, layout.starts[i + 1])
            if (until > from) bytes.copyInto(this, window.first, from, until)
        }
    }

    @Test
    fun factoryBankMatchesAcrossBothRomWindows() {
        for ((version, layout) in listOf(
            "0.25" to LoomBank.Layout.CURRENT,
            "0.19" to LoomBank.Layout.CURRENT,
            "0.8" to LoomBank.Layout.EARLY,
        )) {
            val bytes = factoryBank(version)
            val bank = LoomBank.factory(bytes, layout)
            val readback = image(bytes, layout)
            bank.verifyFlash(readback)
            readback[layout.windows.first().first + 3000] = 0
            assertThrows(IllegalStateException::class.java) { bank.verifyFlash(readback) }
        }
    }

    @Test
    fun sampleBankUploadHasTheSameBytesAsTheOfficialFactoryFile() {
        val bytes = factoryBank("0.25")
        val wanted = LoomBank.factory(bytes, LoomBank.Layout.CURRENT)
        val wireBytes = ByteArray(bytes.size)
        val commands = mutableListOf<Int>()
        val midi = EditorMidi(object : MidiConnection {
            override val endpoint = Endpoint(1, "FM-1", 1)
            private var reply: ByteArray? = null
            override fun send(bytes: ByteArray) {
                val command = bytes[4].toInt()
                commands += command
                val input = bytes.copyOfRange(5, bytes.lastIndex)
                val args = when (command) {
                    1 -> "LOOM-8 0.25\u0000".toByteArray()
                    15 -> byteArrayOf(2, 72, 1)
                    11, 13 -> byteArrayOf(0, 0)
                    12 -> {
                        val start = (0..2).sumOf { (input[it + 1].toInt() and 127) shl (7 * it) }
                        unpack(input.copyOfRange(4, input.size)).copyInto(wireBytes, start)
                        input.copyOf(4) + 0.toByte()
                    }
                    16 -> {
                        val part = input[1].toInt()
                        unpack(input.copyOfRange(2, input.size)).copyInto(wireBytes, part * 320)
                        input.copyOf(2) + 0.toByte()
                    }
                    else -> error("Unexpected command $command")
                }
                reply = bytes.copyOf(5) + args + 0xf7.toByte()
            }
            override fun receive(timeoutMs: Long) = reply.also { reply = null }
            override fun close() = Unit
        })
        wanted.install(midi, emptyFlash()) {}
        assertEquals(listOf(1, 15, 11), commands.take(3))
        assertEquals(6, commands.count { it == 16 })
        assertEquals(13, commands.last())
        assertArrayEquals(bytes, wireBytes)
        wanted.verifyFlash(image(wireBytes, LoomBank.Layout.CURRENT))
    }

    @Test
    fun updatesKeepUserSampleBytesAndRejectUnknownBankHeaders() {
        val early = factoryBank("0.8")
        val from = LoomBank.Layout.EARLY
        val current = LoomBank.factory(factoryBank("0.25"), LoomBank.Layout.CURRENT)
        // Turn the first sample into a user sample, keeping its existing flags and encoded bytes.
        val old = image(early.copyOf().also { it[64 + 33] = 0 }, from)
        val merged = current.withUserSamples(old)
        assertNotSame(current, merged)
        assertSame(current, current.withUserSamples(image(early, from)))
        old[from.windows.first().first] = 0
        assertThrows(IllegalArgumentException::class.java) { current.withUserSamples(old) }
    }

    @Test
    fun everyPublishedLoomPackageCanBePlannedWithItsCachedSampleBank() {
        val fixtures = System.getenv("JUKEBOX_LOOM_FIXTURES")
        val original = System.getenv("JUKEBOX_FIXTURES")
        assumeNotNull(fixtures, original)
        val store = Shelf(context, DocumentFile.fromFile(kotlin.io.path.createTempDirectory().toFile()))
        val cat = Catalog(store)
        val stock = FirmwarePackage.inspect(File(original, "stock.fwsc").readBytes())
        val flash = emptyFlash().also { stock.flashImage.copyInto(it) }
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "0011223344556677")
        for ((version, sha, external, snapshot, _) in registry()) {
            val file = File(fixtures, "loom-$version.fwsc")
            val packageBytes = file.readBytes()
            assertEquals(version, sha, platformSha256(packageBytes))
            val pkg = FirmwarePackage.inspect(packageBytes)
            val loom = requireNotNull(LoomRelease.parse(pkg.identity))
            assertEquals(version, loom.label)
            val release = Release("LOOM-8", version, sha, pkg.identity.toString(), "new",
                local = DocumentFile.fromFile(file))
            assertArrayEquals(cat.prepare(release), packageBytes)
            assertNotNull(version, cat.prepareLoomBank(pkg) { url, _, _ ->
                assertEquals("https://raw.githubusercontent.com/charlesvestal/fm1-loom/$snapshot/samples/factory.bin", url)
                fixture("deployed-$snapshot.bin")
            })
            assertNotNull(cat.prepareLoomBank(pkg) { _, _, _ -> error("The bank should load offline") })
            val folder = requireNotNull(store.firmware.findFile(loom.folder))
            assertNotNull(folder.findFile("factory.bin"))
            assertNotNull(folder.findFile("loom-$version.fwsc"))
            val sidecar = cat.prepareLoomResource(PackageInstall(pkg)) { url, _, _ ->
                assertEquals("https://github.com/charlesvestal/fm1-loom/releases/download/v$version/loom-$version-res.bin", url)
                fixture("sidecar")
            }
            if (sidecar != null) {
                assertNotNull(cat.prepareLoomResource(PackageInstall(pkg)) { _, _, _ -> error("The resource should load offline") })
            }
            assertEquals(version, external == "1", sidecar != null)
            val target = FlashWritePlan.create(FlashOperation.FRESH, flash, info, packageBytes, sha,
                externalResource = sidecar).targetImage()
            if (sidecar != null) {
                assertNotNull(folder.findFile("loom-$version-res.bin"))
                assertArrayEquals(sidecar.bytes, target.copyOfRange(sidecar.start, sidecar.end))
            }
            assertArrayEquals(flash.copyOf(FlashLayout.BOOT_END), target.copyOf(FlashLayout.BOOT_END))
        }
    }

    @Test
    fun newerReleaseUsesAFirmwareMatchedSnapshotAndReopensOffline() {
        val fixtures = System.getenv("JUKEBOX_LOOM_FIXTURES")
        assumeNotNull(fixtures)
        val current = File(fixtures, "loom-0.25.fwsc").readBytes()
        val future = current.copyOf().also { bytes ->
            "FM-1_10002600".forEachIndexed { i, c -> bytes[i * 48 + 47] = (c.code + i + 1).toByte() }
        }
        val firmware = FirmwarePackage.inspect(future)
        val store = Shelf(context, DocumentFile.fromFile(kotlin.io.path.createTempDirectory().toFile()))
        val catalog = Catalog(store)
        val snap = "1".repeat(40)
        val ref = """{"object":{"sha":"$snap"}}""".toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            catalog.prepareLoomBank(firmware) { url, _, _ ->
                if (url.endsWith("gh-pages")) ref else current
            }
        }
        val seen = mutableListOf<String>()
        assertNotNull(catalog.prepareLoomBank(firmware) { url, _, _ ->
            seen += url
            when {
                url.endsWith("gh-pages") -> ref
                url.endsWith("loom-0.26.fwsc") -> future
                url.endsWith("factory.bin") -> factoryBank("0.25")
                else -> error("Unexpected URL $url")
            }
        })
        assertEquals(listOf(
            "https://api.github.com/repos/charlesvestal/fm1-loom/git/ref/heads/gh-pages",
            "https://raw.githubusercontent.com/charlesvestal/fm1-loom/$snap/firmware/loom-0.26.fwsc",
            "https://raw.githubusercontent.com/charlesvestal/fm1-loom/$snap/samples/factory.bin",
        ), seen)
        assertNotNull(catalog.prepareLoomBank(firmware) { _, _, _ -> error("Should open offline") })
    }

    private fun unpack(bytes: ByteArray): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        for (start in bytes.indices step 8) {
            val flags = bytes[start].toInt()
            for (j in 1 until minOf(8, bytes.size - start)) {
                output.write(bytes[start + j].toInt() or ((flags shr (j - 1) and 1) shl 7))
            }
        }
        return output.toByteArray()
    }
}
