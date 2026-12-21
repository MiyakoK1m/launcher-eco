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
            Energy.add(this@CalendarWallpaper, Energy.WP_DRAW)
            val data = CalendarRenderer.loadWithWeather(this@CalendarWallpaper)
            val holder = surfaceHolder
            var c: Canvas? = null
            try {
                c = holder.lockCanvas() ?: return
                CalendarRenderer.draw(c, this@CalendarWallpaper, width, height, data, withClock = false)
            } catch (_: Exception) {
            } finally {
                if (c != null) try { holder.unlockCanvasAndPost(c) } catch (_: Exception) {}
            }
        }
    }
}
