package pl.ekim.fm1_flasher

import android.app.*
import android.content.*
import android.hardware.usb.*
import android.media.midi.MidiManager
import android.os.*
import com.workeffortwaste.protocol.FirmwareIdentity as BackupIdentity
import java.util.concurrent.Executors

data class Target(
    val record: Record? = null,
    val save: Save? = null,
    val release: Release? = null,
    val newName: String = "",
    val update: Boolean = false,
    val imported: ImportedImage? = null,
)

class Instrument(private val ctx: Context) {
    fun recoveryDevice() = bootDevices().singleOrNull()?.takeIf { midi.devices().isEmpty() }

    companion object {
        @Volatile private var verifiedLoaderId: Int? = null
    }

    private val usb = ctx.getSystemService(UsbManager::class.java)
    val midi =
        AndroidMidi(ctx.getSystemService(MidiManager::class.java), Handler(Looper.getMainLooper()))

    private fun <T> query(link: MidiConnection, packet: ByteArray, timeout: Long, parse: (ByteArray) -> T?): T? {
        link.send(packet)
        val end = SystemClock.elapsedRealtime() + timeout
        while (true) {
            val remaining = end - SystemClock.elapsedRealtime()
            if (remaining <= 0) return null
            val reply = link.receive(remaining) ?: return null
            parse(reply)?.let { return it }
        }
    }

    internal fun backupLabel(link: MidiConnection, id: FirmwareIdentity, vendor: Int, product: Int): String? =
        BackupIdentity.query(
            includeLegacyEditor = vendor == 0x1209 && product == 1,
            knownMUpgradeIdentity = id.toString(),
            probeBuildCode = { false }, // Upstream reserves this probe for Pocket AMP.
        ) { packet, parse -> query(link, packet, 2000, parse) }.editorLabel

    fun identify(link: MidiConnection): FirmwareIdentity {
        repeat(3) {
            val standard = query(link, Protocol.identityQuery, 1200, Protocol::identity) ?: return@repeat
            require(standard.model == "FM-1") { "Connect an FM-1 running in instrument mode." }
            if (standard.version.length != 3) return standard
            val extended = query(link, Protocol.frame(0x11, byteArrayOf(1)), 450, Protocol::identity)
            return extended?.takeIf {
                it.model == standard.model && it.version.startsWith(standard.version)
            } ?: standard
        }
        error("The connected MIDI device did not identify as an FM-1.")
    }

    fun single() = midi.devices().singleOrNull()

    private fun bootDevices() = usb.deviceList.values.filter(ChipDetector::supports)

    fun enter(
        shelf: Shelf,
        profile: Profile,
        port: UsbMidi,
        identity: FirmwareIdentity,
        report: (String) -> Unit,
    ): Pair<UsbBootConnection, String?> {
        val prompt = Transfer.recovery
        val name = profile.dir.name.orEmpty()
        var label: String? = null
        var sent = false
        var changed = false
        var recovered: UsbDevice? = null
        try {
            if (single()?.endpoint == port.endpoint) midi.open(port).use { link ->
                val current = identify(link)
                if (current != identity) { changed = true; return@use }
                report("reading firmware label")
                label = backupLabel(link, identity, port.usb.vendorId, port.usb.productId)
                link.send(Protocol.hex("F0 22 24 35 7D F7"))
                sent = true
                // Keep the MIDI handle open until the device leaves instrument mode.
                recovered = prompt.awaitAutomatic(::recoveryDevice) { seconds ->
                    report("Waiting for $name to enter download mode… ${seconds}s")
                }
            }
        } catch (e: Exception) {
            prompt.checkCancelled()
            if (e is InterruptedException) throw e
            // A silent or disconnected MIDI endpoint can still be recovered manually.
        }
        if (!sent || prompt.manual || recovered == null) prompt.phase = RecoveryPhase.MANUAL
        check(!changed) { "Instrument changed. Reconnect and choose its profile." }
        var rejected: Int? = null
        var reason = ""
        val expected = shelf.boundUid(profile)
        while (true) {
            prompt.checkCancelled()
            val device = recovered ?: recoveryDevice()
            recovered = null
            if (device == null || device.deviceId == rejected) {
                prompt.phase = RecoveryPhase.MANUAL
                report(reason + "Waiting for $name in download mode. With m-bootloader, hold REC while powering on. Keep USB connected.")
                Thread.sleep(200)
                continue
            }
            prompt.phase = RecoveryPhase.CONNECTING
            val flash = openRecovery(device, report)
            try {
                prompt.checkCancelled()
                val info = requireNotNull(flash.diagnostics)
                val owner = shelf.profileFor(info)
                if ((expected != null && expected != info.uid) ||
                    (owner != null && owner.dir.uri != profile.dir.uri)) {
                    reason = "This isn’t $name. Reconnect the correct unit.\n\n"
                    rejected = flash.attachmentId ?: device.deviceId
                    sent = false
                    flash.close()
                    continue
                }
                if (expected == null) {
                    check(ChipDetector.classify(info.flashId).name.lowercase() == profile.chip) { "The chip differs from the selected profile." }
                    prompt.phase = RecoveryPhase.PAIR
                    report("Pair this unpaired unit (${info.uid}) with $name and continue?")
                    while (!prompt.paired) {
                        prompt.checkCancelled()
                        if (recoveryDevice()?.deviceId != flash.attachmentId) break
                        Thread.sleep(150)
                    }
                    if (recoveryDevice()?.deviceId != flash.attachmentId) {
                        prompt.paired = false
                        prompt.phase = RecoveryPhase.MANUAL
                        sent = false
                        flash.close()
                        continue
                    }
                }
                prompt.finishWait()
                return flash to label.takeIf { sent && !prompt.usedManual }
            } catch (e: Exception) { flash.close(); throw e }
        }
    }

