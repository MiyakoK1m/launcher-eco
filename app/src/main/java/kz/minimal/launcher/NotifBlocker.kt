package kz.minimal.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/**
 * Пока приложение заблокировано, его уведомления сразу убираются (без звука и значка).
 * Сколько уведомлений пропущено — считаем и после окончания блока показываем одну сводку.
 */
class NotifBlocker : NotificationListenerService() {

    companion object {
        @Volatile private var instance: NotifBlocker? = null

        fun hasAccess(c: Context): Boolean =
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
                ?.contains(c.packageName) == true

        fun openSettings(c: Context) {
            val detail = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(c, NotifBlocker::class.java).flattenToString()
                ) else null
            try {
                c.startActivity((detail ?: Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                c.safeStart(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        /** Убрать уже висящие уведомления только что заблокированных приложений. */
        fun sweepNow() {
            try { instance?.sweep() } catch (_: Exception) {}
        }
    }

    override fun onListenerConnected() {
        instance = this
        sweep()
        Unread.recompute(this)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        Unread.recompute(this)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        WeatherSource.onNotification(this, sbn)
        handle(sbn, count = true)
        Missed.flushIfDone(this)
        Unread.recompute(this)
    }

    private fun sweep() {
        activeNotifications?.forEach {
            WeatherSource.onNotification(this, it)
            handle(it, count = false)
        }
    }

    private fun handle(sbn: StatusBarNotification, count: Boolean) {
        if (sbn.packageName == packageName) return
        val block = Blocker.blockOf(this, sbn.packageName) ?: return
        if (sbn.isOngoing) {
            // музыка, навигация и т.п. — убрать нельзя, прячем до конца блока
            try { snoozeNotification(sbn.key, Blocker.remaining(this, block).coerceAtLeast(60_000)) } catch (_: Exception) {}
            return
        }
        try { cancelNotification(sbn.key) } catch (_: Exception) {}
        // групповые «сводки» не считаем, только сами сообщения
        if (count && sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            Missed.add(this, sbn.packageName)
        }
    }
}

/** Счётчик пропущенных уведомлений и сводка после окончания блока. */
/**
 * Непрочитанные по приложениям — по уведомлениям в шторке.
 * Складываем сообщения всех чатов приложения (MessagingStyle), иначе — число в уведомлении или 1.
 */
object Unread {
    @Volatile var counts: Map<String, Int> = emptyMap()
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun recompute(s: NotificationListenerService) {
        val items = try { s.activeNotifications } catch (_: Exception) { null } ?: return
        val normal = HashMap<String, Int>()
        val summary = HashMap<String, Int>()
        for (sbn in items) {
            if (sbn.isOngoing || sbn.packageName == s.packageName) continue
            val n = sbn.notification
            val msgs = n.extras?.getParcelableArray(Notification.EXTRA_MESSAGES)?.size ?: 0
            val c = maxOf(1, n.number, msgs)
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
                summary[sbn.packageName] = maxOf(summary[sbn.packageName] ?: 0, maxOf(1, n.number))
            } else {
                normal[sbn.packageName] = (normal[sbn.packageName] ?: 0) + c
            }
        }
        // у приложения только «сводка» — берём её число
        summary.forEach { (p, c) -> if (p !in normal) normal[p] = c }
        if (normal != counts) {
            counts = normal
            main.post { listeners.forEach { it() } }
        }
    }
}

object Missed {
    private const val CHANNEL = "missed"

    fun add(c: Context, pkg: String) {
        val js = load(c)
        js.put(pkg, js.optInt(pkg, 0) + 1)
        Prefs.setMissedJson(c, js.toString())
    }

    /** Если у приложений из счётчика блок закончился — показать сводку и очистить. */
    fun flushIfDone(c: Context) {
        val js = load(c)
        if (js.length() == 0) return
        val active = Blocker.active(c)
        val done = js.keys().asSequence().filter { it !in active }.toList()
        if (done.isEmpty()) return
        val pm = c.packageManager
        val parts = done.map { pkg ->
            val name = try {
                @Suppress("DEPRECATION")
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) { pkg }
            "$name ${js.optInt(pkg)}"
        }
        done.forEach { js.remove(it) }
        Prefs.setMissedJson(c, js.toString())

        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Сводка после блокировки", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Блокировка закончилась")
            .setContentText("Пропущено уведомлений: " + parts.joinToString(", "))
            .setStyle(Notification.BigTextStyle().bigText("Пропущено уведомлений:\n" + parts.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify(1001, n) } catch (_: Exception) {}
    }

    private fun load(c: Context) = try { JSONObject(Prefs.missedJson(c)) } catch (_: Exception) { JSONObject() }
}
