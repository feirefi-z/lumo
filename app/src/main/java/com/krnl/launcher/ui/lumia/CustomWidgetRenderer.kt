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
import android.view.View
import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.WidgetLayer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

object CustomWidgetRenderer {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()

    @Volatile private var cachedBatteryPct = 100
    @Volatile private var cachedCharging = false
    @Volatile private var lastBatteryMs = 0L

    private fun readBattery(context: Context): Pair<Int, Boolean> {
        val now = SystemClock.uptimeMillis()
        if (now - lastBatteryMs < 15_000L && lastBatteryMs > 0L) {
            return cachedBatteryPct to cachedCharging
        }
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

    fun resolveColor(raw: String, metro: Metro, fallback: Int = Color.TRANSPARENT): Int {
        val s = raw.trim()
        if (s.isEmpty()) return fallback
        return when (s.lowercase(Locale.ROOT)) {
            "accent" -> metro.accent
            "bg" -> metro.bg
            "surface", "chrome" -> metro.chrome
            "fg" -> metro.fg
            "subtle" -> metro.subtle
            "white" -> Color.WHITE
            "black" -> Color.BLACK
            "transparent", "none" -> Color.TRANSPARENT
            else -> runCatching {
                val hex = if (s.startsWith("#")) s else "#$s"
                if (hex.length == 4) {
                    val r = hex[1]
                    val g = hex[2]
                    val b = hex[3]
                    Color.parseColor("#$r$r$g$g$b$b")
                } else {
                    Color.parseColor(hex)
                }
            }.getOrDefault(fallback)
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
        wallNowMs: Long = System.currentTimeMillis()
    ) {
        if (w <= 0f || h <= 0f) return
        val save = canvas.save()
        canvas.clipRect(0f, 0f, w, h)

        drawBackground(canvas, spec, w, h, metro)

        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(wallNowMs), ZoneId.systemDefault())
        val (batPct, charging) = readBattery(context)
        val minDim = min(w, h)

        for (layer in spec.layers) {
            when (layer.type) {
                "rect" -> drawRect(canvas, layer, spec, w, h, minDim, metro, batPct)
                "circle" -> drawCircle(canvas, layer, w, h, minDim, metro)
                "arc" -> drawArc(canvas, layer, spec, w, h, minDim, metro, now, batPct)
                "line" -> drawLine(canvas, layer, w, h, minDim, metro)
                "path" -> drawPath(canvas, layer, spec, w, h, minDim, metro)
                "text" -> drawText(canvas, layer, spec, w, h, metro, fonts, now, batPct, charging)
                "bars" -> drawBars(canvas, layer, spec, w, h, minDim, metro)
            }
        }

        if (spec.borderColor.isNotEmpty() && spec.borderWidth > 0f) {
            val bc = resolveColor(spec.borderColor, metro, Color.TRANSPARENT)
            if (bc != Color.TRANSPARENT) {
                val bw = (spec.borderWidth * minDim).coerceAtLeast(1f)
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

    private fun drawBackground(canvas: Canvas, spec: CustomWidgetSpec, w: Float, h: Float, metro: Metro) {
        fillPaint.shader = null
        if (spec.bgGradient.size >= 2) {
            val colors = IntArray(spec.bgGradient.size) { i ->
                resolveColor(spec.bgGradient[i], metro, metro.accent)
            }
            val rad = Math.toRadians(spec.bgAngle.toDouble())
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val len = min(w, h) * 0.75f
            fillPaint.shader = LinearGradient(
                cx - dx * len, cy - dy * len,
                cx + dx * len, cy + dy * len,
                colors, null, Shader.TileMode.CLAMP
            )
            fillPaint.color = Color.WHITE
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        } else {
            fillPaint.color = resolveColor(spec.bg, metro, metro.accent)
            canvas.drawRect(0f, 0f, w, h, fillPaint)
        }
    }

    private fun progressFor(expr: String, spec: CustomWidgetSpec, batPct: Int): Float = when (expr) {
        "counter" -> (spec.counter.toFloat() / spec.counterMax.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        "battery" -> (batPct / 100f).coerceIn(0f, 1f)
        "toggle" -> if (spec.toggled) 1f else 0f
        else -> 1f
    }

    private fun drawRect(
        canvas: Canvas,
        l: WidgetLayer,
        spec: CustomWidgetSpec,
        w: Float,
        h: Float,
        minDim: Float,
        metro: Metro,
        batPct: Int
    ) {
        val frac = if (l.progressExpr.isNotEmpty()) progressFor(l.progressExpr, spec, batPct) else 1f
        val left = l.x * w
        val top = l.y * h
        val rw = l.w * w * frac
        val rh = l.h * h
        if (rw <= 0f || rh <= 0f) return
        val rad = l.r * minDim
        rect.set(left, top, left + rw, top + rh)
        if (l.fill.isNotEmpty()) {
            val c = resolveColor(l.fill, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(c, l.alpha)
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, fillPaint) else canvas.drawRect(rect, fillPaint)
            }
        }
        if (l.stroke.isNotEmpty()) {
            val c = resolveColor(l.stroke, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                strokePaint.color = withAlpha(c, l.alpha)
                strokePaint.strokeWidth = (l.strokeWidth * minDim).coerceAtLeast(1f)
                strokePaint.strokeCap = Paint.Cap.ROUND
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, strokePaint) else canvas.drawRect(rect, strokePaint)
            }
        }
    }

    private fun drawCircle(canvas: Canvas, l: WidgetLayer, w: Float, h: Float, minDim: Float, metro: Metro) {
        val cx = l.cx * w
        val cy = l.cy * h
        val rad = l.r * minDim
        if (rad <= 0f) return
        if (l.fill.isNotEmpty()) {
            val c = resolveColor(l.fill, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(c, l.alpha)
                canvas.drawCircle(cx, cy, rad, fillPaint)
            }
        }
        if (l.stroke.isNotEmpty()) {
            val c = resolveColor(l.stroke, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                strokePaint.color = withAlpha(c, l.alpha)
                strokePaint.strokeWidth = (l.strokeWidth * minDim).coerceAtLeast(1f)
                canvas.drawCircle(cx, cy, rad, strokePaint)
            }
        }
    }

    private fun drawArc(
        canvas: Canvas,
        l: WidgetLayer,
        spec: CustomWidgetSpec,
        w: Float,
        h: Float,
        minDim: Float,
        metro: Metro,
        now: LocalDateTime,
        batPct: Int
    ) {
        val cx = l.cx * w
        val cy = l.cy * h
        val rad = l.r * minDim
        if (rad <= 0f) return
        val sweep = when (l.sweepExpr) {
            "counter" -> 360f * progressFor("counter", spec, batPct)
            "battery" -> 360f * (batPct / 100f)
            "second" -> 360f * (now.second / 60f)
            "minute" -> 360f * ((now.minute + now.second / 60f) / 60f)
            "hour" -> 360f * (((now.hour % 12) + now.minute / 60f) / 12f)
            else -> l.sweepAngle
        }
        rect.set(cx - rad, cy - rad, cx + rad, cy + rad)
        if (l.fill.isNotEmpty()) {
            val c = resolveColor(l.fill, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(c, l.alpha)
                canvas.drawArc(rect, l.startAngle, sweep, true, fillPaint)
            }
        }
        if (l.stroke.isNotEmpty()) {
            val c = resolveColor(l.stroke, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                strokePaint.color = withAlpha(c, l.alpha)
                strokePaint.strokeWidth = (l.strokeWidth * minDim).coerceAtLeast(1f)
                strokePaint.strokeCap = if (l.cap == "butt") Paint.Cap.BUTT else Paint.Cap.ROUND
                canvas.drawArc(rect, l.startAngle, sweep, false, strokePaint)
            }
        }
    }

    private fun drawLine(canvas: Canvas, l: WidgetLayer, w: Float, h: Float, minDim: Float, metro: Metro) {
        val c = resolveColor(l.stroke.ifEmpty { l.color }, metro, Color.WHITE)
        if (c == Color.TRANSPARENT) return
        strokePaint.color = withAlpha(c, l.alpha)
        strokePaint.strokeWidth = (l.strokeWidth * minDim).coerceAtLeast(1f)
        strokePaint.strokeCap = if (l.cap == "butt") Paint.Cap.BUTT else Paint.Cap.ROUND
        canvas.drawLine(l.x1 * w, l.y1 * h, l.x2 * w, l.y2 * h, strokePaint)
    }

    private fun drawPath(canvas: Canvas, l: WidgetLayer, spec: CustomWidgetSpec, w: Float, h: Float, minDim: Float, metro: Metro) {
        val pts: List<Pair<Float, Float>> = if (l.seriesVar.isNotEmpty()) {
            val series = CustomWidgetCodec.parseSeries(spec.vars[l.seriesVar])
            if (series.size >= 2) {
                val bx = l.x
                val by = l.y
                val bw = if (l.w > 0f) l.w else 0.84f
                val bh = if (l.h > 0f) l.h else 0.3f
                val denom = (series.size - 1).coerceAtLeast(1).toFloat()
                series.mapIndexed { i, v -> (bx + (i / denom) * bw) to (by + (1f - v) * bh) }
            } else {
                l.points
            }
        } else {
            l.points
        }
        if (pts.size < 2) return
        path.reset()
        val first = pts[0]
        path.moveTo(first.first * w, first.second * h)
        for (i in 1 until pts.size) {
            val p = pts[i]
            path.lineTo(p.first * w, p.second * h)
        }
        if (l.closed) path.close()
        if (l.fill.isNotEmpty()) {
            val c = resolveColor(l.fill, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(c, l.alpha)
                canvas.drawPath(path, fillPaint)
            }
        }
        if (l.stroke.isNotEmpty()) {
            val c = resolveColor(l.stroke, metro, Color.TRANSPARENT)
            if (c != Color.TRANSPARENT) {
                strokePaint.color = withAlpha(c, l.alpha)
                strokePaint.strokeWidth = (l.strokeWidth * minDim).coerceAtLeast(1f)
                strokePaint.strokeCap = Paint.Cap.ROUND
                strokePaint.strokeJoin = Paint.Join.ROUND
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    private fun drawBars(canvas: Canvas, l: WidgetLayer, spec: CustomWidgetSpec, w: Float, h: Float, minDim: Float, metro: Metro) {
        val vals = if (l.seriesVar.isNotEmpty()) {
            CustomWidgetCodec.parseSeries(spec.vars[l.seriesVar]).ifEmpty { l.values }
        } else {
            l.values
        }
        val n = vals.size
        if (n == 0) return
        val bx = l.x * w
        val by = l.y * h
        val bw = l.w * w
        val bh = l.h * h
        if (bw <= 0f || bh <= 0f) return
        val gapPx = l.gap * w
        val barW = ((bw - gapPx * (n - 1)) / n).coerceAtLeast(1f)
        val rad = l.r * minDim
        val bgC = if (l.bgColor.isNotEmpty()) resolveColor(l.bgColor, metro, Color.TRANSPARENT) else Color.TRANSPARENT
        val fgC = resolveColor(l.color, metro, Color.WHITE)
        for (i in 0 until n) {
            val left = bx + i * (barW + gapPx)
            if (bgC != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(bgC, l.alpha)
                rect.set(left, by, left + barW, by + bh)
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, fillPaint) else canvas.drawRect(rect, fillPaint)
            }
            val vh = bh * vals[i].coerceIn(0f, 1f)
            if (vh > 0f && fgC != Color.TRANSPARENT) {
                fillPaint.color = withAlpha(fgC, l.alpha)
                rect.set(left, by + bh - vh, left + barW, by + bh)
                if (rad > 0f) canvas.drawRoundRect(rect, rad, rad, fillPaint) else canvas.drawRect(rect, fillPaint)
            }
        }
    }

    private fun drawText(
        canvas: Canvas,
        l: WidgetLayer,
        spec: CustomWidgetSpec,
        w: Float,
        h: Float,
        metro: Metro,
        fonts: MetroFonts,
        now: LocalDateTime,
        batPct: Int,
        charging: Boolean
    ) {
        val resolved = CustomWidgetCodec.resolveTokens(l.text, spec, now, batPct, charging)
        if (resolved.isEmpty()) return
        val c = resolveColor(l.color, metro, Color.WHITE)
        if (c == Color.TRANSPARENT) return
        textPaint.color = withAlpha(c, l.alpha)
        textPaint.textSize = (l.size * h).coerceAtLeast(8f)
        textPaint.typeface = when (l.weight) {
            "light" -> fonts.light
            "semilight" -> fonts.semilight
            "semibold" -> fonts.semibold
            "bold" -> Typeface.create(fonts.semibold, Typeface.BOLD)
            "mono" -> Typeface.MONOSPACE
            else -> fonts.regular
        }
        val maxW = (l.w * w).toInt().coerceAtLeast(1)
        val alignment = when (l.align) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val sl = StaticLayout.Builder.obtain(resolved, 0, resolved.length, textPaint, maxW)
            .setAlignment(alignment)
            .setMaxLines(l.maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        val tx = when (l.align) {
            "center" -> (l.x * w) - maxW / 2f
            "right" -> (l.x * w) - maxW
            else -> l.x * w
        }
        val ty = l.y * h
        canvas.save()
        canvas.translate(tx, ty)
        sl.draw(canvas)
        canvas.restore()
    }
}

class CustomWidgetPreviewView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var spec: CustomWidgetSpec
) : View(context) {

    fun update(nextSpec: CustomWidgetSpec, nextMetro: Metro = metro) {
        spec = nextSpec
        metro = nextMetro
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        CustomWidgetRenderer.draw(context, canvas, spec, w, h, metro, fonts)
        if (metro.rounded) canvas.bakeCorners(w, h, fonts.dp(CORNER_DP), metro.bg)
    }
}
