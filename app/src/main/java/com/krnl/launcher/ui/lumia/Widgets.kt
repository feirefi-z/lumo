package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.data.repository.WidgetData
import com.krnl.launcher.detox.DetoxHub
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.domain.DetoxState
import com.krnl.launcher.domain.ReminderLogic
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetKind
import com.krnl.launcher.domain.WriteNote
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun glyphFor(kind: WidgetKind): Glyph = when (kind) {
    WidgetKind.WELLBEING -> Glyph.HOURGLASS
    WidgetKind.NOTES -> Glyph.NOTE
    WidgetKind.MUSIC -> Glyph.MUSIC
    WidgetKind.ALARM -> Glyph.ALARM
    WidgetKind.TORCH -> Glyph.TORCH
    WidgetKind.REMINDERS -> Glyph.BELL
    WidgetKind.PAY -> Glyph.SCAN
    WidgetKind.NAV -> Glyph.NAV
    WidgetKind.ASSISTANT -> Glyph.MESSAGE
    WidgetKind.DETOX -> Glyph.DETOX
}

fun compactDuration(ms: Long): String {
    val minutes = ms / 60_000L
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> "${m}m"
        m == 0L -> "${h}h"
        else -> "${h}h ${m}m"
    }
}

fun blendArgb(from: Int, to: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    if (f <= 0f) return from
    if (f >= 1f) return to
    val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f).toInt()
    val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * f).toInt()
    val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * f).toInt()
    val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).toInt()
    return Color.argb(a, r, g, b)
}

