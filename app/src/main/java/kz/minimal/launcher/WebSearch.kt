package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Поиск в Google или Яндексе прямо из поля поиска лаунчера. */
object WebSearch {

    fun engines(c: Context): List<String> = when (Prefs.searchEngine(c)) {
        "yandex" -> listOf("yandex")
        "both" -> listOf("google", "yandex")
        else -> listOf("google")
    }

    fun title(engine: String) = if (engine == "yandex") "Яндекс" else "Google"

    fun label(c: Context) = when (Prefs.searchEngine(c)) {
        "yandex" -> "Яндекс"
        "both" -> "Google и Яндекс"
        else -> "Google"
    }

    fun open(a: Activity, engine: String, query: String) {
        if (query.isBlank()) return
        val q = Uri.encode(query)
        val url = if (engine == "yandex") "https://yandex.kz/search/?text=$q" else "https://www.google.com/search?q=$q"
        a.safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    fun chooseDialog(a: Activity, onChanged: () -> Unit) {
        val ids = arrayOf("google", "yandex", "both")
        val names = arrayOf("Google", "Яндекс", "Оба — две строки в результатах")
        AlertDialog.Builder(a, Ui.DIALOG)
            .setTitle("Поиск в интернете")
            .setSingleChoiceItems(names, ids.indexOf(Prefs.searchEngine(a)).coerceAtLeast(0)) { d, i ->
                Prefs.setSearchEngine(a, ids[i]); d.dismiss(); onChanged()
            }
            .show()
    }
}
