package kz.minimal.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Collator

/** Маленькие значки плеера: назад, играть, пауза, вперёд. */
class MediaIcon(ctx: Context, var kind: Int) : View(ctx) {
    companion object { const val PREV = 0; const val PLAY = 1; const val PAUSE = 2; const val NEXT = 3 }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        val x0 = paddingLeft + (width - paddingLeft - paddingRight - s) / 2
        val y0 = paddingTop + (height - paddingTop - paddingBottom - s) / 2
        path.reset()
        when (kind) {
            PLAY -> {
                path.moveTo(x0 + s * 0.22f, y0 + s * 0.12f)
                path.lineTo(x0 + s * 0.88f, y0 + s * 0.5f)
                path.lineTo(x0 + s * 0.22f, y0 + s * 0.88f)
                path.close(); c.drawPath(path, p)
            }
            PAUSE -> {
                c.drawRoundRect(x0 + s * 0.2f, y0 + s * 0.12f, x0 + s * 0.42f, y0 + s * 0.88f, s * 0.05f, s * 0.05f, p)
                c.drawRoundRect(x0 + s * 0.58f, y0 + s * 0.12f, x0 + s * 0.8f, y0 + s * 0.88f, s * 0.05f, s * 0.05f, p)
            }
            PREV, NEXT -> {
                c.save()
                if (kind == PREV) c.scale(-1f, 1f, x0 + s / 2, y0 + s / 2)
                path.moveTo(x0 + s * 0.12f, y0 + s * 0.18f)
                path.lineTo(x0 + s * 0.7f, y0 + s * 0.5f)
                path.lineTo(x0 + s * 0.12f, y0 + s * 0.82f)
                path.close(); c.drawPath(path, p)
                c.drawRoundRect(x0 + s * 0.74f, y0 + s * 0.18f, x0 + s * 0.88f, y0 + s * 0.82f, s * 0.04f, s * 0.04f, p)
                c.restore()
            }
        }
    }
}

/**
 * Мини-виджет «музыка»: трек выбранного плеера и кнопки ⏮ ⏯ ⏭.
 * Тап по названию — открыть плеер, долгое нажатие — выбрать приложение.
 * Использует тот же «Доступ к уведомлениям», что и блокировка.
 */
class MusicPanel(private val act: Activity) {

    companion object {
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** Известные плееры — показываем в выборе, если установлены. */
        private val KNOWN = listOf(
            "com.spotify.music", "com.google.android.apps.youtube.music", "ru.yandex.music",
            "com.sec.android.app.music", "com.apple.android.music", "com.zvooq.openplay",
            "com.soundcloud.android", "deezer.android.app", "com.google.android.youtube",
            "com.vkontakte.android", "com.uma.musicvk", "com.maxmpz.audioplayer",
        )
    }

    private val main = Handler(Looper.getMainLooper())
    private val msm = act.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(act, NotifBlocker::class.java)
    private var controller: MediaController? = null
    private var listening = false

    private val title: TextView
    private val prev = MediaIcon(act, MediaIcon.PREV)
    private val play = MediaIcon(act, MediaIcon.PLAY)
    private val next = MediaIcon(act, MediaIcon.NEXT)

