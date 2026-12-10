package pl.ekim.fm1_flasher

import org.junit.Assert.*
import org.junit.Test

class TransferProgressTest {
    @Test
    fun optionalStepsAppearInOrderWithoutResettingTheActiveStep() {
        val planned = TransferProgress.forAction(TransferAction.SWITCH)
            .add(TransferStep.VERIFY, TransferStep.MIDI, TransferStep.BANK)
            .at(TransferStep.BACKUP)
            .add(TransferStep.WRITE, TransferStep.BOOTLOADER)
        assertEquals(TransferStep.BACKUP, planned.active)
        assertEquals(listOf(TransferStep.PREPARE, TransferStep.CONNECT, TransferStep.BACKUP,
            TransferStep.BOOTLOADER, TransferStep.WRITE, TransferStep.MIDI, TransferStep.BANK,
            TransferStep.VERIFY, TransferStep.RECONNECT), planned.steps)
        assertSame(planned, planned.at(TransferStep.CONNECT))
        assertEquals(TransferStep.VERIFY, planned.at(TransferStep.VERIFY).active)
    }

    @Test
    fun backupOnlyNeverPredictsAWrite() {
        assertEquals(listOf(TransferStep.CONNECT, TransferStep.BACKUP, TransferStep.RECONNECT),
            TransferProgress.forAction(TransferAction.BACKUP).steps)
    }

    @Test
    fun offlineFavoritesAndCategoryCanBeCombined() {
        val firmware = Release("VNL-1", "0.9.2", "hash", "FM-1_22000902", "new",
            "pianomansam/fm1-vnl", categories = setOf("groove", "synth"), offlineReady = true)
        val filters = FirmwareFilters(offline = true, favorites = true, category = "groove")
        assertEquals(3, filters.count)
        val latest = firmware.copy(version = "3.10", offlineReady = false)
        assertTrue(filters.accepts(listOf(latest, firmware), true))
        assertFalse(filters.accepts(listOf(latest), true))
        assertTrue(filters.copy(category = "synth").accepts(listOf(latest, firmware), true))
        assertFalse(filters.accepts(listOf(firmware.copy(categories = setOf("synth"))), true))
        assertFalse(filters.accepts(listOf(firmware), false))
        assertEquals(firmware.projectKey, firmware.copy(version = "0.9.1", hash = "older").projectKey)
    }
}
