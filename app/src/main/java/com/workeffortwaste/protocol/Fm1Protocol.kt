package com.workeffortwaste.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

private object FlashRestore {
    const val FLASH_SIZE = 0x100000
    const val PROTECTED_SIZE = 0x4000
    const val SECTOR_SIZE = 4096
    const val PAGE_SIZE = 256
}

/**
 * Validated WL82 inquiry fields.
 * @property product Download-mode product string, not proof of the physical FM1 model.
 * @property revision Device-reported firmware revision.
 */
data class Fm1Identity(val product: String, val revision: String) {
    /** Initial loader-upload hint only; a running RAM loader may retain this inquiry string. */
    val needsLoader get() = product == "UBOOT1.00"
}

/**
 * Loader-reported flash metadata.
 * @property type JieLi target type; only known SPI NOR targets are accepted.
 * @property id Unsigned JEDEC identifier returned in a little-endian 32-bit field.
 */
data class FlashInfo(val type: Int, val id: Long) {
    /** The two SPI NOR target codes supported by the fixed WL82 loader. */
    val isNor get() = type == 0x03 || type == 0x16
    fun requireFm1Nor() {
        val manufacturer = (id shr 16).toInt() and 0xff
        val memoryType = (id shr 8).toInt() and 0xff
        if (!isNor || id !in 1..0xffffff ||
            manufacturer in listOf(0, 0xff) || memoryType in listOf(0, 0xff) ||
            suggestedSize != FlashRestore.FLASH_SIZE.toLong()
        ) {
            throw ProtocolException("Supported devices require plausible SPI NOR JEDEC metadata for exactly 1 MiB")
        }
    }

    /** A plausible JEDEC density hint, never a substitute for physical capacity confirmation. */
    val suggestedSize: Long?
        get() {
            if (!isNor || id !in 1..0xffffff) return null
            val densityCode = id.toInt() and 0xff
            return if (densityCode in 16..28) 1L shl densityCode else null
        }
}

/** FM1/WL82 commands; normal restore and emergency boot repair have separate fixed write boundaries. */
class Fm1Protocol(private val transport: ScsiTransport) {
    /** Rejects other chip families and unsupported download modes before loader upload is allowed. */
    fun identify(): Fm1Identity {
        val data = transport.execute(byteArrayOf(0x12, 0, 0, 0, 36, 0), 36)
        fun inquiryField(start: Int, end: Int) = data.copyOfRange(start, end)
            .toString(Charsets.US_ASCII).trim()

        val family = inquiryField(8, 16)
        val product = inquiryField(16, 32)
        if (!family.equals("WL82", ignoreCase = true)) {
            throw ProtocolException("Supported devices must report WL82; found $family")
        }
        if (!product.startsWith("UBOOT") &&
            !product.startsWith("UDISK") && !product.startsWith("DEVICE")
        ) {
            throw ProtocolException("Device is not in a supported recovery mode: $product")
        }
        return Fm1Identity(product, inquiryField(32, 36))
    }

    /** JieLi uses a two-byte command followed by arguments and mandatory 0xff padding. */
    private fun commandDescriptor(command: Int, arguments: ByteArray): ByteArray {
        require(arguments.size <= 14)
        return ByteArray(16) { 0xff.toByte() }.also { descriptor ->
            descriptor[0] = (command shr 8).toByte()
            descriptor[1] = command.toByte()
            arguments.copyInto(descriptor, 2)
        }
    }

    /** Validates the echoed command before returning the fourteen-byte response payload. */
    internal fun response(command: Int, arguments: ByteArray = byteArrayOf()): ByteArray {
        val data = transport.execute(commandDescriptor(command, arguments), 16)
        if ((data[0].toInt() and 0xff) != command shr 8 ||
            (data[1].toInt() and 0xff) != (command and 0xff)
        ) {
            throw ProtocolException("Unexpected JieLi response to %04X".format(command))
        }
        return data.copyOfRange(2, 16)
    }

    /** Reads target type and JEDEC ID without assuming that the density code is trustworthy. */
    fun flashInfo(): FlashInfo {
        val data = response(0xfc0a)
        val targetType = data[0].toInt() and 0xff
        val jedecId = ByteBuffer.wrap(data, 2, 4).order(ByteOrder.LITTLE_ENDIAN)
            .int.toLong() and 0xffffffffL
        return FlashInfo(targetType, jedecId)
    }

