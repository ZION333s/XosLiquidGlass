package dev.xosliquid.glass

import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Checkable
import android.widget.ProgressBar
import kotlin.math.roundToInt

/**
 * One glass element. [view] is scaled and touched, [drawable] paints it,
 * [stateView] reports on/off and [slider] reports the level.
 */
class GlassTarget(
    val view: View,
    val drawable: LiquidGlassDrawable,
    private val stateView: View? = null,
    val slider: View? = null,
) {
    private val pressSpring = spring(0f, 1f, 300f) { drawable.press = it }
    private val activeSpring = spring(0f, 1f, 500f) { drawable.active = it }
    private val scaleX = spring(1f, 0.6f, 250f) { apply() }
    private val scaleY = spring(1f, 0.7f, 250f) { apply() }
    private var checked: Boolean? = null
    private var bucket = -1
    var pressed = false
        private set
    /** Panel overshoot squash, 0 when settled. */
    var overshoot = 0f
        set(value) {
            if (field == value) return
            field = value
            apply()
        }

    private fun spring(initial: Float, ratio: Float, stiffness: Float, update: (Float) -> Unit) =
        Spring(initial, ratio, stiffness, 0.001f) { v, _ -> update(v) }

    private fun apply() {
        val squash = 1f + 0.1f * overshoot
        view.scaleX = scaleX.value / squash
        view.scaleY = scaleY.value * squash
    }

    private val growth: Pair<Float, Float>
        get() = when (drawable.kind) {
            GlassKind.TOGGLE, GlassKind.BUTTON -> 1.12f to 1.12f
            GlassKind.PILL -> 1.06f to 1.08f
            GlassKind.SLIDER -> 1.05f to 1.03f
            GlassKind.INNER -> 1.1f to 1.1f
            else -> 1.03f to 1.04f
        }

    fun press(screenX: Float, screenY: Float) {
        pressed = true
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        drawable.touchX = screenX - location[0]
        drawable.touchY = screenY - location[1]
        pressSpring.animateTo(1f)
        scaleX.animateTo(growth.first)
        scaleY.animateTo(growth.second)
    }

    fun release() {
        if (!pressed) return
        pressed = false
        pressSpring.animateTo(0f)
        scaleX.animateTo(1f)
        scaleY.animateTo(1f)
    }

    fun refreshState() {
        val source = stateView ?: return
        val now = (source as? Checkable)?.isChecked ?: node(source)?.isChecked ?: return
        if (checked == null) activeSpring.snapTo(if (now) 1f else 0f)
        else if (checked != now) {
            activeSpring.animateTo(if (now) 1f else 0f)
            scaleX.kick(1.6f)
            scaleY.kick(1.6f)
        }
        checked = now
    }

    fun refreshLevel() {
        val source = slider ?: return
        val fraction = when (source) {
            is ProgressBar -> (source.progress - source.min).toFloat() / (source.max - source.min).coerceAtLeast(1)
            else -> node(source)?.rangeInfo?.let { (it.current - it.min) / (it.max - it.min).coerceAtLeast(1f) }
        } ?: return
        drawable.level = fraction.coerceIn(0f, 1f)
        val next = (fraction * 20).roundToInt()
        if (pressed && bucket >= 0 && next != bucket) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        bucket = next
    }

    private fun node(view: View): AccessibilityNodeInfo? =
        runCatching { view.createAccessibilityNodeInfo() }.getOrNull()

    fun hit(x: Int, y: Int): Boolean {
        val rect = Rect()
        if (!view.isShown || !view.getGlobalVisibleRect(rect)) return false
        val location = IntArray(2)
        view.rootView.getLocationOnScreen(location)
        rect.offset(location[0], location[1])
        return rect.contains(x, y)
    }
}
