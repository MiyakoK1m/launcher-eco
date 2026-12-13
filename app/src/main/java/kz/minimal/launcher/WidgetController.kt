package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.util.SizeF
import android.view.ViewGroup
import android.widget.LinearLayout
import java.text.Collator

/** Хост виджетов: добавление, высота, порядок, удаление. */
class WidgetController(private val act: Activity, private val box: LinearLayout) {

    companion object {
        const val HOST_ID = 4711
        const val REQ_BIND = 101
        const val REQ_CONFIG = 102
    }

    val host = AppWidgetHost(act.applicationContext, HOST_ID)
    private val mgr = AppWidgetManager.getInstance(act)

    fun restore() {
        box.removeAllViews()
        for (id in Prefs.widgetIds(act)) addView(id)
    }

    // ---------- добавление ----------

    fun startAdd() {
        val pm = act.packageManager
        val la = act.getSystemService(LauncherApps::class.java)
        val providers = la.profiles.flatMap { mgr.getInstalledProvidersForProfile(it) }
        if (providers.isEmpty()) { act.toast("Виджеты не найдены"); return }
        val labeled = providers.map { info ->
            val app = try {
                @Suppress("DEPRECATION")
                pm.getApplicationLabel(pm.getApplicationInfo(info.provider.packageName, 0)).toString()
            } catch (e: Exception) {
                info.provider.packageName
            }
            Pair("$app — ${info.loadLabel(pm)}", info)
        }.sortedWith(compareBy<Pair<String, AppWidgetProviderInfo>, String>(Collator.getInstance()) { it.first })

        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Добавить виджет")
            .setItems(labeled.map { it.first }.toTypedArray()) { _, i -> bind(labeled[i].second) }
            .show()
    }

    private fun bind(info: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        Prefs.setPendingWidget(act, id)
        if (mgr.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)) {
            configure(id)
        } else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            try {
                act.startActivityForResult(i, REQ_BIND)
            } catch (e: Exception) {
                cancel(id)
                act.toast("Система не разрешила добавить виджет")
            }
        }
    }

    private fun configure(id: Int) {
        val info = mgr.getAppWidgetInfo(id) ?: return cancel(id)
        val needsConfig = info.configure != null &&
            (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0
        if (needsConfig) {
            try {
                host.startAppWidgetConfigureActivityForResult(act, id, 0, REQ_CONFIG, null)
                return
            } catch (_: Exception) {
            }
        }
        commit(id)
    }

    /** Вызывать из Activity.onActivityResult. */
    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if (requestCode != REQ_BIND && requestCode != REQ_CONFIG) return false
        val id = Prefs.pendingWidget(act)
        if (id == -1) return true
        if (resultCode == Activity.RESULT_OK) {
            if (requestCode == REQ_BIND) configure(id) else commit(id)
        } else {
            cancel(id)
        }
        return true
    }

    private fun commit(id: Int) {
        Prefs.setPendingWidget(act, -1)
        Prefs.setWidgetIds(act, Prefs.widgetIds(act) + id)
        addView(id)
    }

    private fun cancel(id: Int) {
        Prefs.setPendingWidget(act, -1)
        host.deleteAppWidgetId(id)
    }

    // ---------- отображение ----------

    private fun addView(id: Int) {
        val info = mgr.getAppWidgetInfo(id)
        if (info == null) {
            Prefs.setWidgetIds(act, Prefs.widgetIds(act) - id)
            return
        }
        val v = host.createView(act, id, info)
        val d = act.resources.displayMetrics.density
        val hDp = heightDp(id, info)
        val wDp = act.resources.displayMetrics.widthPixels / d - 32f
        v.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp, hDp.toFloat())))
        box.addView(
            v,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (hDp * d).toInt())
                .apply { topMargin = (12 * d).toInt() }
        )
    }

    private fun heightDp(id: Int, info: AppWidgetProviderInfo): Int {
        val stored = Prefs.widgetHeight(act, id)
        if (stored > 0) return stored
        val d = act.resources.displayMetrics.density
        val minDp = (info.minHeight / d).toInt()
        val cells = if (info.targetCellHeight > 0) info.targetCellHeight * 90 else 0
        return maxOf(minDp, cells, 64)
    }

    // ---------- управление ----------

    fun manage() {
        val ids = Prefs.widgetIds(act)
        if (ids.isEmpty()) { act.toast("Виджетов пока нет"); return }
        val pm = act.packageManager
        val names = ids.map { mgr.getAppWidgetInfo(it)?.loadLabel(pm) ?: "виджет" }.toTypedArray()
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Виджеты")
            .setItems(names) { _, i -> actions(ids[i]) }
            .show()
    }

    private fun actions(id: Int) {
        val opts = arrayOf("Выше (+40 dp)", "Ниже (−40 dp)", "Переместить вверх", "Удалить")
        AlertDialog.Builder(act, Ui.DIALOG)
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> { resize(id, 40); actions(id) }
                    1 -> { resize(id, -40); actions(id) }
                    2 -> moveUp(id)
                    3 -> remove(id)
                }
            }
            .show()
    }

    private fun resize(id: Int, delta: Int) {
        val info = mgr.getAppWidgetInfo(id) ?: return
        val h = (heightDp(id, info) + delta).coerceIn(48, 640)
        Prefs.setWidgetHeight(act, id, h)
        restore()
    }

    private fun moveUp(id: Int) {
        val ids = Prefs.widgetIds(act).toMutableList()
        val i = ids.indexOf(id)
        if (i > 0) {
            ids.removeAt(i); ids.add(i - 1, id)
            Prefs.setWidgetIds(act, ids)
            restore()
        }
    }

    private fun remove(id: Int) {
        host.deleteAppWidgetId(id)
        Prefs.setWidgetIds(act, Prefs.widgetIds(act) - id)
        restore()
    }
}
