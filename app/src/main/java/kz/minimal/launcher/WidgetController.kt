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
import android.view.View
import android.view.ViewGroup
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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

    /** Перерисовать открытое окно «Виджеты» (если оно открыто). */
    private var onChanged: (() -> Unit)? = null

    /**
     * Сетка 4 ячейки в ширину: виджеты встают в ряд по своей ширине (1–4 ячейки),
     * не поместившийся переносится в следующий ряд.
     */
    fun restore() {
        box.removeAllViews()
        var row: LinearLayout? = null
        var used = 0
        fun closeRow() {
            val r = row ?: return
            if (used in 1..3) r.addView(View(act), LinearLayout.LayoutParams(0, 1, (4 - used).toFloat()))
        }
        for (id in Prefs.widgetIds(act)) {
            val info = mgr.getAppWidgetInfo(id)
            if (info == null) { Prefs.setWidgetIds(act, Prefs.widgetIds(act) - id); continue }
            val span = spanOf(id, info)
            if (row == null || used + span > 4) {
                closeRow()
                row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 4f
                }
                box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = act.dp(12) })
                used = 0
            }
            addView(row!!, id, info, span)
            used += span
        }
        closeRow()
    }

    // ---------- добавление ----------

    /**
     * Одно окно для всех виджетов приложений:
     * сначала добавленные (кнопка «−», тап по названию — высота и порядок),
     * затем доступные (кнопка «+»). Сверху поиск.
     */
    fun openManager() {
        val pm = act.packageManager
        val la = act.getSystemService(LauncherApps::class.java)
        val collator = Collator.getInstance()

        fun appLabel(pkg: String) = try {
            @Suppress("DEPRECATION")
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) { pkg }

        val providers = la.profiles.flatMap { mgr.getInstalledProvidersForProfile(it) }
        var dialog: AlertDialog? = null
        var query = ""

        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(16), act.dp(8), act.dp(16), 0)
        }
        val search = EditText(act).apply {
            hint = "поиск виджета"
            setHintTextColor(Ui.DIM)
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            background = GradientDrawable().apply { setColor(Ui.FIELD); cornerRadius = act.dp(20).toFloat() }
            setPadding(act.dp(16), act.dp(10), act.dp(16), act.dp(10))
        }
        box.addView(search)
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act).apply { addView(list) }
        box.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (act.resources.displayMetrics.heightPixels * 0.55).toInt()
        ))

        fun section(title: String) {
            list.addView(act.label(title, 12f, Ui.DIM, Ui.MEDIUM).apply {
                isAllCaps = true; letterSpacing = 0.08f
                setPadding(act.dp(4), act.dp(16), 0, act.dp(4))
            })
        }

        fun row(title: String, sub: String, sign: String, onSign: () -> Unit, onTitle: (() -> Unit)?) {
            val r = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(act.dp(4), act.dp(8), 0, act.dp(8))
            }
            val col = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                if (onTitle != null) setOnClickListener { onTitle() }
            }
            col.addView(act.label(title, 16f, Color.WHITE, Ui.REGULAR))
            col.addView(act.label(sub, 12f, Ui.DIM, Ui.REGULAR))
            r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(act.label(sign, 22f, if (sign == "+") Color.WHITE else Ui.ACCENT, Ui.LIGHT).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(act.dp(1), if (sign == "+") Ui.DIM else Ui.ACCENT)
                }
                setOnClickListener { onSign() }
            }, LinearLayout.LayoutParams(act.dp(38), act.dp(38)).apply { marginStart = act.dp(12) })
            list.addView(r)
        }

        fun render() {
            list.removeAllViews()
            val q = query.lowercase()
            fun match(vararg t: String) = q.isEmpty() || t.any { it.lowercase().contains(q) }

            val addedIds = Prefs.widgetIds(act)
            val addedProviders = HashSet<String>()
            val added = addedIds.mapNotNull { id ->
                val info = mgr.getAppWidgetInfo(id) ?: return@mapNotNull null
                addedProviders += info.provider.flattenToString()
                Triple(id, info.loadLabel(pm), appLabel(info.provider.packageName))
            }.filter { match(it.second, it.third) }

            if (added.isNotEmpty()) {
                section("На главном экране")
                for ((id, name, app) in added) {
                    row(name, "$app · ${mgr.getAppWidgetInfo(id)?.let { spanOf(id, it) } ?: 4}/4 · тап — ширина, высота, порядок", "−",
                        onSign = { remove(id); render() },
                        onTitle = { dialog?.dismiss(); actions(id) })
                }
            }

            val available = providers
                .filter { it.provider.flattenToString() !in addedProviders }
                .map { Triple(it, it.loadLabel(pm), appLabel(it.provider.packageName)) }
                .filter { match(it.second, it.third) }
                .sortedWith(compareBy<Triple<AppWidgetProviderInfo, String, String>, String>(collator) { it.third }
                    .thenBy { it.second })
            if (available.isNotEmpty()) {
                section("Можно добавить")
                for ((info, name, app) in available) {
                    row(name, app, "+", onSign = { bind(info) }, onTitle = null)
                }
            }
            if (added.isEmpty() && available.isEmpty()) {
                list.addView(act.label("Ничего не найдено", 14f, Ui.DIM).apply { setPadding(act.dp(4), act.dp(16), 0, 0) })
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim().orEmpty(); render() }
        })
        render()
        onChanged = { render() }

        dialog = AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Виджеты")
            .setView(box)
            .setPositiveButton("Готово", null)
            .setOnDismissListener { onChanged = null }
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
        restore()
        mgr.getAppWidgetInfo(id)?.let { act.toast("Добавлено: ${it.loadLabel(act.packageManager)}") }
        onChanged?.invoke()
    }

    private fun cancel(id: Int) {
        Prefs.setPendingWidget(act, -1)
        host.deleteAppWidgetId(id)
        onChanged?.invoke()
    }

    // ---------- отображение ----------

    private fun addView(row: LinearLayout, id: Int, info: AppWidgetProviderInfo, span: Int) {
        val v = host.createView(act, id, info)
        val d = act.resources.displayMetrics.density
        val hDp = heightDp(id, info)
        val fullDp = act.resources.displayMetrics.widthPixels / d - 32f
        val wDp = fullDp * span / 4f
        v.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp, hDp.toFloat())))
        row.addView(v, LinearLayout.LayoutParams(0, (hDp * d).toInt(), span.toFloat()).apply {
            val gap = act.dp(4)
            setMargins(gap, 0, gap, 0)
        })
    }

    /** Ширина виджета в ячейках (1–4): сохранённая или по размеру, который просит сам виджет. */
    fun spanOf(id: Int, info: AppWidgetProviderInfo): Int {
        val saved = Prefs.widgetSpan(act, id)
        if (saved in 1..4) return saved
        if (info.targetCellWidth > 0) return info.targetCellWidth.coerceIn(1, 4)
        val d = act.resources.displayMetrics.density
        val cellPx = (act.resources.displayMetrics.widthPixels - 32 * d) / 4f
        return Math.ceil((info.minWidth / cellPx).toDouble()).toInt().coerceIn(1, 4)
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

    private fun actions(id: Int) {
        val info = mgr.getAppWidgetInfo(id) ?: return
        val span = spanOf(id, info)
        val opts = arrayOf(
            "Ширина: $span из 4 ячеек — изменить",
            "Выше (+40 dp)", "Ниже (−40 dp)",
            "Переместить раньше (влево / вверх)",
            "Удалить", "← К списку виджетов",
        )
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle(info.loadLabel(act.packageManager))
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> spanDialog(id, span)
                    1 -> { resize(id, 40); actions(id) }
                    2 -> { resize(id, -40); actions(id) }
                    3 -> { moveUp(id); actions(id) }
                    4 -> { remove(id); openManager() }
                    5 -> openManager()
                }
            }
            .show()
    }

    private fun spanDialog(id: Int, current: Int) {
        val names = arrayOf("1 ячейка — четверть ряда", "2 ячейки — половина", "3 ячейки", "4 ячейки — весь ряд")
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Ширина виджета (ряд = 4 ячейки)")
            .setSingleChoiceItems(names, current - 1) { d, i ->
                Prefs.setWidgetSpan(act, id, i + 1)
                d.dismiss()
                restore()
                actions(id)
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
