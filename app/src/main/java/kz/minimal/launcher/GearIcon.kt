package kz.minimal.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Тонкая шестерёнка — кнопка меню настроек. Рисуется в пределах внутренних отступов. */
class GearIcon(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM }
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    override fun onDraw(c: Canvas) {
        val w = (width - paddingLeft - paddingRight).toFloat()
        val h = (height - paddingTop - paddingBottom).toFloat()
        val size = minOf(w, h)
        val cx = paddingLeft + w / 2
        val cy = paddingTop + h / 2
        val rOuter = size * 0.5f
        val rBody = size * 0.36f
        val toothW = size * 0.2f
        // 8 зубцов
        for (i in 0 until 8) {
            c.save()
            c.rotate(i * 45f, cx, cy)
            c.drawRoundRect(cx - toothW / 2, cy - rOuter, cx + toothW / 2, cy - rBody + 1f,
                toothW * 0.25f, toothW * 0.25f, paint)
            c.restore()
        }
        c.drawCircle(cx, cy, rBody, paint)
        c.drawCircle(cx, cy, size * 0.15f, hole)
    }
}
