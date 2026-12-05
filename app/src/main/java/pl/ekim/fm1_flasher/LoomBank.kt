package pl.ekim.fm1_flasher

import java.util.zip.CRC32

/** LOOM-8's LSMP format and sample-bank commands, documented in tools/sampleio.py and app/samples.c. */
internal class LoomBank(private val bytes: ByteArray, private val layout: Layout) {
    internal enum class Layout(val windows: List<IntRange>, val factoryCount: Int) {
        EARLY(listOf(0xc1000 until 0xdc000, 0xe5000 until 0xfc000, 0x93000 until 0x97000), 12),
        CURRENT(listOf(0xc1000 until 0xdc000, 0xe5000 until 0xfc000), 13);

        val starts = windows.runningFold(0) { total, window -> total + window.count() }
        val capacity = starts.last()

        fun windowAt(offset: Int) = (0 until windows.size).firstOrNull { offset < starts[it + 1] }
            ?: error("The samples do not fit alongside the factory sounds.")

        fun extract(flash: ByteArray): ByteArray = ByteArray(capacity).apply {
            windows.forEachIndexed { i, window -> flash.copyInto(this, starts[i], window.first, window.last + 1) }
        }
    }

    // Preserve the encoded audio, seek checkpoints, and sample slices when moving user entries.
    private data class Sample(val entry: ByteArray, val seek: ByteArray, val audio: ByteArray, val cuts: Int) {
        val factory get() = entry[33].toInt() and 1 != 0
    }

    private val size = bankSize(bytes, layout)
    private val count = bytes[6].toInt() and 255

    init {
        require(size == bytes.size &&
            checksum(bytes, HEADER, size - HEADER) == Protocol.uint(bytes, 12, 4)) {
            "The LOOM-8 sample-bank checksum does not match."
        }
    }

    fun withUserSamples(flash: ByteArray): LoomBank {
        val first = layout.windows.first().first
        val magic = flash.decodeToString(first, first + 4)
        if ((first until first + HEADER).all { flash[it] == 0xff.toByte() }) return this
        require(magic == "LSMP") { "The current LOOM-8 sample bank could not be read safely." }
        val storedCapacity = Protocol.uint(flash, first + 16, 4)
        val originalLayout = Layout.entries.singleOrNull { it.capacity.toLong() == storedCapacity }
            ?: error("The current LOOM-8 sample bank uses an unsupported layout.")
        val full = originalLayout.extract(flash)
        val saved = LoomBank(full.copyOf(bankSize(full, originalLayout)), originalLayout)
        val users = saved.samples().filterNot { it.factory }
        if (users.isEmpty()) return this
        return LoomBank(assemble(users + samples()), layout)
    }

    private fun samples(): List<Sample> {
        val bankVersion = bytes[4].toInt() and 255
        return List(count) { i ->
            val entry = bytes.copyOfRange(ENT_START + i * ENTRY, ENT_START + (i + 1) * ENTRY)
            val audio = Protocol.uint(entry, 12, 4).toInt()
            val checkpoints = Protocol.uint(entry, 16, 4).toInt()
            val n = Protocol.uint(entry, 20, 4)
            require(n in 1..(layout.capacity * 2).toLong()) { "Invalid LOOM-8 sample length." }
            val flags = entry[33].toInt() and 255
            require(flags and 0xfc == 0) { "The LOOM-8 bank contains an unsupported sample type." }
            val wavetable = flags and 2 != 0
            val step = if (bankVersion == 2) 64 else 128
            val cuts = entry[35].toInt() and 255
            require(cuts == 0 || bankVersion == 3 && cuts in 2..32) { "Invalid LOOM-8 sample slices." }
            val cutBytes = (cuts * 2 + 3) and -4
            val seekSize = if (wavetable) 0 else ((n.toInt() + step - 1) / step) * 4
            val audioSize = if (wavetable) n.toInt() else (n.toInt() + 1) / 2
            val seekStart = checkpoints.toLong() - cutBytes
            require(audio >= HEADER && audio.toLong() + audioSize <= size &&
                (wavetable || seekStart >= HEADER && checkpoints.toLong() + seekSize <= size)) {
                "The LOOM-8 sample data extends beyond the bank."
            }
            val seek = when {
                wavetable -> byteArrayOf()
                bankVersion == 3 -> bytes.copyOfRange(seekStart.toInt(), checkpoints + seekSize)
                else -> ByteArray(((seekSize / 4 + 1) / 2) * 4) { j ->
                    bytes[checkpoints + j / 4 * 8 + j % 4]
                }
            }
            Sample(entry, seek, bytes.copyOfRange(audio, audio + audioSize), cutBytes)
        }
    }

