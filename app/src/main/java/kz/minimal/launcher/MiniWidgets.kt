package kz.minimal.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Свои минималистичные виджеты лаунчера (только текст).
 * Чтобы добавить новый: новый пункт в MiniType + ветка в MiniPanel.compute() и onTap().
 */
enum class MiniType(val title: String, val short: String) {
    CLAUDE("Лимиты Claude (рядом с часами)", "claude"),
    STATUS("Статус: сигнал, Wi-Fi, звук, заряд (сверху)", "статус"),
    MUSIC("Музыка: трек и кнопки ⏮ ⏯ ⏭", "музыка"),
    FX("Курс валют", "курс"),
    EVENT("Ближайшее событие", "дальше"),
    WEATHER("Погода", "погода"),
    BATTERY("Батарея и шаги", "заряд"),
    SCREEN("Экранное время", "экран"),
}

// ======================= сеть =======================

object Http {
    fun get(url: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to body
        } finally {
            c.disconnect()
        }
    }
}

// ======================= данные =======================

object MiniData {

    fun nextEvent(ctx: Context): String {
        if (!CalendarRepo.hasPermission(ctx)) return "нет доступа к календарю"
        val now = System.currentTimeMillis()
        val today = CalendarRepo.dayStart(now)
        val e = CalendarRepo.query(ctx, today, CalendarRepo.addDays(today, 8))
            .filter { !it.allDay && it.end > now }
            .minByOrNull { it.begin } ?: return "событий на неделю нет"
        val tf = SimpleDateFormat("HH:mm", Locale.getDefault())
        val whenText = when {
            e.begin <= now -> "сейчас, до ${tf.format(Date(e.end))}"
            e.begin - now < 60 * 60_000L -> "через ${((e.begin - now) + 59_999) / 60_000} мин"
            e.dayStart == today -> "в ${tf.format(Date(e.begin))}"
            e.dayStart == CalendarRepo.addDays(today, 1) -> "завтра ${tf.format(Date(e.begin))}"
            else -> SimpleDateFormat("EE, d MMM HH:mm", Locale.getDefault()).format(Date(e.begin))
        }
        return "$whenText · ${e.title}"
    }

    fun battery(ctx: Context): String {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val b = "$pct%" + if (bm.isCharging) " ⚡" else ""
        val steps = StepTracker.today(ctx) ?: return b
        return "$b · ${groupDigits(steps)} ${plural(steps, "шаг", "шага", "шагов")}"
    }

    fun screen(ctx: Context, apps: List<AppEntry>): String {
        if (!AppRepository.hasUsageAccess(ctx)) return "нет доступа к статистике"
        val total = formatUsage(apps.sumOf { it.usageMs }).ifEmpty { "0 м" }
        val top = apps.filter { it.usageMs >= 60_000 }.sortedByDescending { it.usageMs }.take(3)
        if (top.isEmpty()) return total
        return "$total · " + top.joinToString(", ") { "${it.label} ${formatUsage(it.usageMs)}" }
    }

    /** Open-Meteo: бесплатно и без ключа. Кэш 30 минут. Город — по геолокации, иначе Алматы. */
    fun weather(ctx: Context, force: Boolean): String {
        WeatherSource.appText(ctx)?.let { return it }      // выбрано погодное приложение
        val cached = Prefs.weatherText(ctx)
        if (!force && cached.isNotEmpty() && System.currentTimeMillis() - Prefs.weatherAt(ctx) < 30 * 60_000L) {
            return cached
        }
        val loc = lastLocation(ctx)
        val lat = loc?.latitude ?: 43.238
        val lon = loc?.longitude ?: 76.889
        return try {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f" +
                    "&current=temperature_2m,weather_code" +
                    "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1",
                lat, lon
            )
            Energy.add(ctx, Energy.NET_WEATHER)
            val (code, body) = Http.get(url)
            if (code != 200) return cached.ifEmpty { "нет данных" }
            val js = JSONObject(body)
            val cur = js.getJSONObject("current")
            val daily = js.getJSONObject("daily")
            val t = cur.getDouble("temperature_2m").roundToInt()
            val max = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
            val min = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt()
            val text = "${deg(t)} · ${wmo(cur.getInt("weather_code"))} · ${deg(min)}…${deg(max)}"
            Prefs.setWeather(ctx, text, System.currentTimeMillis())
            text
        } catch (_: Exception) {
            cached.ifEmpty { "нет сети" }
        }
    }

    private fun lastLocation(ctx: Context): Location? {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun deg(t: Int) = (if (t < 0) "−${-t}" else "$t") + "°"

    private fun wmo(c: Int) = when (c) {
        0 -> "ясно"
        1 -> "почти ясно"
        2 -> "облачно"
        3 -> "пасмурно"
        45, 48 -> "туман"
        51, 53, 55 -> "морось"
        56, 57, 66, 67 -> "ледяной дождь"
        61, 63, 65 -> "дождь"
        71, 73, 75 -> "снег"
        77 -> "снежная крупа"
        80, 81, 82 -> "ливень"
        85, 86 -> "снегопад"
        95 -> "гроза"
        96, 99 -> "гроза с градом"
        else -> "—"
    }

    private fun groupDigits(n: Long) = String.format(Locale("ru"), "%,d", n).replace(',', ' ')

    fun plural(n: Long, one: String, few: String, many: String): String {
        val m10 = (n % 10).toInt()
        val m100 = (n % 100).toInt()
        return when {
            m10 == 1 && m100 != 11 -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
    }
}

// ======================= полоска прогресса =======================

class MiniBar(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.FAINT }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, bg)
        if (fraction > 0f) {
            fg.color = if (fraction >= 0.8f) Ui.ACCENT else Color.WHITE
            c.drawRoundRect(0f, 0f, width * fraction, height.toFloat(), r, r, fg)
        }
    }
}

