package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import java.text.Collator

/**
 * Откуда брать погоду: встроенный Open-Meteo или выбранное приложение.
 * Погодные приложения не дают доступа к своим данным, поэтому берём текст
 * их уведомления с погодой (его нужно включить в самом приложении).
 */
object WeatherSource {

    private val KNOWN = listOf(
        "com.sec.android.daemonapp",            // Samsung Погода
        "ru.yandex.weatherplugin",              // Яндекс Погода
        "ru.gismeteo.gismeteo",                 // Gismeteo
        "com.accuweather.android",              // AccuWeather
        "com.weather.Weather",                  // The Weather Channel
        "com.windyty.android",                  // Windy
        "com.google.android.apps.weather",
    )
    private val KEYWORDS = listOf("weather", "pogoda", "погод", "meteo", "gismeteo", "windy", "rp5")

    fun pkg(c: Context) = Prefs.weatherSource(c)

    fun appName(c: Context, pkg: String): String = try {
        val pm = c.packageManager
        @Suppress("DEPRECATION")
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    fun label(c: Context) = pkg(c).ifEmpty { null }?.let { appName(c, it) } ?: "встроенная (Open-Meteo)"

    /** Вызывается из NotifBlocker для каждого уведомления. */
    fun onNotification(c: Context, sbn: StatusBarNotification) {
        val src = pkg(c)
        if (src.isEmpty() || sbn.packageName != src) return
        val ex = sbn.notification.extras ?: return
        val parts = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT)
            .mapNotNull { ex.getCharSequence(it)?.toString()?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (parts.isEmpty()) return
        val text = parts.joinToString(" · ").replace("\n", " · ").replace(Regex("\\s+"), " ")
        Prefs.setWeatherApp(c, text, System.currentTimeMillis())
    }

    /** Текст для мини-виджета, если источник — приложение. null — источник встроенный. */
    fun appText(c: Context): String? {
        val src = pkg(c)
        if (src.isEmpty()) return null
        if (!NotifBlocker.hasAccess(c)) return "нужен «Доступ к уведомлениям»"
        val t = Prefs.weatherAppText(c)
        val fresh = System.currentTimeMillis() - Prefs.weatherAppAt(c) < 6 * 60 * 60_000L
        return if (t.isNotEmpty() && fresh) t
        else "${appName(c, src)}: включите в нём уведомление с погодой"
    }

    fun chooseDialog(a: Activity, onChanged: () -> Unit) {
        val pm = a.packageManager
        val found = LinkedHashSet<String>()
        KNOWN.forEach { if (pm.getLaunchIntentForPackage(it) != null) found += it }
        try {
            val launcher = a.getSystemService(android.content.pm.LauncherApps::class.java)
            launcher.getActivityList(null, android.os.Process.myUserHandle()).forEach { ai ->
                val hay = (ai.componentName.packageName + " " + ai.label).lowercase()
                if (KEYWORDS.any { hay.contains(it) }) found += ai.componentName.packageName
            }
        } catch (_: Exception) {
        }
        val apps = found.map { it to appName(a, it) }
            .sortedWith(compareBy<Pair<String, String>, String>(Collator.getInstance()) { it.second })
        val items = listOf("" to "Встроенная (Open-Meteo) — без приложений") + apps
        val cur = pkg(a)
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("Откуда брать погоду")
            .setSingleChoiceItems(items.map { it.second }.toTypedArray(), items.indexOfFirst { it.first == cur }.coerceAtLeast(0)) { d, i ->
                val p = items[i].first
                Prefs.setWeatherSource(a, p)
                Prefs.setWeatherApp(a, "", 0L)
                d.dismiss()
                if (p.isNotEmpty()) {
                    NotifBlocker.sweepNow()
                    AlertDialog.Builder(a, Ui.DIALOG)
                        .setTitle(appName(a, p))
                        .setMessage("Погодные приложения не делятся данными напрямую, поэтому Minimal читает их уведомление с погодой.\n\n" +
                            "Включите в «${appName(a, p)}» уведомление с погодой в шторке (обычно: настройки приложения → «Уведомления» / «Погода в строке состояния»).\n\n" +
                            "Тап по строке «погода» будет открывать это приложение.")
                        .setPositiveButton("Открыть ${appName(a, p)}") { _, _ ->
                            pm.getLaunchIntentForPackage(p)?.let { a.safeStart(it) }
                        }
                        .setNegativeButton("Понятно", null)
                        .show()
                }
                onChanged()
            }
            .show()
    }
}
