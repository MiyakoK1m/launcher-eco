package kz.minimal.launcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновление «поверх»: берёт последний релиз из GitHub, скачивает APK
 * и ставит его через системный установщик. Данные и настройки сохраняются.
 * Работает, потому что все релизы подписаны одним и тем же ключом.
 */
object Updater {
    const val REPO = "MiyakoK1m/launcher-eco"
    private const val CHECK_EVERY_MS = 6 * 60 * 60_000L

    data class Info(val version: Long, val url: String, val notes: String)

    fun currentVersion(c: Context): Long =
        c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode

    fun isCheckDue(c: Context) = System.currentTimeMillis() - Prefs.updateChecked(c) > CHECK_EVERY_MS

    /** Фоновый поток. null — обновлений нет или GitHub недоступен. */
    fun check(c: Context): Info? {
        Energy.add(c, Energy.NET_UPDATE)
        val (code, body) = Http.get(
            "https://api.github.com/repos/$REPO/releases/latest",
            mapOf("Accept" to "application/vnd.github+json", "User-Agent" to "MinimalLauncher")
        )
        if (code != 200) return null
        Prefs.setUpdateChecked(c, System.currentTimeMillis())
        val js = JSONObject(body)
        val v = js.optString("tag_name").removePrefix("v").toLongOrNull() ?: return null
        val assets = js.optJSONArray("assets") ?: return null
        var url: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break }
        }
        if (url.isNullOrEmpty() || v <= currentVersion(c)) return null
        return Info(v, url, js.optString("body"))
    }

    /** Фоновый поток: скачать и передать системе на установку. */
    fun downloadAndInstall(c: Context, info: Info) {
        val file = File(c.cacheDir, "update.apk")
        val conn = URL(info.url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "MinimalLauncher")
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.use { inp -> file.outputStream().use { inp.copyTo(it) } }
        } finally {
            conn.disconnect()
        }

        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            // После первого обновления из лаунчера следующие могут ставиться без лишних вопросов.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val pi = PendingIntent.getBroadcast(
                c, id, Intent(c, InstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            s.commit(pi.intentSender)
        }
    }
}

/** Получает ответ системного установщика. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(confirm) } catch (_: Exception) {}
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                Toast.makeText(context, "Обновление не установлено. $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
