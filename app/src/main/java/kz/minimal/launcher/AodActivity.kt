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
 * Двойной тап — выход на экран блокировки. Экран гаснет: по таймеру, в кармане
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
    private lateinit var content: LinearLayout
    private lateinit var calBox: LinearLayout
    private lateinit var events: LinearLayout
    private lateinit var battery: TextView
    private var ended = false
    private var sensorManager: SensorManager? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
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
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(40), 0, dp(40), 0)
        }
        content.addView(TextClock(this).apply {
            format24Hour = "HH:mm"; format12Hour = "h:mm"
            textSize = 68f; setTextColor(CLOCK); typeface = Ui.LIGHT
            gravity = Gravity.CENTER
        })
        content.addView(TextClock(this).apply {
            format24Hour = "EEEE, d MMMM"; format12Hour = "EEEE, d MMMM"
            textSize = 15f; setTextColor(TEXT); typeface = Ui.LIGHT
            gravity = Gravity.CENTER
        })
        battery = label("", 12f, TEXT_DIM, Ui.REGULAR).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(20))
        }
        content.addView(battery)
        calBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(calBox, LinearLayout.LayoutParams(dp(250), WRAP))
        events = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(18), 0, 0)
        }
        content.addView(events, LinearLayout.LayoutParams(dp(250), WRAP))
        root.addView(content, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))

        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // выход на экран блокировки с обычной яркостью
                visible = false
                finish()
                return true
            }
        })
        root.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            gestures.onTouchEvent(e)
        }
        setContentView(root)
        hideBars()

        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_EXPORTED)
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

    override fun onResume() {
        super.onResume()
        visible = true
        hideBars()
        main.removeCallbacks(minuteTick)
        main.post(minuteTick)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(minuteTick)
    }

    override fun onDestroy() {
        visible = false
        main.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenOff) } catch (_: Exception) {}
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
        val bm = getSystemService(BatteryManager::class.java)
        battery.text = "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" +
            if (bm.isCharging) " ⚡" else ""

        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        val monthStart = Calendar.getInstance().apply {
            timeInMillis = today; set(Calendar.DAY_OF_MONTH, 1)
        }
        val monthEnd = (monthStart.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis
        io.execute {
            val month = CalendarRepo.query(this, monthStart.timeInMillis, monthEnd)
            val dots = HashSet<Long>()
            for (ev in month) {
                var d = ev.dayStart
                var guard = 0
                while (d < ev.dayEnd && guard++ < 62) { dots.add(d); d = CalendarRepo.addDays(d, 1) }
            }
            val todays = CalendarRepo.query(this, today, CalendarRepo.addDays(today, 1))
                .sortedWith(compareBy<CalEvent>({ !it.allDay }, { it.begin }))
            main.post {
                if (isDestroyed) return@post
                renderMonth(monthStart, today, dots)
                renderEvents(todays)
            }
        }
    }

    private fun renderMonth(month: Calendar, today: Long, dots: Set<Long>) {
        calBox.removeAllViews()
        val firstDow = Calendar.getInstance().firstDayOfWeek
        val names = DateFormatSymbols.getInstance().shortWeekdays
        val head = LinearLayout(this)
        for (i in 0 until 7) {
            val dow = (firstDow - 1 + i) % 7 + 1
            head.addView(label(names[dow].take(2), 10f, TEXT_DIM, Ui.REGULAR).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(0, dp(20), 1f))
        }
        calBox.addView(head)
        val c = month.clone() as Calendar
        val offset = (c.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7
        val daysIn = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        val total = ((offset + daysIn + 6) / 7) * 7
        var row: LinearLayout? = null
        for (i in 0 until total) {
            if (i % 7 == 0) { row = LinearLayout(this); calBox.addView(row) }
            val n = i - offset + 1
            val cell: View = if (n in 1..daysIn) {
                c.set(Calendar.DAY_OF_MONTH, n)
                val ms = c.timeInMillis
                val isToday = ms == today
                label(n.toString() + if (ms in dots && !isToday) "·" else "", 11f,
                    if (isToday) Color.BLACK else TEXT, if (isToday) Ui.MEDIUM else Ui.LIGHT).apply {
                    gravity = Gravity.CENTER
                    if (isToday) background = oval(TEXT, null, 0)
                }
            } else View(this)
            row!!.addView(cell, LinearLayout.LayoutParams(0, dp(24), 1f))
        }
    }

    private fun renderEvents(list: List<CalEvent>) {
        events.removeAllViews()
        if (list.isEmpty()) {
            events.addView(label("сегодня событий нет", 12f, TEXT_DIM, Ui.REGULAR).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(MATCH, WRAP))
            return
        }
        val tf = SimpleDateFormat("HH:mm", Locale.getDefault())
        val now = System.currentTimeMillis()
        for (ev in list.take(6)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(3), 0, dp(3))
                alpha = if (!ev.allDay && ev.end < now) 0.4f else 1f
            }
            row.addView(label(if (ev.allDay) "день" else tf.format(Date(ev.begin)), 12f, TEXT_DIM, Ui.REGULAR),
                LinearLayout.LayoutParams(dp(48), WRAP))
            row.addView(label(ev.title, 13f, TEXT, Ui.LIGHT).apply {
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            events.addView(row)
        }
        if (list.size > 6) {
            events.addView(label("ещё ${list.size - 6}", 11f, TEXT_DIM, Ui.REGULAR).apply {
                setPadding(dp(48), dp(2), 0, 0)
            })
        }
    }
}
