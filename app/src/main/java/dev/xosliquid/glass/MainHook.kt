package dev.xosliquid.glass

import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.WeakHashMap

class MainHook : IXposedHookLoadPackage {
    private val controllers = WeakHashMap<View, SystemUiController>()
    private val notifications = WeakHashMap<View, LiquidGlassDrawable>()
    private var installed = false

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.systemui" &&
            lpparam.packageName != "com.transsion.systemui.plugins"
        ) return
        // Plugins normally load inside the SystemUI process, so install once.
        if (installed) return
        installed = true
        Log.i("loading in ${lpparam.packageName}")
        runCatching(::hookWindows).onFailure { Log.e(it) }
        runCatching(::hookTouch).onFailure { Log.e(it) }
        runCatching { hookNotifications(lpparam.classLoader) }.onFailure { Log.e(it) }
        runCatching { hookShade(lpparam.classLoader) }.onFailure { Log.e(it) }
    }

    /** Every window of this process passes through ViewRootImpl#setView. */
    private fun hookWindows() {
        val viewRoot = XposedHelpers.findClass("android.view.ViewRootImpl", null)
        XposedBridge.hookAllMethods(viewRoot, "setView", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching {
                    val root = param.args.firstOrNull() as? ViewGroup ?: return
                    root.post {
                        runCatching {
                            if (root !in controllers) {
                                val controller = SystemUiController(root)
                                controllers[root] = controller
                                root.viewTreeObserver.addOnPreDrawListener(controller)
                                root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                                    override fun onViewAttachedToWindow(v: View) = Unit
                                    override fun onViewDetachedFromWindow(v: View) {
                                        root.viewTreeObserver.removeOnPreDrawListener(controller)
                                        root.removeOnAttachStateChangeListener(this)
                                        controllers.remove(root)
                                    }
                                })
                            }
                        }.onFailure { Log.e(it) }
                    }
                }.onFailure { Log.e(it) }
            }
        })
    }

    private fun hookTouch() {
        XposedHelpers.findAndHookMethod(ViewGroup::class.java, "dispatchTouchEvent", MotionEvent::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!Log.healthy) return
                    val controller = controllers[param.thisObject as View] ?: return
                    runCatching { controller.onTouch(param.args[0] as MotionEvent) }.onFailure { Log.e(it) }
                }
            })
    }

    /** Covers notification rows and section headers such as "Silent". */
    private fun hookNotifications(loader: ClassLoader) {
        val type = XposedHelpers.findClass(
            "com.android.systemui.statusbar.notification.row.NotificationBackgroundView", loader
        )
        XposedBridge.hookAllMethods(type, "onDraw", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!Log.healthy) return
                runCatching {
                    val view = param.thisObject as View
                    val canvas = param.args[0] as Canvas
                    if (!canvas.isHardwareAccelerated) return
                    val top = intField(view, "mClipTopAmount")
                    val actual = intField(view, "mActualHeight").takeIf { it > 0 } ?: view.height
                    val bottom = actual - intField(view, "mClipBottomAmount")
                    if (view.width > 0 && bottom > top) {
                        val drawable = notifications.getOrPut(view) {
                            LiquidGlassDrawable(GlassKind.NOTIFICATION, view)
                        }
                        Wallpaper.start(view.context.applicationContext ?: view.context)
                        drawable.setBounds(0, top, view.width, bottom)
                        drawable.draw(canvas)
                        controllers[view.rootView]?.registerNotification(view, drawable)
                    }
                    param.result = null // skip the flat grey card
                }.onFailure { Log.e(it) }
            }
        })
    }

    private fun intField(target: Any, name: String): Int =
        runCatching { XposedHelpers.getObjectField(target, name) as Int }.getOrDefault(0)

    private fun hookShade(loader: ClassLoader) {
        val type = XposedHelpers.findClass("com.android.systemui.shade.ShadeExpansionStateManager", loader)
        XposedBridge.hookAllMethods(type, "onPanelExpansionChanged", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                runCatching { ShadeState.fraction = param.args[0] as Float }.onFailure { Log.e(it) }
            }
        })
    }
}
