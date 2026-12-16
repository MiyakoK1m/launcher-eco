package kz.minimal.launcher

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import java.util.Calendar

data class AppEntry(
    val label: String,
    val pkg: String,
    val component: ComponentName,
    val user: UserHandle,
    val usageMs: Long,
    val otherProfile: Boolean,
) {
    val key: String get() = component.flattenToString() + "#" + user.hashCode()
}

object AppRepository {

    fun load(ctx: Context): List<AppEntry> {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val me = Process.myUserHandle()
        val usage = if (hasUsageAccess(ctx)) todayUsage(ctx) else emptyMap()
        val out = ArrayList<AppEntry>()
        for (user in la.profiles) {
            val own = user == me
            for (a in la.getActivityList(null, user)) {
                val pkg = a.componentName.packageName
                if (pkg == ctx.packageName) continue
                out += AppEntry(
                    label = a.label?.toString()?.trim().orEmpty().ifEmpty { pkg },
                    pkg = pkg,
                    component = a.componentName,
                    user = user,
                    usageMs = if (own) usage[pkg] ?: 0L else 0L,
                    otherProfile = !own,
                )
            }
        }
        return out
    }

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED ||
            (mode == AppOpsManager.MODE_DEFAULT &&
                ctx.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED)
    }

    /**
     * Время на экране с полуночи — по событиям «открыто/свернуто».
     * Так же считает «Цифровое благополучие», поэтому цифры близки.
     */
    fun todayUsage(ctx: Context): Map<String, Long> {
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return usageSince(ctx, start)
    }

    /** Сегодня + 6 предыдущих дней. */
    fun weekUsage(ctx: Context): Map<String, Long> {
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, -6)
        }.timeInMillis
        return usageSince(ctx, start)
    }

    /**
     * Сколько раз за последние [days] дней открывали каждое приложение
     * (переход из другого приложения в это — один запуск).
     */
    fun launchCounts(ctx: Context, days: Int = 7): Map<String, Int> {
        if (!hasUsageAccess(ctx)) return emptyMap()
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - days * 86_400_000L, now) ?: return emptyMap()
        val counts = HashMap<String, Int>()
        val e = UsageEvents.Event()
        var last = ""
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            val pkg = e.packageName
            if (pkg != last) {
                counts[pkg] = (counts[pkg] ?: 0) + 1
                last = pkg
            }
        }
        return counts
    }

    fun usageSince(ctx: Context, start: Long): Map<String, Long> {
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val result = HashMap<String, Long>()
        val open = HashMap<String, Long>()          // "pkg/class" -> время открытия
        val events = usm.queryEvents(start, now) ?: return result
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val key = e.packageName + "/" + (e.className ?: "")
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> open[key] = e.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val t = open.remove(key)
                    if (t != null && e.timeStamp > t) {
                        result[e.packageName] = (result[e.packageName] ?: 0L) + (e.timeStamp - t)
                    }
                }
            }
        }
        // Незакрытые сессии игнорируем: сейчас на экране лаунчер.
        return result
    }
}
