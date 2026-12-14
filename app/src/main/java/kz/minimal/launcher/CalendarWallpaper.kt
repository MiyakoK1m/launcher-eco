package kz.minimal.launcher

import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.CalendarContract
import android.service.wallpaper.WallpaperService
import android.text.TextPaint
import android.text.TextUtils
import android.view.SurfaceHolder
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Живые обои для экрана блокировки: календарь на месяц и список событий.
 * Обои рисуются ПОД системным экраном блокировки Samsung и не перекрывают его,
 * поэтому разблокировка отпечатком работает как обычно.
 * Верх (часы Samsung) и низ (ярлыки и значок отпечатка) оставлены пустыми.
 */
class CalendarWallpaper : WallpaperService() {

    override fun onCreateEngine(): Engine = CalEngine()

    inner class CalEngine : Engine() {
        private val worker = HandlerThread("wp").apply { start() }
        private val bg = Handler(worker.looper)
        private val main = Handler(Looper.getMainLooper())
        private var visible = false
        private var width = 0
        private var height = 0

        private val tick = object : Runnable {
            override fun run() {
                if (visible) {
                    requestDraw()
                    main.postDelayed(this, 60_000)
                }
            }
        }

        private val calendarObserver = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = requestDraw()
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(false)
            try {
                contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, calendarObserver)
            } catch (_: Exception) {
            }
        }

        override fun onDestroy() {
            main.removeCallbacksAndMessages(null)
            try { contentResolver.unregisterContentObserver(calendarObserver) } catch (_: Exception) {}
            worker.quitSafely()
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            width = w; height = h
            requestDraw()
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            main.removeCallbacks(tick)
            if (v) main.post(tick)
        }

        private fun requestDraw() {
            bg.post { drawFrame() }
        }

        private fun drawFrame() {
            if (width == 0 || height == 0) return
            val today = CalendarRepo.dayStart(System.currentTimeMillis())
            val monthStart = Calendar.getInstance().apply { timeInMillis = today; set(Calendar.DAY_OF_MONTH, 1) }
            val monthEnd = (monthStart.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis
            val month = CalendarRepo.query(this@CalendarWallpaper, monthStart.timeInMillis, monthEnd)
            val dots = HashSet<Long>()
            for (ev in month) {
                var d = ev.dayStart
                var guard = 0
                while (d < ev.dayEnd && guard++ < 62) { dots.add(d); d = CalendarRepo.addDays(d, 1) }
            }
            val days = Prefs.lockDays(this@CalendarWallpaper)
            val upcoming = CalendarRepo.query(this@CalendarWallpaper, today, CalendarRepo.addDays(today, days))

            val holder = surfaceHolder
            var c: Canvas? = null
            try {
                c = holder.lockCanvas() ?: return
                render(c, monthStart, today, dots, upcoming)
            } catch (_: Exception) {
            } finally {
                if (c != null) try { holder.unlockCanvasAndPost(c) } catch (_: Exception) {}
            }
        }

        private fun render(c: Canvas, month: Calendar, today: Long, dots: Set<Long>, events: List<CalEvent>) {
            val d = resources.displayMetrics.density
            val sp = resources.displayMetrics.scaledDensity
            c.drawColor(Color.BLACK)

            val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
            val regular = Typeface.create("sans-serif", Typeface.NORMAL)
            val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fun paint(size: Float, color: Int, face: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size * sp; this.color = color; typeface = face
            }

            val left = 28 * d
            val right = width - 28 * d
            var y = height * 0.38f            // выше — часы и дата Samsung
            val bottomLimit = height * 0.80f  // ниже — ярлыки и значок отпечатка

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
            if (!CalendarRepo.hasPermission(this@CalendarWallpaper)) {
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
}
