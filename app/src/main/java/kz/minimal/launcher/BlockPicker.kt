package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.Collator
import java.util.concurrent.Executors

/**
 * Окно выбора приложений для блокировки: поиск + период «сегодня / 7 дней».
 * Список сортируется по времени за выбранный период.
 */
class BlockPicker(
    private val act: Activity,
    private val apps: List<AppEntry>,
    preselected: Set<String> = emptySet(),
    private val onDone: (List<AppEntry>) -> Unit,
) {
    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private val selected = LinkedHashSet<String>(preselected)
    private var week: Map<String, Long>? = null          // null — ещё считается
    private var useWeek = Prefs.blockPeriodWeek(act)
    private var query = ""
    private var shown: List<AppEntry> = emptyList()
    private val active = Blocker.active(act)
    private val collator = Collator.getInstance()

    private lateinit var list: ListView
    private lateinit var todayTab: TextView
    private lateinit var weekTab: TextView
    private lateinit var totalText: TextView
    private lateinit var countText: TextView
    private val adapter = Adapter()

    fun show() {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(16), act.dp(8), act.dp(16), 0)
        }

        val search = EditText(act).apply {
            hint = "поиск приложения"
            setHintTextColor(Ui.DIM)
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            background = GradientDrawable().apply { setColor(Ui.FIELD); cornerRadius = act.dp(20).toFloat() }
            setPadding(act.dp(16), act.dp(10), act.dp(16), act.dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim()?.lowercase().orEmpty()
                    refresh()
                }
            })
        }
        box.addView(search, LinearLayout.LayoutParams(MATCH, WRAP))

        // Период:  сегодня | 7 дней            всего 23 ч
        val tabs = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, act.dp(10), 0, act.dp(4))
        }
        todayTab = tab("сегодня") { useWeek = false; refresh() }
        weekTab = tab("7 дней") { useWeek = true; refresh() }
        totalText = act.label("", 12f, Ui.DIM, Ui.REGULAR).apply { gravity = Gravity.END }
        tabs.addView(todayTab)
        tabs.addView(weekTab)
        tabs.addView(totalText, LinearLayout.LayoutParams(0, WRAP, 1f))
        box.addView(tabs)

        list = ListView(act).apply {
            divider = null
            isVerticalScrollBarEnabled = true
            adapter = this@BlockPicker.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val e = shown[pos]
                if (!selected.add(e.pkg)) selected.remove(e.pkg)
                this@BlockPicker.adapter.notifyDataSetChanged()
                updateCount()
            }
        }
        val h = (act.resources.displayMetrics.heightPixels * 0.5).toInt()
        box.addView(list, LinearLayout.LayoutParams(MATCH, h))

        countText = act.label("", 13f, Ui.DIM, Ui.REGULAR).apply { setPadding(0, act.dp(6), 0, 0) }
        box.addView(countText)

        refresh()
        updateCount()
        loadWeek()

        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Что заблокировать?")
            .setView(box)
            .setPositiveButton("Далее") { _, _ ->
                Prefs.setBlockPeriodWeek(act, useWeek)
                val picked = apps.filter { it.pkg in selected }.distinctBy { it.pkg }
                if (picked.isEmpty()) act.toast("Ничего не выбрано") else onDone(picked)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun tab(text: String, onClick: () -> Unit) =
        act.label(text, 14f, Ui.DIM, Ui.REGULAR).apply {
            setPadding(act.dp(12), act.dp(6), act.dp(12), act.dp(6))
            setOnClickListener { onClick() }
        }

    private fun loadWeek() {
        val main = Handler(Looper.getMainLooper())
        val io = Executors.newSingleThreadExecutor()
        io.execute {
            val w = try { AppRepository.weekUsage(act) } catch (_: Exception) { emptyMap() }
            main.post {
                week = w
                if (!act.isDestroyed) refresh()
            }
            io.shutdown()
        }
    }

    private fun usage(e: AppEntry): Long? =
        if (useWeek) week?.get(e.pkg) ?: (if (week == null) null else 0L) else e.usageMs

    private fun refresh() {
        styleTab(todayTab, !useWeek)
        styleTab(weekTab, useWeek)

        val byName = compareBy<AppEntry, String>(collator) { it.label }
        shown = apps.filter { query.isEmpty() || it.label.lowercase().contains(query) }
            .sortedWith(compareByDescending<AppEntry> { (usage(it) ?: 0L) / 60_000 }.then(byName))

        totalText.text = if (useWeek && week == null) "считаю…" else {
            val total = apps.sumOf { usage(it) ?: 0L }
            val avg = if (useWeek) "  ·  в день ${formatUsage(total / 7).ifEmpty { "0 м" }}" else ""
            "всего ${formatUsage(total).ifEmpty { "0 м" }}$avg"
        }
        adapter.notifyDataSetChanged()
    }

    private fun styleTab(t: TextView, on: Boolean) {
        t.setTextColor(if (on) Color.BLACK else Ui.DIM)
        t.typeface = if (on) Ui.MEDIUM else Ui.REGULAR
        t.background = if (on) GradientDrawable().apply {
            setColor(Color.WHITE); cornerRadius = act.dp(16).toFloat()
        } else null
    }

    private fun updateCount() {
        countText.text = if (selected.isEmpty()) "Отметьте приложения" else
            "Выбрано: ${selected.size} — " + apps.filter { it.pkg in selected }.distinctBy { it.pkg }
                .joinToString(", ") { it.label }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(act.dp(4), act.dp(10), act.dp(4), act.dp(10))
                addView(act.label("", 16f), LinearLayout.LayoutParams(act.dp(28), WRAP))
                addView(act.label("", 17f).apply {
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(act.label("", 13f, Ui.DIM, Ui.REGULAR).apply {
                    setPadding(act.dp(10), 0, 0, 0)
                })
            }
            val e = shown[position]
            val on = e.pkg in selected
            (row.getChildAt(0) as TextView).apply {
                text = if (on) "●" else "○"
                setTextColor(if (on) Ui.ACCENT else Ui.DIM)
            }
            (row.getChildAt(1) as TextView).text = e.label
            val right = row.getChildAt(2) as TextView
            val b = active[e.pkg]
            if (b != null) {
                right.setTextColor(Ui.ACCENT)
                right.text = "🔒 " + formatUsage(Blocker.remaining(act, b)).ifEmpty { "<1 м" }
            } else {
                right.setTextColor(Ui.DIM)
                val u = usage(e)
                right.text = when {
                    u == null -> "…"
                    else -> formatUsage(u)
                }
            }
            return row
        }
    }
}