    fun openRecovery(device: UsbDevice, report: (String) -> Unit): UsbBootConnection {
        fun openSession(expected: UsbDevice?): UsbBootConnection {
            val current =
                bootDevices().singleOrNull()
                    ?: throw java.io.IOException("Waiting for one recovery USB interface.")
            require(expected == null || expected.deviceId == current.deviceId) {
                "Recovery device changed before RAM upload."
            }
            ensurePermission(current)
            return UsbBootConnection(
                com.workeffortwaste.protocol.BotTransport(
                    com.workeffortwaste.AndroidUsb.open(usb, current)
                ), current.deviceId
            )
        }
        if (device.deviceId == verifiedLoaderId) {
            val session = openSession(device)
            try { session.verifyLoader(); return session } catch (e: Exception) { session.close(); throw e }
        }
        val loader = ctx.assets.open("mflr-loader-a.bin").use { it.readBytes() }
        return connectAfterMidiReboot(
            loader,
            { openSession(device) },
            { openSession(null) },
            report,
        ).also { verifiedLoaderId = it.attachmentId }
    }

    private fun ensurePermission(device: UsbDevice) {
        if (!usb.hasPermission(device)) {
            val intent = Intent("app.jukebox.fm1.USB_ACCESS").setPackage(ctx.packageName)
            val pending =
                PendingIntent.getBroadcast(
                    ctx,
                    device.deviceId,
                    intent,
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            usb.requestPermission(device, pending)
            waitFor(45000, "USB access was not granted. Reconnect the FM-1 and allow access.") {
                check(bootDevices().singleOrNull()?.deviceId == device.deviceId) {
                    "Device disconnected"
                }
                true.takeIf { usb.hasPermission(device) }
            }
        }
        check(bootDevices().singleOrNull()?.deviceId == device.deviceId && midi.devices().isEmpty())
    }

    private fun <T : Any> waitFor(ms: Long, failure: String, poll: () -> T?): T {
        val end = SystemClock.elapsedRealtime() + ms
        do {
            poll()?.let {
                return it
            }
            Thread.sleep(180)
        } while (SystemClock.elapsedRealtime() < end)
        error(failure)
    }
}

enum class RecoveryPhase { NONE, COUNTDOWN, MANUAL, CONNECTING, PAIR }

class RecoveryWait {
    @Volatile var usedManual = false
        private set
    @Volatile var phase = RecoveryPhase.NONE
        set(value) { if (value == RecoveryPhase.MANUAL) usedManual = true; field = value }
    @Volatile var manual = false
    @Volatile var paired = false
    @Volatile var cancelled = false
    fun <T : Any> awaitAutomatic(
        find: () -> T?,
        clock: () -> Long = SystemClock::elapsedRealtime,
        pause: (Long) -> Unit = Thread::sleep,
        countdown: (Long) -> Unit,
    ): T? {
        val end = clock() + 20000
        phase = RecoveryPhase.COUNTDOWN
        while (!manual) {
            checkCancelled()
            find()?.let { return it }
            val remaining = end - clock()
            if (remaining <= 0) break
            countdown((remaining + 999) / 1000)
            pause(minOf(150, remaining))
        }
        checkCancelled()
        phase = RecoveryPhase.MANUAL
        return null
    }

