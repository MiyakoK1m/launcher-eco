package kz.minimal.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Фоновая служба лаунчера:
 *  1) при выключении экрана заранее открывает экран блокировки с календарём;
 *  2) пока действует блокировка приложений — следит, что открыто, и закрывает
 *     заблокированное приложение экраном «Заблокировано».
 */
class LockService : Service() {

    companion object {
        private const val CHANNEL = "lock"
        private const val NOTIF_ID = 1
        private const val POLL_MS = 500L

        fun needed(c: Context) = Prefs.lockEnabled(c) || Prefs.aodEnabled(c) || Blocker.anyActive(c) || Schedules.anyEnabled(c)

        fun sync(c: Context) {
            val i = Intent(c, LockService::class.java)
            if (needed(c)) {
                try { c.startForegroundService(i) } catch (_: Exception) {}
            } else {
                c.stopService(i)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var lastQuery = 0L
    private var foreground = ""
    private var lastBlockShown = 0L
    private var polling = false
    private var pollCount = 0
    private var pollMsBuffer = 0L

    private fun flushPoll() {
        if (pollMsBuffer > 0) Energy.add(this, Energy.POLL_MS, pollMsBuffer)
        pollMsBuffer = 0L
    }

    private val poll = object : Runnable {
        override fun run() {
            val active = Blocker.anyActive(this@LockService)
            if (!active && Schedules.anyEnabled(this@LockService)) {
                // есть расписания, но сейчас ничего не действует — проверяем редко
                Missed.flushIfDone(this@LockService)
                updateNotification()
                main.postDelayed(this, 30_000)
                return
            }
            if (!active) {
                Missed.flushIfDone(this@LockService)
                polling = false
                updateNotification()
                if (!needed(this@LockService)) stopSelf()
                return
            }
            try { checkForeground() } catch (_: Exception) {}
            pollCount++
            if (pollCount % 20 == 0) Missed.flushIfDone(this@LockService)   // примерно раз в 10 с
            pollMsBuffer += POLL_MS
            if (pollMsBuffer >= 60_000L) flushPoll()          // пишем статистику раз в минуту, не каждые 0,5 с
            main.postDelayed(this, POLL_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Energy.sleepStart(context)
                    stopPolling()
                    StepTracker.sample(context)
                    val wasAod = AodActivity.visible
                    showLockScreen(context)
                    if (wasAod) {
                        // кнопкой питания выключили наш AOD — не включаем его снова до пробуждения
                        Prefs.setAodSuppressed(context, true)
                    } else {
                        main.postDelayed({ showAod(context) }, 400)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (System.currentTimeMillis() - lastAodLaunch > 3000) Prefs.setAodSuppressed(context, false)
                    startPolling()
                }
                Intent.ACTION_USER_PRESENT -> {
                    Energy.sleepEnd(context)
                    Prefs.setAodSuppressed(context, false)
                    startPolling()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Работа лаунчера", NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!needed(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (getSystemService(PowerManager::class.java).isInteractive) startPolling()
        return START_STICKY
    }

    override fun onDestroy() {
        stopPolling()
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- экран блокировки ----------------

    private fun showLockScreen(c: Context) {
        if (!Prefs.lockEnabled(c)) return
        if (!Settings.canDrawOverlays(c)) return    // без этого Android не даст открыть экран из фона
        val am = getSystemService(AudioManager::class.java)
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
        try {
            startActivity(
                Intent(c, LockScreenActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            )
        } catch (_: Exception) {
        }
    }

    // ---------------- свой AOD ----------------

    private var lastAodLaunch = 0L

    private fun showAod(c: Context) {
        fun skip(why: String) = Prefs.setAodLast(c, "${now()} не запущен: $why")
        if (!Prefs.aodEnabled(c)) return
        if (Prefs.aodSuppressed(c)) return skip("экран выключен кнопкой или по таймеру — до пробуждения")
        if (!Settings.canDrawOverlays(c)) return skip("нет разрешения «Поверх других приложений»")
        if (getSystemService(PowerManager::class.java).isInteractive) return skip("экран уже включён")
        val am = getSystemService(AudioManager::class.java)
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return skip("идёт звонок")
        lastAodLaunch = System.currentTimeMillis()
        Energy.add(c, Energy.AOD_LAUNCH)
        // Будим экран заранее: на Android 14+ одного флага активности бывает недостаточно.
        try {
            @Suppress("DEPRECATION")
            getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "minimal:aod"
            ).acquire(3000)
        } catch (_: Exception) {
        }
        try {
            startActivity(
                Intent(c, AodActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            )
            Prefs.setAodLast(c, "${now()} запущен")
        } catch (e: Exception) {
            skip("ошибка запуска: ${e.javaClass.simpleName}")
        }
    }

    private fun now() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())

    // ---------------- блокировка приложений ----------------

    private fun startPolling() {
        updateNotification()
        if (polling || (!Blocker.anyActive(this) && !Schedules.anyEnabled(this))) return
        polling = true
        lastQuery = System.currentTimeMillis() - 60_000
        main.post(poll)
    }

    private fun stopPolling() {
        flushPoll()
        polling = false
        main.removeCallbacks(poll)
    }

    private fun checkForeground() {
        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(lastQuery, now)
        lastQuery = now
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) foreground = e.packageName
        }
        if (foreground.isEmpty() || foreground == packageName) return
        val b = Blocker.blockOf(this, foreground) ?: return
        if (now - lastBlockShown < 1500) return
        lastBlockShown = now
        try {
            startActivity(
                Intent(this, BlockedActivity::class.java)
                    .putExtra(BlockedActivity.EXTRA_PKG, b.pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (_: Exception) {
        }
    }

    // ---------------- уведомление ----------------

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val blocks = Blocker.active(this).values
        val text = if (blocks.isNotEmpty()) {
            val maxLeft = blocks.maxOf { Blocker.remaining(this, it) }
            val until = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + maxLeft))
            "Заблокировано приложений: ${blocks.size}, до $until"
        } else "Календарь на экране блокировки"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Minimal")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
    }
}
