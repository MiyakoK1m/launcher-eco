package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.NumberPicker
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Расписание блокировки: какие приложения, в какие дни недели и с какого по какое время.
 * Окно может переходить через полночь (23:00–07:00). Пока расписание действует,
 * изменить или удалить его нельзя — только после окончания текущего окна.
 */
class Schedule(
    val id: Long,
    var apps: List<String>,          // пакеты
    var days: Set<Int>,              // Calendar.DAY_OF_WEEK: 1 = вс, 2 = пн … 7 = сб
    var start: Int,                  // минуты от полуночи
    var end: Int,
    var enabled: Boolean = true,
)

object Schedules {

    /** Порядок дней для показа: пн … вс */
    val WEEK = listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY,
        Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY)
    private val SHORT = mapOf(2 to "пн", 3 to "вт", 4 to "ср", 5 to "чт", 6 to "пт", 7 to "сб", 1 to "вс")

    fun list(c: Context): MutableList<Schedule> = try {
        val arr = JSONArray(Prefs.schedulesJson(c))
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val a = o.getJSONArray("apps")
            val d = o.getJSONArray("days")
            Schedule(
                o.getLong("id"),
                List(a.length()) { a.getString(it) },
                (0 until d.length()).map { d.getInt(it) }.toSet(),
                o.getInt("start"), o.getInt("end"), o.optBoolean("on", true),
            )
        }
    } catch (_: Exception) {
        mutableListOf()
    }

    fun save(c: Context, l: List<Schedule>) {
        val arr = JSONArray()
        l.forEach { s ->
            arr.put(JSONObject().put("id", s.id).put("apps", JSONArray(s.apps)).put("days", JSONArray(s.days.toList()))
                .put("start", s.start).put("end", s.end).put("on", s.enabled))
        }
        Prefs.setSchedulesJson(c, arr.toString())
    }

    fun anyEnabled(c: Context) = list(c).any { it.enabled && it.apps.isNotEmpty() && it.days.isNotEmpty() }

    /** Если расписание действует прямо сейчас — время окончания текущего окна, иначе null. */
    fun activeUntil(s: Schedule, now: Long = System.currentTimeMillis()): Long? {
        if (!s.enabled || s.days.isEmpty() || s.start == s.end) return null
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val prevDow = if (dow == Calendar.SUNDAY) Calendar.SATURDAY else dow - 1
        fun at(dayOffset: Int, minutes: Int) = (cal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, dayOffset)
            set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return if (s.start < s.end) {
            if (dow in s.days && m >= s.start && m < s.end) at(0, s.end) else null
        } else {
            // через полночь: вечер выбранного дня или утро следующего за ним
            when {
                dow in s.days && m >= s.start -> at(1, s.end)
                prevDow in s.days && m < s.end -> at(0, s.end)
                else -> null
            }
        }
    }

    fun isActive(s: Schedule) = activeUntil(s) != null

    /** Пакет → время окончания для всех действующих сейчас расписаний. */
    fun activeBlocks(c: Context): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (s in list(c)) {
            val until = activeUntil(s) ?: continue
            s.apps.forEach { p -> out[p] = maxOf(out[p] ?: 0L, until) }
        }
        return out
    }

    fun hm(min: Int) = "%02d:%02d".format(min / 60, min % 60)

    fun daysText(days: Set<Int>): String = when (days) {
        WEEK.toSet() -> "каждый день"
        WEEK.take(5).toSet() -> "пн–пт"
        setOf(Calendar.SATURDAY, Calendar.SUNDAY) -> "сб–вс"
        else -> WEEK.filter { it in days }.joinToString(", ") { SHORT[it]!! }
    }

    fun describe(s: Schedule) = "${daysText(s.days)} · ${hm(s.start)}–${hm(s.end)}"
}