    fun checkCancelled() {
        if (cancelled) throw java.util.concurrent.CancellationException()
    }
    @Synchronized fun cancel() {
        if (phase != RecoveryPhase.NONE) cancelled = true
    }
    @Synchronized fun finishWait() {
        checkCancelled()
        phase = RecoveryPhase.NONE
    }
}

// Browsing owns the verified USB session until a transfer claims it once.
class RecoveryUnit(connection: UsbBootConnection, val imageHash: String) : java.io.Closeable {
    val attachment = requireNotNull(connection.attachmentId)
    val info = requireNotNull(connection.diagnostics)
    private val idle = java.util.concurrent.atomic.AtomicReference<UsbBootConnection?>(connection)

    fun claim(currentAttachment: Int?, pairedUid: String?): UsbBootConnection {
        require(currentAttachment == attachment && pairedUid != null && pairedUid == info.uid) {
            "Recovery unit changed. Reopen recovery mode."
        }
        val flash = checkNotNull(idle.getAndSet(null)) { "Recovery session ended. Reopen recovery mode." }
        try {
            check(flash.readUnitId() == pairedUid) { "Physical unit changed. Reopen recovery mode." }
            return flash
        } catch (e: Exception) {
            flash.close()
            throw e
        }
    }

    override fun close() { idle.getAndSet(null)?.close() }
}

internal const val STARTING_WRITE = "backup verified; starting device write"
internal const val FLASH_VERIFIED = "saving the verified record"

internal sealed interface TransferMilestone {
    data class BackupVerified(val backup: OutgoingBackup) : TransferMilestone
    data class FlashVerified(val product: String) : TransferMilestone
}

object Transfer {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile
    var running = false
        private set

    @Volatile
    var message = ""
        private set

    @Volatile var recovery = RecoveryWait()
        private set
    @Volatile internal var milestone: TransferMilestone? = null
        private set

    internal fun advance(next: TransferMilestone) {
        when (next) {
            is TransferMilestone.BackupVerified -> CabinetSession.backupVerified(next.backup)
            is TransferMilestone.FlashVerified -> CabinetSession.flashVerified()
        }
        milestone = next
    }
    @Volatile var result: String? = null

