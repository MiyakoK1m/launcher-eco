package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.Collator
import java.util.concurrent.Executors

/** Приложения по группам с массовым удалением. Заблокированные и системные выбрать нельзя. */
object AppGroups {

    /** Группы в порядке показа: название → признаки в имени пакета / названии. */
    private val RULES: List<Pair<String, List<String>>> = listOf(
        "Банки и финансы" to listOf("bank", "kaspi", "halyk", "homebank", "jusan", "forte", "bcc.", "freedom", "sber",
            "tinkoff", "tbank", "revolut", "alfa", "vtb", "raiffeisen", "eubank", "otbasy", "homecredit", "paypal",
            "wise", "binance", "bybit", "crypto", "банк", "finance", "invest", "broker"),
        "Общение" to listOf("telegram", "whatsapp", "viber", "signal", "messenger", "discord", "skype", "zoom",
            "teams", "slack", "imo.", "wechat", "kakao", "tamtam", "vk.im", "mail"),
        "Соцсети" to listOf("instagram", "facebook", "tiktok", "musically", "twitter", "vkontakte", "snapchat",
            "pinterest", "reddit", "threads", "linkedin", "ok.android", "likee", "bereal"),
        "Покупки" to listOf("wildberries", "ozon", "aliexpress", "temu", "lamoda", "shein", "amazon", "ebay", "olx",
            "krisha", "kolesa", "market", "shop", "joom", "flip.kz", "sulpak", "technodom", "mechta"),
        "Еда и доставка" to listOf("glovo", "wolt", "eats", "food", "delivery", "chocofood", "magnum", "dodo", "kfc",
            "mcdonalds", "burger", "starbucks", "airba", "small"),
        "Путешествия" to listOf("booking", "airbnb", "aviasales", "tripadvisor", "chocotravel", "aviata", "airastana",
            "flyarystan", "scat", "skyscanner", "trip", "hotel", "travel", "ostrovok", "agoda", "expedia", "tutu",
            "kiwi", "rzd", "temirzhol", "ktj"),
        "Транспорт и карты" to listOf("taxi", "uber", "indriver", "indrive", "yandex.go", "onay", "2gis", "dublgis",
            "maps", "navigator", "yango", "bolt", "citymobil", "waze", "drive", "carsharing"),
        "Здоровье и спорт" to listOf("strava", "garmin", "health", "fitness", "nike", "adidas", "runtastic", "zepp",
            "polar", "coros", "komoot", "sport", "workout", "yoga", "sleep"),
        "Образование" to listOf("duolingo", "coursera", "udemy", "edu", "learn", "school", "skyeng", "lingo", "quizlet"),
    )
    const val GAMES = "Игры"
    private val ORDER = listOf("Банки и финансы", "Общение", "Соцсети", GAMES, "Покупки", "Еда и доставка",
        "Путешествия", "Транспорт и карты", "Музыка и аудио", "Видео", "Фото", "Новости", "Здоровье и спорт",
        "Образование", "Работа и продуктивность", "Другое")

    fun groupOf(e: AppEntry, ai: ApplicationInfo?): String {
        val hay = (e.pkg + " " + e.label).lowercase()
        if (ai?.category == ApplicationInfo.CATEGORY_GAME) return GAMES
        RULES.firstOrNull { (_, keys) -> keys.any { hay.contains(it) } }?.let { return it.first }
        return when (ai?.category) {
            ApplicationInfo.CATEGORY_AUDIO -> "Музыка и аудио"
            ApplicationInfo.CATEGORY_VIDEO -> "Видео"
            ApplicationInfo.CATEGORY_IMAGE -> "Фото"
            ApplicationInfo.CATEGORY_SOCIAL -> "Соцсети"
            ApplicationInfo.CATEGORY_NEWS -> "Новости"
            ApplicationInfo.CATEGORY_MAPS -> "Транспорт и карты"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Работа и продуктивность"
            else -> "Другое"
        }
    }

