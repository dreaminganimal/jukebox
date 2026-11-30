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
) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val dest = RectF()
    private val cropped = RectF()
    private val frameCrop by lazy {
        val (x, y, width, height) = resources.assets.open("cabinet/disc-crop.txt")
            .bufferedReader().use { it.readText() }.trim().split(" ").map(String::toInt)
        Rect(x, y, x + width, y + height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val screenHeight = resources.configuration.screenHeightDp * resources.displayMetrics.density
        val height = min(width * HEIGHT / WIDTH, (screenHeight * .27f).toInt())
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val (frame, moving) = motion.sample(SystemClock.uptimeMillis(), ValueAnimator.areAnimatorsEnabled())
        val scale = min(width.toFloat() / WIDTH, height.toFloat() / HEIGHT)
        val left = (width - scale * WIDTH) / 2
        dest.set(left, 0f, left + scale * WIDTH, scale * HEIGHT)

        when (frame.clip) {
            CabinetClip.WAITING -> canvas.drawBitmap(image("waiting"), null, dest, paint)
            CabinetClip.EMPTY -> canvas.drawBitmap(image("empty"), null, dest, paint)
            CabinetClip.LIGHTS_ON, CabinetClip.LIGHTS_OUT -> {
                val name = if (frame.clip == CabinetClip.LIGHTS_ON) "lights-on" else "lights-out"
                drawFrame(canvas, name, frame.index, WIDTH, HEIGHT, dest)
            }
            CabinetClip.LOAD, CabinetClip.SPIN, CabinetClip.UNLOAD -> {
                canvas.drawBitmap(image("empty"), null, dest, paint)
                val bounds = frameCrop
                cropped.set(
                    left + bounds.left * scale, bounds.top * scale,
                    left + bounds.right * scale, bounds.bottom * scale,
                )
                val name = "${checkNotNull(frame.color).name.lowercase()}-${frame.clip.name.lowercase()}"
                // Both axes use the same scale as the cabinet so the sprite joins it.
                drawFrame(canvas, name, frame.index, bounds.width(), bounds.height(), cropped)
            }
        }
        if (moving && isShown && windowVisibility == VISIBLE) postInvalidateDelayed(30)
    }

    private fun drawFrame(canvas: Canvas, name: String, frame: Int, w: Int, h: Int, target: RectF) {
        val slot = frame % FRAMES_PER_PAGE
        val x = slot % COLUMNS * w
        val y = slot / COLUMNS * h
        source.set(x, y, x + w, y + h)
        canvas.drawBitmap(image("$name-${frame / FRAMES_PER_PAGE}"), source, target, paint)
    }

    private fun image(name: String): Bitmap = cache.get(name) ?: resources.assets
        .open("cabinet/$name.png").use { input -> checkNotNull(BitmapFactory.decodeStream(input)) }
        .also { cache.put(name, it) }

    private companion object {
        const val WIDTH = 390
        const val HEIGHT = 150
        const val COLUMNS = 4
        const val FRAMES_PER_PAGE = 12
        val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }
    }
}
