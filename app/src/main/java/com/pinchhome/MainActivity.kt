package com.pinchhome

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** 全机型通用版设置界面 */
class MainActivity : Activity() {

    private var prefs: SharedPreferences? = null
    private var config = Config()
    private lateinit var testPad: TestPadView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val moduleActive = try {
            @Suppress("DEPRECATION")
            prefs = getSharedPreferences(Config.PREFS_NAME, Context.MODE_WORLD_READABLE)
            true
        } catch (e: SecurityException) {
            prefs = getSharedPreferences(Config.PREFS_NAME, Context.MODE_PRIVATE)
            false
        }
        config = Config.load(prefs!!)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }

        root.addView(TextView(this).apply {
            text = if (moduleActive) {
                "✅ 模块已在 LSPosed 中激活（全机型通用版）\n请确认作用域已勾选「系统界面 (com.android.systemui)」，首次启用后点击下方按钮重启系统界面即可生效。"
            } else {
                "⚠️ 模块未激活：请在 LSPosed 中启用本模块并勾选「系统界面 (com.android.systemui)」，然后点击下方重启系统界面"
            }
            setTextColor(if (moduleActive) Color.rgb(40, 180, 100) else Color.rgb(230, 100, 20))
            textSize = 14.5f
            setPadding(0, 0, 0, dp(12))
        })

        root.addView(Button(this).apply {
            text = "重启系统界面（需要 Root，首次勾选作用域后使用）"
            setOnClickListener { restartSystemUi() }
        })

        root.addView(section("手势设置"))
        root.addView(Switch(this).apply {
            text = "启用捏合手势"
            textSize = 17f
            isChecked = config.enabled
            setOnCheckedChangeListener { _, v -> update { copy(enabled = v) } }
        })

        root.addView(Switch(this).apply {
            text = "触发与停顿就绪时震动反馈"
            textSize = 17f
            isChecked = config.vibrate
            setOnCheckedChangeListener { _, v -> update { copy(vibrate = v) } }
        })

        root.addView(Switch(this).apply {
            text = "停顿时先震动提示，松手再打开后台（关闭则停顿立即打开）"
            textSize = 17f
            isChecked = config.releaseToRecents
            setOnCheckedChangeListener { _, v -> update { copy(releaseToRecents = v) } }
        })

        root.addView(label("触发所需手指数"))
        root.addView(RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            val r4 = RadioButton(context).apply { id = View.generateViewId(); text = "四指或五指" }
            val r5 = RadioButton(context).apply { id = View.generateViewId(); text = "仅五指" }
            addView(r4); addView(r5)
            check(if (config.minFingers >= 5) r5.id else r4.id)
            setOnCheckedChangeListener { _, id -> update { copy(minFingers = if (id == r5.id) 5 else 4) } }
        })

        root.addView(slider("开始拦截触摸的捏合比例", 70, 95, (config.startScale * 100).roundToInt(), { "$it%" }) {
            update { copy(startScale = it / 100f) }
        })
        root.addView(slider("触发动作的捏合比例（越小需捏得越紧）", 40, 86, (config.commitScale * 100).roundToInt(), { "$it%" }) {
            update { copy(commitScale = it / 100f) }
        })
        root.addView(slider("停顿多久打开多任务", 150, 1000, config.holdMs, { "$it ms" }) {
            update { copy(holdMs = it) }
        })
        root.addView(slider("停顿判定允许的手指微动范围", 6, 32, config.holdSlopDp, { "$it dp" }) {
            update { copy(holdSlopDp = it) }
        })
        root.addView(slider("手指落下的最长时间窗（防误触）", 200, 1500, config.landWindowMs, { "$it ms" }) {
            update { copy(landWindowMs = it) }
        })
        root.addView(slider("快速捏合速度阈值", 5, 45, (config.flingVelocity * 10).roundToInt(), { "%.1f/s".format(it / 10f) }) {
            update { copy(flingVelocity = it / 10f) }
        })

        root.addView(section("测试区（本地模拟识别，不执行动作）"))
        testPad = TestPadView(this, Handler(Looper.getMainLooper())).apply {
            config = this@MainActivity.config
        }
        root.addView(testPad, LinearLayout.LayoutParams(MATCH_PARENT, dp(320)))

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun update(block: Config.() -> Config) {
        config = config.block()
        prefs?.let { config.save(it.edit()).commit() }
        if (::testPad.isInitialized) testPad.config = config
    }

    private fun restartSystemUi() {
        Thread {
            val ok = try {
                val p = Runtime.getRuntime().exec(
                    arrayOf("su", "-c", "pkill -f com.android.systemui || killall com.android.systemui")
                )
                p.waitFor() == 0
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                if (!ok) Toast.makeText(this, "执行失败，请确认已授予 Root 权限", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun section(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(24), 0, dp(6))
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setPadding(0, dp(14), 0, dp(4))
    }

    private fun slider(
        title: String, min: Int, max: Int, value: Int,
        fmt: (Int) -> String, onChange: (Int) -> Unit,
    ): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tv = label("$title：${fmt(value)}")
        val sb = SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = value.coerceIn(min, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    tv.text = "$title：${fmt(p)}"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) = onChange(s.progress)
            })
        }
        box.addView(tv)
        box.addView(sb, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return box
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
}

class TestPadView(context: Context, handler: Handler) : TextView(context), PinchDetector.Callback {

    private val detector = PinchDetector(handler, resources.displayMetrics.density, this)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var statusText = "等待四/五指捏合手势…"

    var config: Config
        get() = detector.config
        set(v) { detector.config = v.copy(enabled = true) }

    init {
        gravity = Gravity.CENTER
        textSize = 17f
        setBackgroundColor(Color.argb(40, 120, 120, 255))
        render(0)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        detector.onTouchEvent(event)
        val fingers = if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) 0 else event.pointerCount
        render(fingers)
        return true
    }

    private fun render(fingers: Int) {
        text = "当前触点：$fingers  |  缩放比例：${"%.2f".format(detector.scale)}\n\n$statusText"
    }

    override fun onPinchStart(cx: Float, cy: Float) { statusText = "🤏 捏合中…" }
    override fun onRecentsReady() {
        if (detector.config.vibrate) {
            runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)) }
        }
        statusText = if (detector.config.releaseToRecents) "📳 后台已就绪（松手即打开多任务）" else "✅ 已打开多任务"
    }
    override fun onRecentsUnready() { statusText = "↩️ 已张开手指，取消后台就绪" }
    override fun onCommitHome() { statusText = "✅ 返回桌面" }
    override fun onCommitRecents() { statusText = "✅ 打开多任务" }
    override fun onCancel() { statusText = "↩️ 已取消" }
}
