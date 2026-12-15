package pl.ekim.fm1_flasher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DiscSessionTest {
    private val backup = OutgoingBackup("unit", "outgoing-image")
    private val intro = CabinetClip.LIGHTS_ON.duration + CabinetClip.LOAD.duration

    @Test fun startupLoadsOnlyAfterConnectionAndUsesTheSelectedColor() {
        for (color in RecordColor.entries) {
            val motion = CabinetMotion(color)
            assertEquals(CabinetFrame(CabinetClip.WAITING, null, 0), motion.sample(0).first)
            motion.connecting(100)
            assertEquals(CabinetClip.LIGHTS_ON, motion.sample(5000).first.clip)
            assertFalse(motion.sample(5000).second)
            motion.connected(5000)
            assertEquals(CabinetFrame(CabinetClip.LOAD, color, 0), motion.sample(5000).first)
            assertEquals(CabinetFrame(CabinetClip.SPIN, color, 0), motion.sample(6720).first)
        }
    }

    @Test fun fastVerificationQueuesOneLoadAfterTheOutgoingRecordFinishes() {
        val motion = CabinetMotion(RecordColor.PINK)
        motion.connected(0)
        assertEquals(CabinetClip.SPIN, motion.sample(intro).first.clip)
        val start = intro + 100
        motion.backupVerified(start, backup)
        motion.flashVerified(start + 100)
        motion.flashVerified(start + 120)
        motion.connected(start + 150)
        assertEquals(CabinetFrame(CabinetClip.UNLOAD, RecordColor.PINK, 12), motion.sample(start + 480).first)
        assertEquals(CabinetFrame(CabinetClip.LOAD, RecordColor.BLUE, 0), motion.sample(start + 1720).first)
        assertEquals(CabinetFrame(CabinetClip.SPIN, RecordColor.BLUE, 0), motion.sample(start + 3440).first)
    }

    @Test fun failedBackupKeepsPlayingAndUnverifiedWriteWaitsForAnExactBackupMatch() {
        val motion = CabinetMotion(RecordColor.GREEN)
        motion.connected(0)
        assertEquals(RecordColor.GREEN, motion.sample(8000).first.color)
        motion.backupVerified(8100, backup)
        assertEquals(CabinetClip.EMPTY, motion.sample(10000).first.clip)
        motion.connected(10100, backup.copy(unitId = "different-unit"))
        assertEquals(CabinetClip.EMPTY, motion.sample(10200).first.clip)
        motion.connected(10300)
        assertEquals(CabinetClip.EMPTY, motion.sample(10400).first.clip)
        motion.connected(10500, backup)
        assertEquals(CabinetFrame(CabinetClip.LOAD, RecordColor.GREEN, 0), motion.sample(10500).first)
    }

    @Test fun reconnectTimeoutPutsTheCurrentColorAwayAndReloadsItOnNextConnection() {
        val motion = CabinetMotion(RecordColor.BLUE)
        motion.connected(0)
        motion.backupVerified(4000, backup)
        motion.flashVerified(7500)
        val timeout = 28000L
        motion.disconnected(timeout)
        assertEquals(CabinetFrame(CabinetClip.UNLOAD, RecordColor.ORANGE, 0), motion.sample(timeout).first)
        assertEquals(CabinetClip.LIGHTS_OUT, motion.sample(timeout + 1720).first.clip)
        assertEquals(CabinetClip.WAITING, motion.sample(timeout + 2710).first.clip)
        motion.connecting(31000)
        motion.connected(31200)
        assertEquals(CabinetClip.LIGHTS_ON, motion.sample(31200).first.clip)
        assertEquals(CabinetFrame(CabinetClip.LOAD, RecordColor.ORANGE, 0), motion.sample(32320).first)
        assertEquals(CabinetFrame(CabinetClip.SPIN, RecordColor.ORANGE, 0), motion.sample(34040).first)
    }

    @Test fun returningToLightModeRunsTheIntroWithTheCurrentRecord() {
        val motion = CabinetMotion(RecordColor.BLUE)
        motion.connected(0)
        motion.backupVerified(4000, backup)
        motion.flashVerified(6000)
        val changedTheme = 10000L
        motion.resumeFromStandby(changedTheme, connected = true)
        assertEquals(CabinetFrame(CabinetClip.LIGHTS_ON, null, 0), motion.sample(changedTheme).first)
        assertEquals(
            CabinetFrame(CabinetClip.LOAD, RecordColor.ORANGE, 0),
            motion.sample(changedTheme + CabinetClip.LIGHTS_ON.duration).first,
        )
        assertEquals(
            CabinetFrame(CabinetClip.SPIN, RecordColor.ORANGE, 0),
            motion.sample(changedTheme + intro).first,
        )
    }

    @Test fun darkModeUnloadsAndFlickersOutWhileTheLiveTimelineKeepsItsState() {
        val motion = CabinetMotion(RecordColor.BLUE)
        motion.connected(0)
        val now = 4000L
        val transition = motion.standbyTransition(now)
        assertEquals(CabinetFrame(CabinetClip.UNLOAD, RecordColor.BLUE, 0), transition.sample(now).first)
        assertEquals(CabinetClip.SPIN, motion.sample(now).first.clip)

        val lightsOut = now + CabinetClip.UNLOAD.duration
        assertEquals(CabinetFrame(CabinetClip.LIGHTS_OUT, null, 0), transition.sample(lightsOut).first)
        motion.backupVerified(now + 100, backup)
        motion.flashVerified(now + 300)
        val idle = lightsOut + CabinetClip.LIGHTS_OUT.duration
        assertEquals(CabinetFrame(CabinetClip.WAITING, null, 0) to false, transition.sample(idle))
        assertEquals(CabinetFrame(CabinetClip.WAITING, null, 0) to false, transition.sample(12000))
        assertEquals(RecordColor.ORANGE, motion.sample(12000).first.color)
    }

    @Test fun darkModeLeavesAnAlreadyOffCabinetInStandby() {
        val motion = CabinetMotion(RecordColor.BLUE)
        val transition = motion.standbyTransition(4000)
        assertEquals(CabinetFrame(CabinetClip.WAITING, null, 0) to false, transition.sample(4000))
    }

    @Test fun returningToLightModeWithoutADeviceStaysInStandby() {
        val motion = CabinetMotion(RecordColor.BLUE)
        motion.connected(0)
        motion.resumeFromStandby(10000, connected = false)
        assertEquals(CabinetFrame(CabinetClip.WAITING, null, 0) to false, motion.sample(15000))
        motion.connected(20000)
        assertEquals(CabinetClip.LIGHTS_ON, motion.sample(20000).first.clip)
        assertEquals(CabinetFrame(CabinetClip.SPIN, RecordColor.BLUE, 0), motion.sample(20000 + intro).first)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cabinetAssetsRenderAcrossViewsWithTheArchLitDuringStandby() {
        val motion = CabinetMotion(RecordColor.BLUE)
        val context = RuntimeEnvironment.getApplication()
        fun render(lightsOff: Boolean = false): Bitmap {
            val frame = Bitmap.createBitmap(390, 150, Bitmap.Config.ARGB_8888)
            CabinetView(context, motion, lightsOff).apply {
                layout(0, 0, 390, 150)
                draw(Canvas(frame))
            }
            return frame
        }
        val waiting = render()
        val now = SystemClock.uptimeMillis()
        motion.connected(now)
        ShadowSystemClock.advanceBy(Duration.ofMillis(intro))
        val playing = render()
        assertEquals(waiting.getPixel(5, 20), playing.getPixel(5, 20))
        assertNotEquals(waiting.getPixel(242, 117), playing.getPixel(242, 117))
        assertTrue(waiting.sameAs(render(lightsOff = true)))
        motion.backupVerified(SystemClock.uptimeMillis(), backup)
        ShadowSystemClock.advanceBy(Duration.ofMillis(500))
        assertTrue(waiting.sameAs(render(lightsOff = true)))
        motion.flashVerified(SystemClock.uptimeMillis())
        ShadowSystemClock.advanceBy(Duration.ofMillis(2000))
        assertTrue(waiting.sameAs(render(lightsOff = true)))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun discClipsHaveNoTopSeamAtFractionalWidths() {
        val context = RuntimeEnvironment.getApplication() as android.content.Context
        fun asset(name: String) = context.assets.open("cabinet/$name.png")
            .use { BitmapFactory.decodeStream(it) }!!
        val base = asset("empty")
        assertEquals(780, base.width)
        assertEquals(300, base.height)
        for (width in listOf(393, 411, 1080)) {
            val height = width * base.height / base.width
            val scale = height / base.height.toFloat()
            val left = (width - base.width * scale) / 2
            val screen = RectF(left, 0f, left + base.width * scale, height.toFloat())
            val motion = CabinetMotion(RecordColor.BLUE)
            motion.connected(SystemClock.uptimeMillis())
            val view = CabinetView(context, motion)
            view.layout(0, 0, width, height)
            ShadowSystemClock.advanceBy(Duration.ofMillis(CabinetClip.LIGHTS_ON.duration))
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            for (clip in listOf(CabinetClip.LOAD, CabinetClip.SPIN, CabinetClip.UNLOAD)) {
                val action = clip.name.lowercase()
                val (cx, cy, cw, ch) = context.assets.open("cabinet/$action-crop.txt")
                    .bufferedReader().use { it.readText() }.trim().split(" ").map(String::toInt)
                val crop = Rect(cx, cy, cx + cw, cy + ch)
                val row = (crop.top * scale).toInt()
                if (clip == CabinetClip.UNLOAD) motion.backupVerified(SystemClock.uptimeMillis(), backup)
                for (index in 0 until clip.count) {
                    if (index in listOf(0, 5, 6, 11, 12, 23, 24, 35)) {
                        val slot = index % 6
                        val x = slot % 3 * crop.width()
                        val y = slot / 3 * crop.height()
                        val tile = Rect(x, y, x + crop.width(), y + crop.height())
                        val atlas = asset("blue-$action-${index / 6}")
                        val flattened = base.copy(Bitmap.Config.ARGB_8888, true)
                        Canvas(flattened).drawBitmap(atlas, tile, crop, null)
                        val expected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        Canvas(expected).drawBitmap(flattened, null, screen, paint)
                        val actual = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        view.draw(Canvas(actual))
                        val expectedRows = IntArray(width * 4)
                        val actualRows = IntArray(width * 4)
                        expected.getPixels(expectedRows, 0, width, 0, row - 1, width, 4)
                        actual.getPixels(actualRows, 0, width, 0, row - 1, width, 4)
                        assertArrayEquals("width=$width, clip=$clip, frame=$index", expectedRows, actualRows)
                    }
                    ShadowSystemClock.advanceBy(Duration.ofMillis(clip.frameMillis))
                }
            }
        }
    }

}
