package com.pinchhome.xposed

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Service
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.animation.PathInterpolator
import com.pinchhome.BuildConfig
import com.pinchhome.Config
import com.pinchhome.PinchDetector
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.max

/**
 * 注入 Launcher Quickstep（如 ZUXOS 的 com.zui.launcher），直接接管系统原生的手势动画管线：
 *  - TouchInteractionService：复用其全屏 InputMonitor，将多指捏合映射为原生单指手势流；
 *  - AbsSwipeUpHandler + TaskViewSimulator：实时控制真实前台窗口缩放与跟随五指平移（144Hz SurfaceControl）；
 *  - MotionPauseDetector：捏合停顿时触发原生震动反馈并呼出后台卡片预览，松手后窗口平滑归位至后台卡片槽；
 *  - BaseDepthController + BlurUtils：控制过渡期间动态壁纸（Wallpaper Engine）与桌面的实时 GPU 模糊半径。
 */
class QuickstepHook(private val classLoader: ClassLoader) : PinchDetector.Callback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var detector: PinchDetector? = null
    private var serviceInstance: Service? = null

    private var onInputEventMethod: Method? = null
    private var rotationTouchHelperField: Field? = null
    private var inputMonitorCompatField: Field? = null
    private var overviewObserverField: Field? = null

    private var applyScrollAndTransformMethod: Method? = null
    private var getRemoteSimulatorsMethod: Method? = null
    private var getMotionPauseListenerMethod: Method? = null
    private var transitionDragLengthField: Field? = null

    private val prefs: XSharedPreferences? = runCatching {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Config.PREFS_NAME).apply { makeWorldReadable() }
    }.getOrNull()

    private var config = Config()

    // 手势驱动状态（均在主线程访问）
    private var reentrant = false
    private var passthroughBottomSwipe = false
    private var suppressRawEvents = false
    private var drivingQuickstep = false
    private var launcherForegroundMode = false
    private var startedInOverview = false

    private var activeHandler: Any? = null
    private var pauseListener: Any? = null

    private var screenW = 1904f
    private var screenH = 3040f
    private var synStartX = 952f
    private var synStartY = 3030f
    private var synDownTime = 0L
    private var lastSynTime = 0L
    private var lastSynY = 0f

    // 真实窗口附加平移与紧捏附加缩放
    private var hasTransformOverride = false
    private var curTx = 0f
    private var curTy = 0f
    private var curExtraScale = 1f
    private var settleAnimator: ValueAnimator? = null
    private var onPinchCancelAnimating = false
    private var lastCancelDurationMs = 350L
    private val naturalReturnInterpolator = PathInterpolator(0.18f, 0.90f, 0.25f, 1.0f)

    @Volatile
    private var blurOverrideActive = false
    private val clearBlurRunnable = Runnable { blurOverrideActive = false }

    fun install() {
        val tisCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.TouchInteractionService", classLoader
        ) ?: run {
            log("TouchInteractionService not found in classLoader")
            return
        }

        // 按参数签名动态定位 onInputEvent(InputEvent)，不依赖混淆方法名（如 h0）
        val inputMethod = tisCls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterTypes.size == 1 &&
                m.parameterTypes[0] == InputEvent::class.java
        }?.apply { isAccessible = true }

        if (inputMethod == null) {
            log("TouchInteractionService(InputEvent) method not found")
            return
        }
        onInputEventMethod = inputMethod

        rotationTouchHelperField = findFieldByTypeName(tisCls, "com.android.quickstep.RotationTouchHelper")
        inputMonitorCompatField = findFieldByTypeName(tisCls, "com.android.systemui.shared.system.InputMonitorCompat")
        overviewObserverField = findFieldByTypeName(tisCls, "com.android.quickstep.OverviewComponentObserver")

        XposedHelpers.findAndHookMethod(tisCls, "onCreate", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val srv = param.thisObject as Service
                serviceInstance = srv
                reloadConfig(force = true)
                detector = PinchDetector(
                    mainHandler,
                    srv.resources.displayMetrics.density,
                    this@QuickstepHook
                ).also { it.config = config }
                log("TouchInteractionService ready, native Quickstep pinch active")
            }
        })

        XposedBridge.hookMethod(inputMethod, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (reentrant) return
                val ev = param.args[0] as? MotionEvent ?: return
                if (!ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
                val tis = param.thisObject as Service
                serviceInstance = tis
                handleRawTouch(tis, ev, param)
            }
        })

        hookSwipeUpHandler()
        hookMotionPauseDetector()
        hookDepthAndBlur()
        hookImmersiveAndGameBypass()
    }

    private fun handleRawTouch(tis: Service, ev: MotionEvent, param: XC_MethodHook.MethodHookParam) {
        val det = detector ?: PinchDetector(
            mainHandler, tis.resources.displayMetrics.density, this
        ).also { detector = it; it.config = config }

        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            reloadConfig(force = false)
            det.config = config
            suppressRawEvents = false

            if (!config.enabled || isInBottomSwipeRegion(tis, ev)) {
                passthroughBottomSwipe = true
                return
            }
            passthroughBottomSwipe = false
            det.onTouchEvent(ev)
            // 让原始方法正常收到屏幕中部的 ACTION_DOWN（它会置为 NO_OP consumer 并做好清理）
            return
        }

        if (passthroughBottomSwipe) return

        det.onTouchEvent(ev)
        if (suppressRawEvents) {
            // 已经开始用合成单指事件驱动 Quickstep，屏蔽原始 4/5 指事件以防干扰 VelocityTracker
            param.result = null
        }
    }

    // ---------------- PinchDetector.Callback ----------------

    override fun onPinchStart(cx: Float, cy: Float) {
        val tis = serviceInstance ?: return
        suppressRawEvents = true

        // 判断当前是否已经在桌面或最近任务界面
        val launcherState = inspectLauncherState(tis)
        if (launcherState.isResumed) {
            launcherForegroundMode = true
            startedInOverview = launcherState.inOverview
            drivingQuickstep = false
            pilferDirectly(tis)
            return
        }

        launcherForegroundMode = false
        drivingQuickstep = true
        onPinchCancelAnimating = false
        activeHandler = null
        pauseListener = null

        settleAnimator?.cancel()
        settleAnimator = null
        curTx = 0f
        curTy = 0f
        curExtraScale = 1f
        hasTransformOverride = true

        mainHandler.removeCallbacks(clearBlurRunnable)
        blurOverrideActive = true

        val bounds = tis.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        screenW = bounds.width().toFloat().coerceAtLeast(400f)
        screenH = bounds.height().toFloat().coerceAtLeast(400f)

        // 选取底部手势区正中央，避开左右底角的语音助手与手写笔热区
        synStartX = screenW * 0.5f
        synStartY = screenH - 10f

        val now = SystemClock.uptimeMillis()
        synDownTime = now
        lastSynTime = now
        lastSynY = synStartY

        // 1. 注入合成 ACTION_DOWN 激活 OtherActivityInputConsumer 与 RecentsAnimation
        dispatchSynthetic(tis, MotionEvent.ACTION_DOWN, synStartX, synStartY, now)
        // 2. 紧接着纯垂直上移刚好跨过 touchSlop (约 24px)，使系统立即 pilferPointers 拦截应用触摸，同时初始窗口保持 ~99.5% 大小不突变
        val slopPx = android.view.ViewConfiguration.get(tis).scaledTouchSlop.toFloat()
        val firstY = synStartY - (slopPx + 3f)
        lastSynTime = now + 2L
        lastSynY = firstY
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, firstY, lastSynTime)
    }

    override fun onPinchProgress(scale: Float, dx: Float, dy: Float) {
        if (!drivingQuickstep) return
        val tis = serviceInstance ?: return
        val cfg = config

        val slopPx = android.view.ViewConfiguration.get(tis).scaledTouchSlop.toFloat()
        val dragLen = getTransitionDragLength()
        val shift = cfg.quickstepShiftFor(scale)
        // OtherActivityInputConsumer 内部位移 = (synY - synStartY) + slopPx，补偿 slopPx 使 shift 从 0 平滑起步
        val upwardDisp = slopPx + shift * dragLen
        val targetY = (synStartY - upwardDisp).coerceIn(80f, synStartY - 4f)

        curExtraScale = cfg.extraCarouselScaleFor(scale)

        if (cfg.followFingers) {
            curTx = dx * cfg.followFactor
            curTy = dy * cfg.followFactor
        } else {
            curTx = 0f
            curTy = 0f
        }
        hasTransformOverride = true

        val now = max(SystemClock.uptimeMillis(), lastSynTime + 1L)
        lastSynTime = now
        lastSynY = targetY
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, targetY, now)

        // 即使捏合比例不变、仅五指左右平移时，也强制刷新一次窗口矩阵保证 144Hz 跟手
        activeHandler?.let { h ->
            runCatching { applyScrollAndTransformMethod?.invoke(h) }
        }
    }

    override fun onRecentsReady() {
        log("gesture -> RECENTS READY (paused, waiting for release)")
        if (launcherForegroundMode) {
            val tis = serviceInstance ?: return
            if (!startedInOverview) {
                vibrateFallback(tis)
                invokeOverviewCommand(tis, TYPE_SHOW)
            }
            return
        }
        if (!drivingQuickstep) return
        val h = activeHandler ?: return
        try {
            val listener = pauseListener ?: getMotionPauseListenerMethod?.invoke(h)?.also { pauseListener = it }
            if (listener != null) {
                // 触发系统原生悬停震动反馈，并呼出两侧后台任务卡片预览
                XposedHelpers.callMethod(listener, "onMotionPauseDetected")
                XposedHelpers.callMethod(listener, "onMotionPauseChanged", true)
            } else {
                serviceInstance?.let { vibrateFallback(it) }
            }
        } catch (t: Throwable) {
            log("onRecentsReady error: $t")
            serviceInstance?.let { vibrateFallback(it) }
        }
    }

    override fun onRecentsUnready() {
        if (!drivingQuickstep) return
        pauseListener?.let {
            runCatching { XposedHelpers.callMethod(it, "onMotionPauseChanged", false) }
        }
    }

    override fun onCommitRecents() {
        log("gesture -> COMMIT RECENTS (release to overview card)")
        if (launcherForegroundMode) {
            launcherForegroundMode = false
            return
        }
        val tis = serviceInstance
        if (!drivingQuickstep || tis == null) {
            cleanupTransformImmediate()
            return
        }

        // 确保处于暂停态，且落点高度位于标准后台卡片区间（避免触发 ZUXOS 超长上滑回桌面）
        val h = activeHandler
        if (h != null) {
            runCatching {
                val listener = pauseListener ?: getMotionPauseListenerMethod?.invoke(h)?.also { pauseListener = it }
                if (listener != null) XposedHelpers.callMethod(listener, "onMotionPauseChanged", true)
            }
        }
        val dragLen = getTransitionDragLength()
        val settleY = max(lastSynY, synStartY - dragLen * 1.15f)

        // 先平滑把五指偏移收回到后台卡片中心槽位，再以零速度抬起触发 GestureEndTarget.RECENTS
        animateTransformToRest(h, durationMs = 340L)

        var t = max(SystemClock.uptimeMillis(), lastSynTime + 16L)
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, settleY, t)
        t += 28L
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, settleY, t)
        t += 16L
        dispatchSynthetic(tis, MotionEvent.ACTION_UP, synStartX, settleY, t)

        drivingQuickstep = false
        mainHandler.postDelayed(clearBlurRunnable, 700L)
    }

    override fun onCommitHome() {
        log("gesture -> COMMIT HOME")
        if (launcherForegroundMode) {
            val tis = serviceInstance
            if (startedInOverview && tis != null) {
                vibrateClick(tis)
                invokeOverviewCommand(tis, TYPE_HOME)
            }
            launcherForegroundMode = false
            return
        }
        val tis = serviceInstance
        if (!drivingQuickstep || tis == null) {
            cleanupTransformImmediate()
            return
        }

        pauseListener?.let {
            runCatching { XposedHelpers.callMethod(it, "onMotionPauseChanged", false) }
        }
        vibrateClick(tis)

        // 注入微位移高速上滑脉冲（仅 32px 位移避免松手瞬间跳变，但具备充足向上速度 -5.3 px/ms 触发 HOME 弹簧）
        var t = max(SystemClock.uptimeMillis(), lastSynTime + 3L)
        var y = lastSynY
        repeat(2) {
            t += 3L
            y = (y - 16f).coerceAtLeast(40f)
            dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, y, t)
        }
        t += 2L
        // ACTION_UP 同步执行 createWindowAnimationToHome 时会直接读取当前带 (curTx, curTy) 偏移的窗口位置作为起点，无缝衔接！
        dispatchSynthetic(tis, MotionEvent.ACTION_UP, synStartX, y, t)

        drivingQuickstep = false
        resetSimulatorsTransform(activeHandler)
        cleanupTransformImmediate()
        mainHandler.postDelayed(clearBlurRunnable, 650L)
    }

    override fun onCancel() {
        log("gesture -> CANCEL (smooth spring back to app)")
        if (launcherForegroundMode) {
            launcherForegroundMode = false
            return
        }
        val tis = serviceInstance
        if (!drivingQuickstep || tis == null) {
            cleanupTransformImmediate()
            return
        }

        pauseListener?.let {
            runCatching { XposedHelpers.callMethod(it, "onMotionPauseChanged", false) }
        }
        val h = activeHandler
        val dragLen = getTransitionDragLength().coerceAtLeast(200f)
        val curProgress = ((synStartY - lastSynY) / dragLen).coerceIn(0.05f, 1.2f)
        // 根据当前缩小程度自适应回弹时长（280ms ~ 410ms），消除突兀闪回
        val dur = (270L + (curProgress * 130f).toLong()).coerceIn(280L, 420L)
        lastCancelDurationMs = dur
        onPinchCancelAnimating = true

        animateTransformToRest(h, durationMs = dur)

        // 仅注入 2px 微小向下非抛掷位移（零视觉跳变，vy ≈ +0.04 px/ms >= 0 -> 必走 GestureEndTarget.LAST_TASK）
        var t = max(SystemClock.uptimeMillis(), lastSynTime + 16L)
        val y1 = (lastSynY + 1f).coerceAtMost(synStartY)
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, y1, t)
        t += 24L
        val y2 = (y1 + 1f).coerceAtMost(synStartY)
        dispatchSynthetic(tis, MotionEvent.ACTION_MOVE, synStartX, y2, t)
        t += 12L
        dispatchSynthetic(tis, MotionEvent.ACTION_UP, synStartX, y2, t)

        drivingQuickstep = false
        mainHandler.postDelayed(clearBlurRunnable, dur + 80L)
    }

    override fun onGestureEnd() {
        suppressRawEvents = false
        launcherForegroundMode = false
    }

    // ---------------- 子系统 Hook ----------------

    private fun hookSwipeUpHandler() {
        val swipeLogicCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.SwipeUpAnimationLogic", classLoader
        )
        val absHandlerCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.AbsSwipeUpHandler", classLoader
        ) ?: return

        if (swipeLogicCls != null) {
            transitionDragLengthField = runCatching {
                swipeLogicCls.getDeclaredField("mTransitionDragLength").apply { isAccessible = true }
            }.getOrNull()
            getRemoteSimulatorsMethod = runCatching {
                swipeLogicCls.getDeclaredMethod("getRemoteTaskViewSimulators").apply { isAccessible = true }
            }.getOrNull()
        }

        applyScrollAndTransformMethod = runCatching {
            absHandlerCls.getDeclaredMethod("applyScrollAndTransform").apply { isAccessible = true }
        }.getOrNull()
        getMotionPauseListenerMethod = runCatching {
            absHandlerCls.getMethod("getMotionPauseListener").apply { isAccessible = true }
        }.getOrNull()

        XposedBridge.hookAllConstructors(absHandlerCls, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (drivingQuickstep) {
                    activeHandler = param.thisObject
                    pauseListener = null
                }
            }
        })

        applyScrollAndTransformMethod?.let { m ->
            XposedBridge.hookMethod(m, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!hasTransformOverride) return
                    if (activeHandler != null && param.thisObject !== activeHandler) return
                    applySimulatorsTransform(param.thisObject, curTx, curTy, curExtraScale)
                }
            })
        }

        runCatching {
            val hapticMethod = absHandlerCls.getDeclaredMethod("performHapticFeedback").apply { isAccessible = true }
            XposedBridge.hookMethod(hapticMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (drivingQuickstep && !config.vibrate) {
                        param.result = null
                    }
                }
            })
        }

        // 接管 animateToProgressInternal (K0)：在取消回弹至当前应用 (LAST_TASK) 时替换为自然阻尼回弹曲线与合适时长
        runCatching {
            val animMethod = absHandlerCls.declaredMethods.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 6 &&
                    p[0] == java.lang.Float.TYPE &&
                    p[1] == java.lang.Float.TYPE &&
                    p[2] == java.lang.Long.TYPE &&
                    android.view.animation.Interpolator::class.java.isAssignableFrom(p[3]) &&
                    p[4].name.endsWith("GestureEndTarget")
            }?.apply { isAccessible = true }
            if (animMethod != null) {
                XposedBridge.hookMethod(animMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val endTarget = param.args[4] as? Enum<*> ?: return
                        if (endTarget.name == "LAST_TASK" && (onPinchCancelAnimating || hasTransformOverride)) {
                            onPinchCancelAnimating = false
                            param.args[2] = lastCancelDurationMs
                            param.args[3] = naturalReturnInterpolator
                        }
                    }
                })
            }
        }
    }

    private fun hookMotionPauseDetector() {
        val mpdCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.util.MotionPauseDetector", classLoader
        ) ?: return
        // 在捏合接管期间屏蔽单指自动暂停检测，完全交由我们的多指停顿检测器精准控制
        XposedBridge.hookAllMethods(mpdCls, "addPosition", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (drivingQuickstep && activeHandler != null) {
                    param.result = null
                }
            }
        })
    }

    /**
     * 解决全屏游戏 / 沉浸式视频下需先滑出顶部状态栏才能触发手势的问题：
     *  - 全屏隐藏状态栏/导航栏时 mSystemUiStateFlags 带有 SYSUI_STATE_NAV_BAR_HIDDEN (0x2) 且无 ALLOW_GESTURE (0x20000)，
     *    系统为防止单指边缘误触会让 canStartSystemGesture() 返回 false；
     *  - 联想游戏模式（GamemodeUtilEx.isEnterGameMode()）也会拦截首次上滑；
     *  - 这里仅在我们的多指捏合合成事件重入期间（reentrant && drivingQuickstep）放行，
     *    既让四/五指捏合在游戏里一次直接成功，又完整保留游戏底部单指边缘防误触！
     */
    private fun hookImmersiveAndGameBypass() {
        val radsCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.RecentsAnimationDeviceState", classLoader
        )
        if (radsCls != null) {
            runCatching {
                val trackpadMethod = radsCls.getDeclaredMethod("canStartTrackpadGesture").apply { isAccessible = true }
                XposedHelpers.findAndHookMethod(radsCls, "canStartSystemGesture", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (reentrant && drivingQuickstep && config.allowInImmersiveGame) {
                            // 复用触控板多指手势判定：仍然检查锁屏/下拉通知栏/屏幕固定，但忽略全屏隐藏状态栏标志
                            param.result = runCatching {
                                trackpadMethod.invoke(param.thisObject) as Boolean
                            }.getOrDefault(true)
                        }
                    }
                })
            }
            runCatching {
                XposedHelpers.findAndHookMethod(
                    radsCls, "isInExclusionRegion", MotionEvent::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (reentrant && drivingQuickstep && config.allowInImmersiveGame) {
                                param.result = false
                            }
                        }
                    }
                )
            }
        }

        val gameCls = XposedHelpers.findClassIfExists(
            "com.android.systemui.shared.gamemode.GamemodeUtilEx", classLoader
        )
        if (gameCls != null) {
            runCatching {
                XposedHelpers.findAndHookMethod(gameCls, "isEnterGameMode", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (reentrant && drivingQuickstep && config.allowInImmersiveGame) {
                            param.result = false
                        }
                    }
                })
            }
        }

        val rthCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.RotationTouchHelper", classLoader
        )
        if (rthCls != null) {
            runCatching {
                XposedHelpers.findAndHookMethod(
                    rthCls, "isInSwipeUpTouchRegion", MotionEvent::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (reentrant && drivingQuickstep && config.allowInImmersiveGame) {
                                param.result = true
                            }
                        }
                    }
                )
            }
            runCatching {
                XposedHelpers.findAndHookMethod(
                    rthCls, "isAvoidTouchRegion", MotionEvent::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (reentrant && drivingQuickstep && config.allowInImmersiveGame) {
                                param.result = false
                            }
                        }
                    }
                )
            }
        }
    }

    private fun hookDepthAndBlur() {
        val baseDepthCls = XposedHelpers.findClassIfExists(
            "com.android.quickstep.util.BaseDepthController", classLoader
        )
        val blurUtilsCls = XposedHelpers.findClassIfExists(
            "com.zui.launcher.blur.BlurUtils", classLoader
        )

        if (blurUtilsCls != null) {
            runCatching {
                XposedHelpers.findAndHookMethod(blurUtilsCls, "isShowDesktopBlur", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (config.enabled && blurOverrideActive) {
                            param.result = config.blurRadius > 0
                        }
                    }
                })
            }
        }

        if (baseDepthCls != null) {
            val maxBlurField = runCatching {
                baseDepthCls.getDeclaredField("mMaxBlurRadius").apply { isAccessible = true }
            }.getOrNull()
            val crossBlurField = runCatching {
                baseDepthCls.getDeclaredField("mCrossWindowBlursEnabled").apply { isAccessible = true }
            }.getOrNull()

            runCatching {
                val applyMethod = baseDepthCls.getDeclaredMethod("applyDepthAndBlur").apply { isAccessible = true }
                XposedBridge.hookMethod(applyMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!config.enabled) return
                        val obj = param.thisObject
                        val r = config.blurRadius.coerceIn(0, 200)
                        maxBlurField?.setInt(obj, r)
                        if (blurOverrideActive) {
                            crossBlurField?.setBoolean(obj, r > 0)
                        }
                    }
                })
            }
        }
    }

    // ---------------- 工具方法 ----------------

    private fun applySimulatorsTransform(handler: Any, tx: Float, ty: Float, extraScale: Float) {
        val sims = runCatching { getRemoteSimulatorsMethod?.invoke(handler) as? Array<*> }.getOrNull() ?: return
        for (sim in sims) {
            if (sim == null) continue
            runCatching {
                val (pOffset, sOffset) = mapScreenDeltaToSimulatorAxes(sim, tx, ty)
                val pFloat = XposedHelpers.getObjectField(sim, "taskPrimaryTranslation")
                val sFloat = XposedHelpers.getObjectField(sim, "taskSecondaryTranslation")
                val cScale = XposedHelpers.getObjectField(sim, "carouselScale")
                XposedHelpers.setFloatField(pFloat, "value", pOffset)
                XposedHelpers.setFloatField(sFloat, "value", sOffset)
                XposedHelpers.setFloatField(cScale, "value", extraScale)
            }
        }
    }

    private fun resetSimulatorsTransform(handler: Any?) {
        if (handler == null) return
        applySimulatorsTransform(handler, 0f, 0f, 1f)
    }

    /** 将屏幕坐标系下的 (dx, dy) 转换到 TaskViewSimulator 的 (primary, secondary) 轴，适配旋转场景 */
    private fun mapScreenDeltaToSimulatorAxes(sim: Any, dx: Float, dy: Float): Pair<Float, Float> {
        return try {
            val state = XposedHelpers.callMethod(sim, "getOrientationState")
            val touchRot = XposedHelpers.callMethod(state, "getTouchRotation") as Int
            val recentsRot = XposedHelpers.callMethod(state, "getRecentsActivityRotation") as Int
            when ((touchRot - recentsRot + 4) % 4) {
                1 -> -dy to dx
                2 -> -dx to -dy
                3 -> dy to -dx
                else -> dx to dy
            }
        } catch (_: Throwable) {
            dx to dy
        }
    }

    private fun animateTransformToRest(handler: Any?, durationMs: Long) {
        settleAnimator?.cancel()
        val startTx = curTx
        val startTy = curTy
        val startScale = curExtraScale
        if (startTx == 0f && startTy == 0f && startScale == 1f) {
            cleanupTransformImmediate()
            return
        }
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = naturalReturnInterpolator
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                curTx = startTx * (1f - f)
                curTy = startTy * (1f - f)
                curExtraScale = startScale + (1f - startScale) * f
                if (handler != null) {
                    runCatching { applyScrollAndTransformMethod?.invoke(handler) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (settleAnimator === animation) {
                        settleAnimator = null
                        resetSimulatorsTransform(handler)
                        cleanupTransformImmediate()
                    }
                }
            })
        }
        settleAnimator = anim
        anim.start()
    }

    private fun cleanupTransformImmediate() {
        curTx = 0f
        curTy = 0f
        curExtraScale = 1f
        hasTransformOverride = false
    }

    private fun dispatchSynthetic(tis: Service, action: Int, x: Float, y: Float, eventTime: Long) {
        val m = onInputEventMethod ?: return
        val ev = MotionEvent.obtain(synDownTime, eventTime, action, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        reentrant = true
        try {
            m.invoke(tis, ev)
        } catch (t: Throwable) {
            log("dispatchSynthetic($action) error: $t")
        } finally {
            reentrant = false
            ev.recycle()
        }
    }

    private fun getTransitionDragLength(): Float {
        val h = activeHandler
        if (h != null && transitionDragLengthField != null) {
            val len = runCatching { transitionDragLengthField!!.getInt(h) }.getOrDefault(0)
            if (len > 60) return len.toFloat()
        }
        return screenH * 0.42f
    }

    private fun isInBottomSwipeRegion(tis: Service, ev: MotionEvent): Boolean = runCatching {
        val helper = rotationTouchHelperField?.get(tis) ?: return false
        XposedHelpers.callMethod(helper, "isInSwipeUpTouchRegion", ev) as Boolean
    }.getOrDefault(false)

    private fun pilferDirectly(tis: Service) {
        runCatching {
            val monitor = inputMonitorCompatField?.get(tis) ?: return
            XposedHelpers.callMethod(monitor, "pilferPointers")
        }
    }

    private data class LauncherUiState(val isResumed: Boolean, val inOverview: Boolean)

    private fun inspectLauncherState(tis: Service): LauncherUiState {
        return try {
            val obs = overviewObserverField?.get(tis) ?: return LauncherUiState(false, false)
            val containerIf = runCatching { XposedHelpers.callMethod(obs, "getContainerInterface") }.getOrNull()
                ?: runCatching { XposedHelpers.callMethod(obs, "getActivityInterface") }.getOrNull()
                ?: return LauncherUiState(false, false)
            val resumed = XposedHelpers.callMethod(containerIf, "isResumed") as? Boolean ?: false
            if (!resumed) return LauncherUiState(false, false)
            val inOverview = runCatching {
                val created = XposedHelpers.callMethod(containerIf, "getCreatedContainer")
                    ?: XposedHelpers.callMethod(containerIf, "getCreatedActivity")
                if (created != null) {
                    val overviewState = XposedHelpers.getStaticObjectField(
                        XposedHelpers.findClass("com.android.launcher3.LauncherState", classLoader),
                        "OVERVIEW"
                    )
                    XposedHelpers.callMethod(created, "isInState", overviewState) as? Boolean ?: false
                } else false
            }.getOrDefault(false)
            LauncherUiState(isResumed = true, inOverview = inOverview)
        } catch (_: Throwable) {
            LauncherUiState(false, false)
        }
    }

    private fun invokeOverviewCommand(tis: Service, type: Int) {
        runCatching {
            val helper = XposedHelpers.callMethod(tis, "getOverviewCommandHelper")
            XposedHelpers.callMethod(helper, "addCommand", type)
        }.onFailure { log("invokeOverviewCommand($type) failed: $it") }
    }

    private fun vibrateFallback(ctx: Context) {
        if (!config.vibrate) return
        runCatching {
            ctx.getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        }
    }

    private fun vibrateClick(ctx: Context) {
        if (!config.vibrate) return
        runCatching {
            ctx.getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        }
    }

    private fun reloadConfig(force: Boolean) {
        val p = prefs ?: return
        runCatching {
            if (force || p.hasFileChanged()) {
                p.reload()
                config = Config.load(p)
            }
        }
    }

    private fun findFieldByTypeName(cls: Class<*>, typeName: String): Field? {
        var c: Class<*>? = cls
        while (c != null) {
            c.declaredFields.firstOrNull { it.type.name == typeName }?.let {
                it.isAccessible = true
                return it
            }
            c = c.superclass
        }
        return null
    }

    private fun log(msg: String) = XposedBridge.log("${HookEntry.TAG}: $msg")

    companion object {
        private const val TYPE_SHOW = 1
        private const val TYPE_HOME = 5
    }
}
