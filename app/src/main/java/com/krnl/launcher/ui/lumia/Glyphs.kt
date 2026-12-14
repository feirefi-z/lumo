package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

enum class Glyph { SEARCH, PIN, UNPIN, RESIZE, GLOBE, BACK, MORE, CHECK, START, PHONE, MESSAGE, CAMERA, SETTINGS, APP, LIST, ADD, NOTE, HOURGLASS, MUSIC, PLAY, PAUSE, PREV, NEXT, TORCH, ALARM, BELL, SCAN, NAV, SEND, WALLET, SHIELD }

fun Canvas.drawGlyph(
    glyph: Glyph,
    left: Float,
    top: Float,
    size: Float,
    color: Int,
    weight: Float = 0.075f,
    paint: Paint,
    path: Path
) {
    val s = size
    val sw = s * weight
    paint.reset()
    paint.isAntiAlias = true
    paint.color = color
    paint.strokeWidth = sw
    paint.strokeCap = Paint.Cap.SQUARE
    paint.strokeJoin = Paint.Join.MITER

    fun x(f: Float) = left + f * s
    fun y(f: Float) = top + f * s
    fun strokeStyle() { paint.style = Paint.Style.STROKE }
    fun fillStyle() { paint.style = Paint.Style.FILL }
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
        strokeStyle()
        drawLine(x(x1), y(y1), x(x2), y(y2), paint)
    }
    fun poly(close: Boolean, vararg pts: Float) {
        path.rewind()
        var i = 0
        while (i < pts.size) {
            if (i == 0) path.moveTo(x(pts[i]), y(pts[i + 1])) else path.lineTo(x(pts[i]), y(pts[i + 1]))
            i += 2
        }
        if (close) path.close()
        strokeStyle()
        drawPath(path, paint)
    }

    when (glyph) {
        Glyph.SEARCH -> {
            strokeStyle()
            drawCircle(x(0.58f), y(0.42f), s * 0.24f, paint)
            line(0.40f, 0.60f, 0.16f, 0.84f)
        }
        Glyph.PIN, Glyph.UNPIN -> {
            poly(true, 0.36f, 0.16f, 0.64f, 0.16f, 0.60f, 0.44f, 0.72f, 0.56f, 0.28f, 0.56f, 0.40f, 0.44f)
            line(0.5f, 0.56f, 0.5f, 0.86f)
            if (glyph == Glyph.UNPIN) line(0.20f, 0.20f, 0.80f, 0.80f)
        }
        Glyph.RESIZE -> {
            line(0.26f, 0.74f, 0.74f, 0.26f)
            poly(false, 0.44f, 0.26f, 0.74f, 0.26f, 0.74f, 0.56f)
        }
        Glyph.GLOBE -> {
            strokeStyle()
            drawCircle(x(0.5f), y(0.5f), s * 0.34f, paint)
            drawOval(x(0.34f), y(0.16f), x(0.66f), y(0.84f), paint)
            line(0.16f, 0.5f, 0.84f, 0.5f)
        }
        Glyph.BACK -> {
            line(0.20f, 0.5f, 0.80f, 0.5f)
            poly(false, 0.44f, 0.26f, 0.20f, 0.5f, 0.44f, 0.74f)
        }
        Glyph.MORE -> {
            fillStyle()
            val r = sw * 0.75f
            drawCircle(x(0.3f), y(0.5f), r, paint)
            drawCircle(x(0.5f), y(0.5f), r, paint)
            drawCircle(x(0.7f), y(0.5f), r, paint)
        }
        Glyph.CHECK -> poly(false, 0.22f, 0.52f, 0.42f, 0.72f, 0.80f, 0.30f)
        Glyph.START -> {
            fillStyle()
            val g = 0.04f
            for (ix in 0..1) for (iy in 0..1) {
                val l = x(0.22f + ix * (0.28f + g))
                val t = y(0.22f + iy * (0.28f + g))
                drawRect(l, t, l + s * 0.28f, t + s * 0.28f, paint)
            }
        }
        Glyph.PHONE -> {
            path.rewind()
            path.moveTo(x(0.28f), y(0.18f)); path.lineTo(x(0.40f), y(0.18f)); path.lineTo(x(0.46f), y(0.34f))
            path.lineTo(x(0.38f), y(0.42f)); path.cubicTo(x(0.44f), y(0.54f), x(0.48f), y(0.58f), x(0.60f), y(0.64f))
            path.lineTo(x(0.68f), y(0.56f)); path.lineTo(x(0.84f), y(0.62f)); path.lineTo(x(0.84f), y(0.74f))
            path.cubicTo(x(0.80f), y(0.84f), x(0.70f), y(0.86f), x(0.60f), y(0.82f))
            path.cubicTo(x(0.40f), y(0.74f), x(0.26f), y(0.60f), x(0.18f), y(0.40f))
            path.cubicTo(x(0.14f), y(0.30f), x(0.18f), y(0.20f), x(0.28f), y(0.18f)); path.close()
            strokeStyle()
            drawPath(path, paint)
        }
        Glyph.MESSAGE -> poly(true, 0.16f, 0.22f, 0.84f, 0.22f, 0.84f, 0.66f, 0.40f, 0.66f, 0.26f, 0.82f, 0.26f, 0.66f, 0.16f, 0.66f)
        Glyph.CAMERA -> {
            poly(true, 0.14f, 0.32f, 0.36f, 0.32f, 0.42f, 0.22f, 0.58f, 0.22f, 0.64f, 0.32f, 0.86f, 0.32f, 0.86f, 0.76f, 0.14f, 0.76f)
            strokeStyle()
            drawCircle(x(0.5f), y(0.54f), s * 0.13f, paint)
        }
        Glyph.SETTINGS -> {
            strokeStyle()
            drawCircle(x(0.5f), y(0.5f), s * 0.14f, paint)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val c = cos(a).toFloat()
                val n = sin(a).toFloat()
                line(0.5f + c * 0.24f, 0.5f + n * 0.24f, 0.5f + c * 0.34f, 0.5f + n * 0.34f)
            }
            strokeStyle()
            drawCircle(x(0.5f), y(0.5f), s * 0.24f, paint)
        }
        Glyph.LIST -> {
            val ys = floatArrayOf(0.26f, 0.5f, 0.74f)
            for (fy in ys) {
                fillStyle()
                val l = x(0.14f)
                val t = y(fy - 0.06f)
                drawRect(l, t, l + s * 0.12f, t + s * 0.12f, paint)
                line(0.38f, fy, 0.86f, fy)
            }
        }
        Glyph.ADD -> {
            line(0.5f, 0.2f, 0.5f, 0.8f)
            line(0.2f, 0.5f, 0.8f, 0.5f)
        }
        Glyph.NOTE -> {
            poly(true, 0.24f, 0.14f, 0.62f, 0.14f, 0.76f, 0.28f, 0.76f, 0.86f, 0.24f, 0.86f)
            line(0.36f, 0.42f, 0.64f, 0.42f)
            line(0.36f, 0.56f, 0.64f, 0.56f)
            line(0.36f, 0.70f, 0.64f, 0.70f)
        }
        Glyph.HOURGLASS -> poly(true, 0.28f, 0.16f, 0.72f, 0.16f, 0.28f, 0.84f, 0.72f, 0.84f)
        Glyph.MUSIC -> {
            line(0.62f, 0.68f, 0.62f, 0.18f)
            line(0.62f, 0.18f, 0.82f, 0.30f)
            fillStyle()
            drawCircle(x(0.49f), y(0.70f), s * 0.13f, paint)
        }
        Glyph.PLAY -> {
            path.rewind()
            path.moveTo(x(0.32f), y(0.20f)); path.lineTo(x(0.80f), y(0.5f)); path.lineTo(x(0.32f), y(0.80f)); path.close()
            fillStyle()
            drawPath(path, paint)
        }
        Glyph.PAUSE -> {
            fillStyle()
            drawRect(x(0.28f), y(0.22f), x(0.43f), y(0.78f), paint)
            drawRect(x(0.57f), y(0.22f), x(0.72f), y(0.78f), paint)
        }
        Glyph.PREV -> {
            fillStyle()
            drawRect(x(0.18f), y(0.22f), x(0.30f), y(0.78f), paint)
            path.rewind()
            path.moveTo(x(0.80f), y(0.22f)); path.lineTo(x(0.34f), y(0.5f)); path.lineTo(x(0.80f), y(0.78f)); path.close()
            drawPath(path, paint)
        }
        Glyph.NEXT -> {
            fillStyle()
            path.rewind()
            path.moveTo(x(0.20f), y(0.22f)); path.lineTo(x(0.66f), y(0.5f)); path.lineTo(x(0.20f), y(0.78f)); path.close()
            drawPath(path, paint)
            drawRect(x(0.70f), y(0.22f), x(0.82f), y(0.78f), paint)
        }
        Glyph.TORCH -> {
            poly(true, 0.28f, 0.14f, 0.72f, 0.14f, 0.62f, 0.40f, 0.38f, 0.40f)
            poly(true, 0.38f, 0.40f, 0.62f, 0.40f, 0.62f, 0.86f, 0.38f, 0.86f)
            fillStyle()
            drawCircle(x(0.5f), y(0.56f), sw * 0.8f, paint)
        }
        Glyph.ALARM -> {
            strokeStyle()
            drawCircle(x(0.5f), y(0.56f), s * 0.28f, paint)
            line(0.5f, 0.56f, 0.5f, 0.40f)
            line(0.5f, 0.56f, 0.62f, 0.62f)
            line(0.16f, 0.28f, 0.30f, 0.16f)
            line(0.84f, 0.28f, 0.70f, 0.16f)
        }
        Glyph.APP -> {
            strokeStyle()
            drawRect(x(0.26f), y(0.26f), x(0.74f), y(0.74f), paint)
        }
        Glyph.BELL -> {
            poly(true, 0.22f, 0.70f, 0.30f, 0.60f, 0.30f, 0.42f, 0.36f, 0.28f, 0.50f, 0.22f, 0.64f, 0.28f, 0.70f, 0.42f, 0.70f, 0.60f, 0.78f, 0.70f)
            line(0.42f, 0.82f, 0.58f, 0.82f)
            line(0.50f, 0.14f, 0.50f, 0.22f)
        }
        Glyph.SCAN -> {
            poly(false, 0.16f, 0.36f, 0.16f, 0.16f, 0.36f, 0.16f)
            poly(false, 0.64f, 0.16f, 0.84f, 0.16f, 0.84f, 0.36f)
            poly(false, 0.84f, 0.64f, 0.84f, 0.84f, 0.64f, 0.84f)
            poly(false, 0.36f, 0.84f, 0.16f, 0.84f, 0.16f, 0.64f)
            line(0.30f, 0.50f, 0.70f, 0.50f)
        }
        Glyph.NAV -> {
            paint.strokeJoin = Paint.Join.ROUND
            poly(true, 0.50f, 0.14f, 0.80f, 0.84f, 0.50f, 0.68f, 0.20f, 0.84f)
        }
        Glyph.SEND -> {
            line(0.22f, 0.78f, 0.76f, 0.24f)
            poly(false, 0.40f, 0.24f, 0.76f, 0.24f, 0.76f, 0.60f)
        }
        Glyph.WALLET -> {
            poly(true, 0.16f, 0.28f, 0.80f, 0.28f, 0.80f, 0.78f, 0.16f, 0.78f)
            poly(false, 0.84f, 0.44f, 0.60f, 0.44f, 0.60f, 0.62f, 0.84f, 0.62f)
        }
        Glyph.SHIELD -> {
            path.rewind()
            path.moveTo(x(0.50f), y(0.14f))
            path.lineTo(x(0.82f), y(0.26f))
            path.lineTo(x(0.82f), y(0.50f))
            path.cubicTo(x(0.82f), y(0.70f), x(0.66f), y(0.82f), x(0.50f), y(0.88f))
            path.cubicTo(x(0.34f), y(0.82f), x(0.18f), y(0.70f), x(0.18f), y(0.50f))
            path.lineTo(x(0.18f), y(0.26f))
            path.close()
            paint.strokeJoin = Paint.Join.ROUND
            strokeStyle()
            drawPath(path, paint)
            poly(false, 0.36f, 0.51f, 0.46f, 0.61f, 0.66f, 0.39f)
        }
    }
}

