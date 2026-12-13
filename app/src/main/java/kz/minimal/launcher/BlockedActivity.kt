package kz.minimal.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Экран поверх заблокированного приложения. Кнопки «открыть всё равно» нет. */
class BlockedActivity : Activity() {

    companion object { const val EXTRA_PKG = "pkg" }

    private lateinit var title: TextView
    private lateinit var info: TextView
    private val main = Handler(Looper.getMainLooper())
    private var pkg: String = ""
    private val tick = object : Runnable {
        override fun run() { render(); main.postDelayed(this, 15_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        title = label("", 30f, Color.WHITE, Ui.LIGHT).apply { gravity = Gravity.CENTER }
        info = label("", 16f, Ui.DIM, Ui.REGULAR).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(40))
        }
        root.addView(label("заблокировано", 14f, Ui.ACCENT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.1f; isAllCaps = true
            setPadding(0, 0, 0, dp(12))
        })
        root.addView(title)
        root.addView(info)
        root.addView(label("на главный экран", 16f, Color.WHITE, Ui.REGULAR).apply {
            setPadding(dp(24), dp(14), dp(24), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                setStroke(dp(1), Ui.DIM); cornerRadius = dp(24).toFloat()
            }
            setOnClickListener { goHome() }
        })
        setContentView(root)
        readIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        main.post(tick)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = goHome()

    private fun readIntent(i: Intent?) {
        pkg = i?.getStringExtra(EXTRA_PKG).orEmpty()
        render()
    }

    private fun render() {
        val name = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
        title.text = name
        val b = Blocker.blockOf(this, pkg)
        if (b == null) {
            info.text = "Срок вышел, приложение снова доступно"
            return
        }
        val left = Blocker.remaining(this, b)
        val untilText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + left))
        info.text = "до $untilText · осталось ${formatUsage(left).ifEmpty { "меньше минуты" }}"
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
