package kz.minimal.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import android.provider.Settings

/**
 * Следит за выключением экрана и заранее открывает LockScreenActivity,
 * чтобы при включении экрана сразу был виден календарь.
 */
class LockService : Service() {

    companion object {
        private const val CHANNEL = "lock"
        private const val NOTIF_ID = 1

        fun sync(c: Context) {
            val i = Intent(c, LockService::class.java)
            if (Prefs.lockEnabled(c)) {
                try { c.startForegroundService(i) } catch (_: Exception) {}
            } else {
                c.stopService(i)
            }
        }
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            StepTracker.sample(context)                     // снимок шагов для мини-виджета
            if (!Prefs.lockEnabled(context)) return
            if (!Settings.canDrawOverlays(context)) return    // без этого Android не даст открыть экран из фона
            val am = getSystemService(AudioManager::class.java)
            if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) return
            try {
                startActivity(
                    Intent(context, LockScreenActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Экран блокировки", NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Календарь на экране блокировки")
            .setContentText("Работает. Уведомление можно скрыть в настройках канала.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!Prefs.lockEnabled(this)) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOff) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
