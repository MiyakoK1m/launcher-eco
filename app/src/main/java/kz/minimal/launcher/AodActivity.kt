package kz.minimal.launcher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * Свой Always On Display в стиле лаунчера.
 * Сторонним приложениям Android не даёт рисовать в системном AOD, поэтому экран
 * включается на минимальной яркости и показывает чёрный фон с тусклыми элементами.
 * Любое касание — выход на экран блокировки Samsung (там работает отпечаток). Экран гаснет: по таймеру, в кармане
 * (датчик приближения) или при нажатии кнопки питания.
 */
class AodActivity : Activity() {

    companion object {
        @Volatile var visible = false
        private val CLOCK = 0xFFF0F0F0.toInt()
        private val TEXT = 0xFFC8C8C8.toInt()
        private val TEXT_DIM = 0xFF8A8A8A.toInt()

        /** Яркость экрана по освещённости (люксы). */
        fun brightnessForLux(lux: Float): Float = when {
            lux < 5f -> 0.05f        // тёмная комната
            lux < 50f -> 0.10f       // вечер, тусклый свет
            lux < 300f -> 0.20f      // обычное помещение
            lux < 1500f -> 0.40f     // светлое помещение / пасмурно
            else -> 0.75f            // улица днём
        }

        /** 0 — авто (старт со средней), 1 — низкая, 2 — средняя, 3 — высокая */
        fun fixedBrightness(mode: Int): Float = when (mode) {
            1 -> 0.06f
            2 -> 0.18f
            3 -> 0.40f
            else -> 0.18f
        }
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var content: AodView
    private var ended = false
    private var sensorManager: SensorManager? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    private var lastLevel = -1
    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val lvl = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            if (intent.action != Intent.ACTION_BATTERY_CHANGED || lvl != lastLevel) {
                lastLevel = lvl
                refresh()
            }
        }
    }

    private val proximity = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val near = e.values[0] < (e.sensor.maximumRange.coerceAtMost(5f))
            if (near) endAod()        // в кармане или экраном вниз — даём экрану погаснуть
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** Авто-яркость: подстраиваемся под освещение. */
    private val light = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (ended) return
            val target = brightnessForLux(e.values[0])
            val cur = window.attributes.screenBrightness
            if (kotlin.math.abs(cur - target) > 0.02f) {
                window.attributes = window.attributes.apply { screenBrightness = target }
            }
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private val minuteTick = object : Runnable {
        override fun run() {
            shiftPixels()
            refresh()
            main.postDelayed(this, 60_000)
        }
    }

    private val timeout = Runnable { endAod() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness = fixedBrightness(Prefs.aodBrightness(this@AodActivity))
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // Та же картинка, что и обои экрана блокировки, плюс свои часы сверху.
        content = AodView(this)
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        // Любое касание (в т.ч. пальцем на датчик) сразу убирает AOD:
        // под ним экран блокировки Samsung, где отпечаток работает.
        root.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                v.performClick()
                visible = false
                finish()
                overridePendingTransition(0, 0)
            }
            true
        }
        setContentView(root)
        hideBars()

        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_EXPORTED)
        registerReceiver(power, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }, Context.RECEIVER_EXPORTED)
        sensorManager = getSystemService(SensorManager::class.java)
        sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
            sensorManager?.registerListener(proximity, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        if (Prefs.aodBrightness(this) == 0) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
                sensorManager?.registerListener(light, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        val minutes = Prefs.aodMinutes(this)
        if (minutes > 0) main.postDelayed(timeout, minutes * 60_000L)
    }

    private var shownAt = 0L

    /** Учёт времени показа и яркости для энергоотчёта. */
    private fun accountShown() {
        if (shownAt == 0L) return
        val ms = System.currentTimeMillis() - shownAt
        shownAt = 0L
        if (ms <= 0) return
        val b = window.attributes.screenBrightness.let { if (it < 0) 0.5f else it }
        Energy.add(this, Energy.AOD_MS, ms)
        Energy.add(this, Energy.AOD_BRIGHT, (b * ms).toLong())
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (!ended && shownAt == 0L) shownAt = System.currentTimeMillis()
        hideBars()
        main.removeCallbacks(minuteTick)
        main.post(minuteTick)
    }

    override fun onPause() {
        super.onPause()
        accountShown()
        main.removeCallbacks(minuteTick)
    }

    override fun onDestroy() {
        visible = false
        main.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenOff) } catch (_: Exception) {}
        try { unregisterReceiver(power) } catch (_: Exception) {}
        sensorManager?.unregisterListener(proximity)
        sensorManager?.unregisterListener(light)
        io.shutdown()
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {}

    /** Завершить показ: прячем всё и даём системе погасить экран по таймауту. */
    private fun endAod() {
        if (ended) return
        accountShown()
        ended = true
        Prefs.setAodSuppressed(this, true)      // не включать AOD снова, пока вы сами не включите экран
        content.visibility = View.INVISIBLE
        window.attributes = window.attributes.apply { screenBrightness = 0f }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sensorManager?.unregisterListener(proximity)
        sensorManager?.unregisterListener(light)
    }

    private fun hideBars() {
        window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
    }

    /** Защита от выгорания OLED: каждую минуту немного сдвигаем картинку. */
    private fun shiftPixels() {
        content.translationX = Random.nextInt(-dp(14), dp(14)).toFloat()
        content.translationY = Random.nextInt(-dp(24), dp(24)).toFloat()
    }

    private fun refresh() {
        io.execute {
            val data = CalendarRenderer.loadWithWeather(this)
            main.post { if (!isDestroyed) content.setData(data) }
        }
    }

    /** Холст AOD: рисует CalendarRenderer с часами. Сдвиг от выгорания — через translation. */
    class AodView(ctx: android.content.Context) : View(ctx) {
        private var data: CalendarRenderer.Data? = null
        fun setData(d: CalendarRenderer.Data) { data = d; invalidate() }
        override fun onDraw(c: android.graphics.Canvas) {
            val d = data ?: return
            CalendarRenderer.draw(c, context, width, height, d, withClock = true)
        }
    }
}
