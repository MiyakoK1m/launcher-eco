package kz.minimal.launcher

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Обучение при первом запуске: экран затемняется, нужный элемент подсвечивается,
 * рядом — короткое пояснение. «Далее» / «Пропустить». Повтор: ⚙ → «Обучение».
 */
class Tour(private val act: Activity, steps: List<Step>, private val onDone: () -> Unit) {

    /** target = null — карточка по центру без подсветки. */
    class Step(val target: () -> View?, val title: String, val text: String)

    // Шаги, у которых элемент сейчас скрыт, пропускаем.
    private val steps = steps.filter { s ->
        val v = s.target()
        v == null || (v.isShown && v.width > 0)
    }
    private var index = 0
    private val root = act.findViewById<ViewGroup>(android.R.id.content)
    private val dim = Spotlight()
    private val overlay = FrameLayout(act).apply {
        isClickable = true            // касания не проходят под затемнение
        addView(dim, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    private val card = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(act.dp(20), act.dp(18), act.dp(20), act.dp(12))
        background = GradientDrawable().apply {
            setColor(0xFF1C1C1C.toInt()); cornerRadius = act.dp(20).toFloat()
            setStroke(act.dp(1), 0xFF333333.toInt())
        }
    }
    private val title = act.label("", 18f, Color.WHITE, Ui.MEDIUM)
    private val text = act.label("", 15f, 0xFFCFCFCF.toInt(), Ui.REGULAR).apply {
        setPadding(0, act.dp(8), 0, act.dp(12)); setLineSpacing(0f, 1.15f)
    }
    private val counter = act.label("", 12f, Ui.DIM, Ui.REGULAR)
    private val nextBtn = act.label("", 15f, Color.BLACK, Ui.MEDIUM).apply {
        setPadding(act.dp(18), act.dp(9), act.dp(18), act.dp(9))
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = act.dp(18).toFloat() }
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    init {
        card.addView(title)
        card.addView(text)
        val bottom = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottom.addView(counter, LinearLayout.LayoutParams(0, WRAP, 1f))
        bottom.addView(act.label("Пропустить", 14f, Ui.DIM, Ui.REGULAR).apply {
            setPadding(act.dp(12), act.dp(9), act.dp(16), act.dp(9))
            setOnClickListener { finish() }
        })
        bottom.addView(nextBtn)
        card.addView(bottom)
        nextBtn.setOnClickListener { index++; show() }
        overlay.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            leftMargin = act.dp(20); rightMargin = act.dp(20)
        })
    }

    fun start() {
        if (steps.isEmpty()) { onDone(); return }
        root.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay.post { show() }
    }

    private fun finish() {
        root.removeView(overlay)
        onDone()
    }

    private fun show() {
        if (index >= steps.size) { finish(); return }
        val s = steps[index]
        title.text = s.title
        text.text = s.text
        counter.text = "${index + 1} из ${steps.size}"
        nextBtn.text = if (index == steps.size - 1) "Готово" else "Далее"

        val v = s.target()
        val lp = card.layoutParams as FrameLayout.LayoutParams
        if (v == null || !v.isShown) {
            dim.hole = null
            lp.gravity = Gravity.CENTER_VERTICAL
            lp.topMargin = 0
        } else {
            val o = IntArray(2); overlay.getLocationInWindow(o)
            val t = IntArray(2); v.getLocationInWindow(t)
            val pad = act.dp(6).toFloat()
            val r = RectF(
                t[0] - o[0] - pad, t[1] - o[1] - pad,
                t[0] - o[0] + v.width + pad, t[1] - o[1] + v.height + pad
            )
            dim.hole = r
            // карточка — под подсветкой, а если места мало — над ней
            card.measure(
                View.MeasureSpec.makeMeasureSpec(overlay.width - act.dp(40), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val ch = card.measuredHeight
            val below = r.bottom + act.dp(14)
            lp.gravity = Gravity.TOP
            lp.topMargin = if (below + ch < overlay.height - act.dp(16)) below.toInt()
            else (r.top - act.dp(14) - ch).toInt().coerceAtLeast(act.dp(16))
        }
        card.layoutParams = lp
        dim.invalidate()
    }

    /** Затемнение с «окном» вокруг подсвеченного элемента. */
    private inner class Spotlight : View(act) {
        var hole: RectF? = null
        private val shade = Paint().apply { color = 0xD9000000.toInt() }
        private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = Ui.ACCENT; strokeWidth = act.dp(2).toFloat()
        }

        init { setLayerType(LAYER_TYPE_HARDWARE, null) }

        override fun onDraw(c: Canvas) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
            val h = hole ?: return
            val r = act.dp(14).toFloat()
            c.drawRoundRect(h, r, r, clear)
            c.drawRoundRect(h, r, r, ring)
        }
    }
}
