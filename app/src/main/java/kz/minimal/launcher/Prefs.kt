package kz.minimal.launcher

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private fun p(c: Context): SharedPreferences =
        c.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    // Сортировка списка: true — по времени использования, false — по алфавиту
    fun sortByUsage(c: Context) = p(c).getBoolean("sort_usage", true)
    fun setSortByUsage(c: Context, v: Boolean) = p(c).edit().putBoolean("sort_usage", v).apply()

    // Скрытые приложения
    fun hidden(c: Context): Set<String> = p(c).getStringSet("hidden", emptySet())?.toSet() ?: emptySet()
    fun setHidden(c: Context, s: Set<String>) = p(c).edit().putStringSet("hidden", s).apply()

    // Виджеты (порядок сверху вниз) и их высота в dp
    fun widgetIds(c: Context): List<Int> =
        (p(c).getString("widgets", "") ?: "").split(",").mapNotNull { it.toIntOrNull() }
    fun setWidgetIds(c: Context, ids: List<Int>) =
        p(c).edit().putString("widgets", ids.joinToString(",")).apply()
    fun widgetHeight(c: Context, id: Int) = p(c).getInt("wh_$id", -1)
    fun setWidgetHeight(c: Context, id: Int, dp: Int) = p(c).edit().putInt("wh_$id", dp).apply()
    fun widgetSpan(c: Context, id: Int) = p(c).getInt("ws_$id", -1)
    fun setWidgetSpan(c: Context, id: Int, span: Int) = p(c).edit().putInt("ws_$id", span).apply()
    fun pendingWidget(c: Context) = p(c).getInt("pending_widget", -1)
    fun setPendingWidget(c: Context, id: Int) = p(c).edit().putInt("pending_widget", id).apply()

    // Экран блокировки
    // Экран с календарём ПОВЕРХ системного (отпечаток в нём не работает) — по умолчанию выключен.
    // Рекомендуемый вариант — живые обои CalendarWallpaper.
    fun lockEnabled(c: Context) = p(c).getBoolean("lock_overlay", false)
    fun setLockEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("lock_overlay", v).apply()
    fun lockDays(c: Context) = p(c).getInt("lock_days", 30)
    fun setLockDays(c: Context, v: Int) = p(c).edit().putInt("lock_days", v).apply()

    // Мини-виджеты: порядок и какие включены (Claude всегда первый — он рядом с часами)
    fun miniOrder(c: Context): List<MiniType> {
        val saved = (p(c).getString("mini_order", "") ?: "").split(",")
            .mapNotNull { n -> MiniType.values().firstOrNull { it.name == n } }
        val fixed = listOf(MiniType.CLAUDE, MiniType.STATUS)
        val all = (saved + MiniType.values()).distinct().filter { it !in fixed }
        return fixed + all
    }
    fun setMiniOrder(c: Context, l: List<MiniType>) =
        p(c).edit().putString("mini_order", l.joinToString(",") { it.name }).apply()
    fun miniEnabled(c: Context): Set<MiniType> {
        val s = p(c).getStringSet("mini_on", null) ?: return MiniType.values().toSet() - MiniType.STATUS
        val on = MiniType.values().filter { it.name in s }.toMutableSet()
        if ("_status_v2" !in s) on -= MiniType.STATUS        // строка статуса теперь выключена по умолчанию
        if ("_music_v1" !in s) on += MiniType.MUSIC          // новый мини-виджет включён сразу
        if ("_fx_v1" !in s) on += MiniType.FX
        return on
    }
    fun setMiniEnabled(c: Context, s: Set<MiniType>) =
        p(c).edit().putStringSet("mini_on", s.map { it.name }.toSet() + "_status_v2" + "_music_v1" + "_fx_v1").apply()

    // Кэш погоды
    fun weatherText(c: Context) = p(c).getString("w_text", "") ?: ""
    fun weatherAt(c: Context) = p(c).getLong("w_at", 0L)
    fun setWeather(c: Context, text: String, at: Long) =
        p(c).edit().putString("w_text", text).putLong("w_at", at).apply()

    // Claude
    fun claudeOrg(c: Context) = p(c).getString("cl_org", "") ?: ""
    fun setClaudeOrg(c: Context, v: String) = p(c).edit().putString("cl_org", v).apply()
    fun claudeCache(c: Context) = p(c).getString("cl_cache", "") ?: ""
    fun setClaudeCache(c: Context, v: String) = p(c).edit().putString("cl_cache", v).apply()
    fun claudeStatus(c: Context) = p(c).getString("cl_status", "") ?: ""
    fun setClaudeStatus(c: Context, v: String) = p(c).edit().putString("cl_status", v).apply()

    // Обновления
    fun updateChecked(c: Context) = p(c).getLong("upd_checked", 0L)
    fun setUpdateChecked(c: Context, v: Long) = p(c).edit().putLong("upd_checked", v).apply()

    // Блокировки приложений
    fun blocksJson(c: Context) = p(c).getString("blocks", "[]") ?: "[]"
    fun setBlocksJson(c: Context, v: String) = p(c).edit().putString("blocks", v).commit()

    fun blockPeriodWeek(c: Context) = p(c).getBoolean("block_week", false)
    fun setBlockPeriodWeek(c: Context, v: Boolean) = p(c).edit().putBoolean("block_week", v).apply()

    // Системная строка сверху
    fun hideStatusBar(c: Context) = p(c).getBoolean("hide_status", true)
    fun setHideStatusBar(c: Context, v: Boolean) = p(c).edit().putBoolean("hide_status", v).apply()

    // Избранное (*): пункты меню (по порядку) и приложения
    fun favActions(c: Context): List<String> {
        val v = p(c).getString("fav_actions", null) ?: return listOf("menu", "block", "widgets")
        return v.split(",").filter { it.isNotEmpty() }
    }
    fun setFavActions(c: Context, l: List<String>) = p(c).edit().putString("fav_actions", l.joinToString(",")).apply()
    fun favApps(c: Context): Set<String> = p(c).getStringSet("fav_apps", emptySet())?.toSet() ?: emptySet()
    fun setFavApps(c: Context, s: Set<String>) = p(c).edit().putStringSet("fav_apps", s).apply()

    // Свой AOD
    fun aodEnabled(c: Context) = p(c).getBoolean("aod", false)
    fun setAodEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("aod", v).apply()
    fun aodMinutes(c: Context) = p(c).getInt("aod_min", 30)      // 0 — без ограничения
    fun setAodMinutes(c: Context, v: Int) = p(c).edit().putInt("aod_min", v).apply()
    fun aodSuppressed(c: Context) = p(c).getBoolean("aod_off", false)
    fun setAodSuppressed(c: Context, v: Boolean) = p(c).edit().putBoolean("aod_off", v).commit()

    // Пропущенные уведомления заблокированных приложений: {pkg: count}
    fun missedJson(c: Context) = p(c).getString("missed", "{}") ?: "{}"
    fun setMissedJson(c: Context, v: String) = p(c).edit().putString("missed", v).commit()

    fun aodBrightness(c: Context) = p(c).getInt("aod_bright", 0)   // 0 авто, 1 низкая, 2 средняя, 3 высокая
    fun setAodBrightness(c: Context, v: Int) = p(c).edit().putInt("aod_bright", v).apply()
    fun aodLast(c: Context) = p(c).getString("aod_last", "") ?: ""
    fun setAodLast(c: Context, v: String) = p(c).edit().putString("aod_last", v).apply()

    // Музыка: пакет плеера ("" — любой, что играет)
    fun musicPkg(c: Context) = p(c).getString("music_pkg", "") ?: ""
    fun setMusicPkg(c: Context, v: String) = p(c).edit().putString("music_pkg", v).apply()

    // Поиск в интернете из поля поиска: google / yandex / both
    fun searchEngine(c: Context) = p(c).getString("web_engine", "google") ?: "google"
    fun setSearchEngine(c: Context, v: String) = p(c).edit().putString("web_engine", v).apply()

    // Обучение при первом запуске
    fun tourDone(c: Context) = p(c).getBoolean("tour_done", false)
    fun setTourDone(c: Context, v: Boolean) = p(c).edit().putBoolean("tour_done", v).apply()

    // Папки: [{"name": "...", "apps": ["key", ...]}]
    fun foldersJson(c: Context) = p(c).getString("folders", "[]") ?: "[]"
    fun setFoldersJson(c: Context, v: String) = p(c).edit().putString("folders", v).apply()

    // Расписания блокировки
    fun schedulesJson(c: Context) = p(c).getString("schedules", "[]") ?: "[]"
    fun setSchedulesJson(c: Context, v: String) = p(c).edit().putString("schedules", v).commit()

    // Погода из приложения: пакет-источник ("" — Open-Meteo) и последний текст его уведомления
    fun weatherSource(c: Context) = p(c).getString("w_src", "") ?: ""
    fun setWeatherSource(c: Context, v: String) = p(c).edit().putString("w_src", v).apply()
    fun weatherAppText(c: Context) = p(c).getString("w_app_text", "") ?: ""
    fun weatherAppAt(c: Context) = p(c).getLong("w_app_at", 0L)
    fun setWeatherApp(c: Context, text: String, at: Long) =
        p(c).edit().putString("w_app_text", text).putLong("w_app_at", at).apply()

    // Энергоотчёт
    fun energyJson(c: Context) = p(c).getString("energy", "{}") ?: "{}"
    fun setEnergyJson(c: Context, v: String) = p(c).edit().putString("energy", v).apply()
    fun energySleepAt(c: Context) = p(c).getLong("en_sleep_at", 0L)
    fun energySleepPct(c: Context) = p(c).getInt("en_sleep_pct", 0)
    fun energySleepAod(c: Context) = p(c).getBoolean("en_sleep_aod", false)
    fun setEnergySleep(c: Context, at: Long, pct: Int, aod: Boolean) =
        p(c).edit().putLong("en_sleep_at", at).putInt("en_sleep_pct", pct).putBoolean("en_sleep_aod", aod).apply()

    // Обои экрана блокировки: с какой высоты (в % экрана) начинать
    fun wallpaperTop(c: Context) = p(c).getInt("wp_top", 38)
    fun setWallpaperTop(c: Context, v: Int) = p(c).edit().putInt("wp_top", v).apply()

    // Док: 4 ячейки быстрого доступа (ключи AppEntry.key, "" — пусто)
    fun dockKeys(c: Context): List<String> {
        val l = (p(c).getString("dock", "") ?: "").split("|")
        return List(4) { l.getOrNull(it) ?: "" }
    }
    fun setDockKey(c: Context, slot: Int, key: String) {
        val l = dockKeys(c).toMutableList(); l[slot] = key
        p(c).edit().putString("dock", l.joinToString("|")).apply()
    }

    // Курс валют
    fun fxSource(c: Context) = p(c).getString("fx_src", "nbk") ?: "nbk"
    fun setFxSource(c: Context, v: String) = p(c).edit().putString("fx_src", v).apply()
    fun fxBase(c: Context) = p(c).getString("fx_base", "KZT") ?: "KZT"
    fun setFxBase(c: Context, v: String) = p(c).edit().putString("fx_base", v).apply()
    fun fxList(c: Context): List<String> =
        (p(c).getString("fx_list", "USD,EUR,RUB") ?: "").split(",").filter { it.isNotEmpty() }
    fun setFxList(c: Context, l: List<String>) = p(c).edit().putString("fx_list", l.joinToString(",")).apply()
    fun fxCache(c: Context) = p(c).getString("fx_cache", "{}") ?: "{}"
    fun fxCacheSrc(c: Context) = p(c).getString("fx_cache_src", "") ?: ""
    fun fxCacheAt(c: Context) = p(c).getLong("fx_cache_at", 0L)
    fun fxCacheDay(c: Context) = p(c).getString("fx_cache_day", "") ?: ""
    fun setFxCache(c: Context, json: String, src: String, at: Long, day: String) = p(c).edit()
        .putString("fx_cache", json).putString("fx_cache_src", src).putLong("fx_cache_at", at)
        .putString("fx_cache_day", day).apply()
    fun fxPrev(c: Context) = p(c).getString("fx_prev", "{}") ?: "{}"
    fun setFxPrev(c: Context, v: String) = p(c).edit().putString("fx_prev", v).apply()

    // Шаги
    fun stepBase(c: Context) = p(c).getLong("st_base", 0L)
    fun stepBaseDay(c: Context) = p(c).getLong("st_base_day", 0L)
    fun stepLast(c: Context) = p(c).getLong("st_last", 0L)
    fun stepLastDay(c: Context) = p(c).getLong("st_last_day", 0L)
    fun setSteps(c: Context, base: Long, baseDay: Long, last: Long, lastDay: Long) =
        p(c).edit().putLong("st_base", base).putLong("st_base_day", baseDay)
            .putLong("st_last", last).putLong("st_last_day", lastDay).apply()
}
