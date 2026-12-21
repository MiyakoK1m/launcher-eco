package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Учёт энергопотребления лаунчера. Android не даёт обычным приложениям точный расход
 * батареи по функциям, поэтому считаем сами: сколько работали затратные части
 * и как реально садится батарея при выключенном экране (с AOD и без).
 * Хранится по дням, последние 8 дней.
 */
object Energy {
    // ключи счётчиков
    const val AOD_MS = "aod_ms"                // сколько AOD был на экране
    const val AOD_BRIGHT = "aod_bright"        // сумма (яркость × мс) — для средней яркости
    const val AOD_LAUNCH = "aod_launch"        // сколько раз включался
    const val POLL_MS = "poll_ms"              // активное слежение за блокировками (раз в 0,5 с)
    const val NET_CLAUDE = "net_claude"
    const val NET_WEATHER = "net_weather"
    const val NET_UPDATE = "net_update"
    const val WP_DRAW = "wp_draw"              // перерисовки обоев экрана блокировки
    const val OFF_MS = "off_ms"                // сон без AOD: время
    const val OFF_DROP = "off_drop"            // сон без AOD: потеря заряда, сотые доли %
    const val OFF_AOD_MS = "off_aod_ms"        // сон с включённым AOD
    const val OFF_AOD_DROP = "off_aod_drop"