class TileTextDrawer(private val fonts: MetroFonts) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    val path = Path()
    val rect = RectF()
    private val fontScale = fonts.scaledDensity / fonts.density

    private var cachedNoteKey: String = ""
    private var cachedNoteBody: String = ""
    private var cachedNoteWidth: Int = 0
    private var cachedNoteLayout: StaticLayout? = null

    private var cachedMusicKey: String = ""
    private var cachedMusicWidth: Int = 0
    private var cachedMusicLayout: StaticLayout? = null

    private var cachedClockCx = -1f
    private var cachedClockCy = -1f
    private var cachedClockSize = -1f
    private val clockTickCoords = FloatArray(48)
    private val clockTickWide = BooleanArray(12)

    private var cachedCalDate: LocalDate? = null
    private var cachedCalDay: String = ""
    private var cachedCalDayLower: String = ""
    private var cachedCalNum: String = ""

    private var cachedAlarmMs: Long = -1L
    private var cachedAlarm24: Boolean = false
    private var cachedAlarmTime: String = ""
    private var cachedAlarmDay: String = ""

    private val tz = java.util.TimeZone.getDefault()

    fun spPx(pxBase: Float): Float = pxBase * fontScale

    fun drawEllipsized(canvas: Canvas, text: String, x: Float, baselineY: Float, maxW: Float) {
        if (maxW <= 0f || text.isEmpty()) return
        val clipped = TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END)
        canvas.drawText(clipped, 0, clipped.length, x, baselineY, textPaint)
    }

    fun drawClockFace(canvas: Canvas, cx: Float, cy: Float, size: Float, nowMs: Long) {
        val localSec = ((nowMs + tz.getOffset(nowMs)) / 1000L)
        val daySec = ((localSec % 86400L) + 86400L) % 86400L
        val sec = (daySec % 60L).toInt()
        val minInt = ((daySec / 60L) % 60L).toInt()
        val hrInt = ((daySec / 3600L) % 12L).toInt()

        val r = size / 2f
        val ring = r * 0.07f
        if (cachedClockCx != cx || cachedClockCy != cy || cachedClockSize != size) {
            cachedClockCx = cx
            cachedClockCy = cy
            cachedClockSize = size
            for (i in 0 until 12) {
                val a = i * PI / 6.0
                val sa = sin(a).toFloat()
                val ca = cos(a).toFloat()
                val major = i % 3 == 0
                val inner = if (major) r * 0.70f else r * 0.76f
                val outer = r * 0.82f
                val idx = i * 4
                clockTickCoords[idx] = cx + sa * inner
                clockTickCoords[idx + 1] = cy - ca * inner
                clockTickCoords[idx + 2] = cx + sa * outer
                clockTickCoords[idx + 3] = cy - ca * outer
                clockTickWide[i] = major
            }
        }
        paint.reset()
        paint.isAntiAlias = true
        paint.color = Color.WHITE
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = ring
        canvas.drawCircle(cx, cy, r - ring / 2f, paint)
        paint.strokeCap = Paint.Cap.BUTT
        for (i in 0 until 12) {
            val idx = i * 4
            paint.strokeWidth = if (clockTickWide[i]) ring * 0.8f else ring * 0.45f
            canvas.drawLine(clockTickCoords[idx], clockTickCoords[idx + 1], clockTickCoords[idx + 2], clockTickCoords[idx + 3], paint)
        }
        paint.strokeCap = Paint.Cap.SQUARE
        fun hand(turns: Double, length: Float, width: Float, color: Int) {
            val a = turns * 2.0 * PI
            val sa = sin(a).toFloat()
            val ca = cos(a).toFloat()
            paint.color = color
            paint.strokeWidth = width
            canvas.drawLine(
                cx - sa * length * 0.18f,
                cy + ca * length * 0.18f,
                cx + sa * length,
                cy - ca * length,
                paint
            )
        }
        val min = minInt + sec / 60.0
        val hr = hrInt + min / 60.0
        hand(hr / 12.0, r * 0.45f, ring * 1.1f, Color.WHITE)
        hand(min / 60.0, r * 0.64f, ring * 0.8f, Color.WHITE)
        hand(sec / 60.0, r * 0.70f, ring * 0.35f, WHITE_70)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawCircle(cx, cy, ring * 0.9f, paint)
    }

    fun drawCalendarFace(canvas: Canvas, size: TileSize, w: Float, h: Float, today: LocalDate) {
        if (cachedCalDate != today) {
            cachedCalDate = today
            cachedCalDay = today.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            cachedCalDayLower = cachedCalDay.lowercase(Locale.getDefault())
            cachedCalNum = today.dayOfMonth.toString()
        }
        val day = cachedCalDay
        val num = cachedCalNum
        val medium = if (size == TileSize.WIDE) w / 2f else w
        if (size == TileSize.SMALL) {
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(w * 0.13f)
            textPaint.letterSpacing = 0f
            val dayFm = textPaint.fontMetrics
            val dayH = dayFm.descent - dayFm.ascent
            val dayText = cachedCalDayLower
            val dayW = textPaint.measureText(dayText)

            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(w * 0.42f)
            val numFm = textPaint.fontMetrics
            val numH = numFm.descent - numFm.ascent
            val numW = textPaint.measureText(num)

            val totalH = dayH + numH * 0.82f
            val top = (h - totalH) / 2f

            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(w * 0.13f)
            textPaint.color = WHITE_70
            canvas.drawText(dayText, (w - dayW) / 2f, top - dayFm.ascent, textPaint)

            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(w * 0.42f)
            textPaint.color = Color.WHITE
            canvas.drawText(num, (w - numW) / 2f, top + dayH - numFm.ascent - numH * 0.12f, textPaint)
            return
        }

        textPaint.typeface = fonts.light
        textPaint.textSize = spPx(medium * 0.36f)
        textPaint.letterSpacing = 0f
        textPaint.color = Color.WHITE
        val numW = textPaint.measureText(num)
        val numFm = textPaint.fontMetrics
        val endX = w - medium * 0.065f
        val baseY = h - medium * 0.02f - numFm.descent
        canvas.drawText(num, endX - numW, baseY, textPaint)

        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.12f)
        textPaint.color = Color.WHITE
        val dayW = textPaint.measureText(day)
        val dayFm = textPaint.fontMetrics
        canvas.drawText(day, endX - numW - medium * 0.04f - dayW, h - medium * 0.08f - dayFm.descent, textPaint)
    }

    fun drawTileCaption(canvas: Canvas, text: String, medium: Float, w: Float, h: Float, color: Int, extraRightPad: Float = 0f) {
        val pad = medium * 0.065f
        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.092f)
        textPaint.letterSpacing = 0f
        textPaint.color = color
        val fm = textPaint.fontMetrics
        val maxW = w - pad - (if (extraRightPad > 0f) extraRightPad else pad)
        drawEllipsized(canvas, text, pad, h - medium * 0.05f - fm.descent, maxW)
    }

    fun drawWidgetTile(
        context: Context,
        canvas: Canvas,
        kind: WidgetKind,
        size: TileSize,
        w: Float,
        h: Float,
        metro: Metro,
        data: WidgetData,
        note: WriteNote?,
        noteCount: Int,
        torchBlend: Float,
        wavePhase: Float = 0f,
        detoxBlend: Float = 0f
    ) {
        val medium = if (size == TileSize.WIDE) w / 2f else w
        val detoxState = if (kind == WidgetKind.DETOX) DetoxHub.peek()?.state?.value ?: DetoxState() else null
        val detoxOffBg = blendArgb(metro.accent, metro.chrome, 0.58f)
        val bg = when {
            kind == WidgetKind.TORCH -> blendArgb(metro.accent, Color.WHITE, torchBlend)
            kind == WidgetKind.DETOX -> blendArgb(detoxOffBg, metro.accent, detoxBlend)
            else -> metro.accent
        }
        val fg = if (kind == WidgetKind.TORCH && data.torchOn) metro.accent else Color.WHITE
        paint.reset()
        paint.style = Paint.Style.FILL
        paint.color = bg
        canvas.drawRect(0f, 0f, w, h, paint)

        when (kind) {
            WidgetKind.WELLBEING -> drawWellbeingFace(canvas, size, medium, w, h, data)
            WidgetKind.NOTES -> drawNotesFace(canvas, size, medium, w, h, note, noteCount)
            WidgetKind.MUSIC -> drawMusicFace(canvas, size, medium, w, h, data, wavePhase)
            WidgetKind.ALARM -> drawAlarmFace(context, canvas, size, medium, w, h, data)
            WidgetKind.TORCH -> drawTorchFace(canvas, size, medium, w, h, data, fg)
            WidgetKind.REMINDERS -> drawRemindersFace(context, canvas, size, medium, w, h, data)
            WidgetKind.PAY -> drawPayFace(canvas, size, medium, w, h, data)
            WidgetKind.NAV -> drawNavFace(canvas, size, medium, w, h, data)
            WidgetKind.ASSISTANT -> drawAssistantFace(canvas, size, medium, w, h)
            WidgetKind.DETOX -> drawDetoxFace(canvas, size, medium, w, h, detoxState ?: DetoxState(), detoxBlend)
        }
        if (size != TileSize.SMALL && kind != WidgetKind.WELLBEING && kind != WidgetKind.PAY && kind != WidgetKind.NAV) {
            drawTileCaption(canvas, kind.title, medium, w, h, fg)
        }
    }


    private val arrowPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val whiteTint = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)

    private fun drawWrapped(canvas: Canvas, text: String, x: Float, y: Float, width: Float, maxLines: Int): Float {
        if (text.isEmpty() || width <= 1f || maxLines <= 0) return 0f
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width.toInt())
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun drawDetoxFace(
        canvas: Canvas,
        size: TileSize,
        medium: Float,
        w: Float,
        h: Float,
        st: DetoxState,
        blend: Float
    ) {
        val active = st.isActivelyProtecting
        val pad = medium * 0.065f
        val needPerm = st.enabled && !st.serviceConnected
        val glyphColor = blendArgb(WHITE_70, Color.WHITE, blend)

        if (size == TileSize.SMALL) {
            val gs = w * 0.44f
            canvas.drawGlyph(Glyph.DETOX, (w - gs) / 2f, (h - gs) / 2f, gs, glyphColor, 0.08f, paint, path)
            if (active && st.blockedToday > 0) {
                textPaint.typeface = fonts.semibold
                textPaint.textSize = spPx(w * 0.16f)
                textPaint.letterSpacing = 0f
                textPaint.color = Color.WHITE
                val s = st.blockedToday.toString()
                val fm = textPaint.fontMetrics
                canvas.drawText(s, w - w * 0.1f - textPaint.measureText(s), w * 0.08f - fm.ascent, textPaint)
            }
            return
        }

        if (size == TileSize.WIDE) {
            val gs = medium * 0.36f
            canvas.drawGlyph(Glyph.DETOX, (medium - gs) / 2f, (h - gs) / 2f - medium * 0.04f, gs, glyphColor, 0.075f, paint, path)

            paint.reset()
            paint.style = Paint.Style.FILL
            paint.color = 0x2EFFFFFF
            canvas.drawRect(medium, pad * 1.5f, medium + fonts.dp(1f), h - pad * 1.5f, paint)

            val rx = medium + pad * 1.5f
            val rw = w - rx - pad
            val hero = when {
                needPerm -> "setup"
                !st.enabled -> "off"
                st.blockedToday > 0 -> st.blockedToday.toString()
                else -> "on"
            }
            val sub1 = when {
                needPerm -> "tap to allow"
                !st.enabled -> "swipe or tap to turn on"
                st.blockedToday > 0 -> "closed · ${DetoxLogic.formatSaved(st.savedMinutesToday())} saved"
                else -> "blocking shorts & reels"
            }
            val sub2 = when {
                !st.enabled || needPerm -> ""
                st.streakDays > 0 -> "${st.streakDays}d streak"
                else -> ""
            }

            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(medium * 0.28f)
            textPaint.letterSpacing = -1f / 56f
            textPaint.color = glyphColor
            val hfm = textPaint.fontMetrics
            val heroY = pad * 1.1f - hfm.ascent
            drawEllipsized(canvas, hero, rx, heroY, rw)

            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.088f)
            textPaint.letterSpacing = 0f
            textPaint.color = Color.WHITE
            val s1fm = textPaint.fontMetrics
            val s1Y = heroY + hfm.descent + medium * 0.02f - s1fm.ascent
            drawEllipsized(canvas, sub1, rx, s1Y, rw)

            if (sub2.isNotEmpty()) {
                textPaint.color = WHITE_70
                textPaint.textSize = spPx(medium * 0.08f)
                val s2fm = textPaint.fontMetrics
                val s2Y = s1Y + s1fm.descent + medium * 0.025f - s2fm.ascent
                drawEllipsized(canvas, sub2, rx, s2Y, rw)
            }
            return
        }

        val showHeroCount = active && st.blockedToday > 0
        if (!showHeroCount) {
            val hint = when {
                needPerm -> "tap to allow"
                !st.enabled -> "off"
                else -> "on"
            }
            val gs = medium * 0.30f
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.082f)
            textPaint.letterSpacing = 0f
            textPaint.color = glyphColor
            val fm = textPaint.fontMetrics
            val gap = medium * 0.045f
            val top = (h - (gs + gap + (fm.descent - fm.ascent))) / 2f - medium * 0.04f
            canvas.drawGlyph(Glyph.DETOX, (w - gs) / 2f, top, gs, glyphColor, 0.08f, paint, path)
            canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, top + gs + gap - fm.ascent, textPaint)
            return
        }

        if (st.streakDays > 0) {
            textPaint.typeface = fonts.semibold
            textPaint.textSize = spPx(medium * 0.075f)
            textPaint.letterSpacing = 0f
            textPaint.color = WHITE_70
            val s = "${st.streakDays}d"
            val fm = textPaint.fontMetrics
            canvas.drawText(s, w - pad - textPaint.measureText(s), pad - fm.ascent, textPaint)
        }

        textPaint.typeface = fonts.light
        textPaint.textSize = spPx(medium * 0.34f)
        textPaint.letterSpacing = -1f / 56f
        textPaint.color = Color.WHITE
        val nfm = textPaint.fontMetrics
        val numY = pad * 0.9f - nfm.ascent
        canvas.drawText(st.blockedToday.toString(), pad, numY, textPaint)

        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.084f)
        textPaint.letterSpacing = 0f
        textPaint.color = WHITE_70
        val bfm = textPaint.fontMetrics
        val sub = "closed · ${DetoxLogic.formatSaved(st.savedMinutesToday())} saved"
        drawEllipsized(canvas, sub, pad, numY + nfm.descent + medium * 0.02f - bfm.ascent, w - pad * 2f)
    }

    private fun drawAssistantFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float) {
        val hub = com.krnl.launcher.ai.AiHub.peek()
        val st = hub?.state?.value
        val agent = hub?.lastAgent.orEmpty()
        val thread = st?.latestThread(agent)
        val running = thread != null && thread.id in st.running
        val last = thread?.lines?.lastOrNull { it.role == 'a' || it.role == 't' }
        if (size == TileSize.SMALL || (!running && last == null)) {
            if (size == TileSize.SMALL) {
                val gs = w * 0.42f
                canvas.drawGlyph(Glyph.MESSAGE, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            } else {
                drawCenteredHint(canvas, Glyph.MESSAGE, if (st?.anyReady == true) "ask me anything" else "tap to set up", medium, w, h)
            }
            return
        }
        val pad = medium * 0.065f
        textPaint.typeface = fonts.semibold
        textPaint.textSize = spPx(medium * 0.075f)
        textPaint.letterSpacing = 0f
        textPaint.color = WHITE_70
        val fm = textPaint.fontMetrics
        val head = if (running) "$agent · working" else agent
        canvas.drawText(head, pad, pad - fm.ascent, textPaint)
        textPaint.typeface = fonts.semilight
        textPaint.textSize = spPx(medium * 0.095f)
        textPaint.color = Color.WHITE
        val body = if (running && last?.role != 'a') (last?.text ?: "thinking") else last?.text.orEmpty()
        val y = pad + (fm.descent - fm.ascent) + medium * 0.03f
        val capReserve = medium * 0.2f
        val bfm = textPaint.fontMetrics
        val lines = ((h - y - capReserve) / (bfm.descent - bfm.ascent)).toInt().coerceIn(1, 4)
        drawWrapped(canvas, body.replace('\n', ' '), pad, y, w - pad * 2f, lines)
    }

    private fun drawCenteredHint(canvas: Canvas, glyph: Glyph, hint: String, medium: Float, w: Float, h: Float) {
        val gs = medium * 0.3f
        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.08f)
        textPaint.letterSpacing = 0f
        textPaint.color = WHITE_70
        val fm = textPaint.fontMetrics
        val gap = medium * 0.04f
        val top = (h - (gs + gap + (fm.descent - fm.ascent))) / 2f - medium * 0.03f
        canvas.drawGlyph(glyph, (w - gs) / 2f, top, gs, Color.WHITE, 0.08f, paint, path)
        canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, top + gs + gap - fm.ascent, textPaint)
    }

    private fun drawTorchFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData, fg: Int) {
        val scale = if (size == TileSize.SMALL) w else medium
        val gs = if (size == TileSize.SMALL) w * 0.42f else medium * 0.34f
        val bars = data.torchMax > 1 && data.torchOn
        val gy = if (bars) (h - gs) / 2f - scale * 0.06f else (h - gs) / 2f
        canvas.drawGlyph(Glyph.TORCH, (w - gs) / 2f, gy, gs, fg, 0.08f, paint, path)
        if (!bars) return
        val n = data.torchMax
        val barW = scale * 0.07f
        val gap = scale * 0.03f
        val barH = scale * 0.035f
        val total = n * barW + (n - 1) * gap
        var x = (w - total) / 2f
        val y = gy + gs + scale * 0.06f
        paint.reset()
        paint.style = Paint.Style.FILL
        for (i in 1..n) {
            paint.color = if (i <= data.torchLevel) fg else (fg and 0x00FFFFFF) or 0x4D000000
            canvas.drawRect(x, y, x + barW, y + barH, paint)
            x += barW + gap
        }
    }

    private fun drawRemindersFace(context: Context, canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData) {
        val nowMs = System.currentTimeMillis()
        val upcoming = ReminderLogic.upcoming(data.reminders, nowMs)
        val overdue = ReminderLogic.overdue(data.reminders, nowMs)
        val shown = (overdue.take(1) + upcoming)
        val next = shown.firstOrNull()
        val h24 = DateFormat.is24HourFormat(context)
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now()
        if (next == null) {
            if (size == TileSize.SMALL) {
                val gs = w * 0.42f
                canvas.drawGlyph(Glyph.BELL, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            } else {
                drawCenteredHint(canvas, Glyph.BELL, "tap to add", medium, w, h)
            }
            return
        }
        if (size == TileSize.SMALL) {
            val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(next.atMs), zone)
            val time = if (h24) "%d:%02d".format(at.hour, at.minute) else "%d:%02d".format((at.hour + 11) % 12 + 1, at.minute)
            val day = ReminderLogic.whenLabel(next.atMs, now, zone, h24).substringBefore(" ·").take(9)
            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(w * 0.26f)
            textPaint.letterSpacing = -1f / 56f
            val tfm = textPaint.fontMetrics
            val th = tfm.descent - tfm.ascent
            val tw = textPaint.measureText(time)
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(w * 0.12f)
            textPaint.letterSpacing = 0f
            val dfm = textPaint.fontMetrics
            val top = (h - (th + dfm.descent - dfm.ascent)) / 2f
            textPaint.color = WHITE_70
            canvas.drawText(day, (w - textPaint.measureText(day)) / 2f, top + th - dfm.ascent, textPaint)
            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(w * 0.26f)
            textPaint.letterSpacing = -1f / 56f
            textPaint.color = Color.WHITE
            canvas.drawText(time, (w - tw) / 2f, top - tfm.ascent, textPaint)
            textPaint.letterSpacing = 0f
            return
        }
        val pad = medium * 0.065f
        val innerW = w - pad * 2f
        val total = data.reminders.size
        if (size == TileSize.WIDE) {
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.085f)
            textPaint.letterSpacing = 0f
            val fm = textPaint.fontMetrics
            val lineH = (fm.descent - fm.ascent) * 1.25f
            var baseY = pad - fm.ascent
            for (r in shown.take(3)) {
                val label = ReminderLogic.whenLabel(r.atMs, now, zone, h24).replace("today · ", "")
                textPaint.typeface = fonts.regular
                textPaint.color = if (r.atMs < nowMs) WHITE_70 else Color.WHITE
                val lw = textPaint.measureText(label)
                canvas.drawText(label, w - pad - lw, baseY, textPaint)
                textPaint.typeface = fonts.semilight
                textPaint.color = Color.WHITE
                drawEllipsized(canvas, r.text, pad, baseY, innerW - lw - medium * 0.06f)
                baseY += lineH
            }
            return
        }
        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.085f)
        textPaint.letterSpacing = 0f
        textPaint.color = WHITE_70
        val lfm = textPaint.fontMetrics
        var countW = 0f
        if (total > 1) {
            val cs = total.toString()
            countW = textPaint.measureText(cs) + medium * 0.05f
            canvas.drawText(cs, w - pad - textPaint.measureText(cs), pad - lfm.ascent, textPaint)
        }
        val label = if (next.atMs < nowMs) "missed · " + ReminderLogic.whenLabel(next.atMs, now, zone, h24).substringAfter("· ") else ReminderLogic.whenLabel(next.atMs, now, zone, h24)
        drawEllipsized(canvas, label, pad, pad - lfm.ascent, innerW - countW)
        textPaint.typeface = fonts.semilight
        textPaint.textSize = spPx(medium * 0.12f)
        textPaint.color = Color.WHITE
        val top = pad + (lfm.descent - lfm.ascent) + medium * 0.03f
        val lineH = textPaint.fontMetrics.let { it.descent - it.ascent }
        val maxLines = ((h - medium * 0.22f - top) / lineH).toInt().coerceIn(1, 4)
        drawWrapped(canvas, next.text, pad, top, innerW, maxLines)
    }

    private fun drawPayFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData) {
        val pad = medium * 0.065f
        if (size == TileSize.SMALL) {
            val gs = w * 0.42f
            canvas.drawGlyph(Glyph.SCAN, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            return
        }
        val leftW = if (size == TileSize.WIDE) medium else w
        if (data.payApp.isBlank()) {
            drawCenteredHint(canvas, Glyph.SCAN, "no upi app", medium, leftW, h)
        } else {
            val gs = medium * 0.36f
            canvas.drawGlyph(Glyph.SCAN, (leftW - gs) / 2f, (h - gs) / 2f - medium * 0.04f, gs, Color.WHITE, 0.075f, paint, path)
        }
        drawTileCaption(canvas, "scan & pay", medium, leftW, h, Color.WHITE)
        if (size == TileSize.WIDE) {
            paint.reset()
            paint.style = Paint.Style.FILL
            paint.color = 0x33FFFFFF
            canvas.drawRect(medium, pad * 1.5f, medium + fonts.dp(1f), h - pad * 1.5f, paint)
            val rowH = h / 2f
            val gs = medium * 0.15f
            textPaint.typeface = fonts.semilight
            textPaint.textSize = spPx(medium * 0.1f)
            textPaint.letterSpacing = 0f
            textPaint.color = Color.WHITE
            val fm = textPaint.fontMetrics
            val rows = listOf(Glyph.SEND to "send money", Glyph.WALLET to "check balance")
            rows.forEachIndexed { i, (g, label) ->
                val cy = rowH * i + rowH / 2f
                val gx = medium + pad * 1.6f
                canvas.drawGlyph(g, gx, cy - gs / 2f, gs, Color.WHITE, 0.09f, paint, path)
                textPaint.typeface = fonts.semilight
                textPaint.color = Color.WHITE
                drawEllipsized(canvas, label, gx + gs + pad, cy - (fm.ascent + fm.descent) / 2f, w - gx - gs - pad * 2f)
            }
            if (data.payLabel.isNotBlank()) {
                textPaint.typeface = fonts.regular
                textPaint.textSize = spPx(medium * 0.075f)
                textPaint.color = WHITE_70
                val lfm = textPaint.fontMetrics
                val label = data.payLabel.lowercase(Locale.getDefault())
                val lw = textPaint.measureText(label).coerceAtMost(medium * 0.5f)
                drawEllipsized(canvas, label, medium - pad - lw, pad - lfm.ascent, lw)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, bmp: android.graphics.Bitmap, left: Float, top: Float, sz: Float) {
        val shape = runCatching { Color.alpha(bmp.getPixel(0, 0)) < 40 }.getOrDefault(true)
        arrowPaint.colorFilter = if (shape) whiteTint else null
        rect.set(left, top, left + sz, top + sz)
        canvas.drawBitmap(bmp, null, rect, arrowPaint)
        arrowPaint.colorFilter = null
    }

    private fun drawNavFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData) {
        val nav = data.nav
        val pad = medium * 0.065f
        if (!nav.active) {
            if (size == TileSize.SMALL) {
                val gs = w * 0.42f
                canvas.drawGlyph(Glyph.NAV, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            } else {
                drawCenteredHint(canvas, Glyph.NAV, "start a trip in maps", medium, w, h)
                drawTileCaption(canvas, "navigation", medium, w, h, Color.WHITE)
            }
            return
        }
        val arrow = nav.arrow
        val headline = nav.title
        val body = nav.text.ifBlank { if (headline.isBlank()) "navigating" else "" }
        if (size == TileSize.SMALL) {
            val asz = w * 0.44f
            if (arrow != null) drawArrow(canvas, arrow, (w - asz) / 2f, h * 0.12f, asz) else canvas.drawGlyph(Glyph.NAV, (w - asz) / 2f, h * 0.12f, asz, Color.WHITE, 0.08f, paint, path)
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(w * 0.13f)
            textPaint.letterSpacing = 0f
            textPaint.color = Color.WHITE
            val fm = textPaint.fontMetrics
            val small = headline.ifBlank { body }
            val clipped = TextUtils.ellipsize(small, textPaint, w - pad * 2f, TextUtils.TruncateAt.END)
            canvas.drawText(clipped, 0, clipped.length, (w - textPaint.measureText(clipped, 0, clipped.length)) / 2f, h - pad - fm.descent, textPaint)
            return
        }
        val wide = size == TileSize.WIDE
        val asz = if (wide) medium * 0.56f else medium * 0.3f
        val textLeft: Float
        var y: Float
        if (wide) {
            val ax = pad * 1.5f
            val ay = (h - asz) / 2f - medium * 0.04f
            if (arrow != null) drawArrow(canvas, arrow, ax, ay, asz) else canvas.drawGlyph(Glyph.NAV, ax, ay, asz, Color.WHITE, 0.08f, paint, path)
            textLeft = ax + asz + pad * 1.5f
            y = pad
        } else {
            if (arrow != null) drawArrow(canvas, arrow, pad, pad, asz) else canvas.drawGlyph(Glyph.NAV, pad, pad, asz, Color.WHITE, 0.08f, paint, path)
            textLeft = pad
            y = pad + asz + medium * 0.03f
        }
        val textW = w - textLeft - pad
        if (headline.isNotBlank()) {
            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(medium * (if (wide) 0.2f else 0.16f))
            textPaint.letterSpacing = -1f / 56f
            textPaint.color = Color.WHITE
            val hfm = textPaint.fontMetrics
            if (wide) {
                drawEllipsized(canvas, headline, textLeft, y - hfm.ascent, textW)
                y += hfm.descent - hfm.ascent
            } else {
                drawEllipsized(canvas, headline, pad + asz + pad, pad + asz / 2f - (hfm.ascent + hfm.descent) / 2f, w - asz - pad * 3f)
            }
            textPaint.letterSpacing = 0f
        }
        textPaint.typeface = if (headline.isBlank()) fonts.semilight else fonts.regular
        textPaint.textSize = spPx(medium * (if (headline.isBlank()) 0.12f else 0.09f))
        textPaint.color = Color.WHITE
        val bfm = textPaint.fontMetrics
        val lineH = bfm.descent - bfm.ascent
        textPaint.textSize = spPx(medium * 0.08f)
        val sfm = textPaint.fontMetrics
        val subReserve = if (nav.sub.isNotBlank()) (sfm.descent - sfm.ascent) + pad * 1.2f else pad
        textPaint.textSize = spPx(medium * (if (headline.isBlank()) 0.12f else 0.09f))
        val maxLines = ((h - subReserve - y) / lineH).toInt().coerceIn(1, 3)
        if (body.isNotBlank()) drawWrapped(canvas, body, textLeft, y, textW, maxLines)
        if (nav.sub.isNotBlank()) {
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.08f)
            textPaint.color = WHITE_70
            drawEllipsized(canvas, nav.sub, textLeft, h - pad - sfm.descent, textW)
        }
    }

    private fun drawWellbeingFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData) {
        val pad = medium * 0.065f
        val total = if (data.screenTimeMs >= 0) compactDuration(data.screenTimeMs) else "–"
        if (size == TileSize.SMALL) {
            if (data.screenTimeMs >= 0) {
                textPaint.typeface = fonts.light
                textPaint.textSize = spPx(medium * 0.2f)
                textPaint.letterSpacing = 0f
                textPaint.color = Color.WHITE
                val tw = textPaint.measureText(total)
                val fm = textPaint.fontMetrics
                canvas.drawText(total, (w - tw) / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
            } else {
                val gs = medium * 0.42f
                canvas.drawGlyph(Glyph.HOURGLASS, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            }
            return
        }
        val colW = if (size == TileSize.WIDE && data.topApps.isNotEmpty()) (w - pad * 2f) / 2f else (w - pad * 2f)
        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(medium * 0.092f)
        textPaint.letterSpacing = 0f
        textPaint.color = Color.WHITE
        val subFm = textPaint.fontMetrics
        val subBaseY = h - pad - medium * 0.02f - subFm.descent
        drawEllipsized(canvas, "screen time today", pad, subBaseY, colW)

        textPaint.typeface = fonts.light
        textPaint.textSize = spPx(medium * if (data.usageAllowed) 0.25f else 0.12f)
        textPaint.letterSpacing = -1f / 56f
        textPaint.color = Color.WHITE
        val bigFm = textPaint.fontMetrics
        val bigBaseY = subBaseY + subFm.ascent - bigFm.descent - medium * 0.015f
        val mainText = if (data.usageAllowed) total else "tap to allow"
        drawEllipsized(canvas, mainText, pad, bigBaseY, colW)
        textPaint.letterSpacing = 0f

        if (size == TileSize.WIDE && data.topApps.isNotEmpty()) {
            val rightStart = pad + colW
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.085f)
            val fm = textPaint.fontMetrics
            val lineH = (fm.descent - fm.ascent) + fonts.dp(2f)
            var baseY = h - pad - fm.descent
            for (i in data.topApps.lastIndex downTo 0) {
                val line = data.topApps[i]
                textPaint.color = Color.WHITE
                val durW = textPaint.measureText(line.duration)
                canvas.drawText(line.duration, w - pad - durW, baseY, textPaint)
                textPaint.color = WHITE_70
                val label = line.label.lowercase(Locale.getDefault())
                drawEllipsized(canvas, label, rightStart, baseY, colW - durW - fonts.dp(4f))
                baseY -= lineH
            }
        }
    }

    private fun drawNotesFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, note: WriteNote?, count: Int) {
        val pad = medium * 0.065f
        if (size == TileSize.SMALL || note == null || note.content.isBlank()) {
            val gs = if (size == TileSize.SMALL) medium * 0.42f else medium * 0.3f
            if (size == TileSize.SMALL) {
                canvas.drawGlyph(Glyph.NOTE, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            } else {
                textPaint.typeface = fonts.regular
                textPaint.textSize = spPx(medium * 0.08f)
                textPaint.letterSpacing = 0f
                textPaint.color = WHITE_70
                val fm = textPaint.fontMetrics
                val txtH = fm.descent - fm.ascent
                val gap = medium * 0.04f
                val totalH = gs + gap + txtH
                val top = (h - totalH) / 2f
                canvas.drawGlyph(Glyph.NOTE, (w - gs) / 2f, top, gs, Color.WHITE, 0.08f, paint, path)
                val hint = "swipe to write"
                val tw = textPaint.measureText(hint)
                canvas.drawText(hint, (w - tw) / 2f, top + gs + gap - fm.ascent, textPaint)
            }
            return
        }

        val innerW = w - pad * 2f
        var countW = 0f
        if (count > 1) {
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.09f)
            textPaint.letterSpacing = 0f
            textPaint.color = WHITE_70
            val cs = count.toString()
            countW = textPaint.measureText(cs) + medium * 0.05f
            val cfm = textPaint.fontMetrics
            canvas.drawText(cs, w - pad - textPaint.measureText(cs), pad - cfm.ascent, textPaint)
        }

        textPaint.typeface = fonts.semibold
        textPaint.textSize = spPx(medium * 0.1f)
        textPaint.letterSpacing = 0f
        textPaint.color = Color.WHITE
        val tfm = textPaint.fontMetrics
        drawEllipsized(canvas, note.title, pad, pad - tfm.ascent, innerW - countW)

        val noteStamp = "${note.id}:${note.updatedAtMs}"
        val body = if (cachedNoteKey.startsWith(noteStamp)) {
            cachedNoteBody
        } else {
            note.content.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).joinToString("\n").also {
                cachedNoteBody = it
            }
        }
        if (body.isNotEmpty()) {
            val bodyTop = pad + (tfm.descent - tfm.ascent) + medium * 0.02f
            val availH = h - medium * 0.2f - bodyTop
            if (availH > 0f) {
                textPaint.typeface = fonts.regular
                textPaint.textSize = spPx(medium * 0.085f)
                textPaint.color = WHITE_70
                val lineH = spPx(medium * 0.11f)
                val maxLines = (availH / lineH).toInt().coerceAtLeast(1)
                val wInt = innerW.toInt().coerceAtLeast(1)
                val key = "$noteStamp:$maxLines:${textPaint.textSize.toInt()}"
                val layout = if (cachedNoteKey == key && cachedNoteWidth == wInt && cachedNoteLayout != null) {
                    cachedNoteLayout!!
                } else {
                    StaticLayout.Builder.obtain(body, 0, body.length, textPaint, wInt)
                        .setMaxLines(maxLines)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .setIncludePad(false)
                        .build().also {
                            cachedNoteKey = key
                            cachedNoteWidth = wInt
                            cachedNoteLayout = it
                        }
                }
                canvas.save()
                canvas.translate(pad, bodyTop)
                layout.draw(canvas)
                canvas.restore()
            }
        }
    }

    private fun drawMusicWaves(canvas: Canvas, w: Float, h: Float, phase: Float, playing: Boolean) {
        val steps = 28
        val dx = w / steps.toFloat()
        val ampScale = if (playing) 1f else 0.28f

        fun drawWaveLayer(baseFrac: Float, ampFrac: Float, freq1: Float, freq2: Float, phaseMul: Float, phaseOff: Float, fillAlpha: Int, strokeAlpha: Int) {
            val baseY = h * baseFrac
            val amp = h * ampFrac * ampScale
            path.rewind()
            path.moveTo(0f, h)
            var firstY = baseY
            for (i in 0..steps) {
                val x = i * dx
                val u = i.toFloat() / steps.toFloat()
                val env = sin(u * PI).toFloat() * 0.55f + 0.45f
                val w1 = sin((u * freq1 * 2.0 * PI) + phase * phaseMul + phaseOff).toFloat()
                val w2 = sin((u * freq2 * 2.0 * PI) - phase * (phaseMul * 1.45f) + phaseOff * 1.7f).toFloat() * 0.52f
                val w3 = sin((u * (freq1 + freq2) * 2.0 * PI) + phase * (phaseMul * 2.1f)).toFloat() * 0.24f
                val y = (baseY + (w1 + w2 + w3) * amp * env).coerceIn(h * 0.22f, h)
                if (i == 0) {
                    firstY = y
                    path.lineTo(0f, y)
                } else {
                    path.lineTo(x, y)
                }
            }
            path.lineTo(w, h)
            path.close()
            paint.reset()
            paint.isAntiAlias = true
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(fillAlpha, 255, 255, 255)
            canvas.drawPath(path, paint)

            if (strokeAlpha > 0) {
                path.rewind()
                path.moveTo(0f, firstY)
                for (i in 1..steps) {
                    val x = i * dx
                    val u = i.toFloat() / steps.toFloat()
                    val env = sin(u * PI).toFloat() * 0.55f + 0.45f
                    val w1 = sin((u * freq1 * 2.0 * PI) + phase * phaseMul + phaseOff).toFloat()
                    val w2 = sin((u * freq2 * 2.0 * PI) - phase * (phaseMul * 1.45f) + phaseOff * 1.7f).toFloat() * 0.52f
                    val w3 = sin((u * (freq1 + freq2) * 2.0 * PI) + phase * (phaseMul * 2.1f)).toFloat() * 0.24f
                    val y = (baseY + (w1 + w2 + w3) * amp * env).coerceIn(h * 0.22f, h)
                    path.lineTo(x, y)
                }
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = fonts.dp(1.5f)
                paint.color = Color.argb(strokeAlpha, 255, 255, 255)
                canvas.drawPath(path, paint)
            }
        }

        drawWaveLayer(0.66f, 0.085f, 1.4f, 2.7f, 1.0f, 0f, 32, 64)
        drawWaveLayer(0.76f, 0.070f, 2.1f, 3.6f, -1.25f, 1.9f, 26, 44)
    }

    private fun drawMusicFace(canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData, wavePhase: Float) {
        val m = data.music
        val pad = medium * 0.065f
        val hasTrack = m.title.isNotBlank()
        if (hasTrack) {
            drawMusicWaves(canvas, w, h, wavePhase, m.isPlaying)
        }
        if (size == TileSize.SMALL || !hasTrack) {
            val g = if (hasTrack) (if (m.isPlaying) Glyph.PAUSE else Glyph.PLAY) else Glyph.MUSIC
            val gs = if (size == TileSize.SMALL) medium * 0.4f else medium * 0.3f
            if (size != TileSize.SMALL && !m.hasPermission) {
                textPaint.typeface = fonts.regular
                textPaint.textSize = spPx(medium * 0.08f)
                textPaint.letterSpacing = 0f
                textPaint.color = WHITE_70
                val fm = textPaint.fontMetrics
                val txtH = fm.descent - fm.ascent
                val gap = medium * 0.04f
                val top = (h - (gs + gap + txtH)) / 2f
                canvas.drawGlyph(g, (w - gs) / 2f, top, gs, Color.WHITE, 0.08f, paint, path)
                val hint = "tap to allow"
                canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, top + gs + gap - fm.ascent, textPaint)
            } else {
                canvas.drawGlyph(g, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            }
            return
        }

        val textMaxW = (w - pad * 2f - medium * 0.06f).toInt().coerceAtLeast(1)
        textPaint.typeface = fonts.semilight
        textPaint.textSize = spPx(medium * 0.12f)
        textPaint.letterSpacing = 0f
        textPaint.color = Color.WHITE
        val key = "${m.title}:${textPaint.textSize.toInt()}"
        val layout = if (cachedMusicKey == key && cachedMusicWidth == textMaxW && cachedMusicLayout != null) {
            cachedMusicLayout!!
        } else {
            StaticLayout.Builder.obtain(m.title, 0, m.title.length, textPaint, textMaxW)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build().also {
                    cachedMusicKey = key
                    cachedMusicWidth = textMaxW
                    cachedMusicLayout = it
                }
        }
        canvas.save()
        canvas.translate(pad, pad)
        layout.draw(canvas)
        canvas.restore()

        if (m.artist.isNotBlank()) {
            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(medium * 0.088f)
            textPaint.color = WHITE_70
            val fm = textPaint.fontMetrics
            val artistY = pad + layout.height + medium * 0.02f - fm.ascent
            drawEllipsized(canvas, m.artist, pad, artistY, textMaxW.toFloat())
        }

        val playGlyph = if (m.isPlaying) Glyph.PAUSE else Glyph.PLAY
        if (size == TileSize.WIDE) {
            val gs = medium * 0.155f
            val step = medium * 0.24f
            val baseX = w - pad - gs - step * 2f
            val topY = h - pad - gs
            canvas.drawGlyph(Glyph.PREV, baseX, topY, gs, Color.WHITE, 0.075f, paint, path)
            canvas.drawGlyph(playGlyph, baseX + step, topY, gs, Color.WHITE, 0.075f, paint, path)
            canvas.drawGlyph(Glyph.NEXT, baseX + step * 2f, topY, gs, Color.WHITE, 0.075f, paint, path)
        } else {
            val gs = medium * 0.15f
            val topY = h - medium * 0.36f
            val slotW = (w - pad * 2f) / 3f
            canvas.drawGlyph(Glyph.PREV, pad + (slotW - gs) / 2f, topY, gs, Color.WHITE, 0.075f, paint, path)
            canvas.drawGlyph(playGlyph, pad + slotW + (slotW - gs) / 2f, topY, gs, Color.WHITE, 0.075f, paint, path)
            canvas.drawGlyph(Glyph.NEXT, pad + slotW * 2f + (slotW - gs) / 2f, topY, gs, Color.WHITE, 0.075f, paint, path)
        }
    }

    private fun drawAlarmFace(context: Context, canvas: Canvas, size: TileSize, medium: Float, w: Float, h: Float, data: WidgetData) {
        val next = data.nextAlarmMs
        if (next <= 0L) {
            val gs = if (size == TileSize.SMALL) w * 0.42f else medium * 0.3f
            if (size == TileSize.SMALL) {
                canvas.drawGlyph(Glyph.ALARM, (w - gs) / 2f, (h - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
            } else {
                textPaint.typeface = fonts.regular
                textPaint.textSize = spPx(medium * 0.08f)
                textPaint.letterSpacing = 0f
                textPaint.color = WHITE_70
                val fm = textPaint.fontMetrics
                val gap = medium * 0.04f
                val top = (h - (gs + gap + (fm.descent - fm.ascent))) / 2f
                canvas.drawGlyph(Glyph.ALARM, (w - gs) / 2f, top, gs, Color.WHITE, 0.08f, paint, path)
                val hint = "no alarm"
                canvas.drawText(hint, (w - textPaint.measureText(hint)) / 2f, top + gs + gap - fm.ascent, textPaint)
            }
            return
        }

        val h24 = DateFormat.is24HourFormat(context)
        if (cachedAlarmMs != next || cachedAlarm24 != h24) {
            cachedAlarmMs = next
            cachedAlarm24 = h24
            val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(next), ZoneId.systemDefault())
            cachedAlarmTime = if (h24) "%d:%02d".format(at.hour, at.minute) else "%d:%02d".format((at.hour + 11) % 12 + 1, at.minute)
            cachedAlarmDay = at.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).lowercase(Locale.getDefault())
        }
        val time = cachedAlarmTime
        val day = cachedAlarmDay
        val scale = if (size == TileSize.SMALL) w else medium
        val pad = scale * 0.065f

        if (size == TileSize.SMALL) {
            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(scale * 0.26f)
            textPaint.letterSpacing = -1f / 56f
            val tfm = textPaint.fontMetrics
            val th = tfm.descent - tfm.ascent
            val tw = textPaint.measureText(time)

            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(scale * 0.13f)
            textPaint.letterSpacing = 0f
            val dfm = textPaint.fontMetrics
            val dh = dfm.descent - dfm.ascent
            val dw = textPaint.measureText(day)

            val top = (h - (th + dh)) / 2f
            textPaint.typeface = fonts.light
            textPaint.textSize = spPx(scale * 0.26f)
            textPaint.letterSpacing = -1f / 56f
            textPaint.color = Color.WHITE
            canvas.drawText(time, (w - tw) / 2f, top - tfm.ascent, textPaint)

            textPaint.typeface = fonts.regular
            textPaint.textSize = spPx(scale * 0.13f)
            textPaint.letterSpacing = 0f
            textPaint.color = WHITE_70
            canvas.drawText(day, (w - dw) / 2f, top + th - dfm.ascent, textPaint)
            return
        }

        val gs = medium * 0.17f
        canvas.drawGlyph(Glyph.ALARM, pad, pad, gs, Color.WHITE, 0.09f, paint, path)
        textPaint.typeface = fonts.light
        textPaint.textSize = spPx(scale * 0.25f)
        textPaint.letterSpacing = -1f / 56f
        textPaint.color = Color.WHITE
        val tfm = textPaint.fontMetrics
        val timeY = pad + gs - tfm.ascent
        drawEllipsized(canvas, time, pad, timeY, w - pad * 2f)

        textPaint.typeface = fonts.regular
        textPaint.textSize = spPx(scale * 0.09f)
        textPaint.letterSpacing = 0f
        textPaint.color = WHITE_70
        val dfm = textPaint.fontMetrics
        drawEllipsized(canvas, day, pad, timeY + tfm.descent - dfm.ascent, w - pad * 2f)
    }
}

