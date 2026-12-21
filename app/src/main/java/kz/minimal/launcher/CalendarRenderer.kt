package kz.minimal.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Общая отрисовка календаря для обоев экрана блокировки и для AOD — чтобы они выглядели одинаково. */
object CalendarRenderer {

    class Data(
        val month: Calendar, val today: Long, val dots: Set<Long>, val events: List<CalEvent>,
        val weather: String = "",          // строка погоды для AOD — та же, что в мини-виджете
        val charging: String? = null,      // строка зарядки, null — не заряжается
    )

    /** Данные вместе с погодой — общие для AOD и обоев экрана блокировки. */
    fun loadWithWeather(ctx: Context): Data {
        val b = load(ctx)
        val w = try { MiniData.weather(ctx, false) } catch (_: Exception) { "" }
        return Data(b.month, b.today, b.dots, b.events, w, Charging.info(ctx))
    }

    /** Загрузка данных (фоновый поток). */
    fun load(ctx: Context): Data {
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        val monthStart = Calendar.getInstance().apply { timeInMillis = today; set(Calendar.DAY_OF_MONTH, 1) }
        val monthEnd = (monthStart.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis
        val dots = HashSet<Long>()
        for (ev in CalendarRepo.query(ctx, monthStart.timeInMillis, monthEnd)) {
            var d = ev.dayStart
            var guard = 0
            while (d < ev.dayEnd && guard++ < 62) { dots.add(d); d = CalendarRepo.addDays(d, 1) }
        }
        val upcoming = CalendarRepo.query(ctx, today, CalendarRepo.addDays(today, Prefs.lockDays(ctx)))
        return Data(monthStart, today, dots, upcoming)
    }

    /**
     * Рисует экран: календарь на месяц и события.
     * withClock = true (AOD) — сверху свои часы и дата на месте часов Samsung.
     */
    fun draw(c: Canvas, ctx: Context, width: Int, height: Int, data: Data, withClock: Boolean) {
        val res = ctx.resources
        val d = res.displayMetrics.density
        @Suppress("DEPRECATION")
        val sp = res.displayMetrics.scaledDensity
        val month = data.month
        val today = data.today
        val dots = data.dots
        val events = data.events
        c.drawColor(Color.BLACK)

        val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
        val regular = Typeface.create("sans-serif", Typeface.NORMAL)
        val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fun paint(size: Float, color: Int, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size * sp; this.color = color; typeface = face
        }

        if (withClock) {
            val clockP = paint(76f, Color.WHITE, light).apply { textAlign = Paint.Align.CENTER }
            val dateP = paint(16f, 0xFFC8C8C8.toInt(), regular).apply { textAlign = Paint.Align.CENTER }
            val now = Date()
            c.drawText(SimpleDateFormat("HH:mm", Locale.getDefault()).format(now), width / 2f, height * 0.20f, clockP)
            c.drawText(SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now).cap(), width / 2f, height * 0.20f + 30 * d, dateP)
        }
        // AOD: погода по центру под своими часами
        if (withClock && data.weather.isNotEmpty()) {
            val wP = paint(15f, 0xFFB0B0B0.toInt(), regular).apply { textAlign = Paint.Align.CENTER }
            val t = TextUtils.ellipsize(data.weather, wP, width - 56 * d, TextUtils.TruncateAt.END).toString()
            c.drawText(t, width / 2f, height * 0.20f + 58 * d, wP)
        }
        // AOD: зарядка — под погодой, жёлтым
        if (withClock && data.charging != null) {
            val cP = paint(14f, Ui.ACCENT, regular).apply { textAlign = Paint.Align.CENTER }
            val t = TextUtils.ellipsize(data.charging, cP, width - 56 * d, TextUtils.TruncateAt.END).toString()
            c.drawText(t, width / 2f, height * 0.20f + (if (data.weather.isNotEmpty()) 82 else 58) * d, cP)
        }

        val left = 28 * d
        val right = width - 28 * d
        // Экран блокировки: начало — по настройке, чтобы не залезать на часы Samsung любого стиля
        var y = if (withClock) height * 0.38f else height * Prefs.wallpaperTop(ctx) / 100f
        val bottomLimit = height * 0.80f  // ниже — ярлыки и значок отпечатка

        // Экран блокировки: зарядка — первой строкой (жёлтым), затем погода, затем календарь
        if (!withClock && data.charging != null) {
            val cP = paint(14f, Ui.ACCENT, regular)
            val t = TextUtils.ellipsize(data.charging, cP, width - 56 * d, TextUtils.TruncateAt.END).toString()
            c.drawText(t, 28 * d, y, cP)
            y += 26 * d
        }
        if (!withClock && data.weather.isNotEmpty()) {
            val wP = paint(15f, 0xFFB0B0B0.toInt(), regular)
            val t = TextUtils.ellipsize(data.weather, wP, width - 56 * d, TextUtils.TruncateAt.END).toString()
            c.drawText(t, 28 * d, y, wP)
            y += 30 * d
        }

        // Заголовок месяца
        val title = paint(17f, Color.WHITE, regular)
        c.drawText(SimpleDateFormat("LLLL yyyy", Locale.getDefault()).format(month.time).cap(), left, y, title)
        y += 14 * d

        // Дни недели
        val colW = (right - left) / 7
        val head = paint(11f, Ui.DIM, regular).apply { textAlign = Paint.Align.CENTER }
        val firstDow = Calendar.getInstance().firstDayOfWeek
        val names = DateFormatSymbols.getInstance().shortWeekdays
        y += 14 * d
        for (i in 0 until 7) {
            val dow = (firstDow - 1 + i) % 7 + 1
            c.drawText(names[dow].take(2), left + colW * i + colW / 2, y, head)
        }

        // Сетка дней
        val cm = month.clone() as Calendar
        val offset = (cm.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7
        val daysIn = cm.getActualMaximum(Calendar.DAY_OF_MONTH)
        val rowH = 34 * d
        val num = paint(14f, Color.WHITE, light).apply { textAlign = Paint.Align.CENTER }
        val numToday = paint(14f, Color.BLACK, medium).apply { textAlign = Paint.Align.CENTER }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM }
        y += 8 * d
        for (n in 1..daysIn) {
            val i = offset + n - 1
            val col = i % 7
            val row = i / 7
            val cx = left + colW * col + colW / 2
            val cy = y + rowH * row + rowH / 2
            cm.set(Calendar.DAY_OF_MONTH, n)
            val ms = cm.timeInMillis
            if (ms == today) {
                c.drawCircle(cx, cy - 2 * d, 14 * d, fill)
                c.drawText(n.toString(), cx, cy + 3 * d, numToday)
            } else {
                c.drawText(n.toString(), cx, cy + 3 * d, num)
                if (ms in dots) c.drawCircle(cx, cy + 11 * d, 1.6f * d, dotP)
            }
        }
        val rows = (offset + daysIn + 6) / 7
        y += rowH * rows + 10 * d

        // Разделитель
        val line = Paint().apply { color = Ui.FAINT; strokeWidth = 1f }
        c.drawLine(left, y, right, y, line)
        y += 24 * d

        // События по дням
        val dayHead = paint(13f, Color.WHITE, medium)
        val timeP = paint(12f, Ui.DIM, regular)
        val titleP = paint(15f, Color.WHITE, regular)
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        val tf = SimpleDateFormat("HH:mm", Locale.getDefault())
        val now = System.currentTimeMillis()
        if (!CalendarRepo.hasPermission(ctx)) {
            c.drawText("Нет доступа к календарю — откройте Minimal", left, y, timeP)
            return
        }
        if (events.isEmpty()) {
            c.drawText("Событий нет", left, y, timeP)
            return
        }
        val groups = events.groupBy { maxOf(it.dayStart, today) }.toSortedMap()
        loop@ for ((day, evs) in groups) {
            if (y + 20 * d > bottomLimit) break
            c.drawText(dayName(day, today), left, y, dayHead)
            y += 22 * d
            for (ev in evs.sortedWith(compareBy<CalEvent>({ !it.allDay }, { it.begin }))) {
                if (y + 6 * d > bottomLimit) break@loop
                val alpha = if (!ev.allDay && ev.end < now) 100 else 255
                timeP.alpha = alpha; titleP.alpha = alpha
                c.drawText(if (ev.allDay) "весь день" else tf.format(Date(ev.begin)), left, y, timeP)
                bar.color = if (ev.color != 0) ev.color or 0xFF000000.toInt() else Color.WHITE
                bar.alpha = alpha
                c.drawRoundRect(left + 62 * d, y - 13 * d, left + 65 * d, y + 3 * d, 2 * d, 2 * d, bar)
                val maxW = right - (left + 74 * d)
                val t = TextUtils.ellipsize(ev.title, titleP, maxW, TextUtils.TruncateAt.END).toString()
                c.drawText(t, left + 74 * d, y, titleP)
                y += 24 * d
            }
            y += 8 * d
        }
    }

    private fun dayName(day: Long, today: Long): String = when (day) {
        today -> "Сегодня"
        CalendarRepo.addDays(today, 1) -> "Завтра"
        else -> SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(day)).cap()
    }

}