    private fun day(t: Long = System.currentTimeMillis()) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))

    @Synchronized
    fun add(c: Context, key: String, value: Long = 1) {
        try {
            val root = JSONObject(Prefs.energyJson(c))
            val d = day()
            val o = root.optJSONObject(d) ?: JSONObject().also { root.put(d, it) }
            o.put(key, o.optLong(key, 0) + value)
            // храним только последние 8 дней
            val keys = root.keys().asSequence().toList().sorted()
            if (keys.size > 8) keys.take(keys.size - 8).forEach { root.remove(it) }
            Prefs.setEnergyJson(c, root.toString())
        } catch (_: Exception) {
        }
    }

    /** Сумма по ключу за последние [days] дней (включая сегодня). */
    fun sum(c: Context, key: String, days: Int): Long {
        val root = try { JSONObject(Prefs.energyJson(c)) } catch (_: Exception) { return 0 }
        val now = System.currentTimeMillis()
        return (0 until days).sumOf { i -> root.optJSONObject(day(now - i * 86_400_000L))?.optLong(key, 0) ?: 0L }
    }

    // ---------- сон: от выключения экрана до разблокировки ----------

    private fun battery(c: Context): Pair<Int, Boolean> {
        val bm = c.getSystemService(BatteryManager::class.java)
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to bm.isCharging
    }

    fun sleepStart(c: Context) {
        if (Prefs.energySleepAt(c) > 0) return             // уже идёт (AOD включал экран)
        val (pct, charging) = battery(c)
        if (charging) return
        Prefs.setEnergySleep(c, System.currentTimeMillis(), pct, Prefs.aodEnabled(c))
    }

    fun sleepEnd(c: Context) {
        val at = Prefs.energySleepAt(c)
        if (at <= 0) return
        Prefs.setEnergySleep(c, 0, 0, false)
        val (pct, charging) = battery(c)
        val ms = System.currentTimeMillis() - at
        if (charging || ms < 10 * 60_000L) return            // короткие и на зарядке не считаем
        val drop = (Prefs.energySleepPct(c) - pct).coerceAtLeast(0)
        if (Prefs.energySleepAod(c)) { add(c, OFF_AOD_MS, ms); add(c, OFF_AOD_DROP, drop * 100L) }
        else { add(c, OFF_MS, ms); add(c, OFF_DROP, drop * 100L) }
    }

    // ---------- отчёт ----------

    private fun hm(ms: Long): String = formatUsage(ms).ifEmpty { if (ms > 0) "меньше минуты" else "0 м" }

    private fun perHour(dropX100: Long, ms: Long): Double? =
        if (ms < 60 * 60_000L) null else dropX100 / 100.0 / (ms / 3_600_000.0)

    fun report(a: Activity, days: Int): String {
        val sb = StringBuilder()
        val tips = ArrayList<String>()
        fun line(s: String = "") = sb.append(s).append('\n')

        // AOD
        val aodMs = sum(a, AOD_MS, days)
        val aodBright = if (aodMs > 0) sum(a, AOD_BRIGHT, days).toDouble() / aodMs else 0.0
        val aodEst = when {
            aodBright <= 0.07 -> 2.0
            aodBright <= 0.2 -> 3.0
            aodBright <= 0.45 -> 4.5
            else -> 7.0
        }
        line("СВОЙ AOD — ${if (Prefs.aodEnabled(a)) "включён" else "выключен"}")
        if (aodMs > 0) {
            line("• на экране: ${hm(aodMs)}, включался ${sum(a, AOD_LAUNCH, days)} раз")
            line("• средняя яркость: ${(aodBright * 100).roundToInt()}%")
            line("• оценка расхода: ~${(aodEst * aodMs / 3_600_000.0).roundToInt()}% заряда за период")
            if (Prefs.aodMinutes(a) == 0 || Prefs.aodMinutes(a) >= 60) tips += "AOD показывается долго — поставьте таймер 15–30 мин (⚙ → Экран блокировки и AOD → «AOD: время показа»)."
            if (aodBright > 0.2) tips += "Яркость AOD высокая (${(aodBright * 100).roundToInt()}%) — выберите «низкую» или «авто» (⚙ → Экран блокировки и AOD → «AOD: яркость»)."
        } else line("• не показывался")
        line()

        // Сон: реальный расход при выключенном экране
        val offMs = sum(a, OFF_MS, days); val offDrop = sum(a, OFF_DROP, days)
        val offAodMs = sum(a, OFF_AOD_MS, days); val offAodDrop = sum(a, OFF_AOD_DROP, days)
        val noAod = perHour(offDrop, offMs)
        val withAod = perHour(offAodDrop, offAodMs)
        line("БАТАРЕЯ ПРИ ВЫКЛЮЧЕННОМ ЭКРАНЕ (замер)")
        line("• без своего AOD: " + (noAod?.let { "%.1f%% в час (за %s)".format(it, hm(offMs)) } ?: "мало данных"))
        line("• со своим AOD: " + (withAod?.let { "%.1f%% в час (за %s)".format(it, hm(offAodMs)) } ?: "мало данных"))
        if (noAod != null && withAod != null && withAod > noAod + 0.5) {
            tips += "Свой AOD добавляет ≈ %.1f%% в час. Если важнее батарея — верните AOD Samsung (он экономнее).".format(withAod - noAod)
        }
        if (noAod != null && noAod > 1.5) tips += "Даже без AOD телефон теряет %.1f%% в час во сне — проверьте Настройки → Батарея → «Использование батареи»: часто виноваты другие приложения.".format(noAod)
        line()

        // Блокировки
        val pollMs = sum(a, POLL_MS, days)
        line("БЛОКИРОВКА ПРИЛОЖЕНИЙ")
        line("• слежение работало: ${hm(pollMs)} (проверка раз в 0,5 с, только при включённом экране)")
        line("• расписаний: ${Schedules.list(a).count { it.enabled }}")
        if (pollMs > days * 4 * 3_600_000L) tips += "Блокировки действуют больше 4 ч в день — это небольшой, но постоянный расход. Объедините расписания или сократите их окна."
        line()

        // Сеть и обои
        val claude = sum(a, NET_CLAUDE, days); val weather = sum(a, NET_WEATHER, days)
        line("СЕТЬ И ФОН")
        line("• лимиты Claude: $claude запросов (раз в 3 мин, только пока открыт лаунчер)")
        line("• погода: $weather запросов (кэш 30 мин)")
        line("• проверка обновлений: ${sum(a, NET_UPDATE, days)}")
        line("• перерисовок обоев экрана блокировки: ${sum(a, WP_DRAW, days)}")
        if (claude > days * 300) tips += "Много запросов лимитов Claude — если они не нужны постоянно, скройте мини-виджет Claude."
        line()

        // Настройки батареи
        val pm = a.getSystemService(PowerManager::class.java)
        val unrestricted = pm.isIgnoringBatteryOptimizations(a.packageName)
        line("НАСТРОЙКИ")
        line("• ограничения батареи для Minimal: ${if (unrestricted) "сняты" else "есть"}")
        line("• фоновая служба: ${if (LockService.needed(a)) "работает (AOD / блокировки / расписания)" else "не нужна и не работает"}")
        if (Prefs.lockEnabled(a)) tips += "Включён старый «экран поверх блокировки» — он не нужен, если стоят обои-календарь. Выключите его в ⚙."
        line()

        line("ЧТО УЛУЧШИТЬ")
        if (tips.isEmpty()) line("• Всё в порядке — заметных потерь от лаунчера нет.")
        else tips.forEach { line("• $it") }
        line()
        line("Цифры AOD — оценка по яркости и времени. Замер «при выключенном экране» — реальный, по уровню заряда; он копится с каждой ночью.")
        return sb.toString()
    }

    fun show(a: Activity, days: Int = 1) {
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle(if (days == 1) "Энергоотчёт · сегодня" else "Энергоотчёт · $days дней")
            .setMessage(report(a, days))
            .setPositiveButton("Закрыть", null)
            .setNeutralButton(if (days == 1) "За 7 дней" else "За сегодня") { _, _ -> show(a, if (days == 1) 7 else 1) }
            .show()
    }
}
