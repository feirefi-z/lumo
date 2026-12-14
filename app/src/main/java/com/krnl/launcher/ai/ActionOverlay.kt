package com.krnl.launcher.ai

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import com.krnl.launcher.ui.lumia.MetroFonts

class ActionOverlay(private val context: Context, private val fonts: MetroFonts) {

    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    private var glow: GlowView? = null
    private var pill: TextView? = null
    private var accent = 0xFF1BA1E2.toInt()
    private val hideLater = Runnable { hide() }
    private var who = ""
    private val thinking = Runnable { pill?.text = "$who  ·  thinking" }

    fun show(who: String, label: String, color: Int) {
        main.post {
            this.who = who
            accent = color
            ensure()
            glow?.setAccent(color)
            glow?.animate()?.cancel()
            glow?.animate()?.alpha(1f)?.setDuration(220L)?.start()
            pill?.let {
                it.text = "$who  ·  $label"
                (it.background as? PillBg)?.accent = color
                it.animate().cancel()
                it.animate().alpha(1f).translationY(0f).setDuration(200L).start()
            }
            main.removeCallbacks(hideLater)
            main.postDelayed(hideLater, IDLE_MS)
            main.removeCallbacks(thinking)
            main.postDelayed(thinking, THINK_MS)
        }
    }

    fun flashPill(who: String, label: String, color: Int, holdMs: Long = 1600L) {
        main.post {
            this.who = who
            accent = color
            ensure()
            glow?.animate()?.cancel()
            glow?.alpha = 0f
            pill?.let {
                it.text = "$who  ·  $label"
                (it.background as? PillBg)?.accent = color
                it.animate().cancel()
                it.animate().alpha(1f).translationY(0f).setDuration(180L).start()
            }
            main.removeCallbacks(thinking)
            main.removeCallbacks(hideLater)
            main.postDelayed(hideLater, holdMs)
        }
    }

    fun ripple(x: Float, y: Float) {
        main.post {
            ensure()
            glow?.ripple(x, y)
            main.removeCallbacks(hideLater)
            main.postDelayed(hideLater, IDLE_MS)
        }
    }

    fun hide(immediate: Boolean = false) {
        main.post {
            main.removeCallbacks(hideLater)
            main.removeCallbacks(thinking)
            val r = root ?: return@post
            if (immediate) {
                glow?.animate()?.cancel()
                pill?.animate()?.cancel()
                runCatching { wm.removeView(r) }
                root = null
                glow = null
                pill = null
                return@post
            }
            glow?.animate()?.alpha(0f)?.setDuration(300L)?.start()
            pill?.animate()?.alpha(0f)?.translationY(fonts.dp(12f))?.setDuration(240L)?.withEndAction {
                if (root === r && pill?.alpha == 0f) {
                    runCatching { wm.removeView(r) }
                    root = null
                    glow = null
                    pill = null
                }
            }?.start()
        }
    }

    private fun ensure() {
        if (root != null) return
        val frame = FrameLayout(context)
        val g = GlowView(context, fonts).apply { alpha = 0f }
        frame.addView(g, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val p = TextView(context).apply {
            typeface = fonts.semibold
            textSize = 13f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(fonts.dpi(14f), fonts.dpi(7f), fonts.dpi(14f), fonts.dpi(8f))
            background = PillBg(fonts.dp(3f), accent)
            alpha = 0f
            translationY = fonts.dp(12f)
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.86f).toInt()
        }
        frame.addView(p, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = fonts.dpi(10f)
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (runCatching { wm.addView(frame, lp) }.isSuccess) {
            root = frame
            glow = g
            pill = p
        }
    }

    private class PillBg(private val dot: Float, var accent: Int) : android.graphics.drawable.Drawable() {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6141414.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val r = RectF()
        override fun draw(canvas: Canvas) {
            r.set(bounds)
            val rad = r.height() / 2f
            canvas.drawRoundRect(r, rad, rad, bg)
            edge.color = accent
            edge.strokeWidth = dot * 0.7f
            r.inset(dot * 0.35f, dot * 0.35f)
            canvas.drawRoundRect(r, rad, rad, edge)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class GlowView(context: Context, private val fonts: MetroFonts) : View(context) {
        private class Ripple(val x: Float, val y: Float, val startMs: Long)

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()
        private var accent = 0xFF1BA1E2.toInt()
        private val ripples = ArrayList<Ripple>()
        private var pulse = 0f
        private val pulser = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
        }

        fun setAccent(c: Int) {
            accent = c
            invalidate()
        }

        fun ripple(x: Float, y: Float) {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            ripples.add(Ripple(x - loc[0], y - loc[1], SystemClock.uptimeMillis()))
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            pulser.start()
        }

        override fun onDetachedFromWindow() {
            pulser.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val corner = fonts.dp(30f)
            val base = fonts.dp(3f)
            for (i in 0 until 4) {
                val sw = base * (1f + i * 1.6f)
                stroke.strokeWidth = sw
                stroke.color = withAlpha(accent, ((0.9f - i * 0.22f) * (0.65f + 0.35f * pulse) * 255f).toInt())
                rect.set(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f)
                canvas.drawRoundRect(rect, corner, corner, stroke)
            }
            val now = SystemClock.uptimeMillis()
            val it = ripples.iterator()
            while (it.hasNext()) {
                val r = it.next()
                val t = (now - r.startMs) / RIPPLE_MS
                if (t >= 1f) {
                    it.remove()
                    continue
                }
                val rad = fonts.dp(14f) + fonts.dp(34f) * t
                fill.color = withAlpha(accent, ((1f - t) * 150f).toInt())
                canvas.drawCircle(r.x, r.y, rad, fill)
                ring.strokeWidth = fonts.dp(2.5f)
                ring.color = withAlpha(Color.WHITE, ((1f - t) * 230f).toInt())
                canvas.drawCircle(r.x, r.y, rad, ring)
                fill.color = withAlpha(Color.WHITE, ((1f - t) * 255f).toInt())
                canvas.drawCircle(r.x, r.y, fonts.dp(6f), fill)
            }
        }

        private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

        companion object {
            const val RIPPLE_MS = 650f
        }
    }

    companion object {
        const val IDLE_MS = 180_000L
        const val THINK_MS = 2_500L
    }
}