    /** Read-only loader capability check; inquiry text alone does not establish readiness. */
    fun probeLoader(): FlashInfo {
        val info = flashInfo()
        info.requireFm1Nor()
        val sample = readFlash(0, 256)
        if (sample.size != 256) throw ProtocolException("Running loader returned an incomplete flash sample")
        return info
    }

    /** Reads one 1–256-byte block within the unsigned 32-bit flash address space. */
    fun readFlash(address: Long, length: Int): ByteArray {
        require(length in 1..256)
        // Subtract the bounded length first so even Long.MAX_VALUE cannot overflow this check.
        require(address in 0..(0x100000000L - length))
        return transport.execute(commandDescriptor(0xfd05, addressLength(address, length)), length)
    }

    /**
     * Erases exactly one 4 KiB sector, never the bootloader or any byte beyond the 1 MiB chip.
     * No chip/block erase alternative is exposed. The echoed reply and BOT status must both pass.
     */
    fun eraseSector(address: Long) {
        require(
            address in FlashRestore.PROTECTED_SIZE.toLong()..
                    (FlashRestore.FLASH_SIZE - FlashRestore.SECTOR_SIZE).toLong()
        )
        require(address % FlashRestore.SECTOR_SIZE == 0L)
        eraseAt(address)
    }

    /** Reserved for the session-bound bootloader installation plan. */
    internal fun eraseBootSector(address: Long) {
        require(address in 0L..(FlashRestore.PROTECTED_SIZE - FlashRestore.SECTOR_SIZE).toLong() &&
            address % FlashRestore.SECTOR_SIZE == 0L) { "Bootloader erase is outside the boot area." }
        eraseAt(address)
    }

    private fun eraseAt(address: Long) {
        response(0xfb01, ByteBuffer.allocate(4).putInt(address.toInt()).array())
    }

    /**
     * Programs at most one page without implicit erase. Subtraction before range checking prevents
     * overflow even for Long.MAX_VALUE. These checks are mandatory even outside the restore workflow.
     */
    fun writeFlash(address: Long, bytes: ByteArray) {
        require(bytes.size in 1..FlashRestore.PAGE_SIZE)
        require(
            address in FlashRestore.PROTECTED_SIZE.toLong()..
                    (FlashRestore.FLASH_SIZE - bytes.size).toLong()
        )
        require(address % FlashRestore.PAGE_SIZE + bytes.size <= FlashRestore.PAGE_SIZE)
        programAt(address, bytes)
    }

    /** Reserved for the session-bound bootloader installation plan. */
    internal fun writeBootPage(address: Long, bytes: ByteArray) {
        require(bytes.size in 1..FlashRestore.PAGE_SIZE &&
            address in 0L..(FlashRestore.PROTECTED_SIZE - bytes.size).toLong() &&
            address % FlashRestore.PAGE_SIZE + bytes.size <= FlashRestore.PAGE_SIZE
        ) { "Bootloader page write is outside the boot area or crosses a page boundary." }
        programAt(address, bytes)
    }

    private fun programAt(address: Long, bytes: ByteArray) {
        val crc = crc16(bytes)
        val arguments = addressLength(address, bytes.size) +
                byteArrayOf(0, crc.toByte(), (crc shr 8).toByte())
        transport.execute(commandDescriptor(0xfb04, arguments), output = bytes)
    }

    companion object {
        /** Addresses and lengths inside JieLi commands are big-endian, unlike BOT wrappers. */
        private fun addressLength(address: Long, length: Int): ByteArray =
            ByteBuffer.allocate(6).putInt(address.toInt()).putShort(length.toShort()).array()

        /** CRC-16/XMODEM (polynomial 0x1021), required by the WL82 loader upload protocol. */
        fun crc16(bytes: ByteArray, initial: Int = 0): Int {
            var crc = initial
            for (byte in bytes) {
                crc = crc xor ((byte.toInt() and 0xff) shl 8)
                repeat(8) {
                    val polynomial = if (crc and 0x8000 != 0) 0x1021 else 0
                    crc = ((crc shl 1) xor polynomial) and 0xffff
                }
            }
            return crc
        }
    }
}