/** Экраны управления расписаниями. */
class ScheduleUi(
    private val act: Activity,
    private val apps: () -> List<AppEntry>,
    private val onChanged: () -> Unit,
) {
    private fun appName(pkg: String) = apps().firstOrNull { it.pkg == pkg }?.label ?: pkg

    fun open() {
        val list = Schedules.list(act)
        val items = list.map { s ->
            val names = s.apps.take(3).joinToString(", ") { appName(it) } + if (s.apps.size > 3) " +${s.apps.size - 3}" else ""
            val state = when {
                !s.enabled -> "  · выкл."
                Schedules.isActive(s) -> "  · 🔒 сейчас"
                else -> ""
            }
            "${Schedules.describe(s)}$state\n$names"
        } + "+ Новое расписание"
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Расписания блокировки")
            .setItems(items.toTypedArray()) { _, i ->
                if (i == list.size) create() else edit(list[i])
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    // ---------- новое расписание: приложения → дни → время ----------

    private fun create() {
        pickApps(emptySet()) { pkgs ->
            pickDays(Schedules.WEEK.take(5).toSet()) { days ->
                pickTime(9 * 60, 18 * 60) { start, end ->
                    val s = Schedule(System.currentTimeMillis(), pkgs, days, start, end)
                    Schedules.save(act, Schedules.list(act) + s)
                    afterChange()
                    act.toast("Расписание сохранено: ${Schedules.describe(s)}")
                    open()
                }
            }
        }
    }

    // ---------- изменение (только когда не действует) ----------

    private fun edit(s: Schedule) {
        if (Schedules.isActive(s)) {
            val until = Schedules.activeUntil(s)!!
            act.toast("Сейчас действует — изменить можно после ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(until))}")
            return
        }
        val opts = arrayOf(
            "Приложения (${s.apps.size})…",
            "Дни: ${Schedules.daysText(s.days)}…",
            "Время: ${Schedules.hm(s.start)}–${Schedules.hm(s.end)}…",
            if (s.enabled) "Выключить" else "Включить",
            "Удалить",
        )
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle(Schedules.describe(s))
            .setItems(opts) { _, i ->
                when (i) {
                    0 -> pickApps(s.apps.toSet()) { s.apps = it; update(s) }
                    1 -> pickDays(s.days) { s.days = it; update(s) }
                    2 -> pickTime(s.start, s.end) { a, b -> s.start = a; s.end = b; update(s) }
                    3 -> { s.enabled = !s.enabled; update(s) }
                    4 -> AlertDialog.Builder(act, Ui.DIALOG)
                        .setTitle("Удалить расписание?")
                        .setMessage(Schedules.describe(s))
                        .setPositiveButton("Удалить") { _, _ ->
                            Schedules.save(act, Schedules.list(act).filter { it.id != s.id })
                            afterChange(); open()
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                }
            }
            .setNegativeButton("Назад") { _, _ -> open() }
            .show()
    }

    private fun update(s: Schedule) {
        Schedules.save(act, Schedules.list(act).map { if (it.id == s.id) s else it })
        afterChange()
        edit(s)
    }

    private fun afterChange() {
        LockService.sync(act)
        NotifBlocker.sweepNow()
        onChanged()
    }

    // ---------- шаги выбора ----------

    private fun pickApps(pre: Set<String>, onDone: (List<String>) -> Unit) {
        val never = Blocker.neverBlock(act)
        val choices = apps().filter { !it.otherProfile && it.pkg !in never }.distinctBy { it.pkg }
        BlockPicker(act, choices, pre) { picked -> onDone(picked.map { it.pkg }) }.show()
    }

    private fun pickDays(pre: Set<Int>, onDone: (Set<Int>) -> Unit) {
        val names = arrayOf("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")
        val checked = BooleanArray(7) { Schedules.WEEK[it] in pre }
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("В какие дни")
            .setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Далее") { _, _ ->
                val days = Schedules.WEEK.filterIndexed { i, _ -> checked[i] }.toSet()
                if (days.isEmpty()) act.toast("Выберите хотя бы один день") else onDone(days)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun pickTime(start: Int, end: Int, onDone: (Int, Int) -> Unit) {
        val minutes = (0..55 step 5).map { it.toString().padStart(2, '0') }.toTypedArray()
        fun pickers(initial: Int): Pair<NumberPicker, NumberPicker> {
            val h = NumberPicker(act).apply {
                minValue = 0; maxValue = 23; value = initial / 60
                setFormatter { it.toString().padStart(2, '0') }
            }
            val m = NumberPicker(act).apply {
                minValue = 0; maxValue = minutes.size - 1; displayedValues = minutes; value = (initial % 60) / 5
            }
            return h to m
        }
        val (sh, sm) = pickers(start)
        val (eh, em) = pickers(end)
        val hint = act.label("", 13f, Ui.DIM, Ui.REGULAR).apply { gravity = Gravity.CENTER; setPadding(0, act.dp(8), 0, 0) }
        fun upd() {
            val a = sh.value * 60 + sm.value * 5
            val b = eh.value * 60 + em.value * 5
            hint.text = when {
                a == b -> "Начало и конец совпадают"
                a > b -> "Через полночь: ${Schedules.hm(a)} → ${Schedules.hm(b)} следующего дня"
                else -> "С ${Schedules.hm(a)} до ${Schedules.hm(b)}"
            }
        }
        listOf(sh, sm, eh, em).forEach { it.setOnValueChangedListener { _, _, _ -> upd() } }
        upd()
        fun row(title: String, h: NumberPicker, m: NumberPicker) = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(act.label(title, 15f, Ui.DIM, Ui.REGULAR), LinearLayout.LayoutParams(act.dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(h)
            addView(act.label(":", 20f, Ui.DIM).apply { setPadding(act.dp(10), 0, act.dp(10), 0) })
            addView(m)
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(16), act.dp(8), act.dp(16), 0)
            addView(row("с", sh, sm))
            addView(row("до", eh, em))
            addView(hint)
        }
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("В какое время блокировать")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val a = sh.value * 60 + sm.value * 5
                val b = eh.value * 60 + em.value * 5
                if (a == b) act.toast("Начало и конец не могут совпадать") else onDone(a, b)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
