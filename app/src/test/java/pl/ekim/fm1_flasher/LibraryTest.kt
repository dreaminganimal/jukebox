package pl.ekim.fm1_flasher

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryTest {
    private fun library(): Shelf {
        val ctx: Context = RuntimeEnvironment.getApplication()
        val dir = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "jukebox").toFile()
        return Shelf(ctx, DocumentFile.fromFile(dir))
    }

    @Test
    fun pickedFirmwareIsCachedWithoutOverwritingAnotherPackage() {
        val fixtures = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixtures != null)
        val store = library()
        val cat = Catalog(store)
        val file = DocumentFile.fromFile(File(fixtures, "stock.fwsc"))
        val other = File(fixtures, "Felucca.fwsc").readBytes()
        val existing = store.put(store.firmware, "stock.fwsc", other)
        val release = cat.pickedPackage(file, "new")
        assertEquals("M-VAVE stock", release.name)
        repeat(2) { assertArrayEquals(store.bytes(file), cat.prepare(release)) }
        assertArrayEquals(other, store.bytes(existing))
        assertEquals(2, store.firmware.listFiles().size)
        assertThrows(IllegalArgumentException::class.java) { ImportedImage.inspect(store, ByteArray(32)) }
        assertThrows(IllegalArgumentException::class.java) { ImportedImage.inspect(store, ByteArray(FlashLayout.SIZE)) }
    }

    @Test
    fun timedRecoveryWaitHandlesAutomaticManualEarlyEntryAndCancellation() {
        val wait = RecoveryWait()
        var now = 0L
        val displayed = mutableListOf<Long>()
        assertNull(wait.awaitAutomatic<String>({ null }, { now }, { now += it }, displayed::add))
        assertEquals(20000L, now)
        assertEquals((20L downTo 1L).toList(), displayed.distinct())
        assertEquals(RecoveryPhase.MANUAL, wait.phase)
        val early = RecoveryWait()
        early.awaitAutomatic<String>({ null }, { 0L }, { early.manual = true }) {}
        assertTrue(early.usedManual)
        early.cancel()
        assertThrows(java.util.concurrent.CancellationException::class.java) { early.finishWait() }
        val automatic = RecoveryWait()
        assertEquals("attached", automatic.awaitAutomatic({ "attached" }, { 0L }, {}) {})
        automatic.finishWait()
        automatic.cancel()
        automatic.checkCancelled()
        assertFalse(automatic.usedManual)
    }

    @Test
    fun sharedPickerMarksThePairedRecoveryUnitAndKeepsProfileOptions() {
        val store = library()
        val pink = store.profile("pink", "new")
        store.profile("blue", "old")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "123456789abcdef0")
        store.bind(pink, info)

        fun rows(connected: DeviceDiagnostics?): List<Pair<String, Boolean>> {
            val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
            val activity = controller.get()
            Jukebox::class.java.getDeclaredMethod("profileRows", Shelf::class.java, DeviceDiagnostics::class.java)
                .apply { isAccessible = true }.invoke(activity, store, connected)
            fun collect(v: android.view.View): List<Pair<String, Boolean>> = when (v) {
                is android.widget.Button -> listOf(v.text.toString() to v.isEnabled)
                is android.view.ViewGroup -> (0 until v.childCount).flatMap { collect(v.getChildAt(it)) }
                else -> emptyList()
            }
            val result = collect(activity.window.decorView).filter { it.first != "settings" }
            controller.pause().stop().destroy()
            return result
        }
        val paired = rows(info)
        assertEquals("+ new device" to false, paired.first())
        assertTrue("pink  ·  connected" to true in paired)
        assertTrue("blue" to false in paired)
        assertEquals(2, paired.count { it.first == "⋯" && it.second })
        val unpaired = rows(info.copy(uid = "fedcba9876543210", flashId = 0x856014))
        assertTrue("+ new device" to true in unpaired)
        assertTrue("blue" to true in unpaired)
        assertTrue("pink" to false in unpaired)
        val normal = rows(null)
        assertTrue("pink" to true in normal && "blue" to true in normal)
    }

    @Test
    fun recoveryRoutesByUidAndRequiresExactBackupForBadge() {
        val store = library()
        val pink = store.profile("pink", "new")
        store.profile("blue", "new")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "123456789abcdef0")
        assertNull(store.profileFor(info))
        store.bind(pink, info)
        assertEquals(pink.dir.uri, store.profileFor(info)?.dir?.uri)
        assertNull(store.profileFor(info.copy(uid = "0123456789abcdef")))
        val r = store.create(pink, "set")
        val image = ByteArray(FlashLayout.SIZE)
        val save = store.save(r, image, info, "unknown firmware", "unknown firmware", "")
        assertEquals(r.id, store.recordListing(pink, null, platformSha256(image)).first)
        image[99] = 3
        assertNull(store.recordListing(pink, null, platformSha256(image)).first)
        File(save.file.uri.path!!).writeBytes(image)
        assertNull(store.recordListing(pink, null, save.info.getString("sha256")).first)
    }

    @Test
    fun identicalLatestBackupKeepsTheNewPairAndChangedBytesKeepHistory() {
        val store = library()
        val device = store.profile("pink", "new")
        val record = store.create(device, "set")
        val other = store.create(device, "other")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "123456789abcdef0")
        val image = ByteArray(FlashLayout.SIZE)
        fun capture() = store.save(record, image, info, "firmware", "FM-1_123", "")
        val first = capture()
        val independent = store.save(other, image, info, "firmware", "FM-1_123", "")
        Thread.sleep(15)
        val second = capture()
        assertTrue(second.time > first.time)
        assertNotEquals(first.file.name, second.file.name)
        assertFalse(first.file.exists())
        assertNull(record.dir.findFile(first.file.name!!.substringBeforeLast('.') + ".json"))
        assertEquals(second.time, store.history(record).single().time)
        assertArrayEquals(image, store.readSave(second))
        assertTrue(independent.file.exists())
        image[12345] = 1
        val changed = capture()
        assertEquals(2, store.history(record).size)
        image[12345] = 0
        val returned = capture()
        assertEquals(3, store.history(record).size)
        // A damaged previous BIN with a matching JSON digest must not qualify for deletion.
        File(returned.file.uri.path!!).writeBytes(byteArrayOf(0))
        capture()
        assertEquals(4, store.history(record).size)
        assertTrue(changed.file.exists())
        assertTrue(returned.file.exists())
    }

    @Test
    fun exactCatalogLabelIsAvailableOfflineAndManualRefreshDetectsAmbiguity() {
        val store = library()
        val offline = Catalog(store) { error("offline") }
        assertEquals("OFFWORLD 0.5.0", offline.titleForProduct("FM-1_575000500"))
        assertNull(offline.titleForProduct("FM-1_575"))
        val pink = store.profile("pink", "new")
        val record = store.create(pink, "original")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "123456789abcdef0")
        val fixtures = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeNotNull(fixtures)
        val image = ByteArray(FlashLayout.SIZE) { -1 }
        FirmwarePackage.inspect(File(fixtures, "stock.fwsc").readBytes()).flashImage.copyInto(image)
        val rawId = "FM-1_575000500"
        store.save(record, image, info, rawId, rawId, "")
        assertEquals("OFFWORLD 0.5.0", store.recordListing(pink, null).second.single().second!!.label)
        var number = 0
        val hub = Catalog(store) {
            number++
            val product = if (number == 1) "FM-1_123456789" else rawId
            """{"firmwares":[{"name":"Different firmware","version":"2","product":"$product","sha256":"${"a".repeat(64)}"}]}""".toByteArray()
        }
        hub.list("new")
        assertEquals("Different firmware 2", Catalog(store).titleForProduct("FM-1_123456789"))
        hub.list("new", refresh = true)
        assertEquals(2, number)
        assertNull(Catalog(store).titleForProduct(rawId))
        assertEquals(rawId, store.recordListing(pink, null).second.single().second!!.label)
    }

    @Test
    fun localPackageContentsIdentifyDifferentBackupsAndAmbiguousMatchesStayRaw() {
        val dir = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeNotNull(dir)
        val store = library()
        val pink = store.profile("pink", "new")
        val record = store.create(pink, "renamed original")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "123456789abcdef0")
        for (filename in listOf("stock.fwsc", "Felucca.fwsc")) {
            val raw = File(dir, filename).readBytes()
            val fw = FirmwarePackage.inspect(raw)
            val image = ByteArray(FlashLayout.SIZE) { -1 }
            fw.flashImage.copyInto(image)
            image[0xfd000] = 42
            val save = store.save(record, image, info, "FM-1_999", "FM-1_999", "")
            assertEquals("FM-1_999", store.PackageLabels().recognize(save).label)
            store.put(store.firmware, filename, raw)
            assertEquals(filename.dropLast(5), store.recordListing(pink, null).second.single().second!!.label)
            // A different container with the same application bytes must suppress an exact label.
            val different = raw.copyOf()
            different[47 + 5 * 48] = ('8'.code + 6).toByte()
            store.put(store.firmware, "other-$filename", different)
            assertEquals("FM-1_999", store.PackageLabels().recognize(save).label)
        }
    }

    @Test
    fun backupReaderUsesEditorInfoOnlyOnTheSupportedRoute() {
        val instrument = Instrument(RuntimeEnvironment.getApplication())
        val id = FirmwareIdentity("FM-1", "909")
        val sent = mutableListOf<List<Byte>>()
        val editor = com.workeffortwaste.protocol.FirmwareIdentity.editorRequest()
        val shrub = com.workeffortwaste.protocol.FirmwareIdentity.shrubRequest()
        var reply: ByteArray? = null
        val link = object : MidiConnection {
            override val endpoint = Endpoint(1, "fm1", 1)
            override fun send(bytes: ByteArray) {
                sent += bytes.toList()
                reply = if (bytes.contentEquals(editor)) editor.dropLast(1).toByteArray() +
                    "JIANT V10.8.74".encodeToByteArray() + byteArrayOf(0, 8, 0xf7.toByte()) else null
            }
            override fun receive(timeoutMs: Long) = reply.also { reply = null }
            override fun close() {}
        }
        assertEquals("JIANT V10.8.74", instrument.backupLabel(link, id, 0x1209, 1))
        assertEquals(listOf(shrub.toList(), editor.toList()), sent)
        sent.clear()
        assertNull(instrument.backupLabel(link, id, 0x1209, 2))
        assertEquals(listOf(shrub.toList()), sent)
    }

    @Test
    fun perfReportsFamilyThenVersionAndStockFallsBackToStandard() {
        val instrument = Instrument(RuntimeEnvironment.getApplication())
        fun probe(extended: String?): FirmwareIdentity {
            val queries = mutableListOf<ByteArray>()
            var response: ByteArray? = null
            val link = object : MidiConnection {
                override val endpoint = Endpoint(1, "fm1", 1)
                override fun send(bytes: ByteArray) {
                    queries += bytes
                    val text = if (bytes.contentEquals(Protocol.identityQuery)) "FM-1_760" else extended
                    response = text?.let { Protocol.frame(0x11, it.encodeToByteArray().copyOf(27)) }
                }
                override fun receive(timeoutMs: Long) = response.also { response = null }
                override fun close() {}
            }
            val identity = instrument.identify(link)
            assertEquals(2, queries.size)
            assertArrayEquals(byteArrayOf(1), Protocol.payload(queries.last(), 0x11))
            return identity
        }
        assertTrue(probe("FM-1_76010100").matchesProduct("FM-1_76010100"))
        assertFalse(probe("FM-1_76010101").matchesProduct("FM-1_76010100"))
        assertEquals("FM-1_760", probe(null).toString())
        assertEquals("FM-1_760", probe("FM-1_99910100").toString())
    }

    @Test
    fun usageOrderAndVerifiedBadgeSurviveReopenAndProfileRename() {
        val store = library()
        val pink = store.profile("pink", "new")
        val blue = store.profile("blue", "old")
        store.selectProfile(blue)
        store.selectProfile(pink)
        val renamed = store.editProfile(pink, "rose", "new")
        val reopened = Shelf(store.ctx, store.root)
        assertEquals(listOf("rose","blue"), reopened.profiles().map { it.dir.name })
        val uid = "123456789abcdef0"
        reopened.bind(renamed, DeviceDiagnostics(0xB36014,0x980F,FlashLayout.SIZE,uid))
        val active = reopened.create(renamed,"third")
        val recent = reopened.create(renamed,"second")
        val oldest = reopened.create(renamed,"first")
        val sessions = store.ctx.getSharedPreferences("sessions",0)
        sessions.edit().putString("$uid.active", active.id).putString("$uid.product", "FM-1_76010100")
            .putLong("$uid.used.${recent.id}", 2).putLong("$uid.used.${oldest.id}", 1).commit()
        val runtime = FirmwareIdentity("FM-1","76010100")
        val (badge, rows) = reopened.recordListing(renamed, runtime)
        assertEquals(active.id, badge)
        assertEquals(listOf(active,recent,oldest).map { it.id },rows.map { it.first.id })
        assertNull(reopened.recordListing(renamed, FirmwareIdentity("FM-1","76010101")).first)
        sessions.edit().putString("$uid.pending", recent.id).commit()
        assertNull(reopened.recordListing(renamed, runtime).first)
    }

    @Test
    fun editKeepsRecordsAndBindingThenDeleteRemovesOnlySelectedProfile() {
        val store = library()
        val p = store.profile("pink","new")
        val blue = store.profile("blue","old")
        val uid = "123456789abcdef0"
        store.bind(p,DeviceDiagnostics(0xB36014,0x980F,FlashLayout.SIZE,uid))
        val record = store.create(p,"Live set")
        store.put(record.dir,"capture.bin",byteArrayOf(1,2,3))
        store.put(store.firmware,"shared.fwsc",byteArrayOf(4))
        assertThrows(IllegalArgumentException::class.java) { store.editProfile(p,"blue","old") }
        val changed = store.editProfile(p,"rose","old")
        assertNull(store.devices.findFile("pink"))
        assertEquals("old",store.profiles().single { it.dir.name=="rose" }.chip)
        assertEquals(uid,store.json(changed.dir.findFile("unit.json")!!).getString("unit id"))
        val recovered = store.records(changed).single()
        assertEquals(record.id,recovered.id)
        assertArrayEquals(byteArrayOf(1,2,3),store.bytes(recovered.dir.findFile("capture.bin")!!))
        store.deleteProfile(changed)
        assertEquals(listOf(blue.dir.name),store.profiles().map { it.dir.name })
        assertArrayEquals(byteArrayOf(4),store.bytes(store.firmware.findFile("shared.fwsc")!!))
    }

    @Test
    fun refreshRescansFolderWithFreshHubAndFetchesWhenDue() {
        val fixtures = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeNotNull(fixtures)
        val store = library()
        var calls = 0
        fun scan() = Catalog(store) {
            calls++
            """{"firmwares":[{"name":"Hub $calls","product":"FM-1_100","sha256":"${"c".repeat(64)}","chip":"new"}]}""".toByteArray()
        }.list("new")
        assertEquals(1, scan().size)
        val pkg = File(fixtures, "stock.fwsc").readBytes()
        store.put(store.firmware, "manual.fwsc", pkg)
        assertTrue(scan().any { it.local != null })
        assertEquals(1, calls)
        store.ctx.getSharedPreferences("catalog",0).edit().putLong("success",1L).commit()
        assertTrue(scan().any { it.name == "Hub 2" })
        assertEquals(2, calls)
    }

    @Test
    fun offlineFirstLaunchRetriesAfterReopenEvenWithLegacyAttempt() {
        val store = library()
        val prefs = store.ctx.getSharedPreferences("catalog",0)
        prefs.edit().putLong("attempt",System.currentTimeMillis()).commit()
        val offline = Catalog(store) { throw java.io.IOException("offline") }
        assertTrue(offline.list("new").isEmpty())
        assertTrue(offline.needsRetry)
        val catalog = """{"firmwares":[{"name":"Test firmware","version":"1","sha256":"${"c".repeat(64)}","product":"FM-1_100","chip":"new"}]}"""
        val reopened = Catalog(store) { catalog.toByteArray() }
        assertEquals("Test firmware",reopened.list("new").single().name)
        assertFalse(reopened.needsRetry)
        assertFalse(prefs.contains("attempt"))
        assertEquals(1,Catalog(store) { throw AssertionError("fresh cache must be reused") }.list("new").size)
    }

    @Test
    fun folderReindexRenameAndRestoreVerification() {
        val store = library()
        val profile = store.profile("Pink", "new")
        val record = store.create(profile, "Live set")
        val info = DeviceDiagnostics(0xB36014, 0x980F, FlashLayout.SIZE, "0011223344556677")
        store.bind(profile, info)
        assertThrows(IllegalStateException::class.java) {
            store.bind(profile, info.copy(uid = "0123456789abcdef"))
        }
        val image = ByteArray(FlashLayout.SIZE)
        store.save(record, image, info, "SLOOP 2.5", "FM-1_935", "SLOOP")
        image[42] = 1
        store.save(record, image, info, "SLOOP 2.5", "FM-1_935", "SLOOP")
        assertTrue(record.dir.renameTo("Evening"))
        val moved = store.records(profile).single()
        assertEquals(record.id, moved.id)
        val history = store.history(moved)
        assertEquals(2, history.size)
        assertEquals(1, store.readSave(history[0])[42].toInt())
        assertEquals(0, store.readSave(history[1])[42].toInt())
        File(history[0].file.uri.path!!).writeBytes(image.copyOf(8))
        assertThrows(IllegalArgumentException::class.java) { store.readSave(history[0]) }
    }

    @Test
    fun duplicateProfilesAndFolderEscapesAreRejected() {
        val store = library()
        store.profile("Pink", "old")
        assertThrows(IllegalArgumentException::class.java) { store.profile("Pink", "new") }
        assertThrows(IllegalArgumentException::class.java) { store.profile("../escape", "old") }
    }

    @Test
    fun newRecordSwitchAndRewindPreserveIndependentSaves() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixture != null)
        val store = library()
        val pink = store.profile("Pink", "new")
        val stock = FirmwarePackage.inspect(File(fixture, "stock.fwsc").readBytes())
        val custom = File(fixture, "Felucca.fwsc").readBytes()
        val packageInfo = FirmwarePackage.inspect(custom)
        val initial =
            ByteArray(FlashLayout.SIZE) { -1 }
                .also {
                    stock.flashImage.copyInto(it)
                    it[0xea000] = 72
                }
        val memory = initial.copyOf()
        var reads = 0
        var changeSecondRead = true
        var beforeErase: () -> Unit = {}
        val flash =
            object : RecordFlash {
                override val chipKey = 0x980F
                override val flashId = 0xB36014L
                override val diagnostics =
                    DeviceDiagnostics(flashId, chipKey, FlashLayout.SIZE, "0011223344556677")

                override fun read(address: Int, length: Int) =
                    memory.copyOfRange(address, address + length).also {
                        if (++reads == 257 && changeSecondRead) it[0] = it[0].inc()
                    }

                override fun eraseSector(address: Int) {
                    beforeErase()
                    memory.fill(-1, address, address + 4096)
                }

                override fun programSector(address: Int, data: ByteArray) {
                    data.copyInto(memory, address)
                }

                override fun authorize(plan: FlashWritePlan) {}

                override fun restart() {}
            }
        val release =
            Release("Felucca", "1.8.4", packageInfo.sha256, packageInfo.identity.toString(), "new")
        val create = Target(release = release, newName = "Live set")
        val milestones = mutableListOf<TransferMilestone>()
        assertThrows(IllegalStateException::class.java) {
            switchConnected(store, pink, stock.identity, create, custom, flash, milestone = milestones::add) {}
        }
        assertTrue(milestones.isEmpty())
        assertArrayEquals(initial, memory)
        changeSecondRead = false
        beforeErase = {
            val original = store.records(pink).single { it.dir.name == "Original setup" }
            assertArrayEquals(initial, store.readSave(store.history(original).single()))
            assertEquals(
                TransferMilestone.BackupVerified(OutgoingBackup("0011223344556677", platformSha256(initial))),
                milestones.single(),
            )
            beforeErase = {}
        }
        switchConnected(
            store, pink, stock.identity, create, custom, flash, "Editor label 1.0",
            milestone = milestones::add,
        ) {}
        assertEquals(TransferMilestone.FlashVerified(packageInfo.identity.toString()), milestones.last())
        val records = store.records(pink)
        val original = records.single { it.dir.name == "Original setup" }
        val live = records.single { it.dir.name == "Live set" }
        val earliest = store.history(live).single()
        val fromFactory = store.history(original).single()
        assertEquals("Editor label 1.0", fromFactory.label)
        assertEquals("Editor label 1.0", fromFactory.info.getString("editorFirmwareLabel"))
        assertEquals(stock.identity.toString(), fromFactory.info.getString("product"))
        assertTrue(fromFactory.file.name!!.startsWith("Editor label 1.0_"))
        memory[0xfd000] = 42
        switchConnected(
            store,
            pink,
            null,
            Target(original, fromFactory),
            store.readSave(fromFactory),
            flash,
        ) {}
        assertArrayEquals(initial, memory)
        val history = store.history(live)
        assertEquals(2, history.size)
        assertEquals(42, store.readSave(history.first())[0xfd000].toInt())
        // A pre-upgrade restore kept just the raw product. Resolve it again on the outgoing backup.
        store.ctx.getSharedPreferences("sessions", 0).edit()
            .putString("0011223344556677.title", stock.identity.toString()).commit()
        store.put(store.firmware, "external setup.fwsc", File(fixture, "stock.fwsc").readBytes())
        switchConnected(
            store,
            pink,
            stock.identity,
            Target(live, earliest),
            store.readSave(earliest),
            flash,
        ) {}
        assertArrayEquals(store.readSave(earliest), memory)
        assertEquals("external setup", store.history(original).first().label)
        switchConnected(
            store,
            pink,
            packageInfo.identity,
            Target(live, release = release, update = true),
            custom,
            flash,
        ) {}
        assertArrayEquals(store.readSave(earliest), memory)

        // A bare backup carries another unit's factory bytes and a different project.
        val donor = memory.copyOf()
        donor[FlashLayout.FACTORY + 12] = 111
        donor[0xfd000] = 99
        val protected = FlashLayout.appTable(memory, flash.chipKey)
            .filter { it.name in setOf("BTIF", "USRTRIM") && it.length > 0 }
        for (area in protected) donor[area.address] = donor[area.address].inc()
        val old = memory.copyOf()
        val imported = ImportedImage.inspect(store, donor)
        val target = Target(newName = "Borrowed set", imported = imported)
        val other = store.profile("other", "new")
        store.bind(other, flash.diagnostics.copy(uid = "ffeeddccbbaa0099"))
        assertThrows(IllegalStateException::class.java) {
            switchConnected(store, other, null, target, donor, flash) {}
        }
        assertArrayEquals(old, memory)
        switchConnected(store, pink, null, target, donor, flash) {}
        assertEquals(99, memory[0xfd000].toInt())
        assertEquals(old[FlashLayout.FACTORY + 12], memory[FlashLayout.FACTORY + 12])
        for (area in protected) assertEquals(old[area.address], memory[area.address])
        val importedRecord = store.records(pink).single { it.dir.name == "Borrowed set" }
        val snapshot = store.history(importedRecord).single()
        assertEquals(flash.diagnostics.uid, snapshot.info.getString("unit id"))
        assertArrayEquals(memory, store.readSave(snapshot))
    }

    @Test
    fun productOffersTwoActionsAndPreviousVersionsReturnToTheSameFirmware() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val latest = Release("After Images", "3.10", "current", "FM-1_123", "new")
        val old = latest.copy(version = "3.9", hash = "older")
        Jukebox::class.java.getDeclaredMethod("versions", String::class.java, List::class.java, Record::class.java)
            .apply { isAccessible = true }.invoke(activity, latest.name, listOf(latest, old), null)
        fun buttons(view: android.view.View): List<android.widget.Button> = when (view) {
            is android.widget.Button -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun actions() = buttons(activity.window.decorView).filter { it.text !in listOf("back", "settings") }
        assertEquals(listOf("create record", "previous versions"), actions().map { it.text.toString() })
        actions().last().performClick()
        assertEquals(listOf("3.9  ·  online"), actions().map { it.text.toString() })
        activity.onBackPressed()
        assertEquals(listOf("create record", "previous versions"), actions().map { it.text.toString() })
        controller.pause().stop().destroy()
    }

    @Test
    fun newRecordFileActionOpensAndroidDocumentPickerEvenWithAnEmptyCatalog() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val method = Jukebox::class.java.declaredMethods.single { it.name == "browse" }
        method.isAccessible = true
        method.invoke(activity, emptyList<Release>(), null, "", "", true)
        fun buttons(v: android.view.View): List<android.widget.Button> = when (v) {
            is android.widget.Button -> listOf(v)
            is android.view.ViewGroup -> (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) }
            else -> emptyList()
        }
        buttons(activity.window.decorView).single { it.text == "from file" }.performClick()
        val picker = org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT, picker.action)
        assertTrue(picker.hasCategory(android.content.Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", picker.type)
        controller.pause().stop().destroy()
    }

    @Test
    fun waitingScreenExposesSettingsWithoutAnInstrument() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val root = controller.get().window.decorView
        fun find(v: android.view.View, label: String): android.view.View? {
            if (v is android.widget.TextView && v.text.toString() == label) return v
            if (v is android.view.ViewGroup)
                for (i in 0 until v.childCount) find(v.getChildAt(i), label)?.let {
                    return it
                }
            return null
        }
        assertNotNull(find(root, "waiting for connection"))
        find(root, "settings")!!.performClick()
        assertNotNull(find(root, "choose folder"))
        controller.pause().stop().destroy()
    }
}
