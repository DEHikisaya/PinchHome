package com.pinchhome.xposed

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputChannel
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import java.lang.reflect.Method

/**
 * 通过反射访问隐藏 API，兼容 Android 12 (API 31) ~ Android 15 (API 35)。
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object InputCompat {

    fun monitorGestureInput(context: Context, name: String, displayId: Int): Any {
        val im = context.getSystemService(InputManager::class.java)
        findMethod(im.javaClass, "monitorGestureInput", String::class.java, Int::class.javaPrimitiveType!!)
            ?.let { return it.invoke(im, name, displayId)!! }

        val global = inputManagerGlobal()
            ?: throw IllegalStateException("InputManagerGlobal not found")
        val m = findMethod(global.javaClass, "monitorGestureInput", String::class.java, Int::class.javaPrimitiveType!!)
            ?: throw NoSuchMethodException("monitorGestureInput")
        return m.invoke(global, name, displayId)!!
    }

    fun getInputChannel(monitor: Any): InputChannel =
        monitor.javaClass.getMethod("getInputChannel").invoke(monitor) as InputChannel

    fun pilferPointers(monitor: Any) {
        monitor.javaClass.getMethod("pilferPointers").invoke(monitor)
    }

    fun sendKey(context: Context, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        injectKey(context, buildKey(now, now, KeyEvent.ACTION_DOWN, keyCode))
        val up = SystemClock.uptimeMillis()
        injectKey(context, buildKey(now, up, KeyEvent.ACTION_UP, keyCode))
    }

    private fun buildKey(downTime: Long, eventTime: Long, action: Int, keyCode: Int) = KeyEvent(
        downTime, eventTime, action, keyCode, 0, 0,
        KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
        KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY,
        InputDevice.SOURCE_KEYBOARD
    )

    private fun injectKey(context: Context, event: InputEvent) {
        val im = context.getSystemService(InputManager::class.java)
        val sig = arrayOf(InputEvent::class.java, Int::class.javaPrimitiveType!!)
        findMethod(im.javaClass, "injectInputEvent", *sig)?.let {
            it.invoke(im, event, INJECT_MODE_ASYNC)
            return
        }
        val global = inputManagerGlobal() ?: throw IllegalStateException("no InputManagerGlobal")
        val m = findMethod(global.javaClass, "injectInputEvent", *sig)
            ?: throw NoSuchMethodException("injectInputEvent")
        m.invoke(global, event, INJECT_MODE_ASYNC)
    }

    private fun inputManagerGlobal(): Any? = runCatching {
        val cls = Class.forName("android.hardware.input.InputManagerGlobal")
        cls.getMethod("getInstance").invoke(null)
    }.getOrNull()

    private fun findMethod(cls: Class<*>, name: String, vararg params: Class<*>): Method? {
        var c: Class<*>? = cls
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, *params).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
            }
            c = c.superclass
        }
        return null
    }

    private const val INJECT_MODE_ASYNC = 0
}
