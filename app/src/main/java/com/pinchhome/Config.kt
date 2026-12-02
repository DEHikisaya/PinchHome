package com.pinchhome

import android.content.SharedPreferences

/** 通用版手势参数（SystemUI 进程与设置界面共用） */
data class Config(
    val enabled: Boolean = true,
    val minFingers: Int = 4,
    val startScale: Float = 0.88f,
    val commitScale: Float = 0.72f,
    val holdMs: Int = 320,
    val holdSlopDp: Int = 14,
    val landWindowMs: Int = 600,
    val flingVelocity: Float = 1.4f,
    val vibrate: Boolean = true,
    /** true = 停顿时先震动提示，松手才进入后台；false = 停顿时间一到立即进入后台 */
    val releaseToRecents: Boolean = true,
) {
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
        .putBoolean(K_RELEASE_RECENTS, releaseToRecents)

    companion object {
        const val PREFS_NAME = "config"
        private const val K_ENABLED = "enabled"
        private const val K_MIN_FINGERS = "min_fingers"
        private const val K_START_SCALE = "start_scale"
        private const val K_COMMIT_SCALE = "commit_scale"
        private const val K_HOLD_MS = "hold_ms"
        private const val K_HOLD_SLOP = "hold_slop_dp"
        private const val K_LAND_WINDOW = "land_window_ms"
        private const val K_FLING_VELOCITY = "fling_velocity"
        private const val K_VIBRATE = "vibrate"
        private const val K_RELEASE_RECENTS = "release_to_recents"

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
                releaseToRecents = p.getBoolean(K_RELEASE_RECENTS, d.releaseToRecents),
            )
        }
    }
}
