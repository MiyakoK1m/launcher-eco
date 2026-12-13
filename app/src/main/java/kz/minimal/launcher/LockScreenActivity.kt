package kz.minimal.launcher

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Экран поверх системной блокировки: часы, календарь на месяц
 * и полный список событий. Разблокировка — свайп вверх/тап по нижней полосе;
 * PIN/отпечаток Samsung при этом остаются.
 */
class LockScreenActivity : Activity() {

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private lateinit var scroll: ScrollView
    private lateinit var monthTitle: TextView
    private lateinit var calBox: LinearLayout
    private lateinit var listTitle: TextView
    private lateinit var listBox: LinearLayout

    private val month: Calendar = Calendar.getInstance()   // 00:00 первого числа показываемого месяца
    private var selectedDay: Long? = null
    private var pendingAfter: Intent? = null

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // Разблокировали отпечатком/лицом/PIN — сразу убираем экран.
    private val presentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = done()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        buildUi()
        registerReceiver(presentReceiver, IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_EXPORTED)
        resetToToday()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        resetToToday()
        scroll.scrollTo(0, 0)
    }

    override fun onResume() {
        super.onResume()
        applyStatusBarPref()
        load()
    }

    override fun onDestroy() {
        try { unregisterReceiver(presentReceiver) } catch (_: Exception) {}
        io.shutdown()
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        // На заблокированном телефоне «Назад» ничего не делает; в предпросмотре — закрывает.
        if (!getSystemService(KeyguardManager::class.java).isKeyguardLocked) finish()
    }

    // ================= UI =================

    private fun buildUi() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(36), dp(24), dp(128))
        }

        content.addView(TextClock(this).apply {
            format24Hour = "HH:mm"; format12Hour = "h:mm"
            textSize = 76f; setTextColor(Color.WHITE); typeface = Ui.THIN
        })
        content.addView(TextClock(this).apply {
            format24Hour = "EEEE, d MMMM"; format12Hour = "EEEE, d MMMM"
            textSize = 17f; setTextColor(Ui.DIM); typeface = Ui.LIGHT
        })

        // Заголовок месяца:  Декабрь 2026          ‹   ›
        val mh = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(28), 0, dp(8))
        }
        monthTitle = label("", 18f, Color.WHITE, Ui.REGULAR).apply {
            setOnClickListener { resetToToday(); load() }
        }
        val prev = label("‹", 28f, Ui.DIM).apply {
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { shiftMonth(-1) }
        }
        val next = label("›", 28f, Ui.DIM).apply {
            setPadding(dp(16), 0, dp(4), 0)
            setOnClickListener { shiftMonth(1) }
        }
        mh.addView(monthTitle, LinearLayout.LayoutParams(0, WRAP, 1f))
        mh.addView(prev)
        mh.addView(next)
        content.addView(mh)

        calBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(calBox)

        content.addView(View(this).apply { setBackgroundColor(Ui.FAINT) },
            LinearLayout.LayoutParams(MATCH, 1).apply { topMargin = dp(16); bottomMargin = dp(18) })

        listTitle = label("", 13f, Ui.DIM, Ui.MEDIUM).apply {
            letterSpacing = 0.08f
            isAllCaps = true
        }
        content.addView(listTitle)
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox)

        scroll.addView(content)
        root.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

        // Нижняя полоса разблокировки
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0xE6000000.toInt(), 0xFF000000.toInt())
            )
            setOnTouchListener(UnlockTouch())
        }
        bar.addView(View(this).apply {
            background = GradientDrawable().apply { setColor(Ui.DIM); cornerRadius = dp(2).toFloat() }
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply { bottomMargin = dp(10) })
        bar.addView(label("свайп вверх — разблокировать", 13f, Ui.DIM, Ui.REGULAR))
        root.addView(bar, FrameLayout.LayoutParams(MATCH, dp(104), Gravity.BOTTOM))

        setContentView(root)
    }

    private inner class UnlockTouch : View.OnTouchListener {
        private var y0 = 0f
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> y0 = e.rawY
                MotionEvent.ACTION_UP -> {
                    val dy = y0 - e.rawY
                    if (dy > dp(32) || abs(dy) < dp(10)) {
                        v.performClick()
                        unlock(null)
                    }
                }
            }
            return true
        }
    }

    // ================= данные =================

    private fun resetToToday() {
        month.timeInMillis = System.currentTimeMillis()
        month.set(Calendar.DAY_OF_MONTH, 1)
        month.set(Calendar.HOUR_OF_DAY, 0); month.set(Calendar.MINUTE, 0)
        month.set(Calendar.SECOND, 0); month.set(Calendar.MILLISECOND, 0)
        selectedDay = null
    }

    private fun shiftMonth(delta: Int) {
        month.add(Calendar.MONTH, delta)
        selectedDay = null
        load()
    }

    private fun load() {
        val mStart = month.timeInMillis
        val mEnd = (month.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis
        val sel = selectedDay
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        val days = Prefs.lockDays(this)
        val from = sel ?: today
        val to = if (sel != null) CalendarRepo.addDays(sel, 1) else CalendarRepo.addDays(today, days)

        io.execute {
            val dots = HashSet<Long>()
            for (ev in CalendarRepo.query(this, mStart, mEnd)) {
                var d = ev.dayStart
                var guard = 0
                while (d < ev.dayEnd && guard++ < 62) {
                    dots.add(d)
                    d = CalendarRepo.addDays(d, 1)
                }
            }
            val list = CalendarRepo.query(this, from, to)
            main.post {
                if (isDestroyed) return@post
                renderMonth(dots)
                renderList(list, from, sel != null, days)
            }
        }
    }

    // ================= календарь на месяц =================

    private fun renderMonth(dots: Set<Long>) {
        monthTitle.text = SimpleDateFormat("LLLL yyyy", Locale.getDefault()).format(month.time).cap()
        calBox.removeAllViews()

        val firstDow = Calendar.getInstance().firstDayOfWeek
        val names = DateFormatSymbols.getInstance().shortWeekdays
        val head = weekRow()
        for (i in 0 until 7) {
            val dow = (firstDow - 1 + i) % 7 + 1
            head.addView(label(names[dow].take(2), 12f, Ui.DIM, Ui.REGULAR).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, dp(28), 1f))
        }
        calBox.addView(head)

        val c = month.clone() as Calendar
        val offset = (c.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7
        val daysIn = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        val total = ((offset + daysIn + 6) / 7) * 7

        var row: LinearLayout? = null
        for (i in 0 until total) {
            if (i % 7 == 0) {
                row = weekRow()
                calBox.addView(row)
            }
            val n = i - offset + 1
            val cell: View = if (n in 1..daysIn) {
                c.set(Calendar.DAY_OF_MONTH, n)
                dayCell(n, c.timeInMillis, today, dots)
            } else View(this)
            row!!.addView(cell, LinearLayout.LayoutParams(0, dp(46), 1f))
        }
    }

    private fun weekRow() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun dayCell(n: Int, ms: Long, today: Long, dots: Set<Long>): View {
        val isToday = ms == today
        val isSel = ms == selectedDay
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val num = label(n.toString(), 15f,
            if (isToday) Color.BLACK else Color.WHITE,
            if (isToday) Ui.MEDIUM else Ui.LIGHT
        ).apply {
            gravity = Gravity.CENTER
            background = when {
                isToday && isSel -> oval(Color.WHITE, Ui.ACCENT, dp(2))
                isToday -> oval(Color.WHITE, null, 0)
                isSel -> oval(null, Color.WHITE, dp(1))
                else -> null
            }
        }
        box.addView(num, LinearLayout.LayoutParams(dp(32), dp(32)))
        box.addView(label(if (ms in dots) "•" else " ", 10f, Ui.DIM).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, LinearLayout.LayoutParams(WRAP, dp(12)))
        box.setOnClickListener {
            selectedDay = if (isSel) null else ms
            load()
        }
        return box
    }

    // ================= список событий =================

    private fun renderList(list: List<CalEvent>, from: Long, oneDay: Boolean, days: Int) {
        listTitle.text = if (oneDay) dayName(from) else "Ближайшие $days дней"
        listBox.removeAllViews()

        if (!CalendarRepo.hasPermission(this)) {
            listBox.addView(label("Нет доступа к календарю — откройте лаунчер и разрешите", 15f, Ui.DIM)
                .apply { setPadding(0, dp(12), 0, 0) })
            return
        }
        if (list.isEmpty()) {
            listBox.addView(label("Событий нет", 15f, Ui.DIM).apply { setPadding(0, dp(12), 0, 0) })
            return
        }

        val groups = list.groupBy { maxOf(it.dayStart, from) }.toSortedMap()
        for ((day, evs) in groups) {
            if (!oneDay) {
                listBox.addView(label(dayName(day), 14f, Color.WHITE, Ui.MEDIUM).apply {
                    setPadding(0, dp(18), 0, dp(4))
                })
            }
            evs.sortedWith(compareBy<CalEvent>({ !it.allDay }, { it.begin }))
                .forEach { listBox.addView(eventRow(it, day)) }
        }
    }

    private fun dayName(day: Long): String {
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        return when (day) {
            today -> "Сегодня"
            CalendarRepo.addDays(today, 1) -> "Завтра"
            else -> SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(day)).cap()
        }
    }

    private fun eventRow(ev: CalEvent, day: Long): View {
        val tf = SimpleDateFormat("HH:mm", Locale.getDefault())
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val time = when {
            ev.allDay -> "весь\nдень"
            ev.begin < day -> "…\n" + tf.format(Date(ev.end))
            else -> tf.format(Date(ev.begin)) + "\n" + tf.format(Date(ev.end))
        }
        row.addView(label(time, 13f, Ui.DIM, Ui.REGULAR), LinearLayout.LayoutParams(dp(56), WRAP))

        val color = if (ev.color != 0) ev.color or 0xFF000000.toInt() else Color.WHITE
        row.addView(View(this).apply {
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(2).toFloat() }
        }, LinearLayout.LayoutParams(dp(3), MATCH).apply { marginEnd = dp(12) })

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(ev.title, 17f, Color.WHITE, Ui.REGULAR))
        if (ev.location.isNotBlank()) col.addView(label(ev.location, 13f, Ui.DIM))
        row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))

        if (!ev.allDay && ev.end < System.currentTimeMillis()) row.alpha = 0.4f

        row.setOnClickListener {
            unlock(
                Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev.id))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.begin)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.end)
            )
        }
        return row
    }

    // ================= разблокировка =================

    private fun unlock(after: Intent?) {
        pendingAfter = after
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) {
            done()
            return
        }
        // Система покажет PIN / отпечаток / лицо, если они настроены.
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = done()
        })
    }

    private fun done() {
        pendingAfter?.let { applicationContext.safeStart(it) }
        pendingAfter = null
        if (!isFinishing) finish()
    }
}
