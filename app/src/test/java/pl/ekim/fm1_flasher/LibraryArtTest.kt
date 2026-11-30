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

    @Test fun assignsUnusedSleevesAndRetainsManualDuplicates() {
        val context = RuntimeEnvironment.getApplication() as android.content.Context
        val art = LibraryArt(context)
        val ids = (0..17).map { "record-$it" }
        val initial = art.sleeves(ids)
        assertEquals(18, initial.values.toSet().size)
        assertEquals(initial, LibraryArt(context).sleeves(ids.reversed()))
        val free = initial.getValue(ids.last())
        art.setSleeve(ids.last(), initial.getValue(ids.first()))
        val all = art.sleeves(ids + "new")
        assertEquals(free, all["new"])
        assertEquals(all[ids.first()], all[ids.last()])
        assertTrue(art.sleeves(ids + "new" + "overflow").getValue("overflow") in 0..17)
    }

    @Test fun iconSurvivesProfileRenameAndNewProfileStartsFresh() {
        val art = LibraryArt(RuntimeEnvironment.getApplication())
        art.setDevice("pink", 5)
        art.moveDevice("pink", "rose")
        assertEquals(5, art.device("rose"))
        assertEquals(0, art.device("pink"))
        art.removeDevice("rose")
        assertEquals(0, art.device("rose"))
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
