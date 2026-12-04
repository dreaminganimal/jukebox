package pl.ekim.fm1_flasher

import android.app.AlertDialog
import android.widget.Button
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryArtTest {
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun launcherUsesSeparateMaskableLayersAndSleevesHaveSmoothVinylEdges() {
        val app = RuntimeEnvironment.getApplication()
        val icon = app.getDrawable(app.applicationInfo.icon) as android.graphics.drawable.AdaptiveIconDrawable
        assertNotNull(icon.foreground)
        assertNotNull(icon.background)
        assertNotNull(icon.monochrome)
        LibraryArt.sleeves.forEach { resource ->
            val bitmap = android.graphics.BitmapFactory.decodeResource(app.resources, resource)
            // Sample the exposed side, beyond the jacket.
            assertTrue((bitmap.width * 3 / 4 until bitmap.width).any { x ->
                (0 until bitmap.height).any { y -> android.graphics.Color.alpha(bitmap.getPixel(x,y)) in 1..254 }
            })
        }
    }

    @Test fun artworkSurvivesClearedPreferencesAndProfileRename() {
        val context = RuntimeEnvironment.getApplication()
        val dir = java.nio.file.Files.createTempDirectory("jukebox-art").toFile()
        val root = androidx.documentfile.provider.DocumentFile.fromFile(dir)
        val store = Shelf(context, root)
        val profile = store.profile("pink", "new")
        repeat(18) { index ->
            requireNotNull(profile.dir.createDirectory("record-$index"))
        }
        val records = store.records(profile)
        val legacy = context.getSharedPreferences("libraryArtwork", 0)
        legacy.edit().putInt("device/${profile.dir.uri}", 5)
            .putInt("record/${records.first().id}", 4).commit()
        val art = LibraryArt(context)
        art.migrate(store)
        assertEquals(5, art.device(store, profile))
        val initial = art.sleeves(store, records)
        assertEquals(4, initial.getValue(records.first().id))
        assertEquals(18, initial.values.toSet().size)

        store.saveRecordArt(records.last(), LibraryArt.sleeveNames[4])
        val edited = store.editProfile(profile, "rose", "old")
        legacy.edit().clear().commit()
        val reopened = Shelf(context, root)
        val reloaded = LibraryArt(context)
        assertEquals(5, reloaded.device(reopened, edited))
        val restored = reloaded.sleeves(reopened, reopened.records(edited))
        assertEquals(4, restored.getValue(records.first().id))
        assertEquals(4, restored.getValue(records.last().id))
        assertEquals(initial + (records.last().id to 4), restored)
    }

    @Test fun profileFormShowsAndSavesTheChosenIcon() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val dir = java.nio.file.Files.createTempDirectory("jukebox-device-icon").toFile()
        val root = androidx.documentfile.provider.DocumentFile.fromFile(dir)
        val store = Shelf(activity, root)
        Jukebox::class.java.getDeclaredField("shelf").apply { isAccessible = true }.set(activity, store)
        val form = Jukebox::class.java.getDeclaredMethod("newDevice", Profile::class.java)
            .apply { isAccessible = true }
        fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup)
            (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun choose(color: String, selected: String) {
            val preview = views(activity.window.decorView).filterIsInstance<Button>()
                .single { it.text.toString().startsWith("$selected  ·") }
            assertNotNull(preview.compoundDrawablesRelative[0])
            preview.performClick()
            val picker = ShadowAlertDialog.getLatestAlertDialog()
            views(picker.window!!.decorView).filterIsInstance<Button>()
                .single { it.text == color }.performClick()
            assertTrue(preview.text.toString().startsWith("$color  ·"))
        }
        form.invoke(activity, null)
        choose("purple", "black")
        val creating = views(activity.window.decorView)
        creating.filterIsInstance<android.widget.EditText>().single().setText("pink")
        creating.filterIsInstance<android.widget.RadioButton>().single { it.text == "new" }.performClick()
        creating.filterIsInstance<Button>().single { it.text == "create device" }.performClick()
        val created = store.profiles().single()
        assertEquals("purple", store.deviceArt(created))

        form.invoke(activity, created)
        choose("supercolor", "purple")
        val editing = views(activity.window.decorView)
        editing.filterIsInstance<android.widget.EditText>().single().setText("rose")
        editing.filterIsInstance<Button>().single { it.text == "save changes" }.performClick()
        val reloaded = Shelf(activity, root).profiles().single()
        assertEquals("rose", reloaded.dir.name)
        assertEquals("new", reloaded.chip)
        assertEquals("supercolor", store.deviceArt(reloaded))
        controller.pause().stop().destroy()
    }

    @Test fun galleryDisplaysEveryIllustrationAndSelectsByIndex() {
        val controller = Robolectric.buildActivity(Jukebox::class.java).setup()
        val activity = controller.get()
        val method = Jukebox::class.java.declaredMethods.single { it.name == "pickArt" }
        method.isAccessible = true
        fun buttons(v: View): List<Button> = when (v) {
            is Button -> listOf(v)
            is ViewGroup -> (0 until v.childCount).flatMap { buttons(v.getChildAt(it)) }
            else -> emptyList()
        }
        for ((names, icons) in listOf(LibraryArt.sleeveNames to LibraryArt.sleeves,
            LibraryArt.deviceNames to LibraryArt.devices)) {
            var selected = -1
            method.invoke(activity, "art", names, icons, 1, { i: Int -> selected = i })
            val dialog: AlertDialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(android.graphics.Color.rgb(255,239,209), dialog.getButton(AlertDialog.BUTTON_NEGATIVE).currentTextColor)
            val tiles = buttons(dialog.window!!.decorView).filter { it.text.toString() in names }
            assertEquals(names, tiles.map { it.text.toString() })
            assertTrue(tiles.all { it.compoundDrawables[1] != null })
            assertTrue(tiles[1].isSelected)
            tiles.last().performClick()
            assertEquals(names.lastIndex, selected)
        }
        controller.pause().stop().destroy()
    }
}
