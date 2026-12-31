package dev.xosliquid.glass

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Live cross-window blur plus the demo's 40 % dim, drawn behind the shade content. */
private class BlurBackdrop(context: Context) : View(context) {
    private var blur: Drawable? = null
    var progress = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    val ready get() = blur != null

    /** ViewRootImpl#createBackgroundBlurDrawable is hidden API, available to SystemUI. */
    fun prepare() {
        if (blur != null || !isAttachedToWindow) return
        if (!context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled) return
        blur = runCatching {
            val root = View::class.java.getMethod("getViewRootImpl").invoke(this)!!
            root.javaClass.getMethod("createBackgroundBlurDrawable").invoke(root) as Drawable
        }.onFailure { Log.e(it) }.getOrNull()?.also { it.callback = this }
    }

    override fun verifyDrawable(who: Drawable) = who === blur || super.verifyDrawable(who)

    override fun onDraw(canvas: Canvas) {
        val drawable = blur ?: return
        runCatching {
            val radius = (20f * resources.displayMetrics.density * progress).toInt()
            drawable.javaClass.getMethod("setBlurRadius", Int::class.javaPrimitiveType).invoke(drawable, radius)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            canvas.drawColor(Color.argb((255 * 0.4f * progress).toInt(), 0, 0, 0))
        }.onFailure { Log.e(it) }
    }
}

/** Decorates one SystemUI window. Does nothing in windows without shade or Control Center views. */
class SystemUiController(private val root: ViewGroup) : ViewTreeObserver.OnPreDrawListener {
    private val context = root.context
    private val density = context.resources.displayMetrics.density
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    private var panel: View? = null
    private var column: View? = null
    private var stack: View? = null
    private var backdrop: BlurBackdrop? = null

    private val targets = WeakHashMap<View, GlassTarget>()
    /** Flat native fills we removed, to strip again if XOS re-applies them. */
    private val stripped = WeakHashMap<View, Boolean>()
    private val hiddenAlpha = WeakHashMap<View, Float>()

    private var lastScan = 0L
    private var lastState = 0L
    private var shown = false
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private var active: GlassTarget? = null

    private val enter = Spring(0f, 0.5f, 300f, 0.001f) { _, _ -> root.invalidate() }
    private val safeEnter = Spring(0f, 1f, 300f, 0.001f) { _, _ -> root.invalidate() }
    private val trailing = Runnable { root.invalidate() }

    override fun onPreDraw(): Boolean {
        if (Log.healthy) runCatching { sync() }.onFailure { Log.e(it) }
        return true
    }

    private fun sync() {
        val now = SystemClock.uptimeMillis()
        if (now - lastScan > 500) {
            lastScan = now
            scan()
        }
        if (panel == null && stack == null) return

        val panelAlpha = panel?.let(::visibility) ?: 0f
        val ccVisible = panelAlpha > 0.02f
        if (ccVisible != shown) {
            shown = ccVisible
            if (ccVisible) {
                Wallpaper.start(context.applicationContext ?: context)
                ViewDumper.dumpOnce(root)
                enter.snapTo(0f)
                safeEnter.snapTo(0f)
                enter.animateTo(1f)
                safeEnter.animateTo(1f)
            } else {
                enter.snapTo(0f)
                safeEnter.snapTo(0f)
                targets.values.forEach { it.release() }
            }
        }

        val shade = if (stack?.isShown == true) ShadeState.fraction else 0f
        val cc = if (ccVisible) min(panelAlpha, safeEnter.value.coerceIn(0f, 1f)) else 0f
        updateBackdrop(max(cc, shade.coerceIn(0f, 1f)))
        elastic(ccVisible)

        val refresh = now - lastState > 100
        if (refresh) lastState = now
        else {
            root.removeCallbacks(trailing)
            root.postDelayed(trailing, 120)
        }
        for (target in targets.values.toList()) {
            if (!target.view.isShown) continue
            if (refresh) target.refreshState()
            target.refreshLevel()
            // XOS re-assigns backgrounds on state changes.
            val kind = target.drawable.kind
            if (kind != GlassKind.NOTIFICATION && target.view.background !== target.drawable) {
                target.view.background = target.drawable
            }
        }
        stripped.keys.toList().forEach { if (it.background != null) it.background = null }
    }

    /** 0 when hidden, else the product of alphas up to the window root. */
    private fun visibility(view: View): Float {
        if (!view.isShown || view.width == 0 || !view.getGlobalVisibleRect(android.graphics.Rect())) return 0f
        var alpha = 1f
        var current: View? = view
        while (current != null) {
            alpha *= current.alpha * current.transitionAlpha
            current = current.parent as? View
        }
        return alpha.coerceIn(0f, 1f)
    }

    private fun elastic(visible: Boolean) {
        val value = enter.value
        val settling = visible && abs(value - 1f) > 0.002f
        val over = if (settling) max(0f, value - 1f) else 0f
        // Touch XOS's translation only while our entrance runs, then hand it back once.
        if (settling || moved) {
            column?.translationY = if (settling) -48f * density * (1f - value) else 0f
            moved = settling
        }
        targets.values.forEach { if (it.drawable.kind != GlassKind.NOTIFICATION) it.overshoot = over }
    }

    private fun updateBackdrop(progress: Float) {
        val view = backdrop ?: return
        view.prepare()
        val on = progress > 0.01f && view.ready && !keyguard.isKeyguardLocked
        view.visibility = if (on) View.VISIBLE else View.GONE
        view.progress = if (on) progress else 0f
        // Fade the flat grey scrims out only while our blur can replace them.
        root.descendants().filter { it.idName().startsWith("scrim_") }.forEach { scrim ->
            if (on) {
                val original = hiddenAlpha.getOrPut(scrim) { scrim.alpha }
                val wanted = original * (1f - progress)
                if (scrim.alpha != wanted) scrim.alpha = wanted
            } else {
                hiddenAlpha.remove(scrim)?.let { scrim.alpha = it }
            }
        }
    }