    fun isSystem(ai: ApplicationInfo?) = ai != null &&
        (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0

    class Item(val e: AppEntry, val group: String, val system: Boolean, val bytes: Long, val lastUsed: Long)

    /** Сбор данных (фоновый поток): группа, размер, когда последний раз открывали. */
    fun collect(c: Context, apps: List<AppEntry>): List<Item> {
        val pm = c.packageManager
        val ssm = c.getSystemService(StorageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val last = try {
            c.getSystemService(UsageStatsManager::class.java)
                .queryAndAggregateUsageStats(now - 90L * 86_400_000L, now)
                .mapValues { it.value.lastTimeUsed }
        } catch (_: Exception) { emptyMap() }
        return apps.filter { !it.otherProfile && it.pkg != c.packageName }.distinctBy { it.pkg }.map { e ->
            val ai = try {
                @Suppress("DEPRECATION") pm.getApplicationInfo(e.pkg, 0)
            } catch (_: Exception) { null }
            val bytes = try {
                val st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, e.pkg, e.user)
                st.appBytes + st.dataBytes + st.cacheBytes
            } catch (_: Exception) { -1L }
            Item(e, groupOf(e, ai), isSystem(ai), bytes, last[e.pkg] ?: 0L)
        }
    }

    fun size(b: Long): String = when {
        b < 0 -> ""
        b >= 1L shl 30 -> String.format("%.1f ГБ", b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> "${b / (1L shl 20)} МБ"
        else -> "${maxOf(1, b / 1024)} КБ"
    }

    fun ago(t: Long): String {
        if (t <= 0) return "давно не открывали"
        val days = (System.currentTimeMillis() - t) / 86_400_000L
        return when {
            days < 1 -> "сегодня"
            days < 2 -> "вчера"
            else -> "$days дн. назад"
        }
    }

    // ======================= окно =======================

    fun open(act: Activity, apps: List<AppEntry>, onDelete: (List<AppEntry>) -> Unit) {
        act.toast("Собираю список приложений…")
        val main = Handler(Looper.getMainLooper())
        Executors.newSingleThreadExecutor().execute {
            val items = try { collect(act, apps) } catch (_: Exception) { emptyList() }
            main.post { if (!act.isDestroyed) show(act, items, onDelete) }
        }
    }

    private fun show(act: Activity, items: List<Item>, onDelete: (List<AppEntry>) -> Unit) {
        val blocked = Blocker.active(act).keys
        val selected = LinkedHashSet<String>()
        val collator = Collator.getInstance()
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(16), act.dp(4), act.dp(16), act.dp(8))
        }
        val summary = act.label("", 13f, Ui.DIM, Ui.REGULAR).apply { setPadding(act.dp(20), act.dp(4), act.dp(20), act.dp(4)) }
        val marks = HashMap<String, TextView>()

        fun selectable(i: Item) = !i.system && i.e.pkg !in blocked

        fun refreshMarks() {
            for ((pkg, tv) in marks) {
                val on = pkg in selected
                tv.text = if (on) "●" else "○"
                tv.setTextColor(if (on) Ui.ACCENT else Ui.DIM)
            }
            val sel = items.filter { it.e.pkg in selected }
            val total = sel.sumOf { maxOf(0L, it.bytes) }
            summary.text = if (sel.isEmpty()) "Отметьте приложения для удаления. 🔒 — в блоке, удалить нельзя."
            else "Выбрано: ${sel.size}" + if (total > 0) " · освободится ≈ ${size(total)}" else ""
        }

        val groups = items.filter { !it.system }.groupBy { it.group }
        for (g in ORDER) {
            val list = groups[g]?.sortedWith(compareBy<Item, String>(collator) { it.e.label }) ?: continue
            val head = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, act.dp(16), 0, act.dp(4))
            }
            head.addView(act.label("$g · ${list.size}", 13f, Color.WHITE, Ui.MEDIUM).apply {
                isAllCaps = true; letterSpacing = 0.06f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val selectableInGroup = list.filter { selectable(it) }
            if (selectableInGroup.isNotEmpty()) {
                head.addView(act.label("все", 13f, Ui.ACCENT, Ui.REGULAR).apply {
                    setPadding(act.dp(12), act.dp(4), 0, act.dp(4))
                    setOnClickListener {
                        val pkgs = selectableInGroup.map { it.e.pkg }
                        if (pkgs.all { it in selected }) selected.removeAll(pkgs.toSet()) else selected.addAll(pkgs)
                        refreshMarks()
                    }
                })
            }
            content.addView(head)
            for (i in list) {
                val row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, act.dp(7), 0, act.dp(7))
                }
                val isBlocked = i.e.pkg in blocked
                val mark = act.label(if (isBlocked) "🔒" else "○", 15f, Ui.DIM, Ui.REGULAR)
                if (!isBlocked) marks[i.e.pkg] = mark
                row.addView(mark, LinearLayout.LayoutParams(act.dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
                val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                col.addView(act.label(i.e.label, 16f, if (isBlocked) Ui.DIM else Color.WHITE, Ui.REGULAR))
                val info = listOf(size(i.bytes), ago(i.lastUsed)).filter { it.isNotEmpty() }.joinToString(" · ") +
                    if (isBlocked) " · в блоке" else ""
                col.addView(act.label(info, 12f, Ui.DIM, Ui.REGULAR))
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (!isBlocked) row.setOnClickListener {
                    if (!selected.add(i.e.pkg)) selected.remove(i.e.pkg)
                    refreshMarks()
                }
                content.addView(row)
            }
        }
        val sysCount = items.count { it.system }
        if (sysCount > 0) {
            content.addView(act.label("Системные — удалить нельзя: $sysCount", 12f, Ui.DIM, Ui.REGULAR).apply {
                setPadding(0, act.dp(18), 0, 0)
            })
        }
        refreshMarks()

        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        box.addView(summary)
        box.addView(ScrollView(act).apply { addView(content) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (act.resources.displayMetrics.heightPixels * 0.62).toInt()
        ))

        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Приложения по группам")
            .setView(box)
            .setPositiveButton("Удалить выбранные") { _, _ ->
                // перепроверяем блок на момент нажатия
                val nowBlocked = Blocker.active(act).keys
                val chosen = items.filter { it.e.pkg in selected && it.e.pkg !in nowBlocked && !it.system }
                if (chosen.isEmpty()) { act.toast("Ничего не выбрано"); return@setPositiveButton }
                AlertDialog.Builder(act, Ui.DIALOG)
                    .setTitle("Удалить ${chosen.size} ${MiniData.plural(chosen.size.toLong(), "приложение", "приложения", "приложений")}?")
                    .setMessage(chosen.joinToString("\n") { it.e.label } +
                        "\n\nAndroid попросит подтвердить удаление каждого — это защита системы.")
                    .setPositiveButton("Удалить") { _, _ -> onDelete(chosen.map { it.e }) }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }
}
