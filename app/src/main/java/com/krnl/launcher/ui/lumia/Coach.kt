package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class CoachStep(
    val title: String,
    val body: String,
    val page: Int = 0,
    val okLabel: String = "ok",
    val skipLabel: String? = null,
    val target: (() -> RectF?)? = null,
    val onOk: (() -> Unit)? = null
)

class CoachView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val steps: List<CoachStep>,
    private val onPage: (Int) -> Boolean,
    private val onFinish: () -> Unit
) : FrameLayout(context) {

    private var index = 0
    private var hole: RectF? = null
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(205, 0, 0, 0) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val counter = TextView(context)
    private val title = TextView(context)
    private val body = TextView(context)
    private val skip = TextView(context)
    private val ok = TextView(context)
    private val measureRunnable = Runnable { measureTarget() }

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
        val pad = fonts.dpi(20f)
        card.setPadding(pad, pad, pad, fonts.dpi(12f))
        counter.apply {
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        title.apply {
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            includeFontPadding = false
            setPadding(0, fonts.dpi(6f), 0, fonts.dpi(8f))
        }
        body.apply {
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setLineSpacing(0f, 1.1f)
        }
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, fonts.dpi(14f), 0, 0)
        }
        skip.apply {
            text = "skip"
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(fonts.dpi(12f), fonts.dpi(10f), fonts.dpi(16f), fonts.dpi(10f))
            isClickable = true
            setOnClickListener { if (card.visibility == View.VISIBLE) finish() }
        }
        ok.apply {
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.WHITE)
            setPadding(fonts.dpi(22f), fonts.dpi(10f), fonts.dpi(22f), fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener { if (card.visibility == View.VISIBLE && card.alpha > 0.5f) next() }
        }
        buttons.addView(skip)
        buttons.addView(ok)
        card.addView(counter)
        card.addView(title)
        card.addView(body)
        card.addView(buttons, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        applyTheme()
        show(0)
    }

    fun setInsets(top: Int, bottom: Int) {
        topInsetPx = top
        bottomInsetPx = bottom
        placeCard()
    }

    fun setTheme(next: Metro) {
        if (next == metro) return
        metro = next
        applyTheme()
        invalidate()
    }

    fun back() {
        if (index > 0) show(index - 1) else finish()
    }

    private fun applyTheme() {
        card.background = GradientDrawable().apply {
            setColor(metro.bg)
            setStroke(fonts.dpi(2f), metro.accent)
        }
        counter.setTextColor(metro.accent)
        title.setTextColor(metro.fg)
        body.setTextColor(metro.fg)
        skip.setTextColor(metro.subtle)
        ok.setBackgroundColor(metro.accent)
        ring.color = metro.accent
        ring.strokeWidth = fonts.dp(3f)
    }

    private fun show(i: Int) {
        index = i
        val step = steps[i]
        counter.text = "${i + 1} OF ${steps.size}"
        title.text = step.title
        body.text = step.body
        ok.text = step.okLabel
        val last = i == steps.size - 1
        skip.text = step.skipLabel ?: "skip"
        skip.visibility = if (last && step.skipLabel == null) View.GONE else View.VISIBLE
        hole = null
        removeCallbacks(measureRunnable)
        val moved = onPage(step.page)
        if (step.target != null) {
            card.animate().cancel()
            card.alpha = 0f
            card.visibility = View.INVISIBLE
            invalidate()
            postDelayed(measureRunnable, if (moved) 420L else 60L)
        } else {
            placeCard()
            reveal()
            invalidate()
        }
    }

    private fun reveal() {
        card.visibility = View.VISIBLE
        card.animate().cancel()
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(160L).start()
    }

    private fun measureTarget() {
        val r = steps[index].target?.invoke()
        if (r == null) {
            placeCard()
            reveal()
            invalidate()
            return
        }
        val pad = fonts.dp(8f)
        val here = IntArray(2)
        getLocationInWindow(here)
        r.offset(-here[0].toFloat(), -here[1].toFloat())
        r.inset(-pad, -pad)
        hole = r
        placeCard()
        reveal()
        invalidate()
    }

    private fun placeCard() {
        val lp = card.layoutParams as? LayoutParams ?: return
        val h = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val r = hole
        val gap = fonts.dpi(18f)
        val side = fonts.dpi(16f)
        lp.leftMargin = side
        lp.rightMargin = side
        if (r != null && r.centerY() > h / 2f) {
            lp.gravity = Gravity.BOTTOM
            lp.topMargin = topInsetPx + gap
            lp.bottomMargin = maxOf((h - r.top).toInt() + gap, bottomInsetPx + gap)
        } else if (r != null) {
            lp.gravity = Gravity.TOP
            lp.bottomMargin = bottomInsetPx + gap
            lp.topMargin = maxOf(r.bottom.toInt() + gap, topInsetPx + gap)
        } else {
            lp.gravity = Gravity.CENTER_VERTICAL
            lp.topMargin = topInsetPx + gap
            lp.bottomMargin = bottomInsetPx + gap
        }
        card.layoutParams = lp
    }

    private fun next() {
        val step = steps[index]
        if (index >= steps.size - 1) {
            finish()
            step.onOk?.invoke()
        } else {
            step.onOk?.invoke()
            show(index + 1)
        }
    }

    private fun finish() {
        removeCallbacks(measureRunnable)
        onFinish()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (steps[index].target != null) {
            removeCallbacks(measureRunnable)
            post(measureRunnable)
        } else {
            placeCard()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = hole
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        if (r != null) {
            val rad = fonts.dp(10f)
            path.addRoundRect(r, rad, rad, Path.Direction.CW)
        }
        canvas.drawPath(path, scrim)
        if (r != null) {
            val rad = fonts.dp(10f)
            canvas.drawRoundRect(r, rad, rad, ring)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = true

    override fun onDetachedFromWindow() {
        removeCallbacks(measureRunnable)
        super.onDetachedFromWindow()
    }
}