    @Synchronized
    fun launch(ctx: Context, block: ((String) -> Unit) -> Unit) {
        check(!running)
        recovery = RecoveryWait()
        running = true
        milestone = null
        result = null
        message = "preparing"
        val app = ctx.applicationContext
        try {
            app.startForegroundService(Intent(app, TransferService::class.java))
        } catch (e: Exception) {
            running = false
            throw e
        }
        worker.execute {
            val power = app.getSystemService(PowerManager::class.java)
            val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jukebox:switch")
            try {
                lock.acquire(20 * 60 * 1000L)
                block { status -> message = status }
                result = "Record loaded and verified."
            } catch (e: java.util.concurrent.CancellationException) {
                result = "Switch cancelled."
            } catch (e: Exception) {
                val report = buildString {
                    appendLine(
                        "jukebox ${BuildConfig.VERSION_NAME} · Android RAM-loader startup · ${java.time.Instant.now()}"
                    )
                    appendLine(
                        "Android ${android.os.Build.VERSION.SDK_INT} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                    )
                    appendLine("Stage: $message")
                    generateSequence<Throwable>(e) { it.cause }
                        .take(5)
                        .forEach { appendLine(it.message ?: it.javaClass.simpleName) }
                }
                app.getSharedPreferences("diagnostics", 0)
                    .edit()
                    .putString("lastFailure", report)
                    .commit()
                result =
                    "Stopped while $message.\n${e.message ?: "Transfer interrupted."}\n\nDetails are available in settings → USB diagnostics."
            } finally {
                if (lock.isHeld) lock.release()
                running = false
                app.stopService(Intent(app, TransferService::class.java))
            }
        }
    }
}

class TransferService : Service() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("transfer", "Record switches", NotificationManager.IMPORTANCE_LOW)
        )
        val ui =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, Jukebox::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        startForeground(
            1,
            Notification.Builder(this, "transfer")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("jukebox")
                .setContentText("Switching records. Keep the FM-1 connected.")
                .setContentIntent(ui)
                .setOngoing(true)
                .build(),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onBind(intent: Intent?) = null
}

fun switchRecord(
    shelf: Shelf,
    profile: Profile,
    instrument: Instrument,
    port: UsbMidi?,
    identity: FirmwareIdentity?,
    recoveryUnit: RecoveryUnit?,
    target: Target,
    report: (String) -> Unit,
) {
    val pkg =
        target.release?.let {
            report("checking firmware")
            Catalog(shelf).prepare(it)
        }
    val saved = target.save?.let(shelf::readSave)
    val input = pkg ?: target.imported?.bytes ?: requireNotNull(saved)
    if (target.record == null)
        require(profile.dir.findFile(validName(target.newName)) == null) {
            "Record name already exists."
        }
    report("connecting to flash memory")
    val (connection, label) = if (recoveryUnit == null) {
        instrument.enter(shelf, profile, requireNotNull(port), requireNotNull(identity), report)
    } else {
        report("checking physical unit on the open recovery connection")
        recoveryUnit.claim(instrument.recoveryDevice()?.deviceId, shelf.boundUid(profile)) to null
    }
    connection.use { flash ->
        switchConnected(
            shelf, profile, identity.takeUnless { Transfer.recovery.usedManual }, target, input,
            flash, label, milestone = Transfer::advance, report = report,
        )
    }
}

interface RecordFlash : RecoveryFlash {
    val diagnostics: DeviceDiagnostics?

    fun authorize(plan: FlashWritePlan)