fun Canvas.drawRoundGlyph(
    glyph: Glyph,
    cx: Float,
    cy: Float,
    size: Float,
    fg: Int,
    bg: Int,
    paint: Paint,
    path: Path,
    rotationDeg: Float = 0f
) {
    val r = size / 2f
    if (rotationDeg != 0f) {
        save()
        rotate(rotationDeg, cx, cy)
    }
    paint.reset()
    paint.isAntiAlias = true
    paint.style = Paint.Style.FILL
    paint.color = bg
    drawCircle(cx, cy, r, paint)
    paint.style = Paint.Style.STROKE
    paint.color = fg
    paint.strokeWidth = size * 0.07f
    drawCircle(cx, cy, r - size * 0.05f, paint)
    val inset = size * 0.24f
    val inner = size - inset * 2f
    drawGlyph(glyph, cx - r + inset, cy - r + inset, inner, fg, 0.10f, paint, path)
    if (rotationDeg != 0f) restore()
}

class GlyphView(
    context: Context,
    var glyph: Glyph,
    var color: Int,
    var weight: Float = 0.075f
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        canvas.drawGlyph(glyph, (width - s) / 2f, (height - s) / 2f, s, color, weight, paint, path)
    }
}

class RoundGlyphView(
    context: Context,
    var glyph: Glyph,
    var fg: Int,
    var bg: Int
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blitPaint = Paint()
    private val path = Path()
    private var cache: Bitmap? = null
    private var cacheStamp: Int = 0

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val stamp = ((w * 31 + h) * 31 + glyph.ordinal) * 31 + fg * 17 + bg
        var bmp = cache
        if (bmp == null || bmp.isRecycled || cacheStamp != stamp) {
            bmp?.takeIf { !it.isRecycled }?.recycle()
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val c = Canvas(bmp)
            c.drawColor(bg)
            val s = minOf(w, h).toFloat()
            c.drawRoundGlyph(glyph, w / 2f, h / 2f, s, fg, bg, paint, path)
            cache = bmp
            cacheStamp = stamp
        }
        canvas.drawBitmap(bmp, 0f, 0f, blitPaint)
    }

    override fun onDetachedFromWindow() {
        cache?.takeIf { !it.isRecycled }?.recycle()
        cache = null
        super.onDetachedFromWindow()
    }
}