// ======================= панель на главном экране =======================

class MiniPanel(private val act: Activity, private val onChanged: () -> Unit) {

    companion object {
        const val REQ_CLAUDE = 201
        const val REQ_LOCATION = 202
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    /** Блок справа от часов. */
    val claudeBox = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
        setPadding(act.dp(8), 0, act.dp(8), act.dp(10))
    }

    /** Строки под датой. */
    val lines = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(act.dp(8), act.dp(14), act.dp(8), 0)
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    fun refresh(apps: List<AppEntry>, force: Boolean = false) {
        if (busy) return
        busy = true
        val enabled = Prefs.miniEnabled(act)
        val order = Prefs.miniOrder(act)
        val claudeOn = MiniType.CLAUDE in enabled
        val req = if (claudeOn) ClaudeUsage.request(act) else null
        val needClaude = req != null && (force || ClaudeUsage.isStale(act))

        io.execute {
            val values = LinkedHashMap<MiniType, String>()
            for (t in order) {
                if (t == MiniType.CLAUDE || t == MiniType.STATUS || t !in enabled) continue
                values[t] = try { compute(t, apps, force) } catch (_: Exception) { "—" }
            }
            val status = if (needClaude && req != null) ClaudeUsage.refresh(act, req) else null
            main.post {
                busy = false
                if (act.isDestroyed) return@post
                if (status != null) Prefs.setClaudeStatus(act, status.name)
                renderLines(values)
                renderClaude(claudeOn)
                refreshStatus()
            }
        }
    }

    fun shutdown() = io.shutdown()

    private fun compute(t: MiniType, apps: List<AppEntry>, force: Boolean): String = when (t) {
        MiniType.EVENT -> MiniData.nextEvent(act)
        MiniType.WEATHER -> MiniData.weather(act, force)
        MiniType.FX -> Currency.text(act, force)
        MiniType.BATTERY -> MiniData.battery(act)
        MiniType.SCREEN -> MiniData.screen(act, apps)
        MiniType.CLAUDE, MiniType.STATUS, MiniType.MUSIC -> ""
    }

    /** Строка статуса сверху — дёшево, обновляется на главном потоке каждые несколько секунд. */
    val status = StatusRow(act)

    /** Панель плеера — постоянный вид, обновляется сам по событиям плеера. */
    val music = MusicPanel(act)

    fun refreshStatus() = status.render(MiniType.STATUS in Prefs.miniEnabled(act))

    // ---------- строки ----------

