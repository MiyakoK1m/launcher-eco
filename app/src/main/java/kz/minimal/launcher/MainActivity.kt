package kz.minimal.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.ContentUris
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextClock
import android.widget.TextView
import java.text.Collator
import java.util.concurrent.Executors

/** Пункт меню, который можно вынести в список со звёздочкой. */
class MenuAction(val id: String, val title: String, val run: () -> Unit)

/** Строки списка: приложение, пункт меню (*) или отступ после избранного. */
sealed class Row {
    class App(val e: AppEntry, val fav: Boolean, val indent: Boolean = false) : Row()
    class FolderRow(val name: String, val apps: List<AppEntry>, val expanded: Boolean) : Row()
    class Action(val a: MenuAction) : Row()
    object Gap : Row()
    class Web(val engine: String, val query: String) : Row()
}

class MainActivity : Activity() {

    companion object {
        private const val REQ_CAL = 11
        private const val REQ_HOME = 12
        private const val REQ_UNINSTALL = 13
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private lateinit var listView: ListView
    private lateinit var search: EditText
    private lateinit var setupBox: LinearLayout
    private lateinit var widgetBox: LinearLayout
    private lateinit var summary: TextView
    private lateinit var sortToggle: TextView
    private lateinit var widgets: WidgetController
    private lateinit var launcherApps: LauncherApps
    private lateinit var mini: MiniPanel
    private var update: Updater.Info? = null
    private var blocks: Map<String, Block> = emptyMap()
    private lateinit var headerContent: View
    // элементы, на которые показывает обучение
    private var tClock: View? = null
    private var tDate: View? = null
    private var tGear: View? = null
    private var tBlock: View? = null
    private var tSort: View? = null
    private var tourRunning = false
    private val openFolders = HashSet<String>()      // раскрытые папки
    private val uninstallQueue = ArrayDeque<String>()
    private var uninstallTotal = 0
    // три самых частых приложения — показываются над полем поиска
    private lateinit var freqRow: LinearLayout
    private lateinit var dockRow: LinearLayout       // 4 ячейки быстрого доступа внизу
    private var launchCounts: Map<String, Int> = emptyMap()
    private var launchCountsAt = 0L
    private val ticker = object : Runnable {
        override fun run() {
            applyFilter()
            mini.refresh(apps)
            main.postDelayed(this, 60_000)
        }
    }

    private val adapter = AppAdapter()
    private var apps: List<AppEntry> = emptyList()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val pkgCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = reload()
        override fun onPackageAdded(packageName: String, user: UserHandle) = reload()
        override fun onPackageChanged(packageName: String, user: UserHandle) = reload()
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
    }

