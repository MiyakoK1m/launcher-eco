package kz.minimal.launcher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.LinearLayout

private val ICON = 0xFFEDEDED.toInt()
private val ICON_OFF = 0xFF3A3A3A.toInt()

/** Сигнал в стиле One UI: под каждым столбиком точка; неактивные столбики — только точка. */
class SignalBars(ctx: Context) : View(ctx) {
    var level = 0
        set(v) { field = v.coerceIn(0, 4); invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val n = 4
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = w * 0.1f
        val bw = (w - gap * (n - 1)) / n
        val dot = bw                    // квадратная точка внизу
        val dotGap = bw * 0.55f
        val r = bw * 0.45f
        for (i in 0 until n) {
            val x = i * (bw + gap)
            val active = i < level
            paint.color = if (active) ICON else ICON_OFF
            c.drawRoundRect(x, h - dot, x + bw, h, r, r, paint)
            if (active) {
                val top = h - dot - dotGap - (h - dot - dotGap) * (i + 1) / n
                c.drawRoundRect(x, top, x + bw, h - dot - dotGap, r, r, paint)
            }
        }
    }
}

/** Wi-Fi в стиле One UI: сплошной веер из сегментов, цифра диапазона (5/6 ГГц) и стрелки обмена. */
class WifiIcon(ctx: Context) : View(ctx) {
    var level = 4
        set(v) { field = v.coerceIn(0, 4); invalidate() }
    var band = ""
        set(v) { field = v; invalidate() }
    var up = false
    var down = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val path = Path()
    private val outer = RectF()
    private val inner = RectF()

    private fun sector(cx: Float, cy: Float, r0: Float, r1: Float) {
        path.reset()
        outer.set(cx - r1, cy - r1, cx + r1, cy + r1)
        path.arcTo(outer, 225f, 90f, true)
        if (r0 <= 0f) {
            path.lineTo(cx, cy)
        } else {
            inner.set(cx - r0, cy - r0, cx + r0, cy + r0)
            path.arcTo(inner, 315f, -90f, false)
        }
        path.close()
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val fanW = h * 1.42f                       // ширина веера
        val cx = fanW / 2
        val cy = h * 0.98f
        val R = h * 0.98f
        val g = h * 0.09f                          // зазор между сегментами
        val bounds = floatArrayOf(0f, R * 0.40f, R * 0.70f, R)
        for (i in 0 until 3) {
            paint.color = if (level >= i + 1) ICON else ICON_OFF
            sector(cx, cy, if (i == 0) 0f else bounds[i] + g / 2, bounds[i + 1] - if (i < 2) g / 2 else 0f)
            c.drawPath(path, paint)
        }
        // справа: цифра диапазона сверху, стрелки снизу
        val x0 = fanW + h * 0.06f
        if (band.isNotEmpty()) {
            text.textSize = h * 0.5f
            text.color = ICON
            c.drawText(band, x0, h * 0.42f, text)
        }
        val aw = h * 0.16f
        drawArrow(c, x0 + aw * 0.5f, h * 0.55f, h * 0.98f, true, up)
        drawArrow(c, x0 + aw * 1.9f, h * 0.55f, h * 0.98f, false, down)
    }

    private fun drawArrow(c: Canvas, x: Float, top: Float, bottom: Float, isUp: Boolean, active: Boolean) {
        paint.color = if (active) ICON else ICON_OFF
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = height * 0.075f
        paint.strokeCap = Paint.Cap.ROUND
        c.drawLine(x, top, x, bottom, paint)
        val head = (bottom - top) * 0.38f
        if (isUp) {
            c.drawLine(x, top, x - head * 0.6f, top + head, paint)
            c.drawLine(x, top, x + head * 0.6f, top + head, paint)
        } else {
            c.drawLine(x, bottom, x - head * 0.6f, bottom - head, paint)
            c.drawLine(x, bottom, x + head * 0.6f, bottom - head, paint)
        }
        paint.style = Paint.Style.FILL
    }
}

/**
 * Режим звука в стиле One UI:
 *  звук — динамик с волнами; без звука — динамик перечёркнут;
 *  вибро — динамик перечёркнут + волнистая линия справа.
 */
class SoundIcon(ctx: Context) : View(ctx) {
    var mode = AudioManager.RINGER_MODE_NORMAL
        set(v) { field = v; invalidate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ICON }
    private val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ICON
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val s = h                                   // динамик занимает квадрат h×h слева
        stroke.strokeWidth = h * 0.1f

        // динамик: прямоугольник + раструб
        path.reset()
        path.moveTo(s * 0.06f, s * 0.34f)
        path.lineTo(s * 0.3f, s * 0.34f)
        path.lineTo(s * 0.62f, s * 0.06f)
        path.lineTo(s * 0.62f, s * 0.94f)
        path.lineTo(s * 0.3f, s * 0.66f)
        path.lineTo(s * 0.06f, s * 0.66f)
        path.close()
        c.drawPath(path, fill)

        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            val cx = s * 0.62f
            val cy = s / 2
            for (r in floatArrayOf(s * 0.2f, s * 0.38f)) {
                rect.set(cx - r, cy - r, cx + r, cy + r)
                c.drawArc(rect, -50f, 100f, false, stroke)
            }
            return
        }

        // перечёркивание: чёрный зазор + светлая линия
        cut.strokeWidth = h * 0.24f
        c.drawLine(s * 0.04f, s * 0.04f, s * 0.86f, s * 0.96f, cut)
        c.drawLine(s * 0.04f, s * 0.04f, s * 0.86f, s * 0.96f, stroke)

        if (mode == AudioManager.RINGER_MODE_VIBRATE) {
            // волнистая вертикальная линия справа
            val x = s * 0.98f
            val a = s * 0.11f
            path.reset()
            path.moveTo(x, s * 0.08f)
            var y = s * 0.08f
            val step = s * 0.21f
            var dir = 1f
            while (y < s * 0.9f) {
                path.quadTo(x + a * dir, y + step / 2, x, y + step)
                y += step
                dir = -dir
            }
            c.drawPath(path, stroke)
        }
    }
}

