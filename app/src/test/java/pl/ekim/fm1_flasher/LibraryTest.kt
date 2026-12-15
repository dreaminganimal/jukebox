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
    fun recordScreenShowsTheCachedRowsBeforeItCanReadTheLibrary() {
        val store = library()
        val profile = store.profile("white", "new")
        val record = store.create(profile, "Renamed record")
        val info = DeviceDiagnostics(0xB36014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        store.bind(profile, info)
        store.ctx.getSharedPreferences("sessions", 0).edit()
            .putString("${info.uid}.active", record.id).putString("${info.uid}.product", "FM-1_911")
            .commit()
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        fun field(name: String) = Jukebox::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("shelf").set(activity, store)
        field("profile").set(activity, profile)
        field("identity").set(activity, FirmwareIdentity("FM-1", "911"))
        val key = Jukebox::class.java.getDeclaredMethod("recordListKey", Shelf::class.java, Profile::class.java)
            .apply { isAccessible = true }.invoke(activity, store, profile) as String
        RecordListCache(activity).save(key, listOf(RecordListRow(record.id, "Cached record", "echo", onDevice = true)))
        val reader = field("reader").get(activity) as java.util.concurrent.ExecutorService
        val release = java.util.concurrent.CountDownLatch(1)
        reader.submit { release.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        fun visibleText(text: String): android.widget.TextView? {
            val views = arrayListOf<android.view.View>()
            activity.window.decorView.findViewsWithText(views, text, android.view.View.FIND_VIEWS_WITH_TEXT)
            return views.filterIsInstance<android.widget.TextView>().firstOrNull { it.text.toString() == text }
        }
        try {
            val records = Jukebox::class.java.getDeclaredMethod("records", String::class.java, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            records.invoke(activity, null, false)
            assertNotNull(visibleText("Cached record"))
            assertEquals(android.view.View.VISIBLE, visibleText("refreshing…")?.visibility)
            val selection = field("recordSelectionReader").get(activity) as java.util.concurrent.ExecutorService
            selection.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNotNull(visibleText("Cached record  ·  on device"))
            assertNull(visibleText("Reading library…"))
            release.countDown()
            reader.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNotNull(visibleText("Renamed record  ·  on device"))
            assertFalse(visibleText("refreshing…")?.visibility == android.view.View.VISIBLE)
            assertNull(visibleText("Cached record"))
            assertEquals("Renamed record", RecordListCache(activity).read(key)?.single()?.name)

            val refresh = java.util.concurrent.CountDownLatch(1)
            try {
                reader.submit { refresh.await(5, java.util.concurrent.TimeUnit.SECONDS) }
                field("refreshRecordSessionOnEntry").set(activity, true)
                records.invoke(activity, null, false)
                requireNotNull(visibleText("Renamed record  ·  on device")).performClick()
                val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                assertEquals("Backup Renamed record?", org.robolectric.Shadows.shadowOf(dialog).title)
                dialog.dismiss()

                field("recordSession").set(activity, null)
                records.invoke(activity, null, false)
                requireNotNull(visibleText("Renamed record")).performClick()
                val lookup = field("recordSelectionReader").get(activity) as java.util.concurrent.ExecutorService
                lookup.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                val coldDialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                assertNotSame(dialog, coldDialog)
                assertEquals("Backup Renamed record?", org.robolectric.Shadows.shadowOf(coldDialog).title)
            } finally {
                refresh.countDown()
            }
        } finally {
            release.countDown()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun firmwareCatalogSnapshotKeepsFiltersAvailableWithoutRefreshingTheHub() {
        val store = library()
        val snapshot = CatalogSnapshot(store)
        assertNull(snapshot.read())
        val release = Release("VNL-1", "0.9.2", "example", "FM-1_22000902", "new",
            "pianomansam/fm1-vnl", categories = setOf("groove", "synth"), offlineReady = true)
        snapshot.save(listOf(release))
        assertEquals(listOf(release), CatalogSnapshot(store).read())
        assertNull(CatalogSnapshot(library()).read())
    }

    @Test
    fun hubTagsAcceptSingleAndMultipleCategoriesAndKeepThemWhenCached() {
        val store = library()
        val rows = org.json.JSONArray()
        fun firmware(name: String, hashDigit: String, kind: Any?, kinds: Any? = null) =
            org.json.JSONObject().put("name", name).put("version", "2.4")
                .put("sha256", hashDigit.repeat(64)).put("product", "FM-1_710020400")
                .put("kind", kind).put("kinds", kinds)
        val description = "A generative instrument with six assignable tracks."
        rows.put(firmware("Mutable Dreams", "0", org.json.JSONArray(listOf("groove", "synth")))
            .put("what", description).put("author", "Kid Bunka"))
        rows.put(firmware("Single category", "1", "synth"))
        rows.put(firmware("Alternate field", "2", "", org.json.JSONArray(listOf("groove", "drums"))))
        val catalog = Catalog(store) { org.json.JSONObject().put("firmwares", rows).toString().encodeToByteArray() }
        val fresh = catalog.list(null, refresh = true).associateBy { it.name }
        assertEquals(setOf("groove", "synth"), fresh.getValue("Mutable Dreams").categories)
        assertEquals(setOf("synth"), fresh.getValue("Single category").categories)
        assertEquals(setOf("groove", "drums"), fresh.getValue("Alternate field").categories)
        val cache = CatalogSnapshot(store)
        cache.save(fresh.values.toList())
        val offline = requireNotNull(cache.read()).single { it.name == "Mutable Dreams" }
        assertEquals(description, offline.description)
        assertEquals("Kid Bunka", offline.author)
        assertTrue(FirmwareFilters(category = "synth").accepts(listOf(offline), false))
        assertTrue(FirmwareFilters(category = "groove").accepts(listOf(offline), false))
        assertFalse(FirmwareFilters(category = "drums").accepts(listOf(offline), false))
        val oldCache = org.json.JSONObject().put("category", """["groove","synth"]""")
        assertEquals(offline.categories, readFirmwareTags(oldCache))
    }

    @Test
    fun shrubCatalogPinsTheOfficialDownloadAndGroupsOlderSavedCopies() {
        val dir = System.getenv("JUKEBOX_SHRUB_FIXTURES")
        org.junit.Assume.assumeNotNull(dir)
        val store = library()
        val raw = File(dir, "official.fwsc").readBytes()
        val build = File(dir, "build.json").readBytes()
        val catalog = Catalog(store)
        var packageRequests = 0
        val fetch: (String, Int, Boolean) -> ByteArray = { url, _, binary ->
            when (url) {
                "https://shrub.audio/editor/build.json" -> { assertFalse(binary); build }
                "https://shrub.audio/editor/firmware/SHRUB.fwsc" -> { assertTrue(binary); packageRequests++; raw }
                else -> error("Unexpected URL $url")
            }
        }
        val official = catalog.refreshShrub(false, fetch)
        assertEquals("SHRUB 2.07", official.title)
        assertEquals(setOf("synth", "groove"), official.categories)
        assertEquals(FirmwarePackage.sha256(raw), official.hash)
        assertEquals(official, Catalog(store).refreshShrub(false, fetch))
        assertEquals(1, packageRequests)
        val former = official.copy(version = "2.06", url = "")
        store.put(store.firmware, "SHRUB-V2.06.fwsc", raw)
        val versions = catalog.withLocalInstallers(listOf(official.copy(hash = "different-current-build")))
            .filter { it.groupKey == official.groupKey }.displayVersions()
        assertEquals(listOf("2.07", "V2.06"), versions.map(Release::offlineVersionLabel))
        assertTrue(former.isEarlierThan(official.copy(hash = "different-current-build")))
        assertThrows(IllegalStateException::class.java) { catalog.prepare(official) { raw.copyOf(raw.size - 1) } }
        assertArrayEquals(raw, catalog.prepare(official) { raw })
        val archive = requireNotNull(store.firmware.findFile("SHRUB-2.07"))
        assertNotNull(archive.findFile("SHRUB 2.07.fwsc"))
        val bank = System.getenv("JUKEBOX_SHRUB_BANK_FIXTURE")?.let { File(it).readBytes() } ?: return
        catalog.prepareShrubBank(official) { url ->
            assertEquals("https://shrub.audio/editor/banks/fjordlead-1.shrubbank", url)
            bank
        }
        assertArrayEquals(bank, store.bytes(requireNotNull(archive.findFile(ShrubPresetBank.FILE))))
        catalog.prepareShrubBank(official) { error("The cached bank should be reused") }
        val local = requireNotNull(archive.findFile("SHRUB 2.07.fwsc"))
        assertTrue(catalog.saveOffline(official.copy(local = local)).any { it.hash == official.hash && it.offlineReady })
    }

    @Test
    fun libraryJoinsOlderOfflinePackagesByFilenameAndRemembersExactHistoricalLabels() {
        val fixtures = System.getenv("JUKEBOX_LIBRARY_FIXTURES")
        org.junit.Assume.assumeNotNull(fixtures)
        val store = library()
        val abyss = File(fixtures, "ABYSS 1.2.fwsc").readBytes()
        val older = File(fixtures, "ABYSS 1.1.1.fwsc").readBytes()
        val jiant = File(fixtures, "JIANT FM V10.8.79.fwsc").readBytes()
        val current = listOf(
            Release("ABYSS", "1.2", FirmwarePackage.sha256(abyss), "FM-1_1300", "any", "audio/abyss",
                url = "https://api.github.com/repos/audio/abyss/releases/assets/4"),
            Release("JIANT FM", "V10.8.82", "new-jiant", "FM-1_909", "any", "juanjiant-bit/JIANT"),
        )
        store.put(store.firmware, "ABYSS 1.1.1.fwsc", older)
        val loose = store.put(store.firmware, "abyss-duplicate 1.1.1.fwsc", older)
        store.put(store.firmware, "JIANT FM V10.8.79.fwsc", jiant)
        val cat = Catalog(store)
        val list = cat.withLocalInstallers(current)
        val abyssVersions = list.filter { it.groupKey == current[0].groupKey }.displayVersions()
        assertEquals(listOf("1.2", "1.1.1 · offline"), abyssVersions.map(Release::offlineVersionLabel))
        assertEquals(listOf("V10.8.82", "V10.8.79 · offline"), list.filter {
            it.groupKey == current[1].groupKey
        }.displayVersions().map(Release::offlineVersionLabel))
        assertEquals(4, list.size)
        val previous = abyssVersions.last().copy(version = "v1.1.1", local = null, offlineReady = false)
        val associated = cat.associateHistorical(listOf(previous), list).single()
        assertTrue(associated.offlineReady)
        assertEquals("v1.1.1", Catalog(store).withLocalInstallers(current).single { it.hash == previous.hash }.version)
        cat.deleteOffline(listOf(associated))
        assertFalse(loose.exists())
        assertEquals(listOf("1.2"), cat.withLocalInstallers(current).filter {
            it.groupKey == current[0].groupKey
        }.map { it.version })
    }

    @Test
    fun vnlReleaseDownloadsMatchingBankOnceAndArchivesItBesideTheFirmware() {
        val dir = System.getenv("JUKEBOX_VNL_FIXTURES")
        org.junit.Assume.assumeNotNull(dir)
        val bytes = File(dir, "vnl-1-0.9.2.fwsc").readBytes()
        val bank = File(dir, "vnl-1-0.9.2-bank.bin").readBytes()
        val pkg = FirmwarePackage.inspect(bytes)
        val store = library()
        val catalog = Catalog(store)
        val source = "https://example.test/vnl-1-0.9.2.fwsc"
        val release = Release("VNL-1", "0.9.2", pkg.sha256, pkg.identity.toString(), "new",
            repo = VnlReleases.REPO, url = source)
        catalog.prepare(release) { assertEquals(source, it); bytes }
        var fetches = 0
        repeat(2) {
            assertNotNull(catalog.prepareVnlBank(pkg, "") { url, limit, binary ->
                assertEquals("https://github.com/pianomansam/fm1-vnl/releases/download/v0.9.2/vnl-1-0.9.2-bank.bin", url)
                assertEquals(bank.size, limit)
                assertTrue(binary)
                fetches++
                bank
            })
        }
        assertEquals(1, fetches)
        val folder = requireNotNull(store.firmware.findFile("VNL-1-0.9.2"))
        assertNotNull(folder.findFile("VNL-1 0.9.2.fwsc"))
        val savedBank = requireNotNull(folder.findFile("vnl-1-0.9.2-bank.bin"))
        assertArrayEquals(bank, store.bytes(savedBank))
        val offlineCatalog = Catalog(store) { error("No internet") }
        assertTrue(offlineCatalog.list(null).single().offlineReady)
        val loose = store.put(store.firmware, "VNL-1 0.9.2.fwsc", bytes)
        val differentVersion = store.put(store.firmware, "Stock test.fwsc",
            File(requireNotNull(System.getenv("JUKEBOX_FIXTURES")), "stock.fwsc").readBytes())
        val profile = store.profile("pink", "new")
        val record = store.create(profile, "Live")
        val save = store.save(record, ByteArray(FlashLayout.SIZE),
            DeviceDiagnostics(0xB36014L, 0x980f, FlashLayout.SIZE, "0011223344556677"),
            "VNL-1 0.9.2", release.product, "VNL-1")
        assertTrue(savedBank.delete())
        assertFalse(offlineCatalog.list(null).single { it.hash == pkg.sha256 }.offlineReady)
        store.put(folder, "vnl-1-0.9.2-bank.bin", bank)
        offlineCatalog.deleteOffline(offlineCatalog.list(null).filter { it.hash == pkg.sha256 })
        assertFalse(loose.exists())
        assertFalse(folder.exists())
        assertTrue(differentVersion.exists())
        assertTrue(save.file.exists())
        PackageInstall(pkg)
    }

    @Test
    fun duplicateCopiesSavedHistoryAndArtworkWithoutChangingTheActiveRecord() {
        val shelf = library()
        val profile = shelf.profile("device", "old")
        val original = shelf.create(profile, "Live Beats")
        val info = DeviceDiagnostics(0x856014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        shelf.bind(profile, info)
        val first = ByteArray(FlashLayout.SIZE)
        val second = first.copyOf().also { it[0] = 1 }
        shelf.save(original, first, info, "Felucca v1.0", "FM-1_910", "Felucca")
        shelf.save(original, second, info, "Felucca v1.1", "FM-1_911", "Felucca")
        shelf.saveRecordArt(original, "saffron")
        shelf.ctx.getSharedPreferences("sessions", 0).edit()
            .putString("${info.uid}.active", original.id).putString("${info.uid}.product", "FM-1_911")
            .commit()

        assertEquals("Live Beats 2", shelf.duplicateName(profile, original))
        val copy = shelf.duplicate(profile, original, "Live Beats 2")
        assertEquals("Live Beats 3", shelf.duplicateName(profile, original))
        assertNotEquals(original.id, copy.id)
        assertEquals("saffron", shelf.recordArt(copy))
        val sourceSaves = shelf.history(original)
        val copySaves = shelf.history(copy)
        assertEquals(2, copySaves.size)
        for ((a, b) in sourceSaves.zip(copySaves)) {
            assertEquals(a.time, b.time)
            assertEquals(a.file.name, b.file.name)
            assertNotEquals(a.file.uri, b.file.uri)
            assertEquals(a.info.toString(), b.info.toString())
            assertArrayEquals(shelf.readSave(a), shelf.readSave(b))
        }
        assertEquals(original.id, shelf.recordListing(profile, FirmwareIdentity("FM-1", "911")).first)
        assertTrue(copy.dir.delete())
        assertEquals(2, shelf.history(original).size)
    }

    @Test
    fun duplicateDialogReturnsToOptionsOnCancelAndRecordsOnSuccess() {
        val store = library()
        val profile = store.profile("white", "new")
        val original = store.create(profile, "Live Beats")
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        fun field(name: String) = Jukebox::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("shelf").set(activity, store)
        field("profile").set(activity, profile)
        val reader = field("reader").get(activity) as java.util.concurrent.ExecutorService
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun drainLibraryRead() {
            reader.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            main.idle()
        }
        fun latestDialog() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        fun chooseDuplicate() {
            val options = latestDialog()
            val list = options.listView
            assertEquals("duplicate", list.adapter.getItem(1))
            list.performItemClick(list.getChildAt(1), 1, list.adapter.getItemId(1))
            main.idle()
            assertFalse(options.isShowing)
            assertEquals("duplicate record", org.robolectric.Shadows.shadowOf(latestDialog()).title)
        }
        try {
            Jukebox::class.java.getDeclaredMethod("records", String::class.java, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, null, false)
            drainLibraryRead()
            Jukebox::class.java.getDeclaredMethod("menu", Record::class.java, Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, original, false)
            chooseDuplicate()
            latestDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            main.idle()
            assertEquals("Live Beats", org.robolectric.Shadows.shadowOf(latestDialog()).title)
            assertEquals(listOf("Live Beats"), store.records(profile).map { it.dir.name })

            chooseDuplicate()
            latestDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            main.idle()
            drainLibraryRead()
            drainLibraryRead()
            assertFalse(latestDialog().isShowing)
            assertEquals("records", field("page").get(activity))
            val visible = arrayListOf<android.view.View>()
            activity.window.decorView.findViewsWithText(visible, "Live Beats 2", android.view.View.FIND_VIEWS_WITH_TEXT)
            assertTrue(visible.any { (it as? android.widget.Button)?.text == "Live Beats 2" })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun duplicateDeviceCopiesIndependentPortableRecordsAndUsesTheEditedSettings() {
        val store = library()
        val source = store.profile("Pink", "old", "purple")
        store.profile("pink 2", "old")
        val info = DeviceDiagnostics(0x856014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        store.bind(source, info)
        val record = store.create(source, "Live Beats")
        store.create(source, "Empty")
        store.saveRecordArt(record, "stairway")
        store.setActiveLink(source, org.json.JSONObject().put("unit id", info.uid).put("id", record.id))
        for (version in 1..2) {
            val image = ByteArray(FlashLayout.SIZE).also { it[0] = version.toByte() }
            store.save(record, image, info, "Felucca v$version", "FM-1_91$version", "Felucca")
        }

        val copy = store.duplicateProfile(source, "Pink", "new", "supercolor")
        assertEquals("Pink 3", copy.dir.name)
        assertEquals("new", copy.chip)
        assertEquals("supercolor", store.deviceArt(copy))
        assertNull(store.boundUid(copy))
        assertNull(store.activeLink(copy))
        assertEquals(info.uid, store.boundUid(source))
        assertEquals(record.id, store.activeLink(source)?.optString("id"))
        assertEquals("purple", store.deviceArt(source))
        assertEquals(listOf("Empty", "Live Beats"), store.records(copy).map { it.dir.name })
        val copiedRecord = store.records(copy).last()
        assertNotEquals(record.id, copiedRecord.id)
        assertEquals("stairway", store.recordArt(copiedRecord))
        assertTrue(store.allowsCrossDeviceLoad(copiedRecord))
        assertEquals(2, store.history(copiedRecord).size)
        for ((original, copied) in store.history(record).zip(store.history(copiedRecord))) {
            assertEquals(original.time, copied.time)
            assertEquals(original.info.toString(), copied.info.toString())
            assertArrayEquals(store.readSave(original), store.readSave(copied))
        }
        store.deleteProfile(copy)
        assertEquals(2, store.history(record).size)
    }

    @Test
    fun duplicateDeviceCopiesABackupAsIsAndRestoreStillVerifiesIt() {
        val store = library()
        val source = store.profile("Pink", "old")
        store.create(source, "Empty")
        val record = store.create(source, "Zebra")
        val info = DeviceDiagnostics(0x856014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        val save = store.save(record, ByteArray(FlashLayout.SIZE), info, "Firmware", "FM-1_015", "Stock")
        File(requireNotNull(save.file.uri.path)).writeBytes(byteArrayOf(0))

        val copied = store.duplicateProfile(source, "Pink", "old", "purple")
        val copiedBackup = store.history(store.records(copied).last()).single()
        assertArrayEquals(byteArrayOf(0), store.bytes(copiedBackup.file))
        assertThrows(IllegalArgumentException::class.java) { store.readSave(copiedBackup) }
        assertTrue(save.file.exists())
    }

    @Test
    fun recordScanRereadsChangedBackupMetadataAndKeepsItsDisplayOrdering() {
        val store = library()
        val profile = store.profile("Pink", "old")
        val record = store.create(profile, "Live Beats")
        val info = DeviceDiagnostics(0x856014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        val old = store.save(record, ByteArray(FlashLayout.SIZE), info, "First", "FM-1_015", "Stock")
        store.save(record, ByteArray(FlashLayout.SIZE).also { it[0] = 1 }, info, "Second", "FM-1_015", "Stock")
        val cache = RecordMetadataCache()
        fun newest() = store.recordListing(profile, null, scan = RecordLibraryScan(store, cache)).second.single().second
        assertEquals("Second", newest()?.label)
        val basename = requireNotNull(old.file.name).substringBeforeLast('.')
        val sidecar = File(requireNotNull(record.dir.uri.path), "$basename.json")
        sidecar.writeText(old.info.put("captured", old.time + 10000).put("firmware name", "Retitled").toString())
        assertEquals("Retitled", newest()?.label)
    }

    @Test
    fun duplicateOfADamagedBackupNeverExposesAnIncompleteRecord() {
        val shelf = library()
        val profile = shelf.profile("device", "new")
        val original = shelf.create(profile, "Live Beats")
        val info = DeviceDiagnostics(0xB36014L, 0x980f, FlashLayout.SIZE, "0011223344556677")
        val save = shelf.save(original, ByteArray(FlashLayout.SIZE), info, "Firmware", "FM-1_015", "Stock")
        File(requireNotNull(save.file.uri.path)).writeBytes(byteArrayOf(0))
        assertThrows(IllegalArgumentException::class.java) { shelf.duplicate(profile, original, "Live Beats 2") }
        assertEquals(listOf(original.id), shelf.records(profile).map { it.id })
        assertNull(profile.dir.findFile("Live Beats 2"))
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
    fun recoveryWaitIsQuietForFiveSecondsAndThenRequiresProceed() {
        val wait = RecoveryWait()
        var now = 0L
        assertNull(wait.awaitAutomatic<String>({ null }, { now }, {
            assertEquals(RecoveryPhase.AUTOMATIC, wait.phase)
            now += it
        }))
        assertEquals(5000L, now)
        assertFalse(wait.usedManual)
        var attempts = 0
        var pauses = 0
        val prompts = mutableListOf<Boolean>()
        val device = wait.awaitManual({
            (++attempts).takeIf { it == 2 }?.let { "FM-1" }
        }, pause = {
            if (++pauses == 200 || pauses == 201) wait.proceed()
            if (pauses < 200) assertEquals(0, attempts)
        }, prompt = { missing ->
            prompts.add(missing)
            if (missing) "Still waiting." else "Enter download mode."
        })
        assertEquals("FM-1", device)
        assertEquals(listOf(false, true), prompts)
        assertEquals("Still waiting.", wait.manualMessage)
        assertTrue(wait.usedManual)
        wait.cancel()
        assertThrows(java.util.concurrent.CancellationException::class.java) { wait.finishWait() }
        val automatic = RecoveryWait()
        assertEquals("attached", automatic.awaitAutomatic({ "attached" }, { 0L }, {}))
        automatic.finishWait()
        automatic.cancel()
        automatic.checkCancelled()
        assertFalse(automatic.usedManual)
    }

    @Test
    fun installerPopupsKeepManualRetryOpenAndOfferAllBootloaderChoices() {
        val running = Transfer::class.java.getDeclaredField("running").apply { isAccessible = true }
        val recovery = Transfer::class.java.getDeclaredField("recovery").apply { isAccessible = true }
        val originalWait = Transfer.recovery
        val wait = RecoveryWait()
        val message = RecoveryWait::class.java.getDeclaredField("manualMessage").apply { isAccessible = true }
        val proceed = RecoveryWait::class.java.getDeclaredField("proceedRequested").apply { isAccessible = true }
        running.setBoolean(Transfer, true)
        recovery.set(Transfer, wait)
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val poll = Jukebox::class.java.getDeclaredMethod("poll").apply { isAccessible = true }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            wait.phase = RecoveryPhase.MANUAL
            message.set(wait, "Turn the FM-1 on while holding REC.")
            poll.invoke(activity)
            val manual = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Enter download mode", org.robolectric.Shadows.shadowOf(manual).title)
            val manualProceed = manual.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            assertEquals("proceed", manualProceed.text)
            manualProceed.performClick()
            main.idle()
            assertTrue(proceed.getBoolean(wait))
            message.set(wait, "Still waiting for the FM-1 in download mode.")
            poll.invoke(activity)
            assertSame(manual, org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(manual.isShowing)
            assertEquals(wait.manualMessage, manual.findViewById<android.widget.TextView>(android.R.id.message).text)

            wait.phase = RecoveryPhase.BOOTLOADER
            poll.invoke(activity)
            assertFalse(manual.isShowing)
            val boot = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("Install m-bootloader 2.4?", org.robolectric.Shadows.shadowOf(boot).title)
            val choices = boot.listView.adapter
            assertEquals(listOf("install", "ignore", "ignore always"), (0 until choices.count).map(choices::getItem))
            val cancel = boot.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
            assertEquals("cancel", cancel.text)
            cancel.performClick()
            main.idle()
            assertTrue(wait.cancelled)
            assertFalse(boot.isShowing)
        } finally {
            controller.pause().stop().destroy()
            recovery.set(Transfer, originalWait)
            running.setBoolean(Transfer, false)
        }
    }

    @Test
    fun backupDialogsPutLongFirmwareNamesInTheBodyAndKeepRecordChoices() {
        val store = library()
        val profile = store.profile("pink", "new")
        val first = store.create(profile, "First")
        val second = store.create(profile, "Second")
        val firmware = "Long Firmware Name for a Very Small Display 2026.12"
        val description = "Your FM-1 is running $firmware."
        val wait = RecoveryWait()
        wait.phase = RecoveryPhase.BACKUP_DESTINATION
        val prompt = BackupPrompt(firmware, listOf(first, second), firmware, "", emptyList())
        RecoveryWait::class.java.getDeclaredField("backupPrompt").apply { isAccessible = true }.set(wait, prompt)
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val showBackup = Jukebox::class.java.getDeclaredMethod("showBackupDestination", RecoveryWait::class.java)
            .apply { isAccessible = true }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun latest() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        fun picker() = latest().findViewById<android.widget.ListView>(android.R.id.list)
        try {
            showBackup.invoke(activity, wait)
            val initial = latest()
            assertEquals("Choose a record for this backup", org.robolectric.Shadows.shadowOf(initial).title)
            val list = picker()
            assertEquals(description, (list.adapter.getView(0, null, list) as android.widget.TextView).text)
            assertFalse(list.adapter.isEnabled(0))
            assertEquals("+ new record", list.adapter.getItem(1))
            list.performItemClick(list.getChildAt(1), 1, list.adapter.getItemId(1))

            val name = latest()
            assertFalse(initial.isShowing)
            assertEquals("Name a new record for this backup", org.robolectric.Shadows.shadowOf(name).title)
            assertEquals(description, name.findViewById<android.widget.TextView>(android.R.id.message).text)
            name.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            main.idle()
            assertFalse(wait.cancelled)
            val reopened = picker()
            reopened.performItemClick(reopened.getChildAt(3), 3, reopened.adapter.getItemId(3))
            val selected = RecoveryWait::class.java.getDeclaredField("backupDestination")
                .apply { isAccessible = true }.get(wait) as BackupDestination
            assertEquals(second.id, selected.record?.id)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun allCompletionScreensKeepTheirChecklistUntilReconnectTimesOut() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val milestone = Transfer::class.java.getDeclaredField("milestone").apply { isAccessible = true }
        val previous = Transfer.milestone
        val previousResult = Transfer.result
        val progress = Transfer::class.java.getDeclaredField("progress").apply { isAccessible = true }
        val action = Transfer::class.java.getDeclaredField("action").apply { isAccessible = true }
        val previousProgress = Transfer.progress
        val previousAction = Transfer.action
        val poll = Jukebox::class.java.getDeclaredMethod("poll").apply { isAccessible = true }
        val deadline = Jukebox::class.java.getDeclaredField("reconnectUntil").apply { isAccessible = true }
        val checklist = Jukebox::class.java.getDeclaredField("progressChecklist").apply { isAccessible = true }
        activity.getSharedPreferences("jukebox", 0).edit().putString("root", "content://example/jukebox").commit()
        try {
            val product = "FM-1_909"
            for ((kind, step) in listOf(
                TransferAction.SWITCH to TransferMilestone.FlashVerified(product),
                TransferAction.BACKUP to TransferMilestone.BackupOnlySaved(product),
                TransferAction.BOOTLOADER to TransferMilestone.BootloaderOnlyVerified(product),
            )) {
                val expected = TransferProgress.forAction(kind)
                action.set(Transfer, kind)
                progress.set(Transfer, expected.at(TransferStep.RECONNECT))
                milestone.set(Transfer, step)
                Transfer.result = kind.completion
                poll.invoke(activity)
                val panel = checklist.get(activity) as android.widget.LinearLayout
                assertEquals(expected.steps.size, panel.childCount)
                for ((index, row) in expected.steps.withIndex()) {
                    val entry = panel.getChildAt(index) as android.widget.LinearLayout
                    val marker = (entry.getChildAt(0) as android.widget.TextView).text
                    val label = entry.getChildAt(1) as android.widget.TextView
                    if (row == TransferStep.RECONNECT) {
                        assertEquals("→", marker)
                        assertEquals("waiting for the FM-1 to reconnect…", label.text)
                        assertEquals(0xffffefd1.toInt(), label.currentTextColor)
                    } else {
                        assertEquals("✓", marker)
                        assertEquals(row.complete, label.text)
                    }
                }
                poll.invoke(activity)
                assertSame(panel, checklist.get(activity))
                deadline.setLong(activity, -1)
                poll.invoke(activity)
                assertNull(checklist.get(activity))
            }
        } finally {
            controller.pause().stop().destroy()
            milestone.set(Transfer, previous)
            Transfer.result = previousResult
            progress.set(Transfer, previousProgress)
            action.set(Transfer, previousAction)
        }
    }

    @Test
    fun catalogUsesVerifiedHubPackageWhenGithubIsMissingOrUnavailable() {
        val fixtures = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeNotNull(fixtures)
        val data = File(fixtures, "Felucca.fwsc").readBytes()
        val pkg = FirmwarePackage.inspect(data)
        val store = library()
        val catalog = Catalog(store) {
            """{"firmwares":[{"name":"Felucca","version":"1.8.4","product":"${pkg.identity}","sha256":"${pkg.sha256}","repo":"hugelton/Felucca","pkg":"fw/felucca.fwsc","site":"https://example.com/felucca","chip":"new"}]}""".toByteArray()
        }
        val release = catalog.list("new").single()
        assertTrue(release.canInstall)
        assertEquals("https://example.com/felucca", release.website)
        assertEquals("https://thefirmwarehub.com/fw/felucca.fwsc", release.hubUrl)
        val github = "https://api.github.com/repos/hugelton/Felucca/releases/assets/42"
        val attempts = mutableListOf<String>()
        assertArrayEquals(data, catalog.prepare(release.copy(url = github)) {
            attempts += it
            if (it == github) throw java.io.IOException("Missing GitHub asset")
            data
        })
        assertEquals(listOf(github, release.hubUrl), attempts)
        assertThrows(IllegalArgumentException::class.java) {
            catalog.prepare(release) { data.copyOf().also { it[0] = it[0].inc() } }
        }
        assertArrayEquals(data, catalog.prepare(release) {
            assertEquals(release.hubUrl, it)
            data
        })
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
            val snapshot = Jukebox::class.java.getDeclaredMethod("readDeviceList", String::class.java, Shelf::class.java)
                .apply { isAccessible = true }.invoke(activity, store.root.uri.toString(), store)
            val profiles = snapshot.javaClass.getDeclaredMethod("getRows").apply { isAccessible = true }.invoke(snapshot)
            val body = Jukebox::class.java.getDeclaredField("body").apply { isAccessible = true }
                .get(activity) as android.widget.LinearLayout
            Jukebox::class.java.getDeclaredMethod("profileRows", Shelf::class.java, DeviceDiagnostics::class.java,
                List::class.java, android.widget.LinearLayout::class.java)
                .apply { isAccessible = true }.invoke(activity, store, connected, profiles, body)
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
        assertEquals("+ new profile" to false, paired.first())
        assertTrue("pink  ·  connected" to true in paired)
        assertTrue("blue" to false in paired)
        assertEquals(2, paired.count { it.first == "⋯" && it.second })
        val unpaired = rows(info.copy(uid = "fedcba9876543210", flashId = 0x856014))
        assertTrue("+ new profile" to true in unpaired)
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
        assertEquals("Niagara Drift", offline.nameForProduct("FM-1_8000301"))
        assertEquals("Firmware 1", titleWithoutVersion("Firmware 1 v2.0.1-beta"))
        assertEquals("Felucca 2", suggestRecordName("Felucca") { it == "Felucca" })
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
            val original = store.records(pink).single { it.dir.name == "Editor label" }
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
        val original = records.single { it.dir.name == "Editor label" }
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
        // Simulate a pre-upgrade library: only app-private metadata links the record.
        store.setActiveLink(pink, org.json.JSONObject())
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

        val sourceProfile = store.profile("donor", "old")
        val sourceInfo = flash.diagnostics.copy(flashId = 0x856014L, uid = "1234567890abcdef")
        store.bind(sourceProfile, sourceInfo)
        val sourceRecord = store.create(sourceProfile, "Live Beats")
        donor[0xfd000] = 56
        val sourceSave = store.save(sourceRecord, donor, sourceInfo, "Custom", packageInfo.identity.toString(), "Custom")
        store.saveRecordArt(sourceRecord, "ribbon")
        val copied = store.copyToDevice(pink, sourceRecord)
        assertEquals("Live Beats", copied.dir.name)
        assertEquals("ribbon", store.recordArt(copied))
        assertNotEquals(sourceRecord.id, copied.id)
        assertEquals("Live Beats 2", store.copyToDevice(pink, sourceRecord).dir.name)
        val copiedSave = store.history(copied).single()
        assertEquals(sourceSave.info.toString(), copiedSave.info.toString())
        assertArrayEquals(donor, store.readSave(copiedSave))
        assertArrayEquals(memory, store.readSave(snapshot))
        switchConnected(store, pink, null, Target(record = copied, save = copiedSave), donor, flash) {}
        assertEquals(56, memory[0xfd000].toInt())
        assertEquals(old[FlashLayout.FACTORY + 12], memory[FlashLayout.FACTORY + 12])
        assertEquals(setOf(flash.diagnostics.uid, sourceInfo.uid),
            store.history(copied).map { it.info.getString("unit id") }.toSet())
        assertEquals(sourceInfo.uid, store.history(sourceRecord).single().info.getString("unit id"))
    }

    @Test
    fun catalogBackRestoresTheSelectedRowAndItsOffsetEvenIfTheListChanges() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val store = library()
        fun field(name: String) = Jukebox::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("shelf").set(activity, store)
        field("catalogRoot").set(activity, store.root.uri)
        val releases = (0..49).map {
            Release("Firmware %02d".format(java.util.Locale.ROOT, it), "1.0", "release-$it",
                "FM-1_123", "any", hubUrl = "https://example.com/$it.fwsc")
        }
        field("catalogRows").set(activity, releases)
        val stateClass = Jukebox::class.java.declaredClasses.single { it.simpleName == "CatalogViewState" }
        val state = stateClass.getDeclaredConstructor(Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(true)
        val catalog = Jukebox::class.java.getDeclaredMethod("catalog", Record::class.java, stateClass)
            .apply { isAccessible = true }
        fun layout() {
            val view = activity.window.decorView
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 480, 800)
            view.viewTreeObserver.dispatchOnPreDraw()
        }
        fun body() = field("body").get(activity) as android.widget.LinearLayout
        fun rows() = body().getChildAt(body().childCount - 1) as android.widget.LinearLayout
        fun scroll() = body().parent as android.widget.ScrollView
        fun rowPosition(index: Int) = rows().top + rows().getChildAt(index).top
        try {
            catalog.invoke(activity, null, state)
            layout()
            scroll().scrollTo(0, rowPosition(24) - 30)
            assertTrue(scroll().scrollY > 0)
            val offset = rowPosition(24) - scroll().scrollY
            rows().getChildAt(24).performClick()
            assertEquals("versions", field("page").get(activity))

            // A refreshed list has dropped a row above the selected firmware.
            field("catalogRows").set(activity, releases.drop(1))
            activity.onBackPressed()
            layout()
            assertEquals("Firmware 24", rows().getChildAt(23).contentDescription)
            assertEquals(offset, rowPosition(23) - scroll().scrollY)

            // If deleting the last offline copy removes the group, its neighbor takes that spot.
            rows().getChildAt(23).performClick()
            field("catalogRows").set(activity, releases.drop(1).filterNot { it.name == "Firmware 24" })
            activity.onBackPressed()
            layout()
            assertEquals("Firmware 25", rows().getChildAt(23).contentDescription)
            assertEquals(offset, rowPosition(23) - scroll().scrollY)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun screenOnFlagAppliesOnlyDuringTheActiveTransfer() {
        val running = Transfer::class.java.getDeclaredField("running").apply { isAccessible = true }
        Robolectric.buildActivity(Jukebox::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.getSharedPreferences("jukebox", 0).edit().putString("root", library().root.uri.toString()).commit()
            val reconnectUntil = Jukebox::class.java.getDeclaredField("reconnectUntil").apply { isAccessible = true }
            val poll = Jukebox::class.java.getDeclaredMethod("poll").apply { isAccessible = true }
            val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            fun keepsScreenOn() = (activity.window.attributes.flags and flag) != 0
            try {
                poll.invoke(activity)
                assertFalse(keepsScreenOn())
                running.setBoolean(Transfer, true)
                poll.invoke(activity)
                assertTrue(keepsScreenOn())
                running.setBoolean(Transfer, false)
                reconnectUntil.setLong(activity, android.os.SystemClock.elapsedRealtime() + 5000)
                poll.invoke(activity)
                assertFalse(keepsScreenOn())
                assertTrue(reconnectUntil.getLong(activity) > 0)
            } finally {
                running.setBoolean(Transfer, false)
            }
        }
    }

    @Test
    fun reconnectWindowKeepsTickingWhenTheActivityIsPaused() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val reconnectUntil = Jukebox::class.java.getDeclaredField("reconnectUntil").apply { isAccessible = true }
        activity.getSharedPreferences("jukebox", 0).edit().putString("root", library().root.uri.toString()).commit()
        reconnectUntil.setLong(activity, android.os.SystemClock.elapsedRealtime() + 1200)
        try {
            controller.pause()
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofMillis(600))
            assertTrue(reconnectUntil.getLong(activity) > 0)
            main.idleFor(java.time.Duration.ofMillis(1000))
            assertEquals(0L, reconnectUntil.getLong(activity))
        } finally {
            controller.stop().destroy()
        }
    }

    @Test
    fun productOffersOneWebsiteBetweenCreateAndPreviousVersions() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val latest = Release("After Images", "3.10", "current", "FM-1_123", "new",
            repo = "example/after-images", author = "Example Maker", website = "https://example.com/after-images",
            hubUrl = "https://example.com/after-images.fwsc",
            categories = setOf("groove", "synth"), description = "A description from the saved catalog.")
        val old = latest.copy(version = "3.9", hash = "older")
        val state = Jukebox::class.java.declaredClasses.single { it.simpleName == "CatalogViewState" }
        val view = state.getDeclaredConstructor(Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val versions = Jukebox::class.java.getDeclaredMethod("versions", String::class.java,
            List::class.java, Record::class.java, state).apply { isAccessible = true }
        versions.invoke(activity, latest.name, listOf(latest, old), null, view.newInstance(false))
        fun buttons(view: android.view.View): List<android.widget.Button> = when (view) {
            is android.widget.Button -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun actions() = buttons(activity.window.decorView).filter { it.text !in listOf("back", "settings") }
        fun star(description: String): android.widget.ImageButton {
            val views = arrayListOf<android.view.View>()
            activity.window.decorView.findViewsWithText(views, description, android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            return views.filterIsInstance<android.widget.ImageButton>().single()
        }
        assertEquals(listOf("create record", "visit website", "previous versions"), actions().map { it.text.toString() })
        val body = Jukebox::class.java.getDeclaredField("body").apply { isAccessible = true }
            .get(activity) as android.widget.LinearLayout
        assertEquals(listOf("3.10", "grooveboxes · synths", latest.description, "by Example Maker", "create record"),
            (1..5).map { (body.getChildAt(it) as android.widget.TextView).text.toString() })
        body.getChildAt(4).performClick()
        assertEquals("https://github.com/example/after-images",
            org.robolectric.Shadows.shadowOf(activity).nextStartedActivity.data.toString())
        actions()[1].performClick()
        val website = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, website.action)
        assertEquals(latest.website, website.data.toString())
        actions().last().performClick()
        assertEquals(listOf("3.9"), actions().map { it.text.toString() })
        activity.onBackPressed()
        assertEquals(listOf("create record", "visit website", "previous versions"), actions().map { it.text.toString() })
        val star = star("Add After Images to favorites")
        star.performClick()
        assertEquals("Remove After Images from favorites", star.contentDescription)
        versions.invoke(activity, latest.name, listOf(latest, old), null, view.newInstance(true))
        assertEquals(listOf("download", "visit website", "previous versions"), actions().map { it.text.toString() })
        star("Remove After Images from favorites").performClick()
        assertNotNull(star("Add After Images to favorites"))
        actions().last().performClick()
        assertEquals(listOf("download 3.9"), actions().map { it.text.toString() })
        versions.invoke(activity, latest.name, listOf(latest), null, view.newInstance(true))
        assertTrue(actions().none { it.visibility == android.view.View.VISIBLE && it.text.toString().startsWith("previous versions") })
        controller.pause().stop().destroy()
    }

    @Test
    fun projectShowsOlderOfflineVersionsAndDeletingRequiresTwoChoices() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val store = library()
        val latest = Release("Abyss", "1.10", "latest", "FM-1_1300", "any", website = "https://example.com")
        val selected = latest.copy(version = "1.2", hash = "local-12",
            local = store.put(store.firmware, "Abyss 1.2.fwsc", byteArrayOf(1)), offlineReady = true)
        val older = selected.copy(version = "1.1.1", hash = "local-111")
        val state = Jukebox::class.java.declaredClasses.single { it.simpleName == "CatalogViewState" }
        val browse = state.getDeclaredConstructor(Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val versions = Jukebox::class.java.getDeclaredMethod("versions", String::class.java,
            List::class.java, Record::class.java, state).apply { isAccessible = true }
        fun descendants(view: android.view.View): Sequence<android.view.View> = sequence {
            yield(view)
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
            }
        }
        fun buttons() = descendants(activity.window.decorView).filterIsInstance<android.widget.Button>().toList()
        fun latestDialog() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        try {
            versions.invoke(activity, latest.name, listOf(older, latest, selected), null, browse.newInstance(false))
            assertTrue(descendants(activity.window.decorView).filterIsInstance<android.widget.TextView>()
                .any { it.text == "1.10" })
            assertEquals(listOf("create record", "visit website", "previous versions · offline", "delete offline"),
                buttons().map { it.text.toString() }.filterNot { it == "back" || it == "settings" })
            buttons().single { it.text == "delete offline" }.performClick()
            val picker = latestDialog()
            val list = picker.listView
            assertEquals(listOf("Abyss 1.2", "Abyss 1.1.1"), (0 until list.count).map { list.adapter.getItem(it) })
            list.performItemClick(list.getChildAt(0), 0, list.adapter.getItemId(0))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val confirmation = latestDialog()
            assertFalse(picker.isShowing)
            assertEquals("Delete the offline installer for Abyss 1.2?",
                org.robolectric.Shadows.shadowOf(confirmation).title)
            assertTrue(requireNotNull(selected.local).exists())
            confirmation.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(confirmation.isShowing)
            assertTrue(buttons().any { it.text == "delete offline" })
            assertTrue(selected.local.exists())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun newRecordFileActionOpensAndroidDocumentPickerEvenWithAnEmptyCatalog() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val method = Jukebox::class.java.declaredMethods.single { it.name == "browse" }
        method.isAccessible = true
        val state = Jukebox::class.java.declaredClasses.single { it.simpleName == "CatalogViewState" }
        val view = state.getDeclaredConstructor(Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(false)
        method.invoke(activity, null, view, library(), null)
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
    fun firstLaunchTargetsPreparedLibraryAndOffersNoSkip() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences("jukebox", 0).edit()
            .putString("libraryGuide", "content://media/external_primary/downloads/1").commit()
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertFalse(dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.isShown == true)
        val proceed = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        assertEquals("proceed", proceed.text.toString())
        proceed.performClick()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val request = org.robolectric.Shadows.shadowOf(activity).nextStartedActivityForResult
        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE, request.intent.action)
        assertEquals(libraryStartUri, request.intent.getParcelableExtra(
            android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.net.Uri::class.java
        ))
        assertEquals("primary:Download/jukebox", android.provider.DocumentsContract.getDocumentId(libraryStartUri))
        controller.pause().stop().destroy()
    }

    @Test
    fun waitingScreenExposesSettingsWithoutAnInstrument() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences("jukebox", 0).edit()
            .putString("root", android.provider.DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents", "primary:Download/jukebox"
            ).toString()).commit()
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

    @Test
    fun optionalBootloaderIsSavedAndVerifiedBeforeFirmwareWrite() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixture != null)
        val stock = FirmwarePackage.inspect(File(fixture, "stock.fwsc").readBytes())
        val custom = File(fixture, "Felucca.fwsc").readBytes()
        val pkg = FirmwarePackage.inspect(custom)
        val initial = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        assertTrue(BootloaderOffer.eligible(initial, 0x856014))
        assertTrue(BootloaderOffer.eligible(initial, 0xB36014))
        assertFalse(BootloaderOffer.eligible(initial, 0))
        assertFalse(BootloaderOffer.eligible(initial.copyOf().also { it[0xA0] = it[0xA0].inc() }, 0x856014))
        val release = Release("Felucca", "1.8.4", pkg.sha256, pkg.identity.toString(), "new")
        val choices = BootloaderChoice.entries + BootloaderChoice.INSTALL
        for ((index, choice) in choices.withIndex()) {
            val restartFails = index == choices.lastIndex
            val store = library()
            val profile = store.profile("white", "new")
            val uid = "001122334455667$index"
            val memory = initial.copyOf()
            var checkpoint = false
            var bootErases = 0
            var offered = 0
            val flash = object : RecordFlash {
                override val flashId = 0xB36014L
                override val chipKey = 0x980F
                override val diagnostics = DeviceDiagnostics(flashId, chipKey, FlashLayout.SIZE, uid)
                override fun read(address: Int, length: Int) = memory.copyOfRange(address, address + length)
                override fun eraseSector(address: Int) {
                    val outgoing = store.records(profile).single { it.dir.name == "M-VAVE stock" }
                    assertArrayEquals(initial, store.readSave(store.history(outgoing).last()))
                    if (address < FlashLayout.BOOT_END) {
                        assertEquals(BootloaderChoice.INSTALL, choice)
                        assertFalse(checkpoint)
                        bootErases++
                    } else if (choice == BootloaderChoice.INSTALL) assertTrue(checkpoint)
                    memory.fill(-1, address, address + FlashLayout.SECTOR)
                }
                override fun programSector(address: Int, data: ByteArray) { data.copyInto(memory, address) }
                override fun authorize(plan: FlashWritePlan) {}
                override fun restart() {}
            }
            fun perform(name: String) {
                switchConnected(
                    store, profile, stock.identity, Target(release = release, newName = name), custom, flash,
                    chooseBootloader = { offered++; choice },
                    restartAfterBootloader = {
                        assertTrue(bootErases > 0)
                        assertArrayEquals(initial.copyOfRange(FlashLayout.BOOT_END, initial.size),
                            memory.copyOfRange(FlashLayout.BOOT_END, memory.size))
                        assertTrue(FlashLayout.analyze(memory, flash.chipKey).bootloader!!.contains("2.4"))
                        check(!restartFails) { "Simulated startup timeout" }
                        checkpoint = true
                        flash
                    },
                ) {}
            }
            if (restartFails) {
                val failure = assertThrows(IllegalStateException::class.java) { perform("new record") }
                assertTrue(failure.message!!.contains("original full backup is saved"))
                assertEquals(listOf("M-VAVE stock"), store.records(profile).map { it.dir.name })
                assertArrayEquals(initial.copyOfRange(FlashLayout.BOOT_END, initial.size),
                    memory.copyOfRange(FlashLayout.BOOT_END, memory.size))
                continue
            }
            perform("new record")
            assertEquals(1, offered)
            assertEquals(choice == BootloaderChoice.INSTALL, checkpoint)
            assertEquals(choice != BootloaderChoice.INSTALL, BootloaderOffer.eligible(memory, flash.flashId))
            val neverAsk = store.ctx.getSharedPreferences("bootloader-offers", 0).getBoolean(uid, false)
            assertEquals(choice == BootloaderChoice.IGNORE_ALWAYS, neverAsk)
        }
    }


    @Test
    fun officialV16BootAreaAcceptsBundledBootloaderOnBothKnownChips() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixture != null)
        val file = File(fixture, "stock016.fwsc")
        org.junit.Assume.assumeTrue(file.isFile)
        val stock = FirmwarePackage.parse(
            file.readBytes(), "d017fb65e70aca97ee29d944470c3515a74581df5c0576bf70de917c7b2b61d5", "FM-1_016",
        )
        val before = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        val boot = library().ctx.assets.open(BootloaderOffer.ASSET).use { it.readBytes() }
        for (chip in listOf(0x856014L, 0xB36014L)) {
            assertTrue(BootloaderOffer.eligible(before, chip))
            val info = DeviceDiagnostics(chip, 0x980F, FlashLayout.SIZE, "0011223344556677")
            val target = FlashWritePlan.create(FlashOperation.MBOOT, before, info, boot, BootloaderOffer.HASH)
                .targetImage()
            assertFalse(BootloaderOffer.eligible(target, chip))
            assertArrayEquals(before.copyOfRange(FlashLayout.BOOT_END, before.size),
                target.copyOfRange(FlashLayout.BOOT_END, target.size))
        }
    }


    @Test
    fun backupOnlyVerifiesAndSavesChangesWithoutAuthorizingFlashWrites() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixture != null)
        val stock = FirmwarePackage.inspect(File(fixture, "stock.fwsc").readBytes())
        val initial = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        val store = library()
        val profile = store.profile("pink", "new")
        val record = store.create(profile, "M-VAVE stock")
        val info = DeviceDiagnostics(0xB36014L, 0x980F, FlashLayout.SIZE, "0011223344556677")
        val uid = requireNotNull(info.uid)
        store.bind(profile, info)
        store.save(record, initial, info, "M-VAVE stock 015", stock.identity.toString(), "M-VAVE stock")
        store.ctx.getSharedPreferences("sessions", 0).edit()
            .putString("$uid.active", record.id)
            .putString("$uid.product", stock.identity.toString())
            .putString("$uid.code", appFingerprint(initial, info.chipKey))
            .commit()

        val memory = initial.copyOf().also { it[0xea000] = 72 }
        var restarts = 0
        var reads = 0
        val flash = object : RecordFlash {
            override val flashId = info.flashId
            override val chipKey = info.chipKey
            override val diagnostics = info
            override fun read(address: Int, length: Int) =
                memory.copyOfRange(address, address + length).also { reads += length }
            override fun eraseSector(address: Int) = error("Backup must not erase flash")
            override fun programSector(address: Int, data: ByteArray) = error("Backup must not program flash")
            override fun authorize(plan: FlashWritePlan) = error("Backup must not authorize a write plan")
            override fun restart() { restarts++ }
        }
        val milestones = mutableListOf<TransferMilestone>()
        repeat(2) {
            backupConnected(store, profile, stock.identity, record, flash, milestone = milestones::add) {}
            assertEquals(2, store.history(record).size)
            assertArrayEquals(memory, store.readSave(store.history(record).first()))
        }
        assertEquals(2, restarts)
        assertEquals(4 * FlashLayout.SIZE, reads)
        assertEquals(List(2) { TransferMilestone.BackupOnlySaved(stock.identity.toString()) }, milestones)
    }

    @Test
    fun recordConfirmationsHavePlainNamesAndRequireProceed() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val store = library()
        val record = store.create(store.profile("white", "new"), "Niagara Drift")
        val confirm = Jukebox::class.java.getDeclaredMethod(
            "confirmRecordAction", Record::class.java, Boolean::class.javaPrimitiveType, Function0::class.java,
        ).apply { isAccessible = true }
        var proceeded = 0
        val proceed: () -> Unit = { proceeded++ }
        for (active in listOf(true, false)) {
            confirm.invoke(activity, record, active, proceed)
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(if (active) "Backup Niagara Drift?" else "Load Niagara Drift?",
                org.robolectric.Shadows.shadowOf(dialog).title.toString())
            val positive = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            val negative = dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
            assertEquals("proceed", positive.text.toString())
            assertEquals("cancel", negative.text.toString())
            if (active) negative.performClick() else positive.performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertEquals(1, proceeded)
        controller.pause().stop().destroy()
    }


    @Test
    fun standaloneBootloaderInstallCreatesNamedBackupAndPreservesFirmware() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeNotNull(fixture)
        val stock = FirmwarePackage.inspect(File(fixture, "stock.fwsc").readBytes())
        val before = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        val memory = before.copyOf()
        val store = library()
        val profile = store.profile("white", "new")
        val info = DeviceDiagnostics(0xB36014L, 0x980F, FlashLayout.SIZE, "0011223344556677")
        val uid = requireNotNull(info.uid)
        store.ctx.getSharedPreferences("bootloader-offers", 0).edit().putBoolean(uid, true).commit()
        var restarts = 0
        var erases = 0
        val flash = object : RecordFlash {
            override val flashId = info.flashId
            override val chipKey = info.chipKey
            override val diagnostics = info
            override fun read(address: Int, length: Int) = memory.copyOfRange(address, address + length)
            override fun authorize(plan: FlashWritePlan) {
                assertEquals(FlashOperation.MBOOT, plan.operation)
                assertArrayEquals(before, store.readSave(store.history(store.records(profile).single()).single()))
            }
            override fun eraseSector(address: Int) {
                assertTrue(address < FlashLayout.BOOT_END)
                memory.fill(-1, address, address + FlashLayout.SECTOR)
                erases++
            }
            override fun programSector(address: Int, data: ByteArray) { data.copyInto(memory, address) }
            override fun restart() { restarts++ }
        }
        val milestones = mutableListOf<TransferMilestone>()
        installBootloaderConnected(
            store, profile, stock.identity, flash, liveLabel = "Niagara Drift 0.3.1",
            milestone = milestones::add,
        ) {}
        val record = store.records(profile).single()
        assertEquals("Niagara Drift", record.dir.name)
        assertEquals(record.id, store.recordListing(profile, stock.identity).first)
        assertArrayEquals(before, store.readSave(store.history(record).single()))
        assertArrayEquals(before.copyOfRange(FlashLayout.BOOT_END, before.size),
            memory.copyOfRange(FlashLayout.BOOT_END, memory.size))
        assertTrue(FlashLayout.analyze(memory, info.chipKey).bootloader!!.contains("2.4"))
        assertEquals(listOf(TransferMilestone.BootloaderOnlyVerified(stock.identity.toString())), milestones)
        assertEquals(1, restarts)
        val beforeRetry = erases
        val failure = assertThrows(IllegalStateException::class.java) {
            installBootloaderConnected(store, profile, stock.identity, flash) {}
        }
        assertTrue(failure.message!!.contains("already installed"))
        assertEquals(beforeRetry, erases)
    }

    @Test
    fun settingsShowsVersionAndBootloaderActionWithoutAConnectedDevice() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences("jukebox", 0).edit()
            .putString("root", android.provider.DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents", "primary:Download/jukebox"
            ).toString()).commit()
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        fun textViews(v: android.view.View): List<android.widget.TextView> = when (v) {
            is android.widget.TextView -> listOf(v)
            is android.view.ViewGroup -> (0 until v.childCount).flatMap { textViews(v.getChildAt(it)) }
            else -> emptyList()
        }
        fun views() = textViews(activity.window.decorView)
        views().single { it.text == "settings" }.performClick()
        val screen = views()
        val labels = screen.map { it.text.toString() }
        assertTrue(labels.contains("library folder: Downloads/jukebox"))
        assertEquals(labels.indexOf("install m-bootloader") + 1, labels.indexOf("error log"))
        assertEquals(labels.indexOf("error log") + 1, labels.indexOf("jukebox GitHub"))
        assertEquals(labels.indexOf("settings") + 1, labels.indexOf("jukebox v${BuildConfig.VERSION_NAME}"))
        screen.single { it.text == "install m-bootloader" }.performClick()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val message = dialog.findViewById<android.widget.TextView>(android.R.id.message).text.toString()
        assertEquals("Connect an FM-1 and select a device profile, then try again.", message)
        controller.pause().stop().destroy()
    }

    @Test
    fun portableMatchingAfterReinstallAndAmbiguousBackupChoice() {
        val fixture = System.getenv("JUKEBOX_FIXTURES")
        org.junit.Assume.assumeTrue(fixture != null)
        val stock = FirmwarePackage.inspect(File(fixture, "stock.fwsc").readBytes())
        val initial = ByteArray(FlashLayout.SIZE) { -1 }.also { stock.flashImage.copyInto(it) }
        val store = library()
        val profile = store.profile("pink", "new")
        val first = store.create(profile, "Studio")
        val info = DeviceDiagnostics(0xB36014L, 0x980F, FlashLayout.SIZE, "0011223344556677")
        val prefs = store.ctx.getSharedPreferences("sessions", 0)
        store.bind(profile, info)
        val title = "Test firmware 1.0.0"
        val product = stock.identity.toString()
        store.save(first, initial, info, title, product, "Test firmware")
        var memory = initial
        val flash = object : RecordFlash {
            override val flashId = info.flashId
            override val chipKey = info.chipKey
            override val diagnostics = info
            override fun read(address: Int, length: Int) = memory.copyOfRange(address, address + length)
            override fun eraseSector(address: Int) = error("Backup must not erase flash")
            override fun programSector(address: Int, data: ByteArray) = error("Backup must not program flash")
            override fun authorize(plan: FlashWritePlan) = error("Backup must not authorize a write plan")
            override fun restart() = Unit
        }
        // A single name/version match is sufficient even after the project data changed.
        memory = initial.copyOf().also { it[0xea000] = 31 }
        backupConnected(store, profile, stock.identity, first, flash, liveLabel = title,
            chooseBackup = { error("One matching record should avoid prompting") }) {}
        assertArrayEquals(memory, store.readSave(store.history(first).first()))
        assertEquals(first.id, store.activeLink(profile)?.getString("id"))
        store.setActiveLink(profile, org.json.JSONObject())
        prefs.edit().clear().commit()
        memory = initial
        // No app-private link. Exact verified snapshot recovers the record even with MIDI identity.
        backupConnected(store, profile, stock.identity, first, flash,
            chooseBackup = { error("Exact match should avoid prompting") }) {}
        assertEquals(first.id, store.activeLink(profile)?.getString("id"))
        prefs.edit().clear().commit()
        memory = initial.copyOf().also { it[0xea000] = 72 }
        backupConnected(store, profile, stock.identity, first, flash,
            chooseBackup = { error("Portable link should avoid prompting") }) {}
        assertArrayEquals(memory, store.readSave(store.history(first).first()))

        val second = store.create(profile, "Stage")
        store.save(second, initial, info, title, product, "Test firmware")
        memory = initial.copyOf().also { it[0xea000] = 11 }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            backupConnected(store, profile, stock.identity, first, flash, liveLabel = title,
                chooseBackup = { prompt ->
                    assertEquals(setOf(first.id, second.id), prompt.records.map { it.id }.toSet())
                    throw java.util.concurrent.CancellationException()
                }) {}
        }
        assertEquals(2, store.records(profile).size)
        assertEquals(4, store.history(first).size)
        backupConnected(store, profile, stock.identity, first, flash, liveLabel = title,
            chooseBackup = { BackupDestination(newName = "Practice") }) {}
        val created = store.records(profile).single { it.dir.name == "Practice" }
        assertArrayEquals(memory, store.readSave(store.history(created).single()))
        assertEquals(created.id, store.activeLink(profile)?.getString("id"))
        store.setActiveLink(profile, org.json.JSONObject())
        prefs.edit().clear().commit()
        memory = initial.copyOf().also { it[0xea000] = 53 }
        val unmatched = "Unmatched firmware 2.0.0"
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            backupConnected(store, profile, stock.identity, first, flash, liveLabel = unmatched,
                chooseBackup = { prompt ->
                    assertTrue(prompt.records.isEmpty())
                    assertEquals("Unmatched firmware", prompt.suggestedName)
                    throw java.util.concurrent.CancellationException()
                }) {}
        }
        assertEquals(3, store.records(profile).size)

    }

    @Test
    fun guideRefreshRetiresOnlyRecognizedGuides() {
        val store = library()
        store.put(store.root, "jukebox.txt", libraryGuide("1.3").toByteArray())
        store.put(store.root, "jukebox (1).txt", libraryGuide("1.3").toByteArray())
        val unrelated = "My notes".toByteArray()
        store.put(store.root, "jukebox (2).txt", unrelated)
        store.refreshGuide()
        val guide = requireNotNull(store.root.findFile("jukebox.txt"))
        assertEquals(libraryGuide(BuildConfig.VERSION_NAME), String(store.bytes(guide)))
        assertNull(store.root.findFile("jukebox (1).txt"))
        assertArrayEquals(unrelated, store.bytes(requireNotNull(store.root.findFile("jukebox (2).txt"))))
        assertFalse(String(store.bytes(guide)).contains("Downloads"))
    }

}
