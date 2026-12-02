package com.pinchhome

import android.os.Handler
import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot

/**
 * iPadOS 风格多指捏合识别器：
 *  1. 满足手指数后开始跟踪（TRACKING）；
 *  2. 捏合比例 <= startScale 进入 PINCHING：实时回调 (scale, dx, dy) 控制前台真实窗口缩放与跟随移动；
 *  3. 捏合至 <= commitScale 并保持停顿 holdMs：触发 onRecentsReady()（震动反馈 + 呼出后台预览卡片），
 *     此时手势不立即结束，窗口仍跟随手指，直到用户松手时触发 onCommitRecents() 让窗口归位到后台卡片；
 *     若停顿后用户又把手指重新张开超过 startScale，则触发 onRecentsUnready() 取消后台就绪状态；
 *  4. 未进入停顿就绪直接松手：若捏合到位或捏合速度足够快 -> onCommitHome() 飞回桌面图标；否则 -> onCancel() 回弹全屏。
 *  5. 针对电容屏多指紧捏时指尖靠拢合并触点（5->4->3 指）做了平滑重锚定，避免跳变或误判提前抬手。
 */
class PinchDetector(
    private val handler: Handler,
    private val density: Float,
    private val callback: Callback,
) {
    interface Callback {
        /** 开始捏合，(cx, cy) 为此刻多指质心 */
        fun onPinchStart(cx: Float, cy: Float) {}
        /** 捏合进行中：scale 为手指张开比例，(dx, dy) 为质心相对捏合开始时的平滑位移 */
        fun onPinchProgress(scale: Float, dx: Float, dy: Float) {}
        /** 捏合停顿到位：震动提示用户可以松手进入后台，但手指仍在屏幕上 */
        fun onRecentsReady() {}
        /** 停顿就绪后又把手指张开：取消后台就绪 */
        fun onRecentsUnready() {}
        /** 松手：飞回桌面 */
        fun onCommitHome()
        /** 松手：窗口归位进入后台多任务 */
        fun onCommitRecents()
        /** 松手：回弹取消，留在当前应用 */
        fun onCancel() {}
        /** 全部手指离开屏幕，本轮手势彻底结束 */
        fun onGestureEnd() {}
    }

    private enum class State { IDLE, TRACKING, PINCHING, FINISHED }

    @Volatile
    var config: Config = Config()

    val isPinching: Boolean get() = state == State.PINCHING
    val isRecentsReady: Boolean get() = recentsReady

    private var state = State.IDLE
    private var firstDownTime = 0L

    private val trackedIds = IntArray(MAX_POINTERS)
    private var trackedCount = 0

    private var baseline = 0f
    var scale = 1f
        private set

    // 质心位移与重锚定偏移
    private var startCx = 0f
    private var startCy = 0f
    private var curDx = 0f
    private var curDy = 0f

    // 速度估计（缩放比例 / 秒，负数表示向内收缩）
    private var lastScale = 1f
    private var lastTime = 0L
    private var velocity = 0f

    // 手指陆续抬起前瞬间的有效缩放与速度，防止抬手瞬间因手指逐一离开冲淡数据
    private var preLiftScale = 1f
    private var preLiftVelocity = 0f
    private var preLiftTime = 0L

    // 停顿检测锚点
    private var anchorSpread = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var recentsReady = false

    private val holdRunnable = Runnable { onHoldTimeout() }

    fun onTouchEvent(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset(notifyEnd = false)
                firstDownTime = ev.eventTime
            }
            MotionEvent.ACTION_POINTER_DOWN -> onPointerDown(ev)
            MotionEvent.ACTION_MOVE -> onMove(ev)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(ev)
            MotionEvent.ACTION_UP -> {
                if (state == State.PINCHING) finish(commit = true, eventTime = ev.eventTime)
                reset(notifyEnd = true)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (state == State.PINCHING) finish(commit = false, eventTime = ev.eventTime)
                reset(notifyEnd = true)
            }
        }
    }

    private fun onPointerDown(ev: MotionEvent) {
        val cfg = config
        if (!cfg.enabled) return
        when (state) {
            State.IDLE -> if (ev.pointerCount >= cfg.minFingers) {
                if (ev.eventTime - firstDownTime > cfg.landWindowMs) {
                    state = State.FINISHED
                } else {
                    startTracking(ev)
                }
            }
            State.TRACKING -> startTracking(ev)
            State.PINCHING -> {
                // 捏合途中第 5 指补按上屏幕：平滑吸收新手指，保持当前 scale 与 (curDx, curDy) 不跳变
                reanchorPointers(ev, excludeIndex = -1)
            }
            State.FINISHED -> Unit
        }
    }

    private fun startTracking(ev: MotionEvent) {
        trackedCount = minOf(ev.pointerCount, MAX_POINTERS)
        for (i in 0 until trackedCount) trackedIds[i] = ev.getPointerId(i)
        val s = spread(ev)
        if (s < MIN_SPREAD_DP * density) {
            state = State.FINISHED
            return
        }
        baseline = s
        scale = 1f
        lastScale = 1f
        lastTime = ev.eventTime
        velocity = 0f
        preLiftScale = 1f
        preLiftVelocity = 0f
        preLiftTime = ev.eventTime
        state = State.TRACKING
    }

    private fun onMove(ev: MotionEvent) {
        if (state != State.TRACKING && state != State.PINCHING) return
        val s = spread(ev)
        if (s <= 0f) return
        updateScale((s / baseline).coerceIn(0.15f, 1.35f), ev.eventTime)

        val cfg = config
        val cx = centroidX(ev)
        val cy = centroidY(ev)

        if (state == State.TRACKING) {
            if (scale <= cfg.startScale) {
                state = State.PINCHING
                recentsReady = false
                startCx = cx
                startCy = cy
                curDx = 0f
                curDy = 0f
                preLiftScale = scale
                preLiftVelocity = velocity
                preLiftTime = ev.eventTime
                callback.onPinchStart(cx, cy)
                callback.onPinchProgress(scale, 0f, 0f)
                setAnchor(cx, cy, s)
                scheduleHold()
            }
            return
        }

        // PINCHING
        curDx = cx - startCx
        curDy = cy - startCy
        if (trackedCount >= cfg.minFingers - 1) {
            preLiftScale = scale
            preLiftVelocity = velocity
            preLiftTime = ev.eventTime
        }
        callback.onPinchProgress(scale, curDx, curDy)

        if (recentsReady) {
            // 已经震动提示后台就绪后，若用户明显张开手掌超过 startScale，允许反悔取消
            if (scale > cfg.startScale + 0.04f) {
                recentsReady = false
                callback.onRecentsUnready()
                setAnchor(cx, cy, s)
                scheduleHold()
            }
        } else {
            val slop = cfg.holdSlopDp * density
            if (abs(s - anchorSpread) > slop || hypot(cx - anchorX, cy - anchorY) > slop) {
                setAnchor(cx, cy, s)
                scheduleHold()
            }
        }
    }

    private fun onPointerUp(ev: MotionEvent) {
        val upIndex = ev.actionIndex
        val upId = ev.getPointerId(upIndex)
        val remainingTotal = ev.pointerCount - 1

        when (state) {
            State.TRACKING -> {
                if (remainingTotal < config.minFingers) {
                    state = State.FINISHED
                } else {
                    reanchorTracking(ev, upIndex)
                }
            }
            State.PINCHING -> {
                if (!isTracked(upId) && remainingTotal >= 2) return
                // 只要屏幕上还剩至少 3 根手指（或后台已就绪时还剩至少 2 根手指），平滑重锚定而不提前结算，
                // 彻底避免紧捏时两指触点合并导致误触发松手；当整只手真正抬起时，剩余触点会在几十毫秒内降至 < 2。
                val keepAliveMin = if (recentsReady) 2 else 3
                if (remainingTotal >= keepAliveMin && reanchorPointers(ev, excludeIndex = upIndex)) {
                    return
                }
                finish(commit = true, eventTime = ev.eventTime)
            }
            else -> Unit
        }
    }

    /** 在 PINCHING 中平滑重算剩余触点的 baseline 与质心起点，保证 scale 和 (curDx, curDy) 零跳变 */
    private fun reanchorPointers(ev: MotionEvent, excludeIndex: Int): Boolean {
        var count = 0
        for (i in 0 until ev.pointerCount) {
            if (i == excludeIndex) continue
            if (count < MAX_POINTERS) trackedIds[count++] = ev.getPointerId(i)
        }
        if (count < 2) return false
        trackedCount = count
        val newSpread = spread(ev)
        if (newSpread < 8f * density) return false
        baseline = newSpread / scale.coerceAtLeast(0.15f)
        val newCx = centroidX(ev)
        val newCy = centroidY(ev)
        startCx = newCx - curDx
        startCy = newCy - curDy
        setAnchor(newCx, newCy, newSpread)
        return true
    }

    private fun reanchorTracking(ev: MotionEvent, excludeIndex: Int) {
        var count = 0
        for (i in 0 until ev.pointerCount) {
            if (i == excludeIndex) continue
            if (count < MAX_POINTERS) trackedIds[count++] = ev.getPointerId(i)
        }
        trackedCount = count
        val s = spread(ev)
        if (s >= MIN_SPREAD_DP * density) {
            baseline = s
        } else {
            state = State.FINISHED
        }
    }

    private fun finish(commit: Boolean, eventTime: Long) {
        handler.removeCallbacks(holdRunnable)
        state = State.FINISHED
        if (!commit) {
            callback.onCancel()
            return
        }
        if (recentsReady) {
            recentsReady = false
            callback.onCommitRecents()
            return
        }
        val cfg = config
        // 若手指在 120ms 内快速陆续抬起，优先参考抬手前瞬间的有效缩放与速度
        val usePreLift = eventTime - preLiftTime <= 120L
        val effScale = if (usePreLift) minOf(scale, preLiftScale) else scale
        val effVel = if (usePreLift) minOf(velocity, preLiftVelocity) else velocity
        val fastPinch = effVel <= -cfg.flingVelocity && effScale <= cfg.startScale
        if (effScale <= cfg.commitScale || fastPinch) {
            callback.onCommitHome()
        } else {
            callback.onCancel()
        }
    }

    private fun onHoldTimeout() {
        if (state != State.PINCHING || recentsReady) return
        if (scale <= config.commitScale) {
            recentsReady = true
            callback.onRecentsReady()
        } else {
            scheduleHold()
        }
    }

    private fun scheduleHold() {
        handler.removeCallbacks(holdRunnable)
        handler.postDelayed(holdRunnable, config.holdMs.toLong())
    }

    private fun setAnchor(cx: Float, cy: Float, s: Float) {
        anchorSpread = s
        anchorX = cx
        anchorY = cy
    }

    private fun updateScale(newScale: Float, time: Long) {
        val dt = (time - lastTime).coerceAtLeast(1L) / 1000f
        val instant = (newScale - lastScale) / dt
        velocity = velocity * 0.55f + instant * 0.45f
        lastScale = newScale
        lastTime = time
        scale = newScale
    }

    private fun reset(notifyEnd: Boolean) {
        handler.removeCallbacks(holdRunnable)
        val wasActive = state != State.IDLE
        state = State.IDLE
        trackedCount = 0
        scale = 1f
        velocity = 0f
        curDx = 0f
        curDy = 0f
        recentsReady = false
        if (notifyEnd && wasActive) {
            callback.onGestureEnd()
        }
    }

    private fun isTracked(id: Int): Boolean {
        for (i in 0 until trackedCount) if (trackedIds[i] == id) return true
        return false
    }

    /** 被跟踪手指到其质心的平均距离；有手指缺失时返回 -1 */
    private fun spread(ev: MotionEvent): Float {
        if (trackedCount <= 0) return -1f
        var sx = 0f
        var sy = 0f
        for (i in 0 until trackedCount) {
            val idx = ev.findPointerIndex(trackedIds[i])
            if (idx < 0) return -1f
            sx += ev.getX(idx)
            sy += ev.getY(idx)
        }
        val cx = sx / trackedCount
        val cy = sy / trackedCount
        var sum = 0f
        for (i in 0 until trackedCount) {
            val idx = ev.findPointerIndex(trackedIds[i])
            sum += hypot(ev.getX(idx) - cx, ev.getY(idx) - cy)
        }
        return sum / trackedCount
    }

    private fun centroidX(ev: MotionEvent): Float {
        var s = 0f
        var n = 0
        for (i in 0 until trackedCount) {
            val idx = ev.findPointerIndex(trackedIds[i])
            if (idx >= 0) {
                s += ev.getX(idx)
                n++
            }
        }
        return if (n == 0) 0f else s / n
    }

    private fun centroidY(ev: MotionEvent): Float {
        var s = 0f
        var n = 0
        for (i in 0 until trackedCount) {
            val idx = ev.findPointerIndex(trackedIds[i])
            if (idx >= 0) {
                s += ev.getY(idx)
                n++
            }
        }
        return if (n == 0) 0f else s / n
    }

    companion object {
        private const val MAX_POINTERS = 10
        private const val MIN_SPREAD_DP = 25f
    }
}