/** Данные для строки статуса. */
object StatusData {
    /** slot: 1 или 2 (0 — номер SIM неизвестен), level: 0..4 */
    data class Sim(val slot: Int, val level: Int)

    data class S(
        val airplane: Boolean,
        val noSim: Boolean,
        val sims: List<Sim>,
        val wifi: Boolean,
        val wifiLevel: Int,
        val wifiBand: String,
        val ringer: Int,
        val battery: Int,
        val charging: Boolean,
    )

    fun canReadSims(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    fun isDualSim(c: Context) = try {
        (c.getSystemService(TelephonyManager::class.java)?.activeModemCount ?: 1) >= 2
    } catch (_: Exception) { false }

    fun read(c: Context): S {
        val airplane = Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val tm = c.getSystemService(TelephonyManager::class.java)

        val sims = ArrayList<Sim>()
        if (canReadSims(c) && tm != null) {
            try {
                val sm = c.getSystemService(SubscriptionManager::class.java)
                sm?.activeSubscriptionInfoList?.sortedBy { it.simSlotIndex }?.forEach { info ->
                    val lvl = try {
                        tm.createForSubscriptionId(info.subscriptionId).signalStrength?.level ?: 0
                    } catch (_: Exception) { 0 }
                    sims += Sim(info.simSlotIndex + 1, lvl)
                }
            } catch (_: Exception) {
            }
        }
        val noSim = if (sims.isNotEmpty()) false else (tm == null || tm.simState != TelephonyManager.SIM_STATE_READY)
        if (sims.isEmpty() && !noSim) {
            sims += Sim(0, try { tm?.signalStrength?.level ?: 0 } catch (_: Exception) { 0 })
        }

        var wifi = false
        var wifiLevel = 0
        var band = ""
        try {
            val cm = c.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifi = true
                val wm = c.getSystemService(WifiManager::class.java)
                val rssi = caps.signalStrength
                wifiLevel = if (rssi == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) 4 else {
                    val max = wm.maxSignalLevel.coerceAtLeast(1)
                    Math.round(wm.calculateSignalLevel(rssi) * 4f / max).coerceAtLeast(1)
                }
                val f = (caps.transportInfo as? android.net.wifi.WifiInfo)?.frequency ?: 0
                band = when {
                    f >= 5925 -> "6"
                    f >= 4900 -> "5"
                    else -> ""
                }
            }
        } catch (_: Exception) {
        }

        val am = c.getSystemService(AudioManager::class.java)
        val bm = c.getSystemService(BatteryManager::class.java)
        return S(
            airplane, noSim, sims, wifi, wifiLevel, band,
            am.ringerMode, bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging,
        )
    }
}

/** Свой статус вместо системной строки. */
class StatusRow(private val act: Activity) {

    companion object { const val REQ_PHONE = 203 }

    private var lastRx = 0L
    private var lastTx = 0L

    val view = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(2))
        setOnClickListener {
            if (StatusData.isDualSim(act) && !StatusData.canReadSims(act)) {
                act.toast("Разрешите «Телефон», чтобы видеть сигнал обеих SIM")
                act.requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_PHONE)
            }
        }
    }

    fun render(enabled: Boolean) {
        view.removeAllViews()
        view.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) return
        val s = try { StatusData.read(act) } catch (_: Exception) { return }

        val rx = android.net.TrafficStats.getTotalRxBytes()
        val tx = android.net.TrafficStats.getTotalTxBytes()
        val down = lastRx in 1 until rx
        val up = lastTx in 1 until tx
        lastRx = rx; lastTx = tx

        // порядок как в строке Samsung: звук, Wi-Fi, сигнал SIM, заряд
        group(10).addView(SoundIcon(act).apply { mode = s.ringer },
            LinearLayout.LayoutParams(act.dp(if (s.ringer == AudioManager.RINGER_MODE_NORMAL) 16 else 15), act.dp(13)))
        if (s.wifi) {
            group(10).addView(WifiIcon(act).apply {
                level = s.wifiLevel; band = s.wifiBand; this.up = up; this.down = down
            }, LinearLayout.LayoutParams(act.dp(26), act.dp(13)))
        }
        when {
            s.airplane -> text("✈")
            s.noSim -> text("нет SIM")
            else -> s.sims.forEachIndexed { i, sim ->
                val box = group(gapAfter = if (i == s.sims.lastIndex) 12 else 7)
                if (sim.slot > 0) box.addView(act.label(sim.slot.toString(), 9f, 0xFFEDEDED.toInt(), Ui.MEDIUM).apply {
                    setPadding(0, 0, act.dp(2), act.dp(5))
                })
                box.addView(SignalBars(act).apply { level = sim.level },
                    LinearLayout.LayoutParams(act.dp(14), act.dp(13)))
            }
        }
        text(
            "${s.battery}%" + if (s.charging) " ⚡" else "",
            color = if (s.battery <= 20 && !s.charging) Ui.ACCENT else Color.WHITE,
        )
    }

    private fun group(gapAfter: Int): LinearLayout {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, act.dp(gapAfter), 0)
        }
        view.addView(box)
        return box
    }

    private fun text(t: String, color: Int = Ui.DIM) {
        view.addView(act.label(t, 11f, color, Ui.REGULAR).apply {
            if (color == Ui.DIM) setPadding(0, 0, act.dp(14), 0)
        })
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
