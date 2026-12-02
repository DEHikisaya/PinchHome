package com.pinchhome.xposed

import android.app.Application
import android.app.Instrumentation
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * LSPosed 入口（全机型通用版，作用域：com.android.systemui）。
 *
 * 在 SystemUI 主进程 Application.onCreate 之后注册全屏手势输入监视器 (InputMonitor)，
 * 识别到多指捏合后调用 pilferPointers() 拦截触摸，并通过虚拟按键注入触发桌面/多任务。
 */
class HookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != SYSTEMUI || lpparam.processName != SYSTEMUI) return
        XposedBridge.log("$TAG: loaded into SystemUI (universal edition)")

        XposedHelpers.findAndHookMethod(
            Instrumentation::class.java,
            "callApplicationOnCreate",
            Application::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (started) return
                    started = true
                    val app = param.args[0] as Application
                    try {
                        // 必须保持静态强引用：InputEventReceiver 在 native 层仅持有弱引用，
                        // 若被 GC 回收会导致输入通道无人响应而引发 SystemUI ANR。
                        service = GestureService(app).also { it.start() }
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG: start failed")
                        XposedBridge.log(t)
                    }
                }
            }
        )
    }

    companion object {
        const val TAG = "PinchHome"
        private const val SYSTEMUI = "com.android.systemui"

        @Volatile
        private var started = false

        @JvmStatic
        @Volatile
        private var service: GestureService? = null
    }
}
