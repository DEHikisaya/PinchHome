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

/** 模块设置界面（纯代码布局，不依赖 AndroidX） */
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
                "✅ 模块已在 LSPosed 中激活\n" +
                    "请确认 LSPosed 作用域已勾选「ZUI桌面 / 系统桌面 (com.zui.launcher)」（可取消勾选系统界面），首次勾选后点击下方「重启系统桌面」即可生效。"
            } else {
                "⚠️ 模块未激活：请在 LSPosed 中启用本模块，作用域勾选「ZUI桌面 (com.zui.launcher)」，然后点击下方「重启系统桌面」"
            }
            setTextColor(if (moduleActive) Color.rgb(40, 180, 100) else Color.rgb(230, 100, 20))
            textSize = 14.5f
            setPadding(0, 0, 0, dp(12))
        })

        root.addView(Button(this).apply {
            text = "重启系统桌面（修改 LSPosed 作用域后点此立即生效）"
            setOnClickListener { restartLauncher() }
        })

        root.addView(section("基础手势"))
        root.addView(Switch(this).apply {
            text = "启用多指捏合手势"
            textSize = 17f
            isChecked = config.enabled
            setOnCheckedChangeListener { _, v -> update { copy(enabled = v) } }
        })

        root.addView(Switch(this).apply {
            text = "停顿就绪与触发时震动反馈"
            textSize = 17f
            isChecked = config.vibrate
            setOnCheckedChangeListener { _, v -> update { copy(vibrate = v) } }
        })

        root.addView(Switch(this).apply {
            text = "全屏游戏 / 视频中直接响应捏合（无需先滑出状态栏）"
            textSize = 17f
            isChecked = config.allowInImmersiveGame
            setOnCheckedChangeListener { _, v -> update { copy(allowInImmersiveGame = v) } }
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

        root.addView(slider("开始接管窗口的捏合比例", 75, 96, (config.startScale * 100).roundToInt(), { "$it%" }) {
            update { copy(startScale = it / 100f) }
        })
        root.addView(slider("回桌面 / 停顿就绪所需的捏合比例（越小需捏得越紧）", 40, 86, (config.commitScale * 100).roundToInt(), { "$it%" }) {
            update { copy(commitScale = it / 100f) }
        })
        root.addView(slider("停顿多久震动提示可松手进后台", 150, 800, config.holdMs, { "$it ms" }) {
            update { copy(holdMs = it) }
        })
        root.addView(slider("停顿判定允许的手指微动范围", 6, 32, config.holdSlopDp, { "$it dp" }) {
            update { copy(holdSlopDp = it) }
        })
        root.addView(slider("手指落下的最长时间窗（防误触）", 200, 1500, config.landWindowMs, { "$it ms" }) {
            update { copy(landWindowMs = it) }
        })
        root.addView(slider("快速捏合回桌面的速度阈值", 5, 40, (config.flingVelocity * 10).roundToInt(), { "%.1f/s".format(it / 10f) }) {
            update { copy(flingVelocity = it / 10f) }
        })

        // ---------------- 原生窗口动画与动态壁纸模糊 ----------------
        root.addView(section("原生窗口跟随与动态壁纸模糊（实时生效）"))
        root.addView(slider("窗口缩小跟手速度（越小越慢，不会一捏就变很小）", 20, 250, (config.shrinkSpeed * 100).roundToInt(), { "%.2f×".format(it / 100f) }) {
            update { copy(shrinkSpeed = it / 100f) }
        })
        root.addView(slider("轻捏缓动阻尼（越大刚捏时越平缓柔和，1.0 为纯线性）", 7, 24, (config.shrinkCurve * 10).roundToInt(), { "%.1f".format(it / 10f) }) {
            update { copy(shrinkCurve = it / 10f) }
        })
        root.addView(slider("捏合时窗口最小尺寸下限（52% 为后台卡片原始大小）", 25, 85, (config.minWindowScale * 100).roundToInt(), { "$it%" }) {
            update { copy(minWindowScale = it / 100f) }
        })
        root.addView(Switch(this).apply {
            text = "窗口跟随四/五指整体左右上下移动"
            textSize = 17f
            isChecked = config.followFingers
            setOnCheckedChangeListener { _, v -> update { copy(followFingers = v) } }
        })
        root.addView(slider("窗口跟随手指移动比例", 0, 160, (config.followFactor * 100).roundToInt(), { "$it%" }) {
            update { copy(followFactor = it / 100f) }
        })
        root.addView(slider("过渡时动态壁纸 / 桌面实时模糊程度", 0, 150, config.blurRadius, { if (it == 0) "不模糊（清晰动态壁纸）" else "$it px" }) {
            update { copy(blurRadius = it) }
        })

        root.addView(section("手势沙盒测试区（本地模拟两段式识别）"))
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

    private fun restartLauncher() {
        Thread {
            val ok = try {
                val p = Runtime.getRuntime().exec(
                    arrayOf("su", "-c", "am force-stop com.zui.launcher; pkill -f com.zui.launcher")
                )
                p.waitFor() == 0
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) "已重启系统桌面，等待 1 秒即可使用手势" else "执行失败，请确认已授予 Root 权限",
                    Toast.LENGTH_SHORT
                ).show()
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

/** 设置页中的测试区域，实时展示“捏合缩放 -> 停顿震动就绪 -> 松手归位后台”全流程 */
class TestPadView(context: Context, handler: Handler) : TextView(context), PinchDetector.Callback {

    private val detector = PinchDetector(handler, resources.displayMetrics.density, this)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var statusText = "请放上四/五指捏合测试…"

    var config: Config
        get() = detector.config
        set(v) { detector.config = v.copy(enabled = true) }

    init {
        gravity = Gravity.CENTER
        textSize = 17f
        setBackgroundColor(Color.argb(40, 100, 140, 255))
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
        text = "当前触点：$fingers  |  手指比例：${"%.2f".format(detector.scale)}\n\n$statusText"
    }

    override fun onPinchStart(cx: Float, cy: Float) {
        statusText = "🤏 正在接管窗口…"
    }

    override fun onPinchProgress(scale: Float, dx: Float, dy: Float) {
        val winScale = detector.config.previewScaleFor(scale)
        val prefix = if (detector.isRecentsReady) "📳 后台已就绪（松手即归位进入后台）" else "🤏 窗口跟随中（停顿可呼出后台）"
        statusText = "$prefix\n预计窗口比例：${(winScale * 100).roundToInt()}%  |  跟随位移：(${dx.toInt()}, ${dy.toInt()})"
    }

    override fun onRecentsReady() {
        if (detector.config.vibrate) {
            runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)) }
        }
        statusText = "📳 震动反馈：后台已就绪！现在松手窗口将归位至后台卡片"
    }

    override fun onRecentsUnready() {
        statusText = "↩️ 已张开手指，取消后台就绪"
    }

    override fun onCommitHome() {
        statusText = "✅ 松手触发：窗口原生飞回桌面图标"
    }

    override fun onCommitRecents() {
        statusText = "✅ 松手触发：窗口平滑归位至后台任务卡片"
    }

    override fun onCancel() {
        statusText = "↩️ 幅度不足：窗口平滑回弹至全屏应用"
    }
}