    private fun renderLines(values: Map<MiniType, String>) {
        lines.removeAllViews()
        for ((t, v) in values) {
            if (t == MiniType.MUSIC) {
                (music.view.parent as? ViewGroup)?.removeView(music.view)
                lines.addView(music.view)
                continue
            }
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, act.dp(3), 0, act.dp(3))
                setOnClickListener { onTap(t) }
                if (t == MiniType.WEATHER) setOnLongClickListener { WeatherSource.chooseDialog(act) { onChanged() }; true }
                if (t == MiniType.FX) setOnLongClickListener { Currency.settings(act) { onChanged() }; true }
            }
            row.addView(act.label(t.short, 12f, Ui.DIM, Ui.REGULAR), LinearLayout.LayoutParams(act.dp(60), WRAP))
            row.addView(act.label(v, 15f, Color.WHITE, Ui.LIGHT).apply {
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            lines.addView(row)
        }
        lines.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onTap(t: MiniType) {
        when (t) {
            MiniType.EVENT -> {
                val b = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
                ContentUris.appendId(b, System.currentTimeMillis())
                act.safeStart(Intent(Intent.ACTION_VIEW, b.build()))
            }
            MiniType.WEATHER -> {
                val src = WeatherSource.pkg(act)
                if (src.isNotEmpty()) {
                    act.packageManager.getLaunchIntentForPackage(src)?.let { act.safeStart(it) }
                    return
                }
                if (act.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    act.toast("Разрешите геолокацию, чтобы погода была для вашего места (по умолчанию Алматы)")
                    act.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
                } else {
                    act.toast("Обновляю погоду…")
                    onChanged()
                }
            }
            MiniType.BATTERY -> {
                if (StepTracker.available(act) && !StepTracker.hasPermission(act)) {
                    act.requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), REQ_LOCATION)
                } else {
                    act.safeStart(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
                }
            }
            MiniType.SCREEN -> {
                val wellbeing = act.packageManager.getLaunchIntentForPackage("com.samsung.android.forest")
                if (wellbeing != null) act.safeStart(wellbeing)
                else act.safeStart(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            MiniType.FX -> Currency.openSource(act)
            MiniType.CLAUDE, MiniType.STATUS, MiniType.MUSIC -> {}
        }
    }

    // ---------- Claude ----------

    private fun renderClaude(on: Boolean) {
        claudeBox.removeAllViews()
        claudeBox.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) return

        val status = Prefs.claudeStatus(act)
        val lim = ClaudeUsage.cached(act)
        val logged = ClaudeUsage.loggedIn(act)

        claudeBox.addView(act.label("Claude", 12f, Ui.DIM, Ui.MEDIUM))
        when {
            !logged -> claudeBox.addView(act.label("войти →", 14f, Ui.ACCENT, Ui.REGULAR))
            lim == null -> claudeBox.addView(act.label(
                if (status == ClaudeUsage.Status.AUTH.name) "войти снова →" else "загрузка…",
                13f, if (status == ClaudeUsage.Status.AUTH.name) Ui.ACCENT else Ui.DIM, Ui.REGULAR
            ))
            else -> {
                barRow("5 ч", lim.fivePct)
                barRow("нед", lim.weekPct)
                val left = lim.fiveReset - System.currentTimeMillis()
                if (lim.fiveReset > 0 && left > 60_000) {
                    claudeBox.addView(act.label("сброс ${formatUsage(left)}", 11f, Ui.DIM, Ui.REGULAR))
                }
                if (status == ClaudeUsage.Status.AUTH.name) {
                    claudeBox.addView(act.label("войти снова →", 11f, Ui.ACCENT, Ui.REGULAR))
                }
            }
        }
        claudeBox.setOnClickListener {
            if (!ClaudeUsage.loggedIn(act) || Prefs.claudeStatus(act) == ClaudeUsage.Status.AUTH.name) openLogin()
            else { act.toast("Обновляю лимиты…"); onChanged() }
        }
        claudeBox.setOnLongClickListener {
            AlertDialog.Builder(act, Ui.DIALOG)
                .setItems(arrayOf("Обновить", "Открыть claude.ai/settings/usage", "Войти заново", "Выйти из Claude")) { _, i ->
                    when (i) {
                        0 -> onChanged()
                        1 -> act.safeStart(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("${ClaudeUsage.BASE}/settings/usage")))
                        2 -> openLogin()
                        3 -> { ClaudeUsage.logout(act); renderClaude(true) }
                    }
                }.show()
            true
        }
    }

    private fun barRow(name: String, pct: Int) {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, act.dp(3), 0, act.dp(1))
        }
        row.addView(act.label(name, 12f, Ui.DIM, Ui.REGULAR), LinearLayout.LayoutParams(act.dp(30), WRAP))
        row.addView(MiniBar(act).apply { fraction = if (pct < 0) 0f else pct / 100f },
            LinearLayout.LayoutParams(act.dp(64), act.dp(4)))
        row.addView(act.label(if (pct < 0) "—" else "$pct%", 13f, Color.WHITE, Ui.REGULAR).apply {
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(act.dp(42), WRAP))
        claudeBox.addView(row)
    }

    @Suppress("DEPRECATION")
    private fun openLogin() {
        act.startActivityForResult(Intent(act, ClaudeLoginActivity::class.java), REQ_CLAUDE)
    }

    // ---------- настройка ----------

    fun configure() {
        val order = Prefs.miniOrder(act)
        val en = Prefs.miniEnabled(act)
        val names = order.map { (if (it in en) "✓  " else "○  ") + it.title }.toTypedArray()
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Мини-виджеты")
            .setItems(names) { _, i -> itemActions(order[i]) }
            .setPositiveButton("Готово", null)
            .show()
    }

    private fun itemActions(t: MiniType) {
        val en = Prefs.miniEnabled(act).toMutableSet()
        val on = t in en
        val opts = mutableListOf(if (on) "Скрыть" else "Показать")
        if (t != MiniType.CLAUDE && t != MiniType.STATUS) opts += "Выше"
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle(t.title)
            .setItems(opts.toTypedArray()) { _, i ->
                if (i == 0) {
                    if (on) en.remove(t) else en.add(t)
                    Prefs.setMiniEnabled(act, en)
                } else {
                    val order = Prefs.miniOrder(act).toMutableList()
                    val idx = order.indexOf(t)
                    if (idx > 2) { order.removeAt(idx); order.add(idx - 1, t) }   // 0 и 1 — Claude и статус
                    Prefs.setMiniOrder(act, order)
                }
                onChanged()
                configure()
            }
            .show()
    }
}