    // ================= жизненный цикл =================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launcherApps = getSystemService(LauncherApps::class.java)
        mini = MiniPanel(this) { mini.refresh(apps, force = true) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
            isFocusableInTouchMode = true
        }

        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            // Шапка (часы, Claude, виджеты) в обёртке: при поиске прячем её целиком.
            headerContent = buildHeader()
            addHeaderView(android.widget.FrameLayout(this@MainActivity).apply { addView(headerContent) }, null, false)
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> itemAt(pos)?.let { open(it) } }
            setOnItemLongClickListener { _, v, pos, _ ->
                when (val r = itemAt(pos)) {
                    is Row.App -> appMenu(v, r.e)
                    is Row.FolderRow -> folderMenu(v, r.name)
                    is Row.Action -> actionMenu(v, r.a)
                    else -> {}
                }
                true
            }
        }

        search = EditText(this).apply {
            hint = "поиск"
            setHintTextColor(Ui.DIM)
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Ui.LIGHT
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            background = GradientDrawable().apply {
                setColor(Ui.FIELD); cornerRadius = dp(24).toFloat()
            }
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    applyFilter()
                    updateSearchMode()
                }
            })
            setOnFocusChangeListener { _, _ -> updateSearchMode() }
            setOnEditorActionListener { _, _, _ ->
                // «Перейти»: первое приложение, а если приложений нет — поиск в интернете
                (adapter.items.firstOrNull { it is Row.App } ?: adapter.items.firstOrNull { it !is Row.Gap })
                    ?.let { open(it) }
                true
            }
        }

        root.addView(listView, LinearLayout.LayoutParams(MATCH, 0, 1f))
        freqRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(6), dp(12), 0)
        }
        root.addView(freqRow, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            setMargins(dp(16), dp(8), dp(16), dp(4))
        })
        dockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(2), dp(12), dp(10))
        }
        root.addView(dockRow, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(root)
        root.requestFocus()
        // Клавиатуру закрыли стрелкой, а поле пустое — выходим из режима поиска, шапка возвращается.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val imeVisible = insets.isVisible(android.view.WindowInsets.Type.ime())
            if (!imeVisible && search.hasFocus() && search.text.isEmpty()) {
                v.post { search.clearFocus(); root.requestFocus() }
            }
            v.onApplyWindowInsets(insets)
        }

        widgets = WidgetController(this, widgetBox)
        widgets.restore()
        launcherApps.registerCallback(pkgCallback, main)
    }

    override fun onStart() {
        super.onStart()
        try { widgets.host.startListening() } catch (_: Exception) {}
    }

    private val statusTicker = object : Runnable {
        override fun run() {
            mini.refreshStatus()
            main.postDelayed(this, 5_000)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyStatusBarPref()
    }

    override fun onResume() {
        super.onResume()
        if (!Prefs.tourDone(this) && !tourRunning) listView.postDelayed({ startTour() }, 900)
        applyStatusBarPref()
        Unread.addListener(unreadListener)
        adapter.notifyDataSetChanged()
        if (MiniType.MUSIC in Prefs.miniEnabled(this)) mini.music.start()
        main.removeCallbacks(statusTicker)
        main.post(statusTicker)
        reload()
        refreshSetup()
        LockService.sync(this)
        StepTracker.sample(this)
        Missed.flushIfDone(this)
        if (Updater.isCheckDue(this)) checkUpdate(silent = true)
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 60_000)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
        main.removeCallbacks(statusTicker)
        mini.music.stop()
        Unread.removeListener(unreadListener)
    }

    override fun onStop() {
        super.onStop()
        try { widgets.host.stopListening() } catch (_: Exception) {}
        if (search.text.isNotEmpty()) search.setText("")
        // ушли из лаунчера (запустили приложение, экран погас) — папки сворачиваются
        if (openFolders.isNotEmpty()) { openFolders.clear(); applyFilter() }
    }

    override fun onDestroy() {
        launcherApps.unregisterCallback(pkgCallback)
        main.removeCallbacks(ticker)
        mini.shutdown()
        io.shutdown()
        super.onDestroy()
    }

    /** Нажатие «Домой», когда лаунчер уже открыт: сброс поиска и прокрутка наверх. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        search.setText("")
        hideKeyboard()
        openFolders.clear()
        applyFilter()
        listView.setSelection(0)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        search.setText("")
        hideKeyboard()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!widgets.onActivityResult(requestCode, resultCode)) {
            super.onActivityResult(requestCode, resultCode, data)
        }
        refreshSetup()
        if (requestCode == MiniPanel.REQ_CLAUDE) mini.refresh(apps, force = true)
        if (requestCode == REQ_UNINSTALL) nextUninstall()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
        StepTracker.sample(this) { mini.refresh(apps, force = true) }
        mini.refreshStatus()
    }

    // ================= шапка =================

    private fun buildHeader(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }

        val clockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val clock = TextClock(this).also { tClock = it }.apply {
            format24Hour = "HH:mm"; format12Hour = "h:mm"
            textSize = 64f; setTextColor(Color.WHITE); typeface = Ui.THIN
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { safeStart(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
        }
        val date = TextClock(this).also { tDate = it }.apply {
            format24Hour = "EEEE, d MMMM"; format12Hour = "EEEE, d MMMM"
            textSize = 16f; setTextColor(Ui.DIM); typeface = Ui.LIGHT
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { openCalendar() }
        }

        setupBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), 0)
        }
        widgetBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(20), dp(8), dp(6))
        }
        summary = label("", 13f, Ui.DIM, Ui.REGULAR)
        sortToggle = label("", 13f, Ui.DIM, Ui.REGULAR).also { tSort = it }.apply {
            setPadding(dp(12), dp(6), 0, dp(6))
            setOnClickListener {
                Prefs.setSortByUsage(this@MainActivity, !Prefs.sortByUsage(this@MainActivity))
                applyFilter()
            }
        }
        val blockBtn = label("🔒 блок", 13f, Ui.DIM, Ui.REGULAR).also { tBlock = it }.apply {
            setPadding(dp(12), dp(6), dp(4), dp(6))
            setOnClickListener { startBlockFlow() }
        }
        row.addView(summary, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(blockBtn)
        row.addView(sortToggle)

        clockRow.addView(clock, LinearLayout.LayoutParams(0, WRAP, 1f))
        // Справа от часов: лимиты Claude, верх надписи «Claude» — на уровне верха цифр.
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        rightCol.addView(mini.claudeBox, LinearLayout.LayoutParams(WRAP, WRAP))
        clockRow.addView(rightCol)
        clockRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignClaude(clock, rightCol) }

        // Строка даты: дата слева, шестерёнка (меню настроек) справа.
        val dateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dateRow.addView(date, LinearLayout.LayoutParams(0, WRAP, 1f))
        dateRow.addView(GearIcon(this).also { tGear = it }.apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "Настройки"
            setOnClickListener { mainMenu() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(-2) })

        box.addView(mini.status.view)
        box.addView(clockRow.apply { setPadding(0, dp(18), 0, 0) })
        box.addView(dateRow)
        box.addView(mini.lines)
        box.addView(setupBox)
        box.addView(widgetBox)
        box.addView(row)
        return box
    }

    /** Сдвигает блок Claude так, чтобы верх буквы «C» совпал с верхом цифр часов. */
    private fun alignClaude(clock: TextView, rightCol: LinearLayout) {
        val first = mini.claudeBox.getChildAt(0) as? TextView ?: return
        if (clock.height == 0 || first.height == 0) return
        val r = android.graphics.Rect()
        clock.paint.getTextBounds("0", 0, 1, r)
        val clockCapTop = clock.top + clock.baseline + r.top
        first.paint.getTextBounds("C", 0, 1, r)
        val labelCapTop = rightCol.top + mini.claudeBox.top + first.top + first.baseline + r.top
        val newPad = (rightCol.paddingTop + clockCapTop - labelCapTop).coerceAtLeast(0)
        if (kotlin.math.abs(newPad - rightCol.paddingTop) > 1) {
            rightCol.post { rightCol.setPadding(0, newPad, 0, 0) }
        }
    }

    // ================= список приложений =================

    private fun reload() {
        io.execute {
            val list = try { AppRepository.load(this) } catch (e: Exception) { emptyList() }
            val counts = if (System.currentTimeMillis() - launchCountsAt > 15 * 60_000L) {
                try { AppRepository.launchCounts(this) } catch (_: Exception) { null }
            } else null
            main.post {
                if (isDestroyed) return@post
                if (counts != null) { launchCounts = counts; launchCountsAt = System.currentTimeMillis() }
                apps = list
                renderFreq()
                renderDock()
                applyFilter()
                mini.refresh(apps)
            }
        }
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase()
        val hidden = Prefs.hidden(this)
        val collator = Collator.getInstance()
        val byName = compareBy<AppEntry, String>(collator) { it.label }

        val favApps = Prefs.favApps(this)
        val sortApps: (List<AppEntry>) -> List<AppEntry> = { l ->
            if (Prefs.sortByUsage(this)) l.sortedWith(compareByDescending<AppEntry> { it.usageMs / 60_000 }.then(byName))
            else l.sortedWith(byName)
        }
        val rows = ArrayList<Row>()
        if (q.isNotEmpty()) {
            // 1) приложения, начинающиеся с запроса; 2) поиск в интернете; 3) остальные совпадения и пункты меню
            val matched = apps.filter { it.label.lowercase().contains(q) }.sortedWith(byName)
            val (prefix, other) = matched.partition { it.label.lowercase().startsWith(q) }
            prefix.forEach { rows += Row.App(it, it.key in favApps) }
            val raw = search.text.toString().trim()
            WebSearch.engines(this).forEach { rows += Row.Web(it, raw) }
            other.forEach { rows += Row.App(it, it.key in favApps) }
            actions().filter { it.title.lowercase().contains(q) }.forEach { rows += Row.Action(it) }
        } else {
            val visible = apps.filter { it.key !in hidden }
            sortApps(visible.filter { it.key in favApps }).forEach { rows += Row.App(it, true) }
            val byId = actions().associateBy { it.id }
            Prefs.favActions(this).mapNotNull { byId[it] }.forEach { rows += Row.Action(it) }
            if (rows.isNotEmpty()) rows += Row.Gap
            // папки (раскрываются по тапу), затем остальные приложения
            val folders = Folders.list(this)
            val inFolders = folders.flatMap { it.apps }.toSet()
            for (f in folders) {
                val members = sortApps(visible.filter { it.key in f.apps })
                val open = f.name in openFolders
                rows += Row.FolderRow(f.name, members, open)
                if (open) {
                    if (members.isEmpty()) rows += Row.Action(MenuAction("addto", "Добавить приложения в «${f.name}»") { folderAppsDialog(f.name) })
                    members.forEach { rows += Row.App(it, it.key in favApps, indent = true) }
                }
            }
            sortApps(visible.filter { it.key !in favApps && it.key !in inFolders }).forEach { rows += Row.App(it, false) }
        }
        blocks = Blocker.active(this)
        adapter.submit(rows)

        sortToggle.text = if (Prefs.sortByUsage(this)) "↕ по времени" else "↕ А–Я"
        summary.text = if (AppRepository.hasUsageAccess(this)) {
            val total = formatUsage(apps.sumOf { it.usageMs })
            if (total.isEmpty()) "сегодня · меньше минуты" else "сегодня · $total"
        } else ""
    }

    private fun itemAt(listPos: Int): Row? =
        adapter.items.getOrNull(listPos - listView.headerViewsCount)

    private fun open(r: Row) {
        when (r) {
            is Row.App -> launch(r.e)
            is Row.FolderRow -> {
                // открыта может быть только одна папка: остальные сворачиваются
                val wasOpen = r.name in openFolders
                openFolders.clear()
                if (!wasOpen) openFolders.add(r.name)
                applyFilter()
            }
            is Row.Action -> r.a.run()
            is Row.Web -> WebSearch.open(this, r.engine, r.query)
            else -> {}
        }
    }

    private fun launch(e: AppEntry) {
        if (!e.otherProfile && blocks.containsKey(e.pkg) && Blocker.blockOf(this, e.pkg) != null) {
            startActivity(Intent(this, BlockedActivity::class.java).putExtra(BlockedActivity.EXTRA_PKG, e.pkg))
            return
        }
        try {
            launcherApps.startMainActivity(e.component, e.user, null, null)
        } catch (x: Exception) {
            toast("Не удалось открыть ${e.label}")
        }
    }

    private fun appMenu(anchor: View, e: AppEntry) {
        val hidden = Prefs.hidden(this)
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, "О приложении")
            menu.add(0, 2, 1, if (e.key in hidden) "Вернуть в список" else "Скрыть")
            menu.add(0, 3, 2, "Удалить")
            val favs = Prefs.favApps(this@MainActivity)
            menu.add(0, 4, 3, if (e.key in favs) "Убрать из избранного *" else "В избранное *")
            val inFolder = Folders.folderOf(this@MainActivity, e.key)
            menu.add(0, 5, 4, if (inFolder != null) "Папка: $inFolder — изменить" else "В папку…")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> try {
                        launcherApps.startAppDetailsActivity(e.component, e.user, null, null)
                    } catch (x: Exception) {
                        toast("Не удалось открыть")
                    }
                    2 -> {
                        val s = hidden.toMutableSet()
                        if (!s.add(e.key)) s.remove(e.key)
                        Prefs.setHidden(this@MainActivity, s)
                        applyFilter()
                    }
                    3 -> safeStart(Intent(Intent.ACTION_DELETE, Uri.parse("package:${e.pkg}")))
                    4 -> {
                        val f = favs.toMutableSet()
                        if (!f.add(e.key)) f.remove(e.key)
                        Prefs.setFavApps(this@MainActivity, f)
                        applyFilter()
                    }
                    5 -> pickFolder(e)
                }
                true
            }
            show()
        }
    }

    private inner class AppAdapter : BaseAdapter() {
        var items: List<Row> = emptyList()
            private set

        fun submit(list: List<Row>) {
            items = list
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (items[position] is Row.Gap) 1 else 0
        override fun isEnabled(position: Int) = items[position] !is Row.Gap

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = items[position]
            if (item is Row.Gap) {
                return convertView ?: View(this@MainActivity).apply {
                    layoutParams = android.widget.AbsListView.LayoutParams(MATCH, dp(18))
                }
            }
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(11), dp(24), dp(11))   // отступ слева задаётся при показе
                addView(label("*", 22f, Ui.ACCENT, Ui.LIGHT), LinearLayout.LayoutParams(dp(22), WRAP))
                addView(label("", 22f).apply {
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(label("", 13f, Ui.DIM, Ui.REGULAR).apply {
                    setPadding(dp(12), 0, 0, 0)
                })
            }
            val star = row.getChildAt(0) as TextView
            val name = row.getChildAt(1) as TextView
            val right = row.getChildAt(2) as TextView

            when (item) {
                is Row.Action -> {
                    row.setPadding(dp(24), dp(11), dp(24), dp(11))
                    star.text = "*"
                    star.setTextColor(Ui.ACCENT)
                    star.visibility = View.VISIBLE
                    name.text = item.a.title
                    name.alpha = 1f
                    name.setTextColor(Ui.DIM)
                    right.text = ""
                }
                is Row.Web -> {
                    row.setPadding(dp(24), dp(11), dp(24), dp(11))
                    star.visibility = View.GONE
                    name.text = "Искать «${item.query}»"
                    name.alpha = 1f
                    name.setTextColor(Ui.ACCENT)
                    right.setTextColor(Ui.DIM)
                    right.text = WebSearch.title(item.engine)
                }
                is Row.FolderRow -> {
                    row.setPadding(dp(24), dp(11), dp(24), dp(11))
                    star.visibility = View.VISIBLE
                    star.text = if (item.expanded) "▾" else "▸"
                    star.setTextColor(Ui.DIM)
                    name.text = item.name
                    name.alpha = 1f
                    name.setTextColor(Color.WHITE)
                    right.setTextColor(Ui.DIM)
                    val unread = item.apps.distinctBy { it.pkg }.sumOf { Unread.counts[it.pkg] ?: 0 }
                    val total = formatUsage(item.apps.sumOf { it.usageMs })
                    right.text = rightText(unread, if (total.isEmpty()) "${item.apps.size}" else total)
                }
                is Row.App -> {
                    val e = item.e
                    row.setPadding(dp(if (item.indent) 48 else 24), dp(11), dp(24), dp(11))
                    star.text = "*"
                    star.setTextColor(Ui.ACCENT)
                    star.visibility = if (item.fav) View.VISIBLE else View.GONE
                    name.text = e.label
                    name.setTextColor(Color.WHITE)
                    val b = if (e.otherProfile) null else blocks[e.pkg]
                    if (b != null) {
                        name.alpha = 0.35f
                        right.setTextColor(Ui.ACCENT)
                        right.text = "🔒 " + formatUsage(Blocker.remaining(this@MainActivity, b)).ifEmpty { "<1 м" }
                    } else {
                        name.alpha = 1f
                        right.setTextColor(Ui.DIM)
                        right.text = rightText(if (e.otherProfile) 0 else Unread.counts[e.pkg] ?: 0,
                            if (e.otherProfile) "раб." else formatUsage(e.usageMs))
                    }
                }
                else -> {}
            }
            return row
        }
    }

    // ================= меню и разрешения =================

    /** Все пункты меню. Любой можно вынести в список со звёздочкой. */
    private fun actions(): List<MenuAction> {
        val lockOn = Prefs.lockEnabled(this)
        return listOf(
            MenuAction("menu", "Меню") { mainMenu() },
            MenuAction("block", "Блокировка приложений") { startBlockFlow() },
            MenuAction("blocknow", "Заблокировать сейчас…") { startBlockFlow(now = true) },
            MenuAction("schedules", "Расписания блокировки (${Schedules.list(this).size})") {
                ScheduleUi(this, { apps }) { applyFilter() }.open()
            },
            MenuAction("widgets", "Виджеты приложений") { widgets.openManager() },
            MenuAction("mini", "Мини-виджеты: погода, музыка, Claude…") { mini.configure() },
            MenuAction("wallpaper", "Календарь на экране блокировки — установить") { setCalendarWallpaper() },
            MenuAction("lock", if (lockOn) "Старый режим «поверх блокировки» — выключить" else "Старый режим «поверх блокировки» (без отпечатка)") { toggleLock() },
            MenuAction("aod", if (Prefs.aodEnabled(this)) "Свой AOD: включён — выключить" else "Свой AOD: выключен — включить") { toggleAod() },
            MenuAction("aodtime", "AOD: время показа — ${aodLabel(Prefs.aodMinutes(this))}") { aodTimeDialog() },
            MenuAction("aodbright", "AOD: яркость — ${aodBrightLabel(Prefs.aodBrightness(this))}") { aodBrightnessDialog() },
            MenuAction("energy", "Энергоотчёт: что тратит заряд") { Energy.show(this) },
            MenuAction("aodcheck", "AOD: не появляется? Проверка") { aodDiagnostics() },
            MenuAction("aodpreview", "AOD: предпросмотр") {
                startActivity(Intent(this, AodActivity::class.java))
            },
            MenuAction("lockpreview", "Старый режим: предпросмотр") {
                startActivity(Intent(this, LockScreenActivity::class.java))
            },
            MenuAction("wptop", "Календарь на экране блокировки: высота — ${Prefs.wallpaperTop(this)}%") { wallpaperTopDialog() },
            MenuAction("lockdays", "События вперёд: ${Prefs.lockDays(this)} дн.") { lockDaysDialog() },
            MenuAction("hidden", "Скрытые приложения") { hiddenDialog() },
            MenuAction("groups", "Группы приложений и удаление") {
                AppGroups.open(this, apps) { list -> startUninstall(list.map { it.pkg }) }
            },
            MenuAction("newfolder", "Новая папка") { newFolderDialog { name -> folderAppsDialog(name) } },
            MenuAction("favs", "Избранное * — что показывать вверху") { favDialog() },
            MenuAction("tour", "Обучение: куда нажимать") { startTour() },
            MenuAction("update", "Обновления — версия ${Updater.currentVersion(this)}") { checkUpdate(silent = false) },
            MenuAction("statusbar", if (Prefs.hideStatusBar(this)) "Системная строка: скрыта — показать" else "Системная строка: видна — скрыть") {
                Prefs.setHideStatusBar(this, !Prefs.hideStatusBar(this))
                applyStatusBarPref()
            },
            MenuAction("fx", "Курс валют: ${Prefs.fxList(this).joinToString(", ")} · ${Currency.sourceName(Prefs.fxSource(this))}") {
                Currency.settings(this) { mini.refresh(apps, force = true); applyFilter() }
            },
            MenuAction("weathersrc", "Источник погоды: ${WeatherSource.label(this)}") {
                WeatherSource.chooseDialog(this) { mini.refresh(apps, force = true); applyFilter() }
            },
            MenuAction("websearch", "Поиск в интернете: ${WebSearch.label(this)}") { WebSearch.chooseDialog(this) { applyFilter() } },
            MenuAction("settings", "Настройки телефона") { safeStart(Intent(Settings.ACTION_SETTINGS)) },
        )
    }

    /** Раздел меню: название, подсказка «что внутри» и пункты (id из actions()). */
    private class MenuGroup(val title: String, val hint: String, val ids: List<String>)

    private fun menuGroups() = listOf(
        MenuGroup("Главный экран", "виджеты, погода, поиск, избранное",
            listOf("widgets", "mini", "weathersrc", "fx", "favs", "websearch", "statusbar")),
        MenuGroup("Приложения", "папки, скрытые, группы и удаление",
            listOf("newfolder", "hidden", "groups")),
        MenuGroup("Экран блокировки и AOD", "календарь при блокировке, свой AOD",
            listOf("wallpaper", "wptop", "aod", "aodtime", "aodbright", "aodpreview", "aodcheck", "lockdays", "lock", "lockpreview")),
        MenuGroup("Блокировка приложений", "заблокировать сейчас, расписания",
            listOf("blocknow", "schedules")),
        MenuGroup("Батарея", "что тратит заряд и как улучшить",
            listOf("energy")),
        MenuGroup("Система", "обновления, обучение, настройки телефона",
            listOf("update", "tour", "settings")),
    )

    /** Две строки: крупное название и тусклая подсказка под ним. */
    private fun twoLine(title: String, hint: String): CharSequence {
        val sb = android.text.SpannableStringBuilder(title)
        if (hint.isNotEmpty()) {
            val start = sb.length
            sb.append("\n").append(hint)
            sb.setSpan(android.text.style.RelativeSizeSpan(0.78f), start, sb.length, 0)
            sb.setSpan(android.text.style.ForegroundColorSpan(Ui.DIM), start, sb.length, 0)
        }
        return sb
    }

    /** ⚙ — сначала разделы, внутри — пункты. */
    private fun mainMenu() {
        val groups = menuGroups()
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Настройки")
            .setItems(groups.map { twoLine(it.title, it.hint) }.toTypedArray()) { _, i -> openGroup(groups[i]) }
            .show()
    }

    private fun openGroup(g: MenuGroup) {
        val byId = actions().associateBy { it.id }
        val items = g.ids.mapNotNull { byId[it] }
        val favs = Prefs.favActions(this)
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle(g.title)
            .setItems(items.map { (if (it.id in favs) "* " else "") + it.title }.toTypedArray()) { _, i -> items[i].run() }
            .setNegativeButton("← Назад") { _, _ -> mainMenu() }
            .show()
    }

    private fun actionMenu(anchor: View, a: MenuAction) {
        val favs = Prefs.favActions(this)
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, if (a.id in favs) "Убрать из избранного *" else "В избранное *")
            menu.add(0, 2, 1, "Настроить избранное *")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        Prefs.setFavActions(this@MainActivity, if (a.id in favs) favs - a.id else favs + a.id)
                        applyFilter()
                    }
                    2 -> favDialog()
                }
                true
            }
            show()
        }
    }

    private fun favDialog() {
        val all = actions()
        val favs = Prefs.favActions(this)
        val checked = BooleanArray(all.size) { all[it].id in favs }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Что показывать со * в списке")
            .setMultiChoiceItems(all.map { it.title }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Готово") { _, _ ->
                val chosen = all.filterIndexed { i, _ -> checked[i] }.map { it.id }
                // сохраняем прежний порядок, новые — в конец
                Prefs.setFavActions(this, favs.filter { it in chosen } + chosen.filter { it !in favs })
                applyFilter()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun aodLabel(min: Int) = when {
        min == 0 -> "без ограничения"
        min < 60 -> "$min мин"
        else -> "${min / 60} ч"
    }

    private fun toggleAod() {
        if (Prefs.aodEnabled(this)) {
            Prefs.setAodEnabled(this, false)
            LockService.sync(this)
            applyFilter()
            toast("Свой AOD выключен")
            return
        }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Свой AOD")
            .setMessage(
                "Samsung не даёт сторонним приложениям рисовать в своём AOD, поэтому Minimal будет включать экран " +
                    "на минимальной яркости и показывать чёрный экран с часами, календарём и событиями.\n\n" +
                    "• Расход батареи больше, чем у AOD Samsung (примерно 2–5% в час) — поэтому есть таймер показа.\n" +
                    "• Любое касание — экран блокировки Samsung, где работает отпечаток. В кармане экран гаснет сам.\n" +
                    "• Выключите AOD Samsung: Настройки → Экран блокировки → Always On Display.\n" +
                    "• Нужно разрешение «Поверх других приложений»."
            )
            .setPositiveButton("Включить") { _, _ ->
                Prefs.setAodEnabled(this, true)
                Prefs.setAodSuppressed(this, false)
                LockService.sync(this)
                refreshSetup()
                applyFilter()
                toast("Свой AOD включён — заблокируйте телефон")
            }
            .setNeutralButton("Настройки AOD Samsung") { _, _ ->
                safeStart(Intent("android.settings.LOCK_SCREEN_SETTINGS"))
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Проверка всех условий, без которых свой AOD не запустится. */
    private fun aodDiagnostics() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val turnOnAllowed = try {
            val ops = getSystemService(android.app.AppOpsManager::class.java)
            val mode = ops.unsafeCheckOpNoThrow("android:turn_screen_on", android.os.Process.myUid(), packageName)
            mode == android.app.AppOpsManager.MODE_ALLOWED || mode == android.app.AppOpsManager.MODE_DEFAULT
        } catch (_: Exception) { true }
        val samsungAod = try { Settings.System.getInt(contentResolver, "aod_mode", -1) } catch (_: Exception) { -1 }
        fun mark(ok: Boolean) = if (ok) "✓" else "✗"
        val lines = listOf(
            "${mark(Prefs.aodEnabled(this))} Свой AOD включён в меню",
            "${mark(Settings.canDrawOverlays(this))} «Поверх других приложений»",
            "${mark(turnOnAllowed)} «Включение экрана» (Android 14+)",
            "${mark(pm.isIgnoringBatteryOptimizations(packageName))} Батарея: без ограничений",
            when (samsungAod) {
                1 -> "✗ AOD Samsung включён — выключите его"
                0 -> "✓ AOD Samsung выключен"
                else -> "? AOD Samsung — проверьте, что он выключен"
            },
            "",
            "Последняя попытка: " + Prefs.aodLast(this).ifEmpty { "ещё не было — заблокируйте телефон" },
        )
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Проверка AOD")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("Исправить") { _, _ ->
                when {
                    !Prefs.aodEnabled(this) -> toggleAod()
                    !Settings.canDrawOverlays(this) ->
                        safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    !pm.isIgnoringBatteryOptimizations(packageName) -> {
                        @android.annotation.SuppressLint("BatteryLife")
                        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                        safeStart(i)
                    }
                    samsungAod == 1 -> safeStart(Intent("android.settings.LOCK_SCREEN_SETTINGS"))
                    else -> safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun aodBrightLabel(v: Int) = when (v) {
        1 -> "низкая"; 2 -> "средняя"; 3 -> "высокая"; else -> "авто по освещению"
    }

    private fun aodBrightnessDialog() {
        val opts = intArrayOf(0, 1, 2, 3)
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Яркость AOD")
            .setSingleChoiceItems(opts.map { aodBrightLabel(it) }.toTypedArray(), Prefs.aodBrightness(this)) { d, i ->
                Prefs.setAodBrightness(this, opts[i]); applyFilter(); d.dismiss()
                toast("Посмотреть: ⚙ → Экран блокировки и AOD → «AOD: предпросмотр»")
            }
            .show()
    }

    private fun aodTimeDialog() {
        val opts = intArrayOf(5, 15, 30, 60, 180, 0)
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Сколько показывать AOD после блокировки")
            .setSingleChoiceItems(opts.map { aodLabel(it) }.toTypedArray(), opts.indexOf(Prefs.aodMinutes(this))) { d, i ->
                Prefs.setAodMinutes(this, opts[i]); applyFilter(); d.dismiss()
            }
            .show()
    }

    /** Живые обои-календарь: рисуются под экраном блокировки Samsung, отпечаток работает. */
    private fun setCalendarWallpaper() {
        if (!CalendarRepo.hasPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CAL)
        }
        if (Prefs.lockEnabled(this)) {
            Prefs.setLockEnabled(this, false)
            LockService.sync(this)
        }
        toast("Нажмите «Установить» и выберите «Экран блокировки» или «Оба экрана»")
        val i = Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
            android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
            android.content.ComponentName(this, CalendarWallpaper::class.java)
        )
        try { startActivity(i) } catch (_: Exception) {
            safeStart(Intent(android.app.WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
        }
    }

    /** С какой высоты начинать обои — под любой стиль часов Samsung. */
    private fun wallpaperTopDialog() {
        val opts = intArrayOf(30, 38, 45, 52, 58)
        val names = arrayOf(
            "30% — для маленьких часов",
            "38% — для обычных часов (по умолчанию)",
            "45% — для крупных часов",
            "52% — для часов с календарём Samsung",
            "58% — ниже всего",
        )
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("С какой высоты начинать календарь")
            .setSingleChoiceItems(names, opts.indexOf(Prefs.wallpaperTop(this)).coerceAtLeast(0)) { d, i ->
                Prefs.setWallpaperTop(this, opts[i]); d.dismiss(); applyFilter()
                toast("Заблокируйте экран, чтобы посмотреть")
            }
            .show()
    }

    private fun toggleLock() {
        val on = !Prefs.lockEnabled(this)
        Prefs.setLockEnabled(this, on)
        LockService.sync(this)
        refreshSetup()
        toast(if (on) "Экран блокировки включён" else "Экран блокировки выключен")
    }

    private fun lockDaysDialog() {
        val opts = intArrayOf(7, 14, 30, 60, 90)
        val cur = opts.indexOf(Prefs.lockDays(this))
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Сколько дней вперёд показывать")
            .setSingleChoiceItems(opts.map { "$it дней" }.toTypedArray(), cur) { d, i ->
                Prefs.setLockDays(this, opts[i]); d.dismiss()
            }
            .show()
    }

    // ================= папки =================

    private fun nameDialog(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            isSingleLine = true
            setTextColor(Color.WHITE)
            hint = "Например: Работа"
            setHintTextColor(Ui.DIM)
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Готово") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("Отмена", null)
            .show()
        input.requestFocus()
    }

    private fun newFolderDialog(onCreated: (String) -> Unit) {
        nameDialog("Новая папка", "") { name ->
            if (Folders.create(this, name)) { openFolders.clear(); openFolders += name; applyFilter(); onCreated(name) }
            else toast(if (name.isBlank()) "Введите название" else "Папка «$name» уже есть")
        }
    }

    /** Долгое нажатие на приложение → «В папку…». */
    private fun pickFolder(e: AppEntry) {
        val names = Folders.list(this).map { it.name }
        val current = Folders.folderOf(this, e.key)
        val items = names.map { if (it == current) "✓  $it" else it } +
            listOf("+ Новая папка…") + if (current != null) listOf("Убрать из папки") else emptyList()
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Папка для «${e.label}»")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i < names.size -> { Folders.move(this, e.key, names[i]); applyFilter() }
                    i == names.size -> newFolderDialog { name -> Folders.move(this, e.key, name); applyFilter() }
                    else -> { Folders.move(this, e.key, null); applyFilter() }
                }
            }
            .show()
    }

    /** Отметить, какие приложения лежат в папке. */
    private fun folderAppsDialog(folder: String) {
        val hidden = Prefs.hidden(this)
        val f = Folders.list(this).firstOrNull { it.name == folder } ?: return
        val others = Folders.list(this).filter { it.name != folder }
        val candidates = apps.filter { !it.otherProfile && it.key !in hidden }.distinctBy { it.key }
            .sortedWith(compareBy<AppEntry, String>(Collator.getInstance()) { it.label })
        val labels = candidates.map { a ->
            val other = others.firstOrNull { a.key in it.apps }?.name
            if (other != null) "${a.label}   · в «$other»" else a.label
        }.toTypedArray()
        val checked = BooleanArray(candidates.size) { candidates[it].key in f.apps }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Приложения в «$folder»")
            .setMultiChoiceItems(labels, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Готово") { _, _ ->
                Folders.setApps(this, folder, candidates.filterIndexed { i, _ -> checked[i] }.map { it.key })
                openFolders.clear(); openFolders += folder
                applyFilter()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Долгое нажатие на папку. */
    private fun folderMenu(anchor: View, folder: String) {
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, "Приложения в папке…")
            menu.add(0, 2, 1, "Переименовать")
            menu.add(0, 3, 2, "Переместить выше")
            menu.add(0, 4, 3, "Удалить папку")
            menu.add(0, 5, 4, "Новая папка")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> folderAppsDialog(folder)
                    2 -> nameDialog("Переименовать папку", folder) { new ->
                        val wasOpen = openFolders.remove(folder)
                        if (Folders.rename(this@MainActivity, folder, new)) { if (wasOpen) openFolders += new; applyFilter() }
                        else { if (wasOpen) openFolders += folder; toast("Такое название уже есть") }
                    }
                    3 -> { Folders.moveUp(this@MainActivity, folder); applyFilter() }
                    4 -> AlertDialog.Builder(this@MainActivity, Ui.DIALOG)
                        .setTitle("Удалить папку «$folder»?")
                        .setMessage("Приложения не удаляются — они вернутся в общий список.")
                        .setPositiveButton("Удалить") { _, _ -> Folders.delete(this@MainActivity, folder); openFolders.remove(folder); applyFilter() }
                        .setNegativeButton("Отмена", null)
                        .show()
                    5 -> newFolderDialog { name -> folderAppsDialog(name) }
                }
                true
            }
            show()
        }
    }

    // ================= массовое удаление =================

    private fun startUninstall(pkgs: List<String>) {
        uninstallQueue.clear()
        uninstallQueue.addAll(pkgs)
        uninstallTotal = pkgs.size
        nextUninstall()
    }

    /** Удаляем по одному: Android показывает своё подтверждение на каждое приложение. */
    @Suppress("DEPRECATION")
    private fun nextUninstall() {
        // приложение могло попасть в блок, пока шла очередь — такие пропускаем
        while (uninstallQueue.isNotEmpty() && Blocker.blockOf(this, uninstallQueue.first()) != null) {
            uninstallQueue.removeFirst()
        }
        if (uninstallQueue.isEmpty()) {
            if (uninstallTotal > 0) toast("Готово")
            uninstallTotal = 0
            reload()
            return
        }
        val pkg = uninstallQueue.removeFirst()
        try {
            startActivityForResult(
                Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:$pkg"))
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true),
                REQ_UNINSTALL
            )
        } catch (_: Exception) {
            nextUninstall()
        }
    }

    private fun hiddenDialog() {
        val hidden = Prefs.hidden(this).toMutableSet()
        val entries = apps.filter { it.key in hidden }
        if (entries.isEmpty()) {
            toast("Скрытых нет. Скрыть — долгое нажатие на приложении")
            return
        }
        val checked = BooleanArray(entries.size) { true }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Снимите галочку, чтобы вернуть")
            .setMultiChoiceItems(entries.map { it.label }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Готово") { _, _ ->
                entries.forEachIndexed { i, e -> if (!checked[i]) hidden.remove(e.key) }
                Prefs.setHidden(this, hidden)
                applyFilter()
            }
            .show()
    }

    private fun refreshSetup() {
        setupBox.removeAllViews()
        fun add(text: String, action: () -> Unit) {
            setupBox.addView(label("→ $text", 14f, Ui.ACCENT, Ui.REGULAR).apply {
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { action() }
            })
        }
        update?.let { u -> add("Доступно обновление — версия ${u.version}. Установить") { startUpdate(u) } }
        if (!isDefaultHome()) add("Сделать лаунчером по умолчанию") { requestHome() }
        if (Blocker.anyActive(this) && !NotifBlocker.hasAccess(this)) {
            add("Разрешить «Доступ к уведомлениям» — чтобы заблокированные не присылали уведомления") {
                NotifBlocker.openSettings(this)
            }
        }
        if (!AppRepository.hasUsageAccess(this)) {
            add("Разрешить доступ к статистике (время в приложениях)") {
                safeStart(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }
        if (MiniType.BATTERY in Prefs.miniEnabled(this) &&
            StepTracker.available(this) && !StepTracker.hasPermission(this)
        ) {
            add("Разрешить «Физическая активность» — для шагов") {
                requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), REQ_CAL)
            }
        }
        if (Prefs.lockEnabled(this) || Prefs.aodEnabled(this) || MiniType.EVENT in Prefs.miniEnabled(this)) {
            if (!CalendarRepo.hasPermission(this)) {
                add("Разрешить доступ к календарю") {
                    requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CAL)
                }
            }
            if ((Prefs.lockEnabled(this) || Prefs.aodEnabled(this)) && !Settings.canDrawOverlays(this)) {
                add("Разрешить «Поверх других приложений» — для экрана блокировки") {
                    safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }
        }
        setupBox.visibility = if (setupBox.childCount == 0) View.GONE else View.VISIBLE
    }

    // ================= блокировка приложений =================

    private fun startBlockFlow(now: Boolean = false) {
        blockNowDirect = now
        if (!AppRepository.hasUsageAccess(this) || !Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this, Ui.DIALOG)
                .setTitle("Нужны два разрешения")
                .setMessage("Чтобы блокировка работала во всём телефоне, а не только в лаунчере, включите для Minimal:\n\n• Доступ к статистике использования\n• Поверх других приложений")
                .setPositiveButton("Открыть") { _, _ ->
                    if (!AppRepository.hasUsageAccess(this)) safeStart(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    else safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        if (!NotifBlocker.hasAccess(this)) {
            AlertDialog.Builder(this, Ui.DIALOG)
                .setTitle("Уведомления во время блока")
                .setMessage("Чтобы от заблокированных приложений не приходили уведомления, разрешите Minimal «Доступ к уведомлениям».\n\n" +
                    "Если Android пишет, что настройка ограничена: Настройки → Приложения → Minimal → ⋮ → «Разрешить ограниченные настройки», затем повторите.")
                .setPositiveButton("Разрешить") { _, _ -> NotifBlocker.openSettings(this) }
                .setNegativeButton("Продолжить без этого") { _, _ -> openBlockPicker() }
                .show()
            return
        }
        openBlockPicker()
    }

    private var blockNowDirect = false

    /** «🔒 блок»: заблокировать сейчас или настроить расписания. */
    private fun openBlockPicker() {
        if (blockNowDirect) { blockNowDirect = false; blockNowPicker(); return }
        val n = Schedules.list(this).size
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Блокировка")
            .setItems(arrayOf("Заблокировать сейчас…", "Расписания" + if (n > 0) " ($n)" else "")) { _, i ->
                if (i == 0) blockNowPicker()
                else ScheduleUi(this, { apps }) { applyFilter() }.open()
            }
            .show()
    }

    private fun blockNowPicker() {
        val never = Blocker.neverBlock(this)
        val choices = apps.filter { !it.otherProfile && it.pkg !in never }.distinctBy { it.pkg }
        if (choices.isEmpty()) { toast("Список приложений ещё загружается"); return }
        BlockPicker(this, choices) { picked -> chooseDuration(picked) }.show()
    }

    /** Момент «сегодня в h:m», а если это время уже прошло — «завтра в h:m». */
    private fun nextAt(h: Int, m: Int): Long {
        val c = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(java.util.Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    private fun untilLabel(at: Long): String {
        val tf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at))
        val tomorrow = CalendarRepo.dayStart(at) != CalendarRepo.dayStart(System.currentTimeMillis())
        return "До $tf" + if (tomorrow) " завтра" else ""
    }

    private fun chooseDuration(picked: List<AppEntry>) {
        val t = System.currentTimeMillis()
        val min = 60_000L
        val opts = ArrayList<Pair<String, Long>>()
        opts += "15 минут" to 15 * min
        opts += "30 минут" to 30 * min
        opts += "1 час" to 60 * min
        opts += "2 часа" to 120 * min
        opts += "4 часа" to 240 * min
        // ближайшие «круглые» часы суток: до 12:00, 14:00, 18:00 …
        val hourNow = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        listOf(9, 12, 14, 16, 18, 20, 22)
            .map { nextAt(it, 0) }
            .filter { it - t >= 30 * min && CalendarRepo.dayStart(it) == CalendarRepo.dayStart(t) }
            .take(4)
            .forEach { opts += untilLabel(it) to (it - t) }
        opts += "До конца дня" to (nextAt(0, 0) - t)
        if (hourNow >= 18 || hourNow < 8) opts += untilLabel(nextAt(8, 0)) to (nextAt(8, 0) - t)
        opts += "До точного времени…" to -2L
        opts += "На своё время (часы и минуты)…" to -1L

        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("На сколько?")
            .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                when (val ms = opts[i].second) {
                    -1L -> customDuration(picked)
                    -2L -> untilTimeDialog(picked)
                    else -> confirmBlock(picked, ms)
                }
            }
            .show()
    }

    /** Выбор времени суток: заблокировать до 17:30 и т.п. Если время уже прошло — до завтра. */
    private fun untilTimeDialog(picked: List<AppEntry>) {
        val now = java.util.Calendar.getInstance()
        val minutesValues = (0..55 step 5).map { it.toString().padStart(2, '0') }.toTypedArray()
        val hours = android.widget.NumberPicker(this).apply {
            minValue = 0; maxValue = 23
            setFormatter { it.toString().padStart(2, '0') }
            value = (now.get(java.util.Calendar.HOUR_OF_DAY) + 2) % 24
        }
        val minutes = android.widget.NumberPicker(this).apply {
            minValue = 0; maxValue = minutesValues.size - 1; displayedValues = minutesValues; value = 0
        }
        val hint = label("", 14f, Ui.DIM, Ui.REGULAR).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        fun updateHint() {
            val at = nextAt(hours.value, minutes.value * 5)
            hint.text = untilLabel(at) + " · " + formatUsage(at - System.currentTimeMillis()).ifEmpty { "меньше минуты" }
        }
        hours.setOnValueChangedListener { _, _, _ -> updateHint() }
        minutes.setOnValueChangedListener { _, _, _ -> updateHint() }
        updateHint()

        val pickers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(hours)
            addView(label(":", 22f, Ui.DIM).apply { setPadding(dp(12), 0, dp(12), 0) })
            addView(minutes)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), 0)
            addView(pickers)
            addView(hint)
        }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Заблокировать до")
            .setView(box)
            .setPositiveButton("Далее") { _, _ ->
                val ms = nextAt(hours.value, minutes.value * 5) - System.currentTimeMillis()
                confirmBlock(picked, ms)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun customDuration(picked: List<AppEntry>) {
        val hours = android.widget.NumberPicker(this).apply { minValue = 0; maxValue = 72; value = 1 }
        val minutesValues = (0..55 step 5).map { it.toString().padStart(2, '0') }.toTypedArray()
        val minutes = android.widget.NumberPicker(this).apply {
            minValue = 0; maxValue = minutesValues.size - 1; displayedValues = minutesValues
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), 0)
            addView(hours); addView(label("ч", 16f, Ui.DIM).apply { setPadding(dp(8), 0, dp(24), 0) })
            addView(minutes); addView(label("мин", 16f, Ui.DIM).apply { setPadding(dp(8), 0, 0, 0) })
        }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Своё время")
            .setView(box)
            .setPositiveButton("Далее") { _, _ ->
                val ms = (hours.value * 60L + minutes.value * 5L) * 60_000L
                if (ms <= 0) toast("Укажите время больше нуля") else confirmBlock(picked, ms)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmBlock(picked: List<AppEntry>, ms: Long) {
        val until = java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(System.currentTimeMillis() + ms))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label(picked.joinToString(", ") { it.label }, 15f, Ui.DIM, Ui.REGULAR).apply {
                setPadding(0, 0, 0, dp(8))
            })
        }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Заблокировать до $until?\nОтменить будет нельзя.")
            .setView(box)
            .setPositiveButton("Заблокировать") { _, _ ->
                Blocker.add(this, picked.map { it.pkg }, ms)
                NotifBlocker.sweepNow()
                LockService.sync(this)
                applyFilter()
                toast("Заблокировано до $until")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ================= обновления =================

    private fun checkUpdate(silent: Boolean) {
        if (!silent) toast("Проверяю обновления…")
        io.execute {
            val info = try { Updater.check(this) } catch (_: Exception) { null }
            main.post {
                if (isDestroyed) return@post
                update = info
                refreshSetup()
                if (!silent) {
                    if (info != null) startUpdate(info) else toast("У вас последняя версия")
                }
            }
        }
    }

    private fun startUpdate(info: Updater.Info) {
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Разрешите Minimal устанавливать приложения и вернитесь")
            safeStart(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        toast("Скачиваю версию ${info.version}…")
        io.execute {
            try {
                Updater.downloadAndInstall(this, info)
            } catch (e: Exception) {
                main.post { toast("Не удалось скачать обновление: ${e.message ?: ""}") }
            }
        }
    }

    private fun isDefaultHome(): Boolean =
        getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) ?: false

    @Suppress("DEPRECATION")
    private fun requestHome() {
        val rm = getSystemService(RoleManager::class.java)
        try {
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME)
        } catch (e: Exception) {
            safeStart(Intent(Settings.ACTION_HOME_SETTINGS))
        }
    }

    private fun openCalendar() {
        val b = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
        ContentUris.appendId(b, System.currentTimeMillis())
        safeStart(Intent(Intent.ACTION_VIEW, b.build()))
    }

    /** Пока идёт поиск (курсор в поле или есть текст) — шапка скрыта, результаты сразу сверху. */
    /** Справа в строке: число непрочитанных (жёлтым) и время использования (серым). */
    private fun rightText(unread: Int, usage: String): CharSequence {
        if (unread <= 0) return usage
        val sb = android.text.SpannableStringBuilder()
        val n = if (unread > 99) "99+" else unread.toString()
        sb.append(n)
        sb.setSpan(android.text.style.ForegroundColorSpan(Ui.ACCENT), 0, n.length, 0)
        sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, n.length, 0)
        sb.setSpan(android.text.style.RelativeSizeSpan(1.15f), 0, n.length, 0)
        if (usage.isNotEmpty()) sb.append("   ").append(usage)
        return sb
    }

    private val unreadListener: () -> Unit = {
        if (!isDestroyed) { adapter.notifyDataSetChanged(); renderDock() }
    }

    // ================= док: 4 ячейки быстрого доступа =================

    private fun renderDock() {
        dockRow.removeAllViews()
        val keys = Prefs.dockKeys(this)
        for (i in 0 until 4) {
            val e = keys[i].takeIf { it.isNotEmpty() }?.let { k -> apps.firstOrNull { it.key == k } }
            val n = e?.let { Unread.counts[it.pkg] } ?: 0
            val cell = label(e?.let { if (n > 0) "${it.label} $n" else it.label } ?: "+", if (e == null) 20f else 14f, if (e == null) Ui.DIM else Color.WHITE, Ui.REGULAR).apply {
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(6), dp(12), dp(6), dp(12))
                if (e != null && blocks.containsKey(e.pkg)) alpha = 0.35f
                setOnClickListener { if (e != null) launch(e) else pickDockApp(i) }
                setOnLongClickListener { dockMenu(i, e); true }
            }
            dockRow.addView(cell, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    private fun dockMenu(slot: Int, e: AppEntry?) {
        if (e == null) { pickDockApp(slot); return }
        AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Ячейка ${slot + 1}: ${e.label}")
            .setItems(arrayOf("Заменить приложение…", "Очистить ячейку")) { _, w ->
                if (w == 0) pickDockApp(slot) else { Prefs.setDockKey(this, slot, ""); renderDock() }
            }
            .show()
    }

    /** Выбор приложения в ячейку: сверху частые, ниже все по алфавиту, с поиском. */
    private fun pickDockApp(slot: Int) {
        val all = apps.filter { !it.otherProfile }.distinctBy { it.key }
            .sortedWith(compareBy<AppEntry, String>(Collator.getInstance()) { it.label })
        val top = all.filter { (launchCounts[it.pkg] ?: 0) > 0 }.sortedByDescending { launchCounts[it.pkg] ?: 0 }.take(6)
        var shown: List<AppEntry> = top + all.filter { it !in top }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val input = EditText(this).apply {
            hint = "поиск приложения"; setHintTextColor(Ui.DIM); setTextColor(Color.WHITE); isSingleLine = true
        }
        val list = ListView(this).apply { divider = null }
        var dialog: AlertDialog? = null
        fun bind() {
            list.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.label })
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s.toString().trim().lowercase()
                shown = if (q.isEmpty()) top + all.filter { it !in top } else all.filter { it.label.lowercase().contains(q) }
                bind()
            }
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            Prefs.setDockKey(this, slot, shown[pos].key)
            renderDock()
            dialog?.dismiss()
        }
        bind()
        box.addView(input)
        box.addView(list, LinearLayout.LayoutParams(MATCH, (resources.displayMetrics.heightPixels * 0.5).toInt()))
        dialog = AlertDialog.Builder(this, Ui.DIALOG)
            .setTitle("Ячейка ${slot + 1}")
            .setView(box)
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Чипы «частых» приложений над поиском. */
    private fun renderFreq() {
        freqRow.removeAllViews()
        val hidden = Prefs.hidden(this)
        val top = apps.filter { !it.otherProfile && it.key !in hidden && (launchCounts[it.pkg] ?: 0) > 0 }
            .distinctBy { it.pkg }
            .sortedByDescending { launchCounts[it.pkg] ?: 0 }
            .take(3)
        for (e in top) {
            freqRow.addView(label(e.label, 14f, Color.WHITE, Ui.REGULAR).apply {
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = GradientDrawable().apply {
                    setColor(Ui.FIELD); cornerRadius = dp(18).toFloat()
                }
                setOnClickListener { launch(e) }
            }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
    }

    private fun updateSearchMode() {
        val searching = search.hasFocus() || search.text.isNotEmpty()
        freqRow.visibility = if (searching && freqRow.childCount > 0) View.VISIBLE else View.GONE
        dockRow.visibility = if (searching) View.GONE else View.VISIBLE
        val v = if (searching) View.GONE else View.VISIBLE
        if (headerContent.visibility != v) {
            headerContent.visibility = v
            listView.setSelection(0)
        }
    }

    // ================= обучение =================

    private fun startTour() {
        if (tourRunning) return
        tourRunning = true
        search.setText("")
        hideKeyboard()
        listView.setSelection(0)
        val firstApp = { listView.getChildAt(listView.headerViewsCount - listView.firstVisiblePosition) }
        val steps = listOf(
            Tour.Step({ null }, "Добро пожаловать в Minimal",
                "Лаунчер без иконок: только названия приложений и время, которое вы в них провели. Покажу, куда нажимать — это займёт минуту."),
            Tour.Step({ setupBox.takeIf { it.childCount > 0 } }, "Сначала — разрешения",
                "Жёлтые строки — то, что нужно разрешить. Нажмите каждую по очереди: лаунчер по умолчанию, статистика использования, календарь. Когда всё готово, строки исчезнут."),
            Tour.Step({ tClock }, "Часы",
                "Тап по часам открывает будильники."),
            Tour.Step({ tDate }, "Дата",
                "Тап по дате открывает календарь."),
            Tour.Step({ tGear }, "Настройки ⚙",
                "Настройки разложены по разделам: Главный экран, Приложения, Экран блокировки и AOD, Блокировка приложений, Батарея, Система. Под каждым — подсказка, что внутри."),
            Tour.Step({ mini.claudeBox.takeIf { it.isShown } }, "Лимиты Claude",
                "Сколько использовано за 5 часов и за неделю. Нажмите «войти →» и войдите по email. Долгое нажатие — обновить или выйти."),
            Tour.Step({ mini.lines.takeIf { it.isShown && it.childCount > 0 } }, "Мини-виджеты",
                "Ближайшее событие, погода, заряд и шаги, экранное время, музыка. Тап открывает нужное приложение. У музыки долгое нажатие — выбрать плеер. Убрать или переставить: ⚙ → Главный экран → «Мини-виджеты»."),
            Tour.Step({ tBlock }, "Блокировка приложений",
                "Выберите приложения и срок — до 18:00, на 2 часа и т.д. Снять блок раньше нельзя, уведомления от них тоже не придут."),
            Tour.Step({ tSort }, "Сортировка",
                "Переключает список: по времени использования за сегодня или по алфавиту."),
            Tour.Step({ firstApp() }, "Приложения",
                "Тап — открыть. Долгое нажатие — «В избранное *» (закрепить наверху), «В папку…», скрыть, удалить или открыть сведения о приложении. Папка раскрывается тапом, долгое нажатие на папку — переименовать, наполнить, удалить."),
            Tour.Step({ dockRow }, "Быстрый доступ",
                "4 ячейки в самом низу. Тап по «+» — выбрать приложение, тап по названию — открыть, долгое нажатие — заменить или очистить."),
            Tour.Step({ search }, "Поиск",
                "Начните печатать — останутся только подходящие приложения и строка «Искать в Google». «Перейти» на клавиатуре открывает первое найденное."),
            Tour.Step({ null }, "Экран блокировки и AOD",
                "Всё в ⚙ → «Экран блокировки и AOD»: календарь на экране блокировки (отпечаток работает) и свой AOD в том же стиле."),
        )
        Tour(this, steps) {
            tourRunning = false
            Prefs.setTourDone(this, true)
        }.start()
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }
}
