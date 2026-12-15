package pl.ekim.fm1_flasher

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThemeTest {
    @Suppress("DEPRECATION")
    @Test fun settingsToggleSitsAfterTheTitleAndRemembersTheTheme() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("jukebox", 0)
        prefs.edit().putString("root", "content://example/tree/jukebox").commit()

        fun openSettings(activity: Jukebox) {
            val views = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(views, "settings", View.FIND_VIEWS_WITH_TEXT)
            views.filterIsInstance<Button>().single { it.text == "settings" }.performClick()
        }

        fun toggle(activity: Jukebox, description: String, titleColor: Int): ImageButton {
            val views = arrayListOf<View>()
            activity.window.decorView.findViewsWithText(views, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val button = views.filterIsInstance<ImageButton>().single()
            val heading = button.parent as ViewGroup
            val title = heading.getChildAt(0) as TextView
            assertEquals("settings", title.text.toString())
            assertEquals(titleColor, title.currentTextColor)
            assertEquals(1, heading.indexOfChild(button))
            return button
        }

        Robolectric.buildActivity(Jukebox::class.java).create().use { controller ->
            val activity = controller.get()
            openSettings(activity)
            assertEquals(JukeboxColors.Light.footer, activity.window.navigationBarColor)
            assertEquals(JukeboxColors.Light.footer, activity.window.statusBarColor)
            toggle(activity, "Switch to dark mode", JukeboxColors.Light.text).performClick()
            toggle(activity, "Switch to light mode", JukeboxColors.Espresso.text)
            assertEquals(JukeboxColors.Espresso.footer, activity.window.navigationBarColor)
            assertEquals(JukeboxColors.Espresso.footer, activity.window.statusBarColor)
            assertEquals(JukeboxColors.Espresso.footer, activity.window.navigationBarDividerColor)
            assertTrue(prefs.getBoolean("nightMode", false))
        }
        Robolectric.buildActivity(Jukebox::class.java).create().use { controller ->
            val activity = controller.get()
            openSettings(activity)
            assertEquals(JukeboxColors.Espresso.footer, activity.window.navigationBarColor)
            assertEquals(JukeboxColors.Espresso.footer, activity.window.statusBarColor)
            toggle(activity, "Switch to light mode", JukeboxColors.Espresso.text).performClick()
            toggle(activity, "Switch to dark mode", JukeboxColors.Light.text)
            assertEquals(JukeboxColors.Light.footer, activity.window.navigationBarColor)
            assertEquals(JukeboxColors.Light.footer, activity.window.statusBarColor)
            assertFalse(prefs.getBoolean("nightMode", true))
        }
    }
}
