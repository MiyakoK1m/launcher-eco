package kz.minimal.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Блокировка приложений на время. Снять досрочно нельзя: в интерфейсе нет такой кнопки,
 * а срок считается по «времени с включения телефона», поэтому перевод часов вперёд не помогает.
 * После перезагрузки срок проверяется по обычным часам.
 */
data class Block(
    val pkg: String,
    val until: Long,            // обычное время окончания (для показа и после перезагрузки)
    val deadlineElapsed: Long,  // SystemClock.elapsedRealtime() окончания
    val boot: Int,              // номер загрузки телефона, когда ставили блок
)

object Blocker {

    /** Эти приложения нельзя заблокировать никогда (звонки, экстренная помощь). */
    fun neverBlock(c: Context): Set<String> {
        val dialer = try { c.getSystemService(TelecomManager::class.java)?.defaultDialerPackage } catch (_: Exception) { null }
        return setOfNotNull(
            c.packageName, dialer,
            "com.android.phone", "com.samsung.android.dialer", "com.google.android.dialer",
            "com.android.systemui", "com.android.emergency", "com.samsung.android.emergency",
        )
    }

    private fun bootCount(c: Context) =
        try { Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT) } catch (_: Exception) { -1 }

    fun remaining(c: Context, b: Block): Long =
        if (b.boot == bootCount(c) && b.boot != -1) b.deadlineElapsed - SystemClock.elapsedRealtime()
        else b.until - System.currentTimeMillis()

    /** Действующие блоки; истёкшие удаляются. */
    /** Блоки «на время», поставленные вручную. */
    private fun manual(c: Context): Map<String, Block> {
        val all = load(c)
        val live = all.filter { remaining(c, it) > 0 }
        if (live.size != all.size) save(c, live)
        return live.associateBy { it.pkg }
    }

    /** Все действующие блоки: ручные + по расписанию (берётся более поздний срок). */
    fun active(c: Context): Map<String, Block> {
        val map = manual(c).toMutableMap()
        val sched = Schedules.activeBlocks(c)
        if (sched.isEmpty()) return map
        val now = System.currentTimeMillis()
        val el = SystemClock.elapsedRealtime()
        val boot = bootCount(c)
        val never = neverBlock(c)
        for ((pkg, until) in sched) {
            if (pkg in never) continue
            val b = Block(pkg, until, el + (until - now), boot)
            val old = map[pkg]
            if (old == null || remaining(c, old) < until - now) map[pkg] = b
        }
        return map
    }

    fun anyActive(c: Context) = active(c).isNotEmpty()

    fun blockOf(c: Context, pkg: String): Block? = active(c)[pkg]

    /** Добавить/продлить. Сократить уже идущий блок нельзя — берётся более длинный срок. */
    fun add(c: Context, pkgs: Collection<String>, durationMs: Long) {
        val now = System.currentTimeMillis()
        val el = SystemClock.elapsedRealtime()
        val boot = bootCount(c)
        val never = neverBlock(c)
        val map = manual(c).toMutableMap()
        for (p in pkgs) {
            if (p in never) continue
            val nb = Block(p, now + durationMs, el + durationMs, boot)
            val old = map[p]
            if (old == null || remaining(c, old) < durationMs) map[p] = nb
        }
        save(c, map.values.toList())
    }

    private fun load(c: Context): List<Block> = try {
        val arr = JSONArray(Prefs.blocksJson(c))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Block(o.getString("p"), o.getLong("u"), o.getLong("e"), o.getInt("b"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun save(c: Context, list: List<Block>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("p", it.pkg).put("u", it.until).put("e", it.deadlineElapsed).put("b", it.boot)) }
        Prefs.setBlocksJson(c, arr.toString())
    }
}
