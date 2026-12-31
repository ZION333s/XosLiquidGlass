package dev.xosliquid.glass

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import de.robv.android.xposed.XposedBridge

object Log {
    const val TAG = "XosLiquidGlass"
    private var errors = 0

    /** Too many failures switches the module off for this process. */
    val healthy get() = errors < 25

    fun i(message: String) {
        android.util.Log.i(TAG, message)
        XposedBridge.log("$TAG: $message")
    }

    fun e(t: Throwable) {
        errors++
        if (errors <= 25) i(t.stackTraceToString())
    }
}

fun View.idName(): String =
    if (id == View.NO_ID || (id ushr 24) == 0) ""
    else runCatching { resources.getResourceEntryName(id) }.getOrDefault("")

fun ViewGroup.children(): List<View> = List(childCount) { getChildAt(it) }

fun View.descendants(): Sequence<View> = sequence {
    val queue = ArrayDeque<View>()
    queue.add(this@descendants)
    while (queue.isNotEmpty()) {
        val view = queue.removeFirst()
        yield(view)
        if (view is ViewGroup) queue.addAll(view.children())
    }
}

/** One dump per process, so runtime class names can be checked against the XML dump. */
object ViewDumper {
    private var done = false

    fun dumpOnce(root: View) {
        if (done) return
        done = true
        fun visit(view: View, depth: Int) {
            val image = (view as? ImageView)?.drawable?.javaClass?.simpleName
            Log.i(
                "${"  ".repeat(depth)}${view.javaClass.name} #${view.idName()} " +
                    "${view.width}x${view.height} vis=${view.visibility} " +
                    "bg=${view.background?.javaClass?.simpleName} img=$image"
            )
            if (view is ViewGroup) view.children().forEach { visit(it, depth + 1) }
        }
        runCatching { visit(root, 0) }.onFailure { Log.e(it) }
    }
}
