package pl.ekim.fm1_flasher

import android.graphics.Bitmap
import android.graphics.Canvas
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

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cabinetAssetsRenderAcrossViewsWithTheArchLitDuringStandby() {
        val motion = CabinetMotion(RecordColor.BLUE)
        val context = RuntimeEnvironment.getApplication()
        fun render(): Bitmap {
            val frame = Bitmap.createBitmap(390, 150, Bitmap.Config.ARGB_8888)
            CabinetView(context, motion).apply {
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
    }
}
