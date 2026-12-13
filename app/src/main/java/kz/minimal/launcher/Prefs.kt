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
    fun pendingWidget(c: Context) = p(c).getInt("pending_widget", -1)
    fun setPendingWidget(c: Context, id: Int) = p(c).edit().putInt("pending_widget", id).apply()

    // Экран блокировки
    fun lockEnabled(c: Context) = p(c).getBoolean("lock", true)
    fun setLockEnabled(c: Context, v: Boolean) = p(c).edit().putBoolean("lock", v).apply()
    fun lockDays(c: Context) = p(c).getInt("lock_days", 30)
    fun setLockDays(c: Context, v: Int) = p(c).edit().putInt("lock_days", v).apply()
}