class WidgetPickerView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var pinned: Set<String>,
    private val topInsetPx: Int,
    private val bottomInsetPx: Int,
    private var customWidgets: List<CustomWidgetSpec> = emptyList(),
    private val onPick: (WidgetKind) -> Unit,
    private val onPickCustom: (CustomWidgetSpec) -> Unit = {},
    private val onEditCustom: (CustomWidgetSpec) -> Unit = {},
    private val onDeleteCustom: (CustomWidgetSpec) -> Unit = {},
    private val onMakeWithAi: () -> Unit = {}
) : FrameLayout(context) {

    private val subViews = HashMap<WidgetKind, TextView>()
    private val customSubViews = HashMap<String, TextView>()
    private var menuOverlay: FrameLayout? = null
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    init {
        setBackgroundColor(metro.bg)
        isClickable = true
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        render()
    }

    fun updateData(nextPinned: Set<String>, nextCustom: List<CustomWidgetSpec>) {
        val customChanged = nextCustom != customWidgets
        pinned = nextPinned
        customWidgets = nextCustom
        if (customChanged) {
            render()
        } else {
            updatePinned(nextPinned)
        }
    }

    private fun render() {
        scroll.removeAllViews()
        subViews.clear()
        customSubViews.clear()
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val tile = (screenW * 0.2f).toInt()

        val rowsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }

        rowsContainer.addView(TextView(context).apply {
            text = "ADD A TILE"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        rowsContainer.addView(TextView(context).apply {
            text = "widgets"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        rowsContainer.addView(TextView(context).apply {
            text = "AI WIDGETS"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, fonts.dpi(4f))
        })

        val makeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(8f), 0, fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener { onMakeWithAi() }
        }
        val makeSq = FrameLayout(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
        }
        val plusSz = (tile * 0.42f).toInt()
        makeSq.addView(GlyphView(context, Glyph.ADD, Color.WHITE, 0.09f), LayoutParams(plusSz, plusSz, Gravity.CENTER))
        makeRow.addView(makeSq, LinearLayout.LayoutParams(tile, tile))
        val makeCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, 0, 0, 0)
        }
        makeCol.addView(TextView(context).apply {
            text = "make with ai"
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.accent)
            includeFontPadding = false
        })
        makeCol.addView(TextView(context).apply {
            text = "describe any widget and design, ai builds it for start"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            includeFontPadding = false
        })
        makeRow.addView(makeCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        rowsContainer.addView(makeRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        for (spec in customWidgets) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
                isClickable = true
                isLongClickable = true
                attachTilt()
                setOnClickListener { onPickCustom(spec) }
                setOnLongClickListener {
                    showCustomMenu(spec)
                    true
                }
            }
            val preview = CustomWidgetPreviewView(context, fonts, metro, spec)
            row.addView(preview, LinearLayout.LayoutParams(tile, tile))

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(side, 0, 0, 0)
            }
            col.addView(TextView(context).apply {
                text = spec.title
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(metro.fg)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            })
            val sub = TextView(context).apply {
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                includeFontPadding = false
            }
            customSubViews[spec.tileKey] = sub
            col.addView(sub)
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            rowsContainer.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        rowsContainer.addView(TextView(context).apply {
            text = "BUILT-IN"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(18f), 0, fonts.dpi(4f))
        })

        for (kind in WidgetKind.offered) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
                isClickable = true
                attachTilt()
                setOnClickListener { onPick(kind) }
            }
            val sq = FrameLayout(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(metro.accent)
                    if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
                }
            }
            val iconSz = (tile * 0.46f).toInt()
            sq.addView(
                GlyphView(context, glyphFor(kind), Color.WHITE, 0.08f),
                LayoutParams(iconSz, iconSz, Gravity.CENTER)
            )
            row.addView(sq, LinearLayout.LayoutParams(tile, tile))

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(side, 0, 0, 0)
            }
            col.addView(TextView(context).apply {
                text = kind.title
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            val sub = TextView(context).apply {
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                includeFontPadding = false
            }
            subViews[kind] = sub
            col.addView(sub)
            row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            rowsContainer.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        scroll.addView(rowsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updatePinned(pinned)
    }

    fun updatePinned(next: Set<String>) {
        pinned = next
        for (spec in customWidgets) {
            val on = spec.tileKey in pinned
            customSubViews[spec.tileKey]?.apply {
                text = if (on) "on start · tap to remove · hold for options" else "${spec.size.name.lowercase()} · tap to add · hold for options"
                setTextColor(if (on) metro.accent else metro.subtle)
            }
        }
        for (kind in WidgetKind.offered) {
            val on = kind.key in pinned
            subViews[kind]?.apply {
                text = if (on) "on start · tap to remove" else kind.blurb
                setTextColor(if (on) metro.accent else metro.subtle)
            }
        }
    }

    private fun showCustomMenu(spec: CustomWidgetSpec) {
        dismissMenu()
        val wrap = FrameLayout(context).apply {
            setBackgroundColor(SCRIM_40)
            isClickable = true
            setOnClickListener { dismissMenu() }
        }
        val items = listOf(
            "edit with ai" to {
                dismissMenu()
                onEditCustom(spec)
            },
            "delete widget" to {
                dismissMenu()
                onDeleteCustom(spec)
            }
        )
        val sheet = ContextMenuView(context, fonts, metro, items) { dismissMenu() }
        wrap.addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = bottomInsetPx
        })
        menuOverlay = wrap
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun dismissMenu() {
        val m = menuOverlay ?: return
        removeView(m)
        menuOverlay = null
    }
}
