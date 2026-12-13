package kz.minimal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** После перезагрузки или обновления приложения снова запускает службу экрана блокировки. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        LockService.sync(context)
    }
}
