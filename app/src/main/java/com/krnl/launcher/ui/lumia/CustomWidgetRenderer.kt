package com.krnl.launcher.ui.lumia

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.LayerProps
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.SystemStats
import com.krnl.launcher.domain.WidgetEnv
import com.krnl.launcher.domain.WidgetScript
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object CustomWidgetRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val glyphPath = Path()

    @Volatile private var cachedBatteryPct = 100
    @Volatile private var cachedCharging = false
    @Volatile private var lastBatteryMs = 0L

    private fun readBattery(context: Context): Pair<Int, Boolean> {
        val now = SystemClock.uptimeMillis()
        if (now - lastBatteryMs < 15_000L && lastBatteryMs > 0L) return cachedBatteryPct to cachedCharging
        lastBatteryMs = now
        val intent = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        if (intent != null) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) cachedBatteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            cachedCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        }
        return cachedBatteryPct to cachedCharging
    }

    fun sizeName(size: TileSize): String = size.name.lowercase(Locale.ROOT)

    fun env(context: Context, metro: Metro, w: Float, h: Float, size: TileSize, nowMs: Long = System.currentTimeMillis()): WidgetEnv {
        SystemStats.init(context)
        val (bat, charging) = readBattery(context)
        return WidgetEnv(
            nowMs = nowMs,
            battery = bat,
            charging = charging,
            size = sizeName(size),
            aspect = if (h > 0f) w / h else 1f,
            accent = WidgetScript.hex(metro.accent)
        )
    }

    fun resolveColor(raw: String, metro: Metro, fallback: Int = Color.TRANSPARENT): Int {
        val s = raw.trim()
        if (s.isEmpty()) return fallback
        return when (s.lowercase(Locale.ROOT)) {
            "accent" -> metro.accent
            "bg" -> metro.bg
            "surface", "chrome" -> metro.chrome
            "fg" -> metro.fg
            "subtle" -> metro.subtle
            else -> WidgetScript.parseColor(s) ?: fallback
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        if (alpha >= 0.999f) return color
        val a = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    fun draw(
        context: Context,
        canvas: Canvas,
        spec: CustomWidgetSpec,
        w: Float,
        h: Float,
        metro: Metro,
        fonts: MetroFonts,
        wallNowMs: Long = System.currentTimeMillis(),
        size: TileSize = spec.size
    ) {
        if (w <= 0f || h <= 0f) return
        val save = canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        val env = env(context, metro, w, h, size, wallNowMs)
        val ctx = WidgetScript.Ctx(CustomWidgetRuntime.mutableState(spec), env)
        drawBackground(canvas, spec, ctx, w, h, metro)
        val minDim = min(w, h)
        CustomWidgetRuntime.forEachLayer(spec, ctx) { _, lp ->
            val alpha = lp.f("alpha", 1f).coerceIn(0f, 1f)
            if (alpha <= 0f) return@forEachLayer
            val rot = lp.f("rotate", 0f)
            val rs = if (rot != 0f) {
                val (px, py) = pivot(lp, w, h)
                canvas.save().also { canvas.rotate(rot, px, py) }
            } else {
                -1
            }
            when (lp.layer.type) {
                "rect" -> drawRect(canvas, lp, w, h, minDim, metro, alpha)
                "circle" -> drawCircle(canvas, lp, w, h, minDim, metro, alpha)
                "arc" -> drawArc(canvas, lp, w, h, minDim, metro, alpha)
                "line" -> drawLine(canvas, lp, w, h, minDim, metro, alpha)
                "path" -> drawPath(canvas, lp, w, h, minDim, metro, alpha)
                "bars" -> drawBars(canvas, lp, w, h, minDim, metro, alpha)
                "text" -> drawText(canvas, lp, w, h, metro, fonts, alpha)
                "glyph" -> drawGlyphLayer(canvas, lp, w, h, minDim, metro, alpha)
            }
            if (rs >= 0) canvas.restoreToCount(rs)
        }
        val border = runCatching { WidgetScript.prop(spec.border, ctx) }.getOrNull()?.let { WidgetScript.str(it) }.orEmpty()
        if (border.isNotEmpty() && spec.borderWidth > 0.0) {
            val bc = resolveColor(border, metro)
            if (bc != Color.TRANSPARENT) {
                val bw = (spec.borderWidth.toFloat() * minDim).coerceAtLeast(1f)
                strokePaint.shader = null
                strokePaint.color = bc
                strokePaint.strokeWidth = bw
                strokePaint.strokeCap = Paint.Cap.SQUARE
                rect.set(bw / 2f, bw / 2f, w - bw / 2f, h - bw / 2f)
                canvas.drawRect(rect, strokePaint)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun pivot(lp: LayerProps, w: Float, h: Float): Pair<Float, Float> {
        if (lp.has("px") || lp.has("py")) return lp.f("px", 0.5f) * w to lp.f("py", 0.5f) * h
        if (lp.layer.type == "line") return lp.f("x1", 0f) * w to lp.f("y1", 0f) * h
        val b = CustomWidgetRuntime.bounds(lp, w, h) ?: return w / 2f to h / 2f
        return (b[0] + b[2]) / 2f to (b[1] + b[3]) / 2f
    }

    private fun colorList(raw: Any?, ctx: WidgetScript.Ctx, metro: Metro): IntArray? {
        val v = runCatching { WidgetScript.prop(raw, ctx) }.getOrNull()
        val list = (v as? List<*>) ?: return null
        val colors = list.mapNotNull { item -> WidgetScript.prop(item, ctx)?.let { resolveColor(WidgetScript.str(it), metro, Color.TRANSPARENT) } }
        return if (colors.size >= 2) colors.toIntArray() else null
    }

    private fun gradient(colors: IntArray, angle: Float, l: Float, t: Float, r: Float, b: Float): Shader {
        val rad = Math.toRadians(angle.toDouble())
        val dx = cos(rad).toFloat()
        val dy = sin(rad).toFloat()
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val len = max(r - l, b - t) / 2f
        return LinearGradient(cx - dx * len, cy - dy * len, cx + dx * len, cy + dy * len, colors, null, Shader.TileMode.CLAMP)
    }

    private fun drawBackground(canvas: Canvas, spec: CustomWidgetSpec, ctx: WidgetScript.Ctx, w: Float, h: Float, metro: Metro) {
        fillPaint.shader = null
        val grad = colorList(spec.bgGradient, ctx, metro)
        if (grad != null) {
            val angle = WidgetScript.numOrNull(runCatching { WidgetScript.prop(spec.bgAngle, ctx) }.getOrNull())?.toFloat() ?: 135f
            fillPaint.shader = gradient(grad, angle, 0f, 0f, w, h)
            fillPaint.color = Color.WHITE
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        } else {
            val bg = runCatching { WidgetScript.prop(spec.bg, ctx) }.getOrNull()?.let { WidgetScript.str(it) } ?: "accent"
            val c = resolveColor(bg, metro, metro.accent)
            fillPaint.color = if (Color.alpha(c) < 255) blendOver(metro.bg, c) else c
            canvas.drawRect(0f, 0f, w, h, fillPaint)
        }
    }

    private fun blendOver(base: Int, top: Int): Int {
        val a = Color.alpha(top) / 255f
        fun ch(b: Int, t: Int) = (b + (t - b) * a).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(base), Color.red(top)), ch(Color.green(base), Color.green(top)), ch(Color.blue(base), Color.blue(top)))
    }

    private fun fillAndStroke(
        canvas: Canvas,
        lp: LayerProps,
        metro: Metro,
        alpha: Float,
        minDim: Float,
        bounds: RectF,
        drawFill: (Paint) -> Unit,
        drawStroke: (Paint) -> Unit
    ) {
        val grad = if (lp.has("grad")) colorList(lp.raw("grad"), lp.ctx, metro) else null
        if (grad != null) {
            fillPaint.shader = gradient(grad, lp.f("angle", 90f), bounds.left, bounds.top, bounds.right, bounds.bottom)
            fillPaint.color = withAlpha(Color.WHITE, alpha)
            drawFill(fillPaint)
            fillPaint.shader = null
        } else {
            val fill = lp.str("fill")
            if (fill.isNotEmpty()) {
                val c = resolveColor(fill, metro)
                if (c != Color.TRANSPARENT) {
                    fillPaint.color = withAlpha(c, alpha)
                    drawFill(fillPaint)
                }
            }
        }
        val stroke = lp.str("stroke")
        if (stroke.isNotEmpty()) {
            val c = resolveColor(stroke, metro)
            if (c != Color.TRANSPARENT) {
                strokePaint.shader = null
                strokePaint.color = withAlpha(c, alpha)
                strokePaint.strokeWidth = (lp.f("sw", 0.03f) * minDim).coerceAtLeast(1f)
                strokePaint.strokeCap = if (lp.str("cap", "round") == "butt") Paint.Cap.BUTT else Paint.Cap.ROUND
                strokePaint.strokeJoin = Paint.Join.ROUND
                drawStroke(strokePaint)
            }
        }
    }

    private fun drawRect(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val left = lp.f("x", 0f) * w
        val top = lp.f("y", 0f) * h
        val rw = lp.f("w", 0f) * w
        val rh = lp.f("h", 0f) * h
        if (rw <= 0f || rh <= 0f) return
        val rad = lp.f("r", 0f) * minDim
        val box = RectF(left, top, left + rw, top + rh)
        fillAndStroke(canvas, lp, metro, alpha, minDim, box,
            { p -> if (rad > 0f) canvas.drawRoundRect(box, rad, rad, p) else canvas.drawRect(box, p) },
            { p -> if (rad > 0f) canvas.drawRoundRect(box, rad, rad, p) else canvas.drawRect(box, p) })
    }

    private fun drawCircle(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val cx = lp.f("cx", 0.5f) * w
        val cy = lp.f("cy", 0.5f) * h
        val rad = lp.f("r", 0f) * minDim
        if (rad <= 0f) return
        val box = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        fillAndStroke(canvas, lp, metro, alpha, minDim, box, { p -> canvas.drawCircle(cx, cy, rad, p) }, { p -> canvas.drawCircle(cx, cy, rad, p) })
    }

    private fun drawArc(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val cx = lp.f("cx", 0.5f) * w
        val cy = lp.f("cy", 0.5f) * h
        val rad = lp.f("r", 0f) * minDim
        if (rad <= 0f) return
        val start = lp.f("start", -90f)
        val sweep = lp.f("sweep", 360f).coerceIn(-360f, 360f)
        if (sweep == 0f) return
        val box = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        fillAndStroke(canvas, lp, metro, alpha, minDim, box,
            { p -> canvas.drawArc(box, start, sweep, true, p) },
            { p -> canvas.drawArc(box, start, sweep, false, p) })
    }

    private fun drawLine(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val c = resolveColor(lp.str("stroke").ifEmpty { lp.str("color", "#FFFFFF") }, metro, Color.WHITE)
        if (c == Color.TRANSPARENT) return
        strokePaint.shader = null
        strokePaint.color = withAlpha(c, alpha)
        strokePaint.strokeWidth = (lp.f("sw", 0.03f) * minDim).coerceAtLeast(1f)
        strokePaint.strokeCap = if (lp.str("cap", "round") == "butt") Paint.Cap.BUTT else Paint.Cap.ROUND
        canvas.drawLine(lp.f("x1", 0f) * w, lp.f("y1", 0f) * h, lp.f("x2", 0f) * w, lp.f("y2", 0f) * h, strokePaint)
    }

    private fun series(lp: LayerProps): List<Float>? {
        val raw = lp.list("values").mapNotNull { WidgetScript.numOrNull(it) }
        if (raw.isEmpty()) return null
        val lo = if (lp.has("min")) lp.num("min", 0.0) else min(0.0, raw.min())
        val hi = if (lp.has("max")) lp.num("max", 1.0) else raw.max()
        val span = (hi - lo).takeIf { kotlin.math.abs(it) > 1e-12 } ?: 1.0
        return raw.takeLast(128).map { ((it - lo) / span).coerceIn(0.0, 1.0).toFloat() }
    }

    private fun drawPath(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        path.reset()
        val bx = lp.f("x", 0.08f) * w
        val by = lp.f("y", 0.5f) * h
        val bw = lp.f("w", 0.84f) * w
        val bh = lp.f("h", 0.3f) * h
        var area = false
        if (lp.has("values")) {
            val vals = series(lp) ?: return
            if (vals.size < 2) return
            val denom = (vals.size - 1).toFloat()
            vals.forEachIndexed { i, v ->
                val px = bx + (i / denom) * bw
                val py = by + (1f - v) * bh
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            area = true
        } else {
            val pts = lp.list("points").mapNotNull { p ->
                val l = p as? List<*> ?: return@mapNotNull null
                if (l.size < 2) null else WidgetScript.toNum(l[0]).toFloat() to WidgetScript.toNum(l[1]).toFloat()
            }
            if (pts.size < 2) return
            pts.forEachIndexed { i, (px, py) -> if (i == 0) path.moveTo(px * w, py * h) else path.lineTo(px * w, py * h) }
            if (lp.bool("closed", false)) path.close()
        }
        val box = RectF(bx, by, bx + bw, by + bh)
        val fillPath = if (area && (lp.has("fill") || lp.has("grad"))) {
            Path(path).apply {
                lineTo(bx + bw, by + bh)
                lineTo(bx, by + bh)
                close()
            }
        } else {
            path
        }
        fillAndStroke(canvas, lp, metro, alpha, minDim, box, { p -> canvas.drawPath(fillPath, p) }, { p -> canvas.drawPath(path, p) })
    }

    private fun drawBars(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val vals = series(lp) ?: return
        val n = vals.size
        val bx = lp.f("x", 0f) * w
        val by = lp.f("y", 0f) * h
        val bw = lp.f("w", 0f) * w
        val bh = lp.f("h", 0f) * h
        if (bw <= 0f || bh <= 0f) return
        val gapPx = lp.f("gap", 0.02f) * w
        val barW = ((bw - gapPx * (n - 1)) / n).coerceAtLeast(1f)
        val rad = lp.f("r", 0f) * minDim
        val bgC = resolveColor(lp.str("bg"), metro)
        val fg = resolveColor(lp.str("color").ifEmpty { lp.str("fill", "#FFFFFF") }, metro, Color.WHITE)
        val colors = if (lp.has("colors")) lp.list("colors").map { resolveColor(WidgetScript.str(it), metro, fg) } else emptyList()
        for (i in 0 until n) {
            val left = bx + i * (barW + gapPx)
            if (bgC != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(bgC, alpha)
                rect.set(left, by, left + barW, by + bh)
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, fillPaint) else canvas.drawRect(rect, fillPaint)
            }
            val vh = bh * vals[i]
            val c = colors.getOrNull(i) ?: fg
            if (vh > 0f && c != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(c, alpha)
                rect.set(left, by + bh - vh, left + barW, by + bh)
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, fillPaint) else canvas.drawRect(rect, fillPaint)
            }
        }
    }

    private fun drawText(canvas: Canvas, lp: LayerProps, w: Float, h: Float, metro: Metro, fonts: MetroFonts, alpha: Float) {
        val text = lp.str("text")
        if (text.isEmpty()) return
        val c = resolveColor(lp.str("color", "#FFFFFF"), metro, Color.WHITE)
        if (c == Color.TRANSPARENT) return
        textPaint.color = withAlpha(c, alpha)
        textPaint.textSize = (lp.f("size", 0.14f).coerceIn(0.03f, 0.9f) * h).coerceAtLeast(8f)
        textPaint.typeface = when (lp.str("weight", "regular")) {
            "light" -> fonts.light
            "semilight" -> fonts.semilight
            "semibold" -> fonts.semibold
            "bold" -> Typeface.create(fonts.semibold, Typeface.BOLD)
            "mono" -> Typeface.MONOSPACE
            else -> fonts.regular
        }
        textPaint.letterSpacing = lp.f("tracking", 0f).coerceIn(-0.2f, 1f)
        val maxW = (lp.f("w", 0.9f) * w).toInt().coerceAtLeast(1)
        val align = lp.str("align", "left")
        val alignment = when (align) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val sl = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, maxW)
            .setAlignment(alignment)
            .setMaxLines(lp.num("maxLines", 2.0).toInt().coerceIn(1, 8))
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        val x = lp.f("x", 0f) * w
        val tx = when (align) {
            "center" -> x - maxW / 2f
            "right" -> x - maxW
            else -> x
        }
        canvas.save()
        canvas.translate(tx, lp.f("y", 0f) * h)
        sl.draw(canvas)
        canvas.restore()
        textPaint.letterSpacing = 0f
    }

    private fun drawGlyphLayer(canvas: Canvas, lp: LayerProps, w: Float, h: Float, minDim: Float, metro: Metro, alpha: Float) {
        val glyph = runCatching { Glyph.valueOf(lp.str("name").uppercase(Locale.ROOT)) }.getOrNull() ?: return
        val c = resolveColor(lp.str("color", "#FFFFFF"), metro, Color.WHITE)
        val s = lp.f("s", 0.3f) * minDim
        canvas.drawGlyph(glyph, lp.f("x", 0.5f) * w - s / 2f, lp.f("y", 0.5f) * h - s / 2f, s, withAlpha(c, alpha), 0.075f, glyphPaint, glyphPath)
    }
}

