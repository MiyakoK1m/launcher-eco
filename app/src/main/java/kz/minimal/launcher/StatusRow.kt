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

private val ICON = 0xFFD0D0D0.toInt()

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
            paint.color = if (i < level) ICON else Ui.FAINT
            c.drawRoundRect(x, height - h, x + bw, height.toFloat(), bw / 3, bw / 3, paint)
        }
    }
}

/** Классический значок Wi-Fi: точка и три дуги, яркость по уровню сигнала. */
class WifiIcon(ctx: Context) : View(ctx) {
    var level = 4
        set(v) { field = v.coerceIn(0, 4); invalidate() }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = h * 0.13f
        stroke.strokeWidth = sw
        val cx = w / 2
        val cy = h - sw
        fill.color = if (level >= 1) ICON else Ui.FAINT
        c.drawCircle(cx, cy - sw * 0.2f, sw * 0.85f, fill)
        val radii = floatArrayOf(h * 0.36f, h * 0.62f, h * 0.88f)
        for (i in radii.indices) {
            val r = radii[i]
            stroke.color = if (level >= i + 2) ICON else Ui.FAINT
            rect.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(rect, 225f, 90f, false, stroke)
        }
    }
}

/** Режим звука: динамик с волнами / вибро (телефон с волнами по бокам) / динамик перечёркнут. */
class SoundIcon(ctx: Context) : View(ctx) {
    var mode = AudioManager.RINGER_MODE_NORMAL
        set(v) { field = v; invalidate() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ICON }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ICON
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        stroke.strokeWidth = h * 0.1f

        if (mode == AudioManager.RINGER_MODE_VIBRATE) {
            // корпус телефона
            rect.set(w * 0.34f, h * 0.08f, w * 0.66f, h * 0.92f)
            c.drawRoundRect(rect, w * 0.06f, w * 0.06f, stroke)
            // волны вибрации слева и справа
            for (side in listOf(-1f, 1f)) {
                val x0 = if (side < 0) w * 0.2f else w * 0.8f
                val x1 = if (side < 0) w * 0.06f else w * 0.94f
                path.reset()
                path.moveTo(x0, h * 0.25f); path.lineTo(x1, h * 0.38f)
                path.lineTo(x0, h * 0.5f); path.lineTo(x1, h * 0.62f); path.lineTo(x0, h * 0.75f)
                c.drawPath(path, stroke)
            }
            return
        }

        // динамик
        path.reset()
        path.moveTo(w * 0.04f, h * 0.36f)
        path.lineTo(w * 0.22f, h * 0.36f)
        path.lineTo(w * 0.48f, h * 0.1f)
        path.lineTo(w * 0.48f, h * 0.9f)
        path.lineTo(w * 0.22f, h * 0.64f)
        path.lineTo(w * 0.04f, h * 0.64f)
        path.close()
        c.drawPath(path, fill)

        if (mode == AudioManager.RINGER_MODE_SILENT) {
            c.drawLine(w * 0.62f, h * 0.32f, w * 0.94f, h * 0.68f, stroke)
            c.drawLine(w * 0.62f, h * 0.68f, w * 0.94f, h * 0.32f, stroke)
        } else {
            val cx = w * 0.48f
            val cy = h / 2
            for (r in floatArrayOf(w * 0.24f, w * 0.44f)) {
                rect.set(cx - r, cy - r, cx + r, cy + r)
                c.drawArc(rect, -45f, 90f, false, stroke)
            }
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
            }
        } catch (_: Exception) {
        }

        val am = c.getSystemService(AudioManager::class.java)
        val bm = c.getSystemService(BatteryManager::class.java)
        return S(
            airplane, noSim, sims, wifi, wifiLevel,
            am.ringerMode, bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging,
        )
    }
}

/** Свой статус вместо системной строки. */
class StatusRow(private val act: Activity) {

    companion object { const val REQ_PHONE = 203 }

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

        when {
            s.airplane -> text("✈")
            s.noSim -> text("нет SIM")
            else -> s.sims.forEachIndexed { i, sim ->
                val box = group(gapAfter = if (i == s.sims.lastIndex) 14 else 8)
                if (sim.slot > 0) box.addView(act.label(sim.slot.toString(), 9f, Ui.DIM, Ui.MEDIUM).apply {
                    setPadding(0, 0, act.dp(3), 0)
                })
                box.addView(SignalBars(act).apply { level = sim.level },
                    LinearLayout.LayoutParams(act.dp(13), act.dp(10)))
            }
        }
        if (s.wifi) {
            group(14).addView(WifiIcon(act).apply { level = s.wifiLevel },
                LinearLayout.LayoutParams(act.dp(15), act.dp(11)))
        }
        group(14).addView(SoundIcon(act).apply { mode = s.ringer },
            LinearLayout.LayoutParams(act.dp(15), act.dp(12)))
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
