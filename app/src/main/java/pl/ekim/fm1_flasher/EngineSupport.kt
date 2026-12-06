package pl.ekim.fm1_flasher

import java.security.MessageDigest

fun platformSha256(bytes: ByteArray) =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun msg(text: String, vararg args: Any) = (listOf(text.replace('_', ' ')) + args).joinToString(" ")

fun failed(text: String): Nothing = throw IllegalStateException(text)

fun invalid(text: String): Nothing = throw IllegalArgumentException(text)

class PlatformLock {
    @Synchronized fun <T> locked(block: () -> T) = block()
}

enum class FlashChip {
    NEW,
    OLD,
    UNKNOWN,
}

data class Endpoint(val id: Int, val usbPath: String, val generation: Long)

internal class BootloaderReconnect(val attachmentId: Int) {
    private var candidate: Endpoint? = null
    private var firstSeen = 0L

    fun reset() {
        candidate = null
    }

    fun ready(endpoint: Endpoint?, recoveryAttached: Boolean, now: Long): Boolean {
        if (recoveryAttached || endpoint == null) {
            reset()
            return false
        }
        if (endpoint != candidate) {
            candidate = endpoint
            firstSeen = now
            return false
        }
        return now - firstSeen >= 500L
    }
}

interface MidiConnection : AutoCloseable {
    val endpoint: Endpoint

    fun send(bytes: ByteArray)

    fun receive(timeoutMs: Long): ByteArray?
}

interface RecoveryFlash {
    val flashId: Long
    val chipKey: Int

    fun read(address: Int, length: Int): ByteArray

    fun eraseSector(address: Int)

    fun programSector(address: Int, data: ByteArray)
}

object Recovery {
    const val FLASH_SIZE = FlashLayout.SIZE
    const val SECTOR_SIZE = FlashLayout.SECTOR

    fun checkSector(address: Int): Nothing = error("No authorized write plan for sector $address")

    fun readAll(flash: RecoveryFlash, progress: (Int) -> Unit): ByteArray {
        val result = ByteArray(FLASH_SIZE)
        for (offset in result.indices step SECTOR_SIZE) {
            val block = flash.read(offset, SECTOR_SIZE)
            check(block.size == SECTOR_SIZE) { "Incomplete flash read" }
            block.copyInto(result, offset)
            progress((offset + SECTOR_SIZE) * 100 / FLASH_SIZE)
        }
        return result
    }
}

fun appFingerprint(image: ByteArray, key: Int): String {
    val entry = FlashLayout.appTable(image, key).single { it.name == "app.bin" }
    val start = FlashLayout.BOOT_END + entry.address
    require(entry.length > 0 && start.toLong() + entry.length <= image.size)
    return platformSha256(image.copyOfRange(start, start + entry.length))
}