    fun restart()
}

internal fun switchConnected(
    shelf: Shelf,
    profile: Profile,
    identity: FirmwareIdentity?,
    target: Target,
    input: ByteArray,
    flash: RecordFlash,
    liveLabel: String? = null,
    milestone: (TransferMilestone) -> Unit = {},
    report: (String) -> Unit,
): String {
    val prefs = shelf.ctx.getSharedPreferences("sessions", 0)
    val isPackage = target.release != null
    var writing = false
    var verified = false
    try {
        if (target.imported != null) require(
            target.record == null && target.save == null && !isPackage && !target.update && target.newName.isNotBlank()
        )
        val info = requireNotNull(flash.diagnostics)
        require(info.chipKey == 0x980F && info.capacity == FlashLayout.SIZE)
        val bound = shelf.boundUid(profile)
        check(bound == null || bound == info.uid) { "This FM-1 belongs to another profile." }
        val uid = requireNotNull(info.uid)
        report("reading current record")
        val before = Recovery.readAll(flash) { report("reading current record · $it%") }
        report("checking backup")
        check(Recovery.readAll(flash) { report("checking backup · $it%") }.contentEquals(before)) {
            "The two backup reads differ."
        }
        if (identity == null) require(FlashLayout.analyze(before, info.chipKey).fm1Evidence) {
            "Recovery flash does not identify a supported FM-1."
        }
        report("preparing the record switch")
        shelf.bind(profile, info)
        val fingerprint = appFingerprint(before, info.chipKey)
        val records = shelf.records(profile)
        val exact = if (identity == null)
            shelf.recoveryMatch(records.map { it to shelf.history(it).firstOrNull() },
                platformSha256(before), uid, prefs.getString("$uid.active", null))
        else null
        val previous = exact?.first ?:
            records
                .singleOrNull { it.id == prefs.getString("$uid.active", null) }
                ?.takeIf {
                    prefs.getString("$uid.code", null) == fingerprint &&
                        !prefs.contains("$uid.pending")
                }
        val previousTitle = (exact?.second?.label ?: previous?.let { prefs.getString("$uid.title", null) })
            ?.takeUnless { it.isBlank() || it.matches(Regex("FM-1_[0-9]+")) }
        val identified = if (previousTitle == null)
            shelf.PackageLabels().match(fingerprint, info.chipKey)
        else null
        val productBefore = identity?.toString() ?: exact?.second?.info?.optString("product")?.takeIf { it.isNotBlank() } ?: previous?.let { prefs.getString("$uid.product", null) } ?: "unknown firmware"
        val sourceTitle = previousTitle ?: liveLabel ?: identified?.first
            ?: Catalog(shelf).titleForProduct(productBefore) ?: productBefore
        val family = (exact?.second?.info?.optString("family") ?: previous?.let { prefs.getString("$uid.family", null) })?.takeIf { it.isNotBlank() }
            ?: identified?.second.orEmpty()
        if (target.update)
            require(
                previous?.id == target.record?.id &&
                    family == target.release?.name &&
                    family.isNotEmpty()
            ) {
                "Update requires the active record and its original firmware family."
            }
        val metadata = target.save?.info
        val savedInfo =
            metadata?.let {
                DeviceDiagnostics(
                    it.getString("flash").removePrefix("0x").toLong(16),
                    it.getString("chip key").removePrefix("0x").toInt(16),
                    FlashLayout.SIZE,
                    it.getString("unit id").lowercase(),
                )
            }
        val plan =
            FlashWritePlan.create(
                if (target.update) FlashOperation.UPDATE
                else if (isPackage) FlashOperation.FRESH
                else if (target.imported != null) FlashOperation.IMPORT else FlashOperation.RESTORE,
                before,
                info,
                input,
                platformSha256(input),
                savedInfo,
            )
        if (target.update) {
            val region =
                FlashLayout.analyze(before, info.chipKey).regions.single {
                    it.name == "tools_region_firmware"
                }
            require(
                !plan.layoutChanges &&
                    plan.changedSectors.all {
                        it >= region.start && it + FlashLayout.SECTOR <= region.end
                    }
            ) {
                "This update changes the storage layout. Create a new record instead."
            }
        }
        report("saving verified backup")
        val source =
            previous
                ?: run {
                    val base = if (records.isEmpty()) "Original setup" else "Saved " + sourceTitle
                    var label = base
                    var n = 2
                    while (profile.dir.findFile(label) != null || label == target.newName) label =
                        "$base ${n++}"
                    shelf.create(profile, label)
                }
        shelf.save(source, before, info, sourceTitle, productBefore, family, liveLabel)
        val backup = OutgoingBackup(uid, platformSha256(before))
        val dest = target.record ?: shelf.create(profile, target.newName)
        val title = target.release?.title ?: target.imported?.title ?: target.save!!.label
        val newFamily = target.release?.name ?: target.imported?.family ?: metadata!!.optString("family")
        val product =
            target.release?.product?.ifBlank { FirmwarePackage.productPrefix(input) }
                ?: target.imported?.product ?: metadata!!.optString("product", metadata.optString("firmware"))
        check(prefs.edit().putString("$uid.pending", dest.id).commit())
        milestone(TransferMilestone.BackupVerified(backup))
        report(STARTING_WRITE)
        writing = true
        flash.authorize(plan)
        DeviceToolsWriter.apply(
            flash,
            info,
            before,
            plan,
            { report("loading and verifying · $it%") },
            beforeFinalRead = { report("verifying the full flash") },
        )
        verified = true
        milestone(TransferMilestone.FlashVerified(product))
        report(FLASH_VERIFIED)
        if (isPackage || target.imported != null) shelf.save(dest, plan.targetImage(), info, title, product, newFamily)
        check(
            prefs
                .edit()
                .putLong("$uid.used.${dest.id}", System.currentTimeMillis())
                .putString("$uid.active", dest.id)
                .putString("$uid.code", appFingerprint(plan.targetImage(), info.chipKey))
                .putString("$uid.product", product)
                .putString("$uid.title", title)
                .putString("$uid.family", newFamily)
                .remove("$uid.pending")
                .commit()
        )
        report("restarting instrument")
        flash.restart()
        return product
    } catch (e: Exception) {
        if (!writing) {
            runCatching { flash.restart() }
            throw IllegalStateException("No firmware was written. ${e.message ?: "Could not prepare the switch."}", e)
        }
        if (verified) throw IllegalStateException("Flash verified. ${e.message ?: "Could not finish the switch."}", e)
        throw IllegalStateException(
            "Flash verification did not finish. The outgoing backup is saved. Check the device before retrying. " + e.message,
            e,
        )
    }
}