    private fun scan() {
        var adapter: View? = null
        var toggles: View? = null
        var clear: View? = null
        var scrim: View? = null
        // Recycled rows and reinflated tiles must not be kept alive.
        targets.keys.toList().filterNot { it.isAttachedToWindow }.forEach { targets.remove(it) }
        for (view in root.descendants()) {
            when (val id = view.idName()) {
                "tr_qc_default_panel" -> panel = view
                "content_scrollview_child_view" -> column = view
                "notification_stack_scroller" -> stack = view
                "tiles_adapter_container" -> adapter = view
                "quick_settings_panel" -> toggles = view
                "scrim_behind" -> scrim = view
                else -> if (CLEAR.containsMatchIn(id) && view.isClickable &&
                    view.width in (36 * density).toInt()..(84 * density).toInt() &&
                    abs(view.width - view.height) < 8 * density
                ) clear = view
            }
        }
        if (panel == null && stack == null) return
        addBackdrop(scrim)
        adapter?.let(::decorateModules)
        toggles?.let(::decorateToggles)
        clear?.let { add(it, GlassKind.BUTTON) }
    }

    private fun addBackdrop(scrim: View?) {
        if (backdrop != null) return
        val parent = scrim?.parent as? ViewGroup ?: return
        val view = BlurBackdrop(context)
        view.visibility = View.GONE
        parent.addView(
            view, parent.indexOfChild(scrim) + 1,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        backdrop = view
    }

    private fun decorateModules(adapter: View) {
        val views = adapter.descendants().filter { it.width > 0 }.toList()

        // Wi-Fi and mobile data: wide clickable stadiums with a square icon circle inside.
        views.filter {
            it is ViewGroup && it.isClickable &&
                it.width.toFloat() / it.height.coerceAtLeast(1) in 1.8f..2.6f &&
                it.height in (50 * density).toInt()..(96 * density).toInt()
        }.forEach { pill ->
            add(pill, GlassKind.PILL)
            pill.descendants().firstOrNull {
                it !== pill && it !is ImageView && it.width == it.height &&
                    it.width in (32 * density).toInt()..(52 * density).toInt()
            }?.let { add(it, GlassKind.INNER, stateView = pill) }
        }

        views.firstOrNull { it.idName() == "media_top_container" }
            ?.let { it.parent as? View }
            ?.let { add(it, GlassKind.CARD) }

        views.filter { it.idName() == "slider" }.forEach { slider ->
            val card = slider.parent as? View ?: return@forEach
            add(card, GlassKind.SLIDER, slider = slider)
            // Alpha 0 hides the native track but the view still receives drags.
            slider.alpha = 0f
            if (slider is SeekBar) slider.progressDrawable = ColorDrawable(Color.TRANSPARENT)
        }
    }

    private fun decorateToggles(panel: View) {
        val grid = panel.descendants()
            .filterIsInstance<ViewGroup>()
            .firstOrNull { it.childCount >= 4 } ?: return
        for (tile in grid.children()) {
            val circle = tile.descendants().firstOrNull {
                it !== tile && it !is ImageView && it.width > 0 && it.width == it.height &&
                    it.width in (52 * density).toInt()..(90 * density).toInt()
            } ?: continue
            add(circle, GlassKind.TOGGLE, stateView = tile)
            if (tile.background != null) {
                tile.background = null
                stripped[tile] = true
            }
        }
    }

    private fun add(view: View, kind: GlassKind, stateView: View? = null, slider: View? = null) {
        strip(view)
        if (targets[view] != null) return
        val drawable = LiquidGlassDrawable(kind, view)
        view.background = drawable
        targets[view] = GlassTarget(view, drawable, stateView, slider)
    }

    /** Removes flat shape layers that cover most of a module. Icons are far smaller. */
    private fun strip(host: View) {
        if (host !is ViewGroup) return
        for (child in host.descendants()) {
            if (child === host || child in targets || child.idName() == "slider") continue
            if (child.width < host.width * 0.85f || child.height < host.height * 0.85f) continue
            if (child.background != null) {
                child.background = null
                stripped[child] = true
            }
            if (child is ImageView && child.idName() !in KEEP_IMAGES) child.imageAlpha = 0
        }
    }

    /** Glass painted by NotificationBackgroundView also gets press feedback on its row. */
    fun registerNotification(background: View, drawable: LiquidGlassDrawable) {
        val row = background.parent as? View ?: return
        if (targets[row] == null) targets[row] = GlassTarget(row, drawable)
    }

    fun onTouch(event: MotionEvent) {
        if (panel == null && stack == null) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                Wallpaper.start(context.applicationContext ?: context)
                active = targets.values
                    .filter { it.hit(event.rawX.toInt(), event.rawY.toInt()) }
                    .minByOrNull { it.view.width * it.view.height }
                    ?.also { it.press(event.rawX, event.rawY) }
            }
            MotionEvent.ACTION_MOVE -> {
                val target = active ?: return
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (target.slider == null && (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop)) {
                    target.release() // it is a swipe, not a press
                    active = null
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active?.release()
                active = null
                root.postDelayed(trailing, 150)
            }
        }
    }

    private companion object {
        val CLEAR = Regex("clear|dismiss|delete|trash", RegexOption.IGNORE_CASE)
        val KEEP_IMAGES = setOf("icon", "volume_icon", "media_cover")
    }
}

/** Notification shade expansion, fed by a hook when this build exposes it. */
object ShadeState {
    @Volatile var fraction = 0f
}