class CustomWidgetPreviewView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var spec: CustomWidgetSpec
) : View(context) {

    var lastTouchX = 0.5f
        private set
    var lastTouchY = 0.5f
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            invalidate()
            val step = if (spec.clockSeconds == 1) 1000L else 30_000L
            val now = System.currentTimeMillis()
            postDelayed(this, (step - now % step).coerceAtLeast(16L))
        }
    }

    fun update(nextSpec: CustomWidgetSpec, nextMetro: Metro = metro) {
        val wasTicking = spec.clockSeconds > 0
        spec = nextSpec
        metro = nextMetro
        if (!wasTicking && spec.clockSeconds > 0 && isAttachedToWindow) {
            removeCallbacks(tick)
            post(tick)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (spec.clockSeconds > 0) {
            removeCallbacks(tick)
            post(tick)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && width > 0 && height > 0) {
            lastTouchX = (event.x / width).coerceIn(0f, 1f)
            lastTouchY = (event.y / height).coerceIn(0f, 1f)
        }
        return super.onTouchEvent(event)
    }

    private fun previewSize(w: Float, h: Float): TileSize = when {
        w > h * 1.5f -> TileSize.WIDE
        spec.size == TileSize.SMALL -> TileSize.SMALL
        else -> TileSize.MEDIUM
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (spec.size == TileSize.WIDE && w < h * 1.5f) {
            val dh = w / 2f
            canvas.save()
            canvas.translate(0f, (h - dh) / 2f)
            canvas.clipRect(0f, 0f, w, dh)
            CustomWidgetRenderer.draw(context, canvas, spec, w, dh, metro, fonts, size = TileSize.WIDE)
            if (metro.rounded) canvas.bakeCorners(w, dh, fonts.dp(CORNER_DP * 0.6f), metro.bg)
            canvas.restore()
            return
        }
        CustomWidgetRenderer.draw(context, canvas, spec, w, h, metro, fonts, size = previewSize(w, h))
        if (metro.rounded) canvas.bakeCorners(w, h, fonts.dp(CORNER_DP), metro.bg)
    }
}
