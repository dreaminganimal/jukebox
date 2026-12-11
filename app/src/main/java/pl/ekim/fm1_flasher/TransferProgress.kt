package pl.ekim.fm1_flasher

internal enum class TransferStep(val upcoming: String, val complete: String) {
    PREPARE("check firmware", "firmware checked"),
    CONNECT("connect to flash memory", "flash memory connected"),
    BACKUP("save verified backup", "backup saved"),
    BOOTLOADER("install m-bootloader", "m-bootloader installed"),
    WRITE("install firmware", "firmware written"),
    MIDI("install MIDI components", "MIDI components installed"),
    BANK("check sample bank", "sample bank checked"),
    PRESETS("install FjordLead 1 presets", "FjordLead 1 presets verified"),
    VERIFY("verify installation", "installation verified"),
    RECONNECT("reconnect FM-1", "FM-1 reconnected"),
}

internal data class TransferProgress(
    val steps: List<TransferStep>,
    val active: TransferStep,
    val completedLabels: Map<TransferStep, String> = emptyMap(),
) {
    fun at(step: TransferStep): TransferProgress =
        if (step in steps && steps.indexOf(step) >= steps.indexOf(active)) copy(active = step) else this

    fun add(before: TransferStep, vararg details: TransferStep): TransferProgress {
        val included = details.filterNot(steps::contains)
        val index = steps.indexOf(before)
        return if (index < 0 || included.isEmpty()) this
            else copy(steps = steps.take(index) + included + steps.drop(index))
    }

    companion object {
        fun forAction(action: TransferAction): TransferProgress {
            val common = listOf(TransferStep.CONNECT, TransferStep.BACKUP)
            val steps = when (action) {
                TransferAction.BACKUP -> common
                TransferAction.BOOTLOADER -> common + listOf(TransferStep.BOOTLOADER, TransferStep.VERIFY)
                TransferAction.SWITCH -> listOf(TransferStep.PREPARE) + common +
                    listOf(TransferStep.WRITE, TransferStep.VERIFY)
            } + TransferStep.RECONNECT
            return TransferProgress(steps, steps.first())
        }
    }
}
