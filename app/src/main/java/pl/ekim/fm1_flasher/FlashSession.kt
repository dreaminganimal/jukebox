package pl.ekim.fm1_flasher

// Adapted from ekim’s MIT-licensed FM-1 Flasher, credited in notices/android-fm1-flasher.md.
internal class FlashSession(
    private val reconnect: (Endpoint, Boolean) -> MidiConnection,
    private val report: (String, Int) -> Unit,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val validate: (Endpoint) -> Unit = {},
    private val expectedLoaderVersion: String? = null,
) {
    companion object { const val MAX_SESSION_MS = 15 * 60_000L }
    private var sessionDeadline = Long.MAX_VALUE
    private fun checkTime() { check(now() < sessionDeadline) { failed(msg("flash_timeout")) } }

    fun identify(link: MidiConnection): FirmwareIdentity {
        repeat(3) {
            checkTime()
            link.send(Protocol.identityQuery)
            val deadline = minOf(now() + 1200, sessionDeadline)
            while (now() < deadline) {
                val message = link.receive((deadline - now()).coerceAtLeast(1)) ?: break
                Protocol.identity(message)?.let { return it }
            }
        }
        failed(msg("flash_identity_missing"))
    }

    fun flash(image: FirmwarePackage, initial: MidiConnection, expectedCurrent: FirmwareIdentity): FirmwareIdentity {
        var link = initial
        val started = now()
        sessionDeadline = started + MAX_SESSION_MS
        try {
            val current = identify(link)
            check(current.matchesProduct(expectedCurrent.toString()) && current.baseModel == image.identity.model) {
                failed(msg("flash_identity_changed"))
            }
            var twoPassLoader = current.isLoader && current.version == "900"
            if (!current.isLoader) {
                report(msg("flash_stage_verify"), -1)
                serve(link, image, Protocol.VERIFIED, 15_000, started)
                pause(3000)
                val previous = link.endpoint
                link.close()
                checkTime()
                link = reconnect(previous, true)
                checkTime()
                val loader = identify(link)
                check(loader.isLoader && loader.baseModel == image.identity.model) { failed(msg("loader_not_fm1")) }
                check(expectedLoaderVersion == null || loader.version == expectedLoaderVersion) {
                    "The updater reopened as $loader instead of ota-FM-1_$expectedLoaderVersion."
                }
                twoPassLoader = loader.version == "900"
            }
            // A directly connected loader may validate and request the image twice (MBOOT).
            // Bytes served are not evidence of bytes written in that mode.
            report(msg(if (twoPassLoader) "flash_stage_verify" else "flash_stage_write"), if (twoPassLoader) -1 else 0)
            serve(link, image, Protocol.FINISHED, 180_000, started)
            pause(1500)
            val previous = link.endpoint
            link.close()
            checkTime()
            link = reconnect(previous, false)
            checkTime()
            val installed = identify(link)
            check(installed.matchesProduct(image.identity.toString())) {
                failed(msg("flash_identity_mismatch", installed, image.identity))
            }
            validate(link.endpoint)
            report(msg("flash_midi_completed", installed), 100)
            return installed
        } finally {
            link.close()
        }
    }

    private fun serve(link: MidiConnection, image: FirmwarePackage, terminal: Long, idleMs: Long, started: Long) {
        checkTime()
        validate(link.endpoint)
        link.send(Protocol.upgrade)
        pause(2000)
        var lastRequest = now()
        // Loader reads indicate transfer progress. The flash is checked separately afterward.
        val covered = if (terminal == Protocol.FINISHED) BooleanArray(image.logical.size) else null
        var coveredBytes = 0
        var requests = 0
        var lastPercent = -1
        while (now() - lastRequest < idleMs && now() - started < MAX_SESSION_MS) {
            val message = link.receive(500) ?: continue
            val request = Protocol.request(message) ?: continue
            if (request.address == Protocol.VERIFIED || request.address == Protocol.FINISHED) {
                check(request.address == terminal && request.length == 8 && request.flashType == 0 && requests > 0) {
                    failed(msg("flash_stage_unexpected"))
                }
                link.send(Protocol.response(request, "success\u0000".encodeToByteArray()))
                return
            }
            check(request.length in 1..Protocol.MAX_DATA && request.address <= image.logical.size &&
                request.address + request.length <= image.logical.size) { failed(msg("flash_out_of_bounds")) }
            val start = request.address.toInt()
            pause(10)
            validate(link.endpoint)
            link.send(Protocol.response(request, image.logical.copyOfRange(start, start + request.length)))
            requests++
            if (covered != null) {
                val end = start + request.length
                for (index in start until end) {
                    if (!covered[index]) { covered[index] = true; coveredBytes++ }
                }
                val percent = (coveredBytes * 100L / image.logical.size).toInt().coerceAtMost(99)
                if (percent != lastPercent) {
                    lastPercent = percent
                    report(msg("flash_progress", percent), percent)
                }
            }
            lastRequest = now()
        }
        failed(msg("flash_timeout"))
    }
}
