package kz.minimal.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Шаги за сегодня по датчику шагов телефона.
 * Датчик считает шаги с момента включения телефона, поэтому мы запоминаем
 * «точку отсчёта» на начало дня. Снимки делаются при каждом выключении экрана
 * и открытии лаунчера. Цифра близка к Samsung Health, но может немного отличаться
 * (часы Galaxy Watch сюда не входят).
 */
object StepTracker {

    fun hasPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    fun available(c: Context) =
        c.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    /** Снять показание датчика (асинхронно), потом вызвать done на главном потоке. */
    fun sample(c: Context, done: (() -> Unit)? = null) {
        val sm = c.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        if (sm == null || sensor == null || !hasPermission(c)) { done?.invoke(); return }
        val app = c.applicationContext
        val main = Handler(Looper.getMainLooper())
        val listener = object : SensorEventListener {
            var finished = false
            override fun onSensorChanged(e: SensorEvent) {
                if (finished) return
                finished = true
                sm.unregisterListener(this)
                record(app, e.values[0].toLong())
                done?.invoke()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, main)
        main.postDelayed({
            if (!listener.finished) {
                listener.finished = true
                sm.unregisterListener(listener)
                done?.invoke()
            }
        }, 3000)
    }

    /** null — датчика или разрешения нет. */
    fun today(c: Context): Long? {
        if (!hasPermission(c) || !available(c)) return null
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        if (Prefs.stepBaseDay(c) != today) return 0
        return maxOf(0L, Prefs.stepLast(c) - Prefs.stepBase(c))
    }

    private fun record(c: Context, value: Long) {
        val today = CalendarRepo.dayStart(System.currentTimeMillis())
        var base = Prefs.stepBase(c)
        val baseDay = Prefs.stepBaseDay(c)
        val last = Prefs.stepLast(c)
        val lastDay = Prefs.stepLastDay(c)

        if (baseDay != today) {
            // Новый день: отсчёт от последнего вчерашнего снимка (если он был вчера).
            base = if (lastDay > 0 && CalendarRepo.addDays(lastDay, 1) == today && last in 0..value) last else value
        } else if (value < last) {
            // Телефон перезагружался — датчик начал с нуля. Сохраняем уже пройденное сегодня.
            val alreadyToday = maxOf(0L, last - base)
            base = -alreadyToday
        }
        Prefs.setSteps(c, base = base, baseDay = today, last = value, lastDay = today)
    }
}
