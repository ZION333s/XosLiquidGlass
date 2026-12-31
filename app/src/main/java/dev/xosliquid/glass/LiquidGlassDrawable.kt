package dev.xosliquid.glass

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference
import kotlin.concurrent.thread
import kotlin.math.min

enum class GlassKind { PILL, CARD, SLIDER, TOGGLE, INNER, NOTIFICATION, BUTTON }

/** Wallpaper used as the refraction source; other windows cannot be read from a view. */
object Wallpaper {
    private const val DOWNSCALE = 4

    private fun solid() = BitmapShader(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP
    )

    @Volatile var shader: BitmapShader = solid()
        private set
    @Volatile var available = false
        private set
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        load(context)
        runCatching {
            WallpaperManager.getInstance(context)
                .addOnColorsChangedListener({ _, _ -> load(context) }, android.os.Handler(context.mainLooper))
        }
    }

    private fun load(context: Context) {
        thread(name = "xlg-wallpaper") {
            runCatching {
                val source = WallpaperManager.getInstance(context).drawable ?: return@runCatching
                val metrics = context.resources.displayMetrics
                val w = metrics.widthPixels / DOWNSCALE
                val h = metrics.heightPixels / DOWNSCALE
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val sw = source.intrinsicWidth.coerceAtLeast(1)
                val sh = source.intrinsicHeight.coerceAtLeast(1)
                val scale = maxOf(w / sw.toFloat(), h / sh.toFloat())
                val dw = (sw * scale).toInt()
                val dh = (sh * scale).toInt()
                source.copyBounds().let { old ->
                    source.setBounds((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
                    source.draw(Canvas(bitmap))
                    source.bounds = old
                }
                shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply { setScale(DOWNSCALE.toFloat(), DOWNSCALE.toFloat()) })
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
                available = true
            }.onFailure { Log.e(it) }
        }
    }
}

class LiquidGlassDrawable(val kind: GlassKind, host: View) : Drawable() {
    private val hostRef = WeakReference(host)
    private val density = host.resources.displayMetrics.density
    private val shader = RuntimeShader(Shaders.GLASS)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.shader = shader }
    private val location = IntArray(2)
    private var drawableAlpha = 255

    /** 0..1 press progress, clamped against spring overshoot. */
    var press = 0f
        set(value) = update(field, value.coerceIn(0f, 1f)) { field = it }
    /** 0..1 on-state colour mix. */
    var active = 0f
        set(value) = update(field, value.coerceIn(0f, 1f)) { field = it }
    /** Slider level 0..1, or -1 for no liquid. */
    var level = -1f
        set(value) = update(field, value) { field = it }
    var touchX = 0f
    var touchY = 0f

    private fun update(old: Float, new: Float, store: (Float) -> Unit) {
        if (old == new) return
        store(new)
        invalidateSelf()
        hostRef.get()?.invalidate()
    }

    override fun draw(canvas: Canvas) {
        val host = hostRef.get() ?: return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w < 2f || h < 2f || !canvas.isHardwareAccelerated) return
        host.getLocationOnScreen(location)

        val dark = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val max = min(w, h) / 2f
        val radius = when (kind) {
            GlassKind.CARD -> min(34f * density, max)
            GlassKind.NOTIFICATION -> min(28f * density, max)
            else -> max
        }
        val surface = when (kind) {
            GlassKind.NOTIFICATION -> if (dark) 0x47000000 else 0x8CFFFFFF.toInt()
            GlassKind.INNER -> 0x33FFFFFF
            else -> 0x0D000000 // Color.Black 5 %, as in the demo
        }
        val lift = when (kind) {
            GlassKind.TOGGLE -> 0x14FFFFFF
            else -> 0
        }

        shader.setInputShader("backdrop", Wallpaper.shader)
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("origin", (location[0] + bounds.left).toFloat(), (location[1] + bounds.top).toFloat())
        shader.setFloatUniform("radius", radius)
        val lens = min(24f * density, max) * (if (kind == GlassKind.INNER) 0.5f else 1f)
        shader.setFloatUniform("refractionHeight", lens)
        shader.setFloatUniform("refractionAmount", -lens * (2f + 0.4f * press))
        shader.setFloatUniform("depthEffect", 1f)
        shader.setFloatUniform("chromaticAberration", 0.12f + 0.4f * press)
        // Mostly see-through: the live compositor blur behind must stay visible.
        shader.setFloatUniform("backdropAlpha", if (Wallpaper.available) 0.22f + 0.13f * press else 0f)
        shader.setColorUniform("surface", if (active < 1f && lift != 0) lift else surface)
        val accent = 0x0091FF
        shader.setColorUniform("tint", ((0xF2 * active).toInt() shl 24) or accent)
        shader.setColorUniform("fill", 0x8CFFFFFF.toInt())
        shader.setFloatUniform("fillTop", if (level >= 0f) h * (1f - level.coerceAtMost(1f)) else h + 1f)
        shader.setFloatUniform("fillLens", 10f * density)
        shader.setFloatUniform("glow", press)
        shader.setFloatUniform("touch", touchX, touchY)
        shader.setFloatUniform("rimWidth", 1f * density)
        shader.setFloatUniform("rimAlpha", 0.5f)
        shader.setFloatUniform("lightAngle", (Math.PI / 4).toFloat())
        shader.setFloatUniform("falloff", 2f)
        paint.alpha = drawableAlpha

        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.drawRect(0f, 0f, w, h, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit // XOS tints must not recolour glass

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
