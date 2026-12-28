package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Курс валют для мини-виджета. Источники бесплатные, без ключей:
 *  nbk — Нацбанк РК (официальный курс к тенге), cbr — ЦБ РФ (к рублю), er — рыночный (Open ER-API).
 * Курсы приводятся к одной «опорной» валюте источника, поэтому можно показывать в любой валюте.
 */
object Currency {

    val SOURCES = listOf(
        "nbk" to "Нацбанк РК — официальный курс тенге",
        "mig" to "МИГ (mig.kz) — курс обменника: покупка / продажа",
        "cbr" to "ЦБ РФ — официальный курс рубля",
        "er" to "Рыночный курс (Open ER-API), обновляется раз в день",
    )
    val ALL = listOf("USD", "EUR", "RUB", "KZT", "CNY", "GBP", "TRY", "KGS", "UZS", "AED", "JPY", "CHF", "KRW", "GEL", "BYN", "THB")

    private const val CACHE_MS = 3 * 60 * 60_000L
    private const val CACHE_MIG_MS = 30 * 60_000L      // обменник меняет курс в течение дня

    fun sourceName(id: String) = SOURCES.firstOrNull { it.first == id }?.second?.substringBefore(" —") ?: id

    /** Курсы: валюта → цена 1 единицы в опорной валюте источника. */
    private fun fetch(src: String): Map<String, Double> {
        appCtx?.let { Energy.add(it, Energy.NET_WEATHER) }   // учитываем как сетевой запрос
        return when (src) {
            "nbk" -> {
                val date = SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date())
                val (code, body) = Http.get("https://nationalbank.kz/rss/get_rates.cfm?fdate=$date")
                if (code != 200) return emptyMap()
                val m = HashMap<String, Double>()
                Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL).findAll(body).forEach { item ->
                    val x = item.groupValues[1]
                    val t = Regex("<title>\\s*([A-Z]{3})\\s*</title>").find(x)?.groupValues?.get(1)
                    val d = Regex("<description>\\s*([0-9.,]+)\\s*</description>").find(x)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
                    val q = Regex("<quant>\\s*([0-9]+)\\s*</quant>").find(x)?.groupValues?.get(1)?.toDoubleOrNull() ?: 1.0
                    if (t != null && d != null && q > 0) m[t] = d / q
                }
                if (m.isNotEmpty()) m["KZT"] = 1.0
                m
            }
            "mig" -> {
                // Таблица на mig.kz: «покупка  КОД  продажа». Убираем разметку и ищем тройки.
                val (code, body) = Http.get("https://mig.kz/", mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14)"))
                if (code != 200) return emptyMap()
                val text = body.replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace(Regex("\\s+"), " ")
                val m = HashMap<String, Double>()
                Regex("([0-9]+(?:[.,][0-9]+)?) ([A-Z]{3}) ([0-9]+(?:[.,][0-9]+)?)").findAll(text).forEach { r ->
                    val buy = r.groupValues[1].replace(",", ".").toDoubleOrNull() ?: return@forEach
                    val cur = r.groupValues[2]
                    val sell = r.groupValues[3].replace(",", ".").toDoubleOrNull() ?: return@forEach
                    if (cur in m || buy <= 0 || sell <= 0 || sell < buy) return@forEach
                    m[cur] = (buy + sell) / 2
                    m["${cur}_buy"] = buy
                    m["${cur}_sell"] = sell
                }
                if (m.isNotEmpty()) m["KZT"] = 1.0
                m
            }
            "cbr" -> {
                val (code, body) = Http.get("https://www.cbr-xml-daily.ru/daily_json.js")
                if (code != 200) return emptyMap()
                val v = JSONObject(body).getJSONObject("Valute")
                val m = HashMap<String, Double>()
                v.keys().forEach { k ->
                    val o = v.getJSONObject(k)
                    m[k] = o.getDouble("Value") / o.getDouble("Nominal")
                }
                m["RUB"] = 1.0
                m
            }
            else -> {
                val (code, body) = Http.get("https://open.er-api.com/v6/latest/USD")
                if (code != 200) return emptyMap()
                val r = JSONObject(body).getJSONObject("rates")
                val m = HashMap<String, Double>()
                r.keys().forEach { k -> val x = r.getDouble(k); if (x > 0) m[k] = 1.0 / x }
                m["USD"] = 1.0
                m
            }
        }
    }

    @Volatile private var appCtx: Context? = null

    private fun toJson(m: Map<String, Double>) = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }.toString()
    private fun fromJson(s: String): Map<String, Double> = try {
        val o = JSONObject(s); o.keys().asSequence().associateWith { o.getDouble(it) }
    } catch (_: Exception) { emptyMap() }

    /** Текст для мини-виджета (фоновый поток). */
    fun text(c: Context, force: Boolean): String {
        appCtx = c.applicationContext
        val src = Prefs.fxSource(c)
        val base = Prefs.fxBase(c)
        val list = Prefs.fxList(c).filter { it != base }
        if (list.isEmpty()) return "выберите валюты — удерживайте строку"

        var rates = fromJson(Prefs.fxCache(c))
        val ttl = if (src == "mig") CACHE_MIG_MS else CACHE_MS
        val fresh = Prefs.fxCacheSrc(c) == src && System.currentTimeMillis() - Prefs.fxCacheAt(c) < ttl
        if (force || !fresh || rates.isEmpty()) {
            val got = try { fetch(src) } catch (_: Exception) { emptyMap() }
            if (got.isNotEmpty()) {
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                // при смене дня запоминаем вчерашние курсы — для стрелок ↑↓
                if (Prefs.fxCacheDay(c) != today && Prefs.fxCacheSrc(c) == src && rates.isNotEmpty()) {
                    Prefs.setFxPrev(c, toJson(rates))
                }
                Prefs.setFxCache(c, toJson(got), src, System.currentTimeMillis(), today)
                rates = got
            } else if (Prefs.fxCacheSrc(c) != src) rates = emptyMap()
        }
        if (rates.isEmpty()) return "нет данных от «${sourceName(src)}»"
        val prev = if (Prefs.fxCacheSrc(c) == src) fromJson(Prefs.fxPrev(c)) else emptyMap()

        val b = rates[base] ?: return "«${sourceName(src)}» не даёт курс $base"
        return list.mapNotNull { cur ->
            val r = rates[cur] ?: return@mapNotNull null
            val v = r / b
            val arrow = prev[cur]?.let { pr -> prev[base]?.let { pb ->
                val old = pr / pb
                when { v > old * 1.0005 -> " ↑"; v < old * 0.9995 -> " ↓"; else -> "" }
            } } ?: ""
            // МИГ в тенге — покупка / продажа, иначе — один курс
            val buy = rates["${cur}_buy"]; val sell = rates["${cur}_sell"]
            if (src == "mig" && base == "KZT" && buy != null && sell != null) "$cur ${fmt(buy)} / ${fmt(sell)}$arrow"
            else "$cur ${fmt(v)}$arrow"
        }.joinToString(" · ").ifEmpty { "нет выбранных валют у этого источника" }
    }

    private fun fmt(v: Double): String = when {
        v >= 100 -> String.format(Locale("ru"), "%.1f", v)
        v >= 1 -> String.format(Locale("ru"), "%.2f", v)
        else -> String.format(Locale("ru"), "%.4f", v)
    }

    fun openSource(a: Activity) {
        val url = when (Prefs.fxSource(a)) {
            "nbk" -> "https://nationalbank.kz/ru/exchangerates/ezhednevnye-oficialnye-rynochnye-kursy-valyut"
            "cbr" -> "https://www.cbr.ru/currency_base/daily/"
            "mig" -> "https://mig.kz/"
            else -> "https://www.exchangerate-api.com/"
        }
        a.safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    // ---------- настройки ----------

    fun settings(a: Activity, onChanged: () -> Unit) {
        val items = arrayOf(
            "Источник: ${sourceName(Prefs.fxSource(a))}",
            "Показывать в валюте: ${Prefs.fxBase(a)}",
            "Валюты: ${Prefs.fxList(a).joinToString(", ")}",
        )
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("Курс валют")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> chooseSource(a) { onChanged(); settings(a, onChanged) }
                    1 -> chooseBase(a) { onChanged(); settings(a, onChanged) }
                    2 -> chooseList(a) { onChanged(); settings(a, onChanged) }
                }
            }
            .setNegativeButton("Готово", null)
            .show()
    }

    private fun chooseSource(a: Activity, done: () -> Unit) {
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("Источник курса")
            .setSingleChoiceItems(SOURCES.map { it.second }.toTypedArray(), SOURCES.indexOfFirst { it.first == Prefs.fxSource(a) }) { d, i ->
                val id = SOURCES[i].first
                Prefs.setFxSource(a, id)
                // удобная валюта показа по умолчанию для официальных источников
                if (id == "nbk" || id == "mig") Prefs.setFxBase(a, "KZT")
                if (id == "cbr") Prefs.setFxBase(a, "RUB")
                Prefs.setFxCache(a, "{}", "", 0L, "")
                d.dismiss(); done()
            }
            .show()
    }

    private fun chooseBase(a: Activity, done: () -> Unit) {
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("В какой валюте показывать курс")
            .setSingleChoiceItems(ALL.toTypedArray(), ALL.indexOf(Prefs.fxBase(a))) { d, i ->
                Prefs.setFxBase(a, ALL[i]); d.dismiss(); done()
            }
            .show()
    }

    private fun chooseList(a: Activity, done: () -> Unit) {
        val cur = Prefs.fxList(a)
        val checked = BooleanArray(ALL.size) { ALL[it] in cur }
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("Какие валюты показывать")
            .setMultiChoiceItems(ALL.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Готово") { _, _ ->
                Prefs.setFxList(a, ALL.filterIndexed { i, _ -> checked[i] }); done()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
