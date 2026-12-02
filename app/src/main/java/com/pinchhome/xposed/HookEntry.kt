package com.pinchhome.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * LSPosed 入口。
 *
 * 新版架构直接注入系统桌面（如 ZUXOS 的 com.zui.launcher）的 Quickstep 服务，
 * 驱动真实的系统窗口动画、Wallpaper Engine 动态壁纸与跨窗口实时模糊；
 * 若用户旧作用域中仍勾选了 com.android.systemui，自动跳过，彻底杜绝 SystemUI 无响应风险。
 */
class HookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName
        if (pkg == BuildConfigPkg || pkg == "android" || pkg == "com.android.systemui") {
            return
        }
        // 只在主进程中挂载 TouchInteractionService
        if (lpparam.processName != pkg) return

        val tisClass = XposedHelpers.findClassIfExists(
            "com.android.quickstep.TouchInteractionService",
            lpparam.classLoader
        ) ?: return

        if (quickstepHook != null) return
        XposedBridge.log("$TAG: installing Quickstep pinch hook into $pkg (${tisClass.name})")
        try {
            quickstepHook = QuickstepHook(lpparam.classLoader).also { it.install() }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: install failed in $pkg")
            XposedBridge.log(t)
        }
    }

    companion object {
        const val TAG = "PinchHome"
        private const val BuildConfigPkg = "com.pinchhome"

        /** 强引用保持 Hook 控制器常驻 */
        @JvmStatic
        @Volatile
        private var quickstepHook: QuickstepHook? = null
    }
}
