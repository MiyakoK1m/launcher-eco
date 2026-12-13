package kz.minimal.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

object Ui {
    val DIM = 0xFF8C8C8C.toInt()
    val FAINT = 0xFF2E2E2E.toInt()
    val FIELD = 0xFF151515.toInt()
    val ACCENT = 0xFFFFC56B.toInt()
    val DIALOG = android.R.style.Theme_DeviceDefault_Dialog_Alert
    val THIN: Typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    val LIGHT: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

fun Context.label(
    text: CharSequence,
    sizeSp: Float,
    color: Int = Color.WHITE,
    face: Typeface = Ui.LIGHT
): TextView = TextView(this).apply {
    this.text = text
    textSize = sizeSp
    setTextColor(color)
    typeface = face
}

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun Context.safeStart(i: Intent) {
    try {
        if (this !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    } catch (e: Exception) {
        toast("Не удалось открыть")
    }
}

/** 0–59 сек → пусто, 12 м, 1 ч 05 м, 2 ч */
fun formatUsage(ms: Long): String {
    val totalMin = ms / 60_000
    if (totalMin < 1) return ""
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h == 0L -> "$m м"
        m == 0L -> "$h ч"
        else -> "$h ч ${m.toString().padStart(2, '0')} м"
    }
}

fun String.cap(): String = replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

fun oval(fill: Int?, stroke: Int?, strokePx: Int): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    if (fill != null) setColor(fill)
    if (stroke != null) setStroke(strokePx, stroke)
}
