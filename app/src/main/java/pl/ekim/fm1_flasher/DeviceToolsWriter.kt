package pl.ekim.fm1_flasher

/** Called only with a session-bound, validated plan by FlasherService. */
internal object DeviceToolsWriter {
    fun apply(
        flash: RecoveryFlash,
        info: DeviceDiagnostics,
        before: ByteArray,
        plan: FlashWritePlan,
        report: (Int) -> Unit = {},
        beforeFinalRead: () -> Unit = {},
        validate: () -> Unit = {},
    ) {
        require(
            info == plan.diagnostics &&
                flash.flashId == info.flashId &&
                flash.chipKey == info.chipKey
        ) { "The connected FM-1 does not match the flash write plan." }
        require(FirmwarePackage.sha256(before) == plan.beforeHash) { "The verified backup does not match the flash write plan." }
        val target = plan.targetImage()
        require(FirmwarePackage.sha256(target) == plan.targetHash) { "The expected flash image changed before writing." }
        plan.changedSectors.forEach(plan::checkSector)
        validate()
        check(Recovery.readAll(flash) {}.contentEquals(before)) { "Flash changed after preview" }
        for ((index, address) in plan.changedSectors.withIndex()) {
            val bytes = target.copyOfRange(address, address + Recovery.SECTOR_SIZE)
            validate()
            flash.eraseSector(address)
            flash.programSector(address, bytes)
            check(flash.read(address, bytes.size).contentEquals(bytes)) {
                "Sector verification failed"
            }
            report((index + 1) * 100 / plan.changedSectors.size)
        }
        beforeFinalRead()
        check(Recovery.readAll(flash) {}.contentEquals(target)) { "Full flash verification failed" }
    }
}
