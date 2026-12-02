package com.pinchhome.xposed

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Display
import android.view.InputChannel
import android.view.InputDevice
import android.view.InputEvent
import android.view.InputEventReceiver
import android.view.KeyEvent
import android.view.MotionEvent
import com.pinchhome.BuildConfig
import com.pinchhome.Config
import com.pinchhome.PinchDetector
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge

/** 运行在 SystemUI 进程中的通用手势服务 */
class GestureService(private val context: Context) : PinchDetector.Callback {

    private val thread = HandlerThread("PinchHome", Process.THREAD_PRIORITY_URGENT_DISPLAY)
    private lateinit var handler: Handler
    private lateinit var detector: PinchDetector

    private var monitor: Any? = null
    /** 强引用保持 InputEventReceiver 不被回收 */
    @Suppress("unused")
    private var receiver: Receiver? = null
    private var pilfered = false
    private var recentsAlreadyTriggered = false

    private val prefs: XSharedPreferences? = runCatching {
        XSharedPreferences(BuildConfig.APPLICATION_ID, Config.PREFS_NAME).apply { makeWorldReadable() }
    }.getOrNull()

    private val vibrator: Vibrator? by lazy { context.getSystemService(Vibrator::class.java) }

    fun start() {
        thread.start()
        handler = Handler(thread.looper)
        detector = PinchDetector(handler, context.resources.displayMetrics.density, this)
        handler.post {
            try {
                reloadConfig(force = true)
                register()
            } catch (t: Throwable) {
                log("register failed: $t")
                XposedBridge.log(t)
            }
        }
    }

    private fun register() {
        val m = InputCompat.monitorGestureInput(context, "pinch-home", Display.DEFAULT_DISPLAY)
        monitor = m
        receiver = Receiver(InputCompat.getInputChannel(m))
        log("input monitor registered, config=${detector.config}")
    }

    private fun reloadConfig(force: Boolean = false) {
        val p = prefs ?: return
        try {
            if (force || p.hasFileChanged()) {
                p.reload()
                detector.config = Config.load(p)
            }
        } catch (t: Throwable) {
            log("load config failed: $t")
        }
    }

    private inner class Receiver(channel: InputChannel) : InputEventReceiver(channel, thread.looper) {
        override fun onInputEvent(event: InputEvent) {
            try {
                if (event is MotionEvent && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        pilfered = false
                        recentsAlreadyTriggered = false
                        reloadConfig()
                    }
                    detector.onTouchEvent(event)
                }
            } catch (t: Throwable) {
                log("onInputEvent error: $t")
            } finally {
                finishInputEvent(event, false)
            }
        }
    }

    override fun onPinchStart(cx: Float, cy: Float) {
        val m = monitor ?: return
        if (!pilfered) {
            pilfered = true
            runCatching { InputCompat.pilferPointers(m) }.onFailure { log("pilfer failed: $it") }
        }
    }

    override fun onRecentsReady() {
        haptic(VibrationEffect.EFFECT_HEAVY_CLICK)
        if (!detector.config.releaseToRecents && !recentsAlreadyTriggered) {
            recentsAlreadyTriggered = true
            log("gesture -> RECENTS (immediate)")
            sendKey(KeyEvent.KEYCODE_APP_SWITCH)
        }
    }

    override fun onCommitRecents() {
        if (!recentsAlreadyTriggered) {
            recentsAlreadyTriggered = true
            log("gesture -> RECENTS (on release)")
            sendKey(KeyEvent.KEYCODE_APP_SWITCH)
        }
    }

    override fun onCommitHome() {
        log("gesture -> HOME")
        haptic(VibrationEffect.EFFECT_CLICK)
        sendKey(KeyEvent.KEYCODE_HOME)
    }

    private fun sendKey(code: Int) {
        try {
            InputCompat.sendKey(context, code)
        } catch (t: Throwable) {
            log("inject key $code failed: $t")
        }
    }

    private fun haptic(effect: Int) {
        if (!detector.config.vibrate) return
        runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(effect)) }
    }

    private fun log(msg: String) = XposedBridge.log("${HookEntry.TAG}: $msg")
}
