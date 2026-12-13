package kz.minimal.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.LinearLayout

/** Четыре столбика уровня сигнала. */
class SignalBars(ctx: Context) : View(ctx) {
    var level = 0
        set(v) { field = v.coerceIn(0, 4); invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val n = 4
        val gap = width * 0.14f
        val bw = (width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = height * (i + 1) / n.toFloat()
            val x = i * (bw + gap)
            paint.color = if (i < level) Color.WHITE else Ui.FAINT
            c.drawRoundRect(x, height - h, x + bw, height.toFloat(), bw / 3, bw / 3, paint)
        }
    }
}

/** Свой статус вместо системной строки: оператор, сигнал, Wi-Fi, звук, заряд. */
object StatusData {
    data class S(
        val airplane: Boolean,
        val operator: String,
        val noSim: Boolean,
        val cellLevel: Int,
        val wifi: Boolean,
        val wifiLevel: Int,
        val ringer: Int,
        val battery: Int,
        val charging: Boolean,
    )

    fun read(c: Context): S {
        val airplane = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val tm = c.getSystemService(TelephonyManager::class.java)
        val noSim = tm == null || tm.simState != TelephonyManager.SIM_STATE_READY
        val operator = try { tm?.networkOperatorName.orEmpty().trim() } catch (_: Exception) { "" }
        val cell = try { tm?.signalStrength?.level ?: 0 } catch (_: Exception) { 0 }

        var wifi = false
        var wifiLevel = 0
        try {
            val cm = c.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifi = true
                val wm = c.getSystemService(WifiManager::class.java)
                val rssi = caps.signalStrength
                wifiLevel = if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 4 else {
                    val max = wm.maxSignalLevel.coerceAtLeast(1)
                    Math.round(wm.calculateSignalLevel(rssi) * 4f / max)
                }
            }
        } catch (_: Exception) {
        }

        val am = c.getSystemService(AudioManager::class.java)
        val bm = c.getSystemService(BatteryManager::class.java)
        return S(
            airplane, operator, noSim, cell, wifi, wifiLevel,
            am.ringerMode, bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging,
        )
    }
}

class StatusRow(private val act: Activity) {

    val view = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(2))
    }

    fun render(enabled: Boolean) {
        view.removeAllViews()
        view.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) return
        val s = try { StatusData.read(act) } catch (_: Exception) { return }

        if (s.airplane) {
            item("авиарежим")
        } else if (s.noSim) {
            item("нет SIM")
        } else {
            item(s.operator.take(12).lowercase(), bars = s.cellLevel)
        }
        if (s.wifi) item("wi-fi", bars = s.wifiLevel)
        when (s.ringer) {
            AudioManager.RINGER_MODE_SILENT -> item("без звука")
            AudioManager.RINGER_MODE_VIBRATE -> item("вибро")
        }
        item(
            "${s.battery}%" + if (s.charging) " ⚡" else "",
            color = if (s.battery <= 20 && !s.charging) Ui.ACCENT else Color.WHITE,
            last = true,
        )
    }

    private fun item(text: String, bars: Int? = null, color: Int = Ui.DIM, last: Boolean = false) {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, if (last) 0 else act.dp(14), 0)
        }
        if (text.isNotEmpty()) box.addView(act.label(text, 11f, color, Ui.REGULAR))
        if (bars != null) {
            box.addView(SignalBars(act).apply { level = bars },
                LinearLayout.LayoutParams(act.dp(14), act.dp(10)).apply { marginStart = act.dp(5) })
        }
        view.addView(box)
    }
}

/** Скрыть/показать системную строку сверху на экранах лаунчера. Свайп от края покажет её временно. */
fun Activity.applyStatusBarPref() {
    val c = window.insetsController ?: return
    if (Prefs.hideStatusBar(this)) {
        c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsets.Type.statusBars())
    } else {
        c.show(WindowInsets.Type.statusBars())
    }
}