    private fun assemble(samples: List<Sample>): ByteArray {
        require(samples.size <= 32 + layout.factoryCount && samples.count { !it.factory } <= 32) {
            "The LOOM-8 sample bank has too many entries."
        }
        val image = ByteArray(layout.capacity) { 0xff.toByte() }
        image.fill(0, 0, HEADER)
        var end = HEADER
        for ((i, sample) in samples.withIndex()) {
            var offset = (end + 3) and -4
            while (true) {
                val window = layout.windowAt(offset)
                if (offset + sample.seek.size > layout.starts[window + 1]) {
                    offset = layout.starts[window + 1]
                    continue
                }
                val audio = offset + sample.seek.size
                val audioWindow = layout.windowAt(audio)
                val next = audio + sample.audio.size
                if (next > layout.starts[minOf(audioWindow + 2, layout.windows.size)]) {
                    offset = layout.starts[audioWindow + 1]
                    continue
                }
                sample.seek.copyInto(image, offset)
                sample.audio.copyInto(image, audio)
                // LOOM-8 rejects blobs that look like OTA update records in its extra windows.
                if (hasUpdateMarker(image, offset, next)) {
                    image.fill(0xff.toByte(), offset, next)
                    offset += 4
                    continue
                }
                val entryOffset = ENT_START + i * ENTRY
                sample.entry.copyInto(image, entryOffset)
                Protocol.little(audio.toLong(), 4).copyInto(image, entryOffset + 12)
                Protocol.little((offset + sample.cuts).toLong(), 4).copyInto(image, entryOffset + 16)
                end = next
                break
            }
        }
        "LSMP".encodeToByteArray().copyInto(image)
        image[4] = 3
        image[6] = samples.size.toByte()
        Protocol.little((end - HEADER).toLong(), 4).copyInto(image, 8)
        Protocol.little(checksum(image, HEADER, end - HEADER), 4).copyInto(image, 12)
        Protocol.little(layout.capacity.toLong(), 4).copyInto(image, 16)
        return image.copyOf(end)
    }

    private fun hasUpdateMarker(image: ByteArray, start: Int, end: Int): Boolean =
        (1 until layout.windows.size).any { i ->
            (layout.starts[i] + 0xf06 until minOf(end - 1, layout.starts[i + 1]) step 0x1000).any { at ->
                at + 1 >= start && image[at] == 'A'.code.toByte() && image[at + 1] == 'T'.code.toByte()
            }
        }

    fun install(midi: EditorMidi, stagedFlash: ByteArray, report: (String) -> Unit) {
        val name = midi.request(1, timeout = 2200, attempts = 3)
        val end = name.indexOf(0)
        check(end > 0 && name.decodeToString(0, end).startsWith("LOOM-8 ")) {
            "The FM-1 did not identify itself as LOOM-8 for the sample-bank install."
        }
        val info = midi.request(15, byteArrayOf(0), timeout = 2200, attempts = 3)
        val capacity = if (info.size >= 3 && info[0] == 2.toByte()) {
            (info[1].toInt() or (info[2].toInt() shl 7)) * 1024
        } else 0
        check(capacity == layout.capacity) { "LOOM-8 reported an unexpected sample-bank capacity." }
        if (matchesFlash(stagedFlash)) return

        fun request(command: Int, prefix: ByteArray, data: ByteArray, timeout: Long, attempts: Int = 1) {
            val reply = midi.request(command, prefix + editorPack7(data), timeout, attempts) {
                it.size == prefix.size + 1 && prefix.indices.all { index -> it[index] == prefix[index] }
            }
            check(reply.last() == 0.toByte()) { "LOOM-8 sample-bank command $command returned ${reply.last()}." }
        }
        report("installing LOOM-8 factory sounds over USB MIDI")
        request(11, byteArrayOf(0), byteArrayOf(), 10_000)
        var lastPercent = -1
        for (offset in HEADER until size step 256) {
            val stop = minOf(offset + 256, size)
            val address = byteArrayOf(0, (offset and 127).toByte(), (offset shr 7 and 127).toByte(), (offset shr 14).toByte())
            request(12, address, bytes.copyOfRange(offset, stop), 5000, attempts = 4)
            val percent = (stop - HEADER) * 100 / (size - HEADER)
            if (percent != lastPercent) report("installing LOOM-8 factory sounds over USB MIDI · $percent%")
            lastPercent = percent
        }
        val headerParts = (ENT_START + (32 + layout.factoryCount) * ENTRY + 319) / 320
        for (part in 0 until headerParts) {
            request(16, byteArrayOf(0, part.toByte()), bytes.copyOfRange(part * 320, (part + 1) * 320), 3000)
        }
        request(13, byteArrayOf(0), byteArrayOf(), 20_000)
    }

    private fun matchesFlash(flash: ByteArray): Boolean {
        val observed = layout.extract(flash)
        return (0 until ENT_START + count * ENTRY).all { observed[it] == bytes[it] } &&
            (HEADER until size).all { observed[it] == bytes[it] }
    }

    fun verifyFlash(flash: ByteArray) {
        check(matchesFlash(flash)) { "The full flash readback did not match the installed LOOM-8 sample bank." }
    }

    companion object {
        private const val HEADER = 2048
        private const val ENT_START = 64
        private const val ENTRY = 40

        fun factory(bytes: ByteArray, layout: Layout): LoomBank = LoomBank(bytes, layout).also { bank ->
            require(bank.count == layout.factoryCount && bank.samples().all { it.factory }) {
                "The LOOM-8 file does not contain the expected factory sample set."
            }
        }

        private fun bankSize(bytes: ByteArray, layout: Layout): Int {
            require(bytes.size >= HEADER && bytes.decodeToString(0, 4) == "LSMP" &&
                Protocol.uint(bytes, 4, 2) in 2L..3L && Protocol.uint(bytes, 16, 4) == layout.capacity.toLong() &&
                Protocol.uint(bytes, 6, 1) <= 32 + layout.factoryCount) { "Invalid LOOM-8 sample-bank header." }
            val length = Protocol.uint(bytes, 8, 4)
            require(length <= minOf(bytes.size, layout.capacity) - HEADER) { "The LOOM-8 sample bank is truncated." }
            return HEADER + length.toInt()
        }

        private fun checksum(bytes: ByteArray, offset: Int, length: Int) =
            CRC32().apply { update(bytes, offset, length) }.value
    }
}
