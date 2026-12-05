package pl.ekim.fm1_flasher

import android.os.SystemClock

/** The FL editor's SysEx framing, shared by JIANT and the sample-bank uploaders. */
internal class EditorMidi(private val link: MidiConnection) {
    fun request(
        command: Int,
        args: ByteArray = byteArrayOf(),
        timeout: Long = 1500,
        attempts: Int = 1,
        match: (ByteArray) -> Boolean = { true },
    ): ByteArray {
        val header = byteArrayOf(0xf0.toByte(), 0x7d, 0x46, 0x4c, command.toByte())
        repeat(attempts) {
            link.send(header + args + 0xf7.toByte())
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < deadline) {
                val reply = link.receive((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) ?: break
                if (reply.size <= header.size || reply.last() != 0xf7.toByte() ||
                    !header.indices.all { reply[it] == header[it] }) continue
                val payload = reply.copyOfRange(header.size, reply.lastIndex)
                if (match(payload)) return payload
            }
        }
        error("The firmware did not answer editor command $command over USB MIDI.")
    }
}

internal fun editorPack7(data: ByteArray): ByteArray {
    val result = ByteArray(data.size + (data.size + 6) / 7)
    var dest = 0
    for (start in data.indices step 7) {
        val flags = dest++
        for (index in start until minOf(start + 7, data.size)) {
            val byte = data[index].toInt() and 255
            result[flags] = (result[flags].toInt() or ((byte shr 7) shl (index - start))).toByte()
            result[dest++] = (byte and 127).toByte()
        }
    }
    return result
}