    val view = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, act.dp(1), 0, act.dp(1))
    }

    init {
        view.addView(act.label("музыка", 12f, Ui.DIM, Ui.REGULAR), LinearLayout.LayoutParams(act.dp(60), WRAP))
        title = act.label("", 15f, Color.WHITE, Ui.LIGHT).apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { openPlayer() }
            setOnLongClickListener { chooseApp(); true }
        }
        view.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        for ((icon, action) in listOf<Pair<MediaIcon, () -> Unit>>(
            prev to { controller?.transportControls?.skipToPrevious() },
            play to { togglePlay() },
            next to { controller?.transportControls?.skipToNext() },
        )) {
            icon.setPadding(act.dp(9), act.dp(9), act.dp(9), act.dp(9))
            icon.setOnClickListener { action() }
            view.addView(icon, LinearLayout.LayoutParams(act.dp(34), act.dp(34)))
        }
        view.setOnLongClickListener { chooseApp(); true }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = render()
        override fun onMetadataChanged(metadata: MediaMetadata?) = render()
        override fun onSessionDestroyed() { pick(null) }
    }

    fun start() {
        if (!listening && NotifBlocker.hasAccess(act)) {
            try {
                msm.addOnActiveSessionsChangedListener(sessionsListener, component, main)
                listening = true
            } catch (_: SecurityException) {
            }
        }
        pick(null)
    }

    fun stop() {
        if (listening) {
            try { msm.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
            listening = false
        }
        controller?.unregisterCallback(callback)
        controller = null
    }

    private fun sessions(): List<MediaController> = try {
        msm.getActiveSessions(component)
    } catch (_: Exception) { emptyList() }

    private fun isPlaying(c: MediaController?) = c?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun pick(list: List<MediaController>?) {
        val all = list ?: if (NotifBlocker.hasAccess(act)) sessions() else emptyList()
        val want = Prefs.musicPkg(act)
        val c = if (want.isEmpty()) all.firstOrNull { isPlaying(it) } ?: all.firstOrNull()
        else all.firstOrNull { it.packageName == want }
        if (c?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = c
            c?.registerCallback(callback, main)
        }
        render()
    }

    private fun appName(pkg: String): String = try {
        val pm = act.packageManager
        @Suppress("DEPRECATION")
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    private fun render() {
        if (!NotifBlocker.hasAccess(act)) {
            title.text = "нужен «Доступ к уведомлениям» →"
            title.setTextColor(Ui.ACCENT)
            title.setOnClickListener { NotifBlocker.openSettings(act) }
            listOf(prev, play, next).forEach { it.visibility = View.GONE }
            return
        }
        title.setTextColor(Color.WHITE)
        title.setOnClickListener { openPlayer() }
        val c = controller
        val want = Prefs.musicPkg(act)
        if (c == null) {
            title.text = if (want.isEmpty()) "ничего не играет · удерживайте, чтобы выбрать плеер"
            else "${appName(want)} · не играет"
            prev.visibility = View.GONE; next.visibility = View.GONE
            play.visibility = if (want.isEmpty()) View.GONE else View.VISIBLE
            play.kind = MediaIcon.PLAY; play.invalidate()
            return
        }
        val md = c.metadata
        val song = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty()
        title.text = when {
            song.isEmpty() -> appName(c.packageName)
            artist.isEmpty() -> song
            else -> "$song — $artist"
        }
        listOf(prev, play, next).forEach { it.visibility = View.VISIBLE }
        play.kind = if (isPlaying(c)) MediaIcon.PAUSE else MediaIcon.PLAY
        play.invalidate()
    }

    private fun togglePlay() {
        val c = controller
        if (c != null) {
            if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
            return
        }
        // Плеер выбран, но сейчас не активен — просим его начать играть, иначе открываем.
        val pkg = Prefs.musicPkg(act).ifEmpty { return }
        val t = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            act.sendBroadcast(
                Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
                    .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(t, t, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            )
        }
        main.postDelayed({ if (controller == null) openPlayer() }, 1500)
    }

    private fun openPlayer() {
        val c = controller
        try {
            if (c?.sessionActivity != null) { c.sessionActivity!!.send(); return }
        } catch (_: Exception) {
        }
        val pkg = c?.packageName ?: Prefs.musicPkg(act).ifEmpty { null }
        if (pkg == null) { chooseApp(); return }
        act.packageManager.getLaunchIntentForPackage(pkg)?.let { act.safeStart(it) }
    }

    fun chooseApp() {
        val pm = act.packageManager
        val pkgs = LinkedHashSet<String>()
        try {
            pm.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
                .forEach { pkgs += it.serviceInfo.packageName }
        } catch (_: Exception) {
        }
        sessions().forEach { pkgs += it.packageName }
        KNOWN.forEach { p -> if (pm.getLaunchIntentForPackage(p) != null) pkgs += p }
        pkgs.remove(act.packageName)
        val apps = pkgs.filter { pm.getLaunchIntentForPackage(it) != null }
            .map { it to appName(it) }
            .sortedWith(compareBy<Pair<String, String>, String>(Collator.getInstance()) { it.second })
        val items = listOf("" to "Любое, что играет сейчас") + apps
        val cur = Prefs.musicPkg(act)
        AlertDialog.Builder(act, Ui.DIALOG)
            .setTitle("Каким плеером управлять")
            .setSingleChoiceItems(items.map { it.second }.toTypedArray(), items.indexOfFirst { it.first == cur }.coerceAtLeast(0)) { d, i ->
                Prefs.setMusicPkg(act, items[i].first)
                d.dismiss()
                pick(null)
            }
            .show()
    }
}
