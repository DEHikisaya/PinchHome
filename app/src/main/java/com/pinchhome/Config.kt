package com.pinchhome

import android.content.SharedPreferences
import kotlin.math.pow

/** 手势参数，模块进程（Launcher Quickstep）与设置界面共用。 */
data class Config(
    val enabled: Boolean = true,
    /** 最少手指数：4 = 四指或五指都可触发；5 = 仅五指 */
    val minFingers: Int = 4,
    /** 手指平均张开距离缩小到初始的该比例时，判定为开始捏合并接管系统窗口动画 */
    val startScale: Float = 0.90f,
    /** 松手回桌面 / 停顿进后台所需的捏合比例阈值 */
    val commitScale: Float = 0.72f,
    /** 捏合后停顿多久（毫秒）震动提示可松手进入后台 */
    val holdMs: Int = 300,
    /** 停顿判定允许的抖动范围（dp） */
    val holdSlopDp: Int = 14,
    /** 从第一根手指按下到满足手指数的最长时间（毫秒），避免误触 */
    val landWindowMs: Int = 600,
    /** 快速捏合速度阈值（缩放比例/秒），快速捏合即使幅度未达 commitScale 也返回桌面 */
    val flingVelocity: Float = 1.4f,
    val vibrate: Boolean = true,
    /** 全屏游戏/视频隐藏状态栏时允许直接捏合触发，无需先从底部滑出状态栏 */
    val allowInImmersiveGame: Boolean = true,

    // ---------------- 原生窗口动画与壁纸模糊 ----------------
    /** 窗口缩小速度（默认 0.75× 温和跟手；调小则捏很大幅度才缓慢缩小，调大则轻捏即缩小） */
    val shrinkSpeed: Float = 0.75f,
    /** 轻捏缓动阻尼指数（1.0 = 线性；>1.0 时前段轻捏变化平缓，越往紧捏才明显缩小） */
    val shrinkCurve: Float = 1.3f,
    /** 捏合过程中窗口允许缩小的最小比例（默认 52% 对齐后台卡片大小，调高可限制过度缩小） */
    val minWindowScale: Float = 0.52f,
    /** 窗口是否跟随多指整体平移 */
    val followFingers: Boolean = true,
    /** 跟随移动的比例（1.0 = 与手指质心 1:1 同步移动） */
    val followFactor: Float = 1.0f,
    /** 过渡期间动态壁纸 / 桌面跨窗口实时模糊半径（像素，0 = 不模糊） */
    val blurRadius: Int = 60,
) {
    /**
     * 将手指捏合比例映射为目标窗口大小比例（1.0 = 全屏，minWindowScale = 最小尺寸），
     * 与触发阈值 commitScale 解耦，避免轻轻一捏就骤然变小。
     */
    fun targetWindowScaleFor(fingerScale: Float): Float {
        if (fingerScale >= startScale) return 1f
        // 从 startScale（例如 0.90）捏到满程（约 0.25，跨度 0.65）归一化为 0..1
        val fullSpan = (startScale - 0.25f).coerceAtLeast(0.20f)
        val normalized = ((startScale - fingerScale) / fullSpan).coerceIn(0f, 1.5f)
        val curved = normalized.pow(shrinkCurve.coerceIn(0.6f, 2.5f))
        // shrinkSpeed = 1.0 时捏满全程刚好缩到 50%；默认 0.75 更柔和
        val scaleDrop = curved * 0.52f * shrinkSpeed.coerceIn(0.15f, 3.0f)
        return (1f - scaleDrop).coerceIn(minWindowScale.coerceIn(0.20f, 0.90f), 1f)
    }

    /**
     * 将目标窗口比例换算为 Quickstep 的上滑进度 shift：
     * Quickstep 中 shift = 0 对应 100% 全屏，shift = 1.0 对应约 52% 后台卡片尺寸。
     */
    fun quickstepShiftFor(fingerScale: Float): Float {
        val targetScale = targetWindowScaleFor(fingerScale)
        val shift = (1f - targetScale) / OVERVIEW_CARD_SCALE_DROP
        return shift.coerceIn(0f, 1.35f)
    }

    /** 当目标窗口尺寸小于 52%（后台卡片标准尺寸）时，返回需要叠加的 carouselScale */
    fun extraCarouselScaleFor(fingerScale: Float): Float {
        val targetScale = targetWindowScaleFor(fingerScale)
        val overviewScale = 1f - OVERVIEW_CARD_SCALE_DROP // 0.52f
        return if (targetScale < overviewScale) {
            (targetScale / overviewScale).coerceIn(0.38f, 1f)
        } else {
            1f
        }
    }

    fun previewScaleFor(fingerScale: Float): Float = targetWindowScaleFor(fingerScale)

    fun save(e: SharedPreferences.Editor): SharedPreferences.Editor = e
        .putBoolean(K_ENABLED, enabled)
        .putInt(K_MIN_FINGERS, minFingers)
        .putFloat(K_START_SCALE, startScale)
        .putFloat(K_COMMIT_SCALE, commitScale)
        .putInt(K_HOLD_MS, holdMs)
        .putInt(K_HOLD_SLOP, holdSlopDp)
        .putInt(K_LAND_WINDOW, landWindowMs)
        .putFloat(K_FLING_VELOCITY, flingVelocity)
        .putBoolean(K_VIBRATE, vibrate)
        .putBoolean(K_ALLOW_IMMERSIVE_GAME, allowInImmersiveGame)
        .putFloat(K_SHRINK_SPEED, shrinkSpeed)
        .putFloat(K_SHRINK_CURVE, shrinkCurve)
        .putFloat(K_WIN_MIN_V2, minWindowScale)
        .putBoolean(K_FOLLOW, followFingers)
        .putFloat(K_FOLLOW_FACTOR, followFactor)
        .putInt(K_BLUR, blurRadius)

    companion object {
        const val PREFS_NAME = "config"
        private const val OVERVIEW_CARD_SCALE_DROP = 0.48f

        private const val K_ENABLED = "enabled"
        private const val K_MIN_FINGERS = "min_fingers"
        private const val K_START_SCALE = "start_scale"
        private const val K_COMMIT_SCALE = "commit_scale"
        private const val K_HOLD_MS = "hold_ms"
        private const val K_HOLD_SLOP = "hold_slop_dp"
        private const val K_LAND_WINDOW = "land_window_ms"
        private const val K_FLING_VELOCITY = "fling_velocity"
        private const val K_VIBRATE = "vibrate"
        private const val K_ALLOW_IMMERSIVE_GAME = "allow_immersive_game"
        private const val K_SHRINK_SPEED = "win_shrink_speed"
        private const val K_SHRINK_CURVE = "win_shrink_curve"
        private const val K_WIN_MIN_V2 = "win_min_scale_v2"
        private const val K_FOLLOW = "follow_fingers"
        private const val K_FOLLOW_FACTOR = "follow_factor"
        private const val K_BLUR = "blur_radius"

        fun load(p: SharedPreferences): Config {
            val d = Config()
            return Config(
                enabled = p.getBoolean(K_ENABLED, d.enabled),
                minFingers = p.getInt(K_MIN_FINGERS, d.minFingers),
                startScale = p.getFloat(K_START_SCALE, d.startScale),
                commitScale = p.getFloat(K_COMMIT_SCALE, d.commitScale),
                holdMs = p.getInt(K_HOLD_MS, d.holdMs),
                holdSlopDp = p.getInt(K_HOLD_SLOP, d.holdSlopDp),
                landWindowMs = p.getInt(K_LAND_WINDOW, d.landWindowMs),
                flingVelocity = p.getFloat(K_FLING_VELOCITY, d.flingVelocity),
                vibrate = p.getBoolean(K_VIBRATE, d.vibrate),
                allowInImmersiveGame = p.getBoolean(K_ALLOW_IMMERSIVE_GAME, d.allowInImmersiveGame),
                shrinkSpeed = p.getFloat(K_SHRINK_SPEED, d.shrinkSpeed),
                shrinkCurve = p.getFloat(K_SHRINK_CURVE, d.shrinkCurve),
                minWindowScale = p.getFloat(K_WIN_MIN_V2, d.minWindowScale),
                followFingers = p.getBoolean(K_FOLLOW, d.followFingers),
                followFactor = p.getFloat(K_FOLLOW_FACTOR, d.followFactor),
                blurRadius = p.getInt(K_BLUR, d.blurRadius),
            )
        }
    }
}
