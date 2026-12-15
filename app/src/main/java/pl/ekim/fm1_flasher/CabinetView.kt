package pl.ekim.fm1_flasher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import kotlin.math.min

/** Renders the process-local cabinet timeline independently of the current page. */
internal class CabinetView(
    ctx: Context,
    private val motion: CabinetMotion = CabinetSession.motion,
    private val lightsOff: Boolean = false,
) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val dest = RectF()
    private val composite by lazy { Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }
    private val compositeCanvas by lazy { Canvas(composite) }
    private val fullFrame = Rect(0, 0, WIDTH, HEIGHT)
    private val loadCrop by lazy { crop("load") }
    private val spinCrop by lazy { crop("spin") }
    private val unloadCrop by lazy { crop("unload") }

    private fun crop(name: String): Rect {
        val (x, y, width, height) = resources.assets.open("cabinet/$name-crop.txt")
            .bufferedReader().use { it.readText() }.trim().split(" ").map(String::toInt)
        return Rect(x, y, x + width, y + height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val screenHeight = resources.configuration.screenHeightDp * resources.displayMetrics.density
        val height = min(width * HEIGHT / WIDTH, (screenHeight * .27f).toInt())
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val scale = min(width.toFloat() / WIDTH, height.toFloat() / HEIGHT)
        val left = (width - scale * WIDTH) / 2
        dest.set(left, 0f, left + scale * WIDTH, scale * HEIGHT)

        if (lightsOff) {
            canvas.drawBitmap(image("waiting"), null, dest, paint)
            return
        }

        val (frame, moving) = motion.sample(SystemClock.uptimeMillis(), ValueAnimator.areAnimatorsEnabled())
        val bitmap = when (frame.clip) {
            CabinetClip.WAITING -> image("waiting")
            CabinetClip.EMPTY -> image("empty")
            CabinetClip.LIGHTS_ON, CabinetClip.LIGHTS_OUT -> {
                compositeCanvas.drawBitmap(image("empty"), null, fullFrame, null)
                val name = if (frame.clip == CabinetClip.LIGHTS_ON) "lights-on" else "lights-out"
                composeFrame(name, frame.index, fullFrame)
            }
            CabinetClip.LOAD, CabinetClip.SPIN, CabinetClip.UNLOAD -> {
                compositeCanvas.drawBitmap(image("empty"), null, fullFrame, null)
                val name = "${checkNotNull(frame.color).name.lowercase()}-${frame.clip.name.lowercase()}"
                val crop = when (frame.clip) {
                    CabinetClip.LOAD -> loadCrop
                    CabinetClip.UNLOAD -> unloadCrop
                    else -> spinCrop
                }
                composeFrame(name, frame.index, crop)
            }
        }
        canvas.drawBitmap(bitmap, null, dest, paint)
        if (moving && isShown && windowVisibility == VISIBLE) postInvalidateDelayed(30)
    }

    private fun composeFrame(name: String, frame: Int, target: Rect): Bitmap {
        val slot = frame % FRAMES_PER_PAGE
        val w = target.width()
        val h = target.height()
        val x = slot % COLUMNS * w
        val y = slot / COLUMNS * h
        source.set(x, y, x + w, y + h)
        // Copy the tile at native size before filtering the complete cabinet image.
        compositeCanvas.drawBitmap(image("$name-${frame / FRAMES_PER_PAGE}"), source, target, null)
        return composite
    }

    private fun image(name: String): Bitmap = cache.get(name) ?: resources.assets
        .open("cabinet/$name.png").use { input -> checkNotNull(BitmapFactory.decodeStream(input)) }
        .also { cache.put(name, it) }

    private companion object {
        const val WIDTH = 780
        const val HEIGHT = 300
        const val COLUMNS = 3
        const val FRAMES_PER_PAGE = 6
        val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }
}
