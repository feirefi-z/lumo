package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.LruCache
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import com.krnl.launcher.data.model.AppEntry
import com.krnl.launcher.data.repository.TileIcon
import com.krnl.launcher.data.repository.WidgetData
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.LiveFace
import com.krnl.launcher.domain.LiveTiles
import com.krnl.launcher.domain.PlacedTile
import com.krnl.launcher.domain.StartGrid
import com.krnl.launcher.domain.StartLayout
import com.krnl.launcher.domain.StartTile
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetKind
import com.krnl.launcher.domain.WriteNote
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

const val CORNER_DP = 8f

class StartGeometry(widthPx: Float, val columns: Int) {
    val margin: Float = widthPx * 0.0458f
    val unit: Float = (widthPx - margin * 2f) / (columns + GAP_RATIO * (columns - 1))
    val gap: Float = unit * GAP_RATIO
    fun span(cells: Int): Float = unit * cells + gap * (cells - 1)
    fun at(cell: Int): Float = (unit + gap) * cell

    private companion object {
        const val GAP_RATIO = 0.12f
    }
}

private class CachedTileBitmap(val bmp: Bitmap, val stamp: Long)

private class TileVariant(val bmp: Bitmap, val base: Bitmap, val baseGen: Int, val sc: Float, val alphaInt: Int)

private class TileVisual(val key: String, x: Float, y: Float) {
    val ax = FloatAnim(x)
    val ay = FloatAnim(y)
    val scale = FloatAnim(1f)
    val alpha = FloatAnim(1f)
    val turn = FloatAnim(0f)
    val tilt = TiltAnim()
    var app: AppEntry? = null
    var face: LiveFace? = null
    var widgetKind: WidgetKind? = null
    var clippedLabel: CharSequence = ""
    var labelMaxW: Float = -1f
    var labelTextSize: Float = -1f
}

private class GhostTile(
    val placed: PlacedTile,
    val app: AppEntry?,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    startMs: Long
) {
    val progress = FloatAnim(0f).apply { animateTo(1f, 420L, startMs, MetroExit) }
}

enum class MusicAction { PREV, TOGGLE, NEXT, OPEN }

enum class PayTap { SCAN, SEND, BALANCE }

class StartView(
    context: Context,
    private val fonts: MetroFonts,
    private val peekIcon: (AppEntry) -> TileIcon?,
    private val loadIconAsync: (AppEntry, (TileIcon?) -> Unit) -> Unit
) : View(context) {

    var onTap: ((StartTile, AppEntry?) -> Unit)? = null
    var onCustomTap: ((StartTile, Float, Float, Float, Float) -> Unit)? = null
    var onMusicAction: ((MusicAction) -> Unit)? = null
    var onSwipeNotes: ((StartTile) -> Unit)? = null
    var onSwipeDetox: (() -> Unit)? = null
    var onTorchLevel: ((Int) -> Unit)? = null
    var onPayTap: ((PayTap) -> Unit)? = null
    var onEdit: ((String?) -> Unit)? = null
    var onUnpin: ((String) -> Unit)? = null
    var onResize: ((String) -> Unit)? = null
    var onMore: ((String) -> Unit)? = null
    var onMove: ((String, Int) -> Unit)? = null
    var onBackgroundLongPress: (() -> Unit)? = null
    var onDragShift: (() -> Unit)? = null

    private var metro: Metro = metroFor("cobalt", false)
    private var tiles: List<Pair<StartTile, AppEntry?>> = emptyList()
    private var appsByKey: Map<String, AppEntry?> = emptyMap()
    private var columns: Int = 4
    private var grid: StartGrid = StartGrid(emptyList(), 4, 0)
    private var editKey: String? = null
    private var exiting: Boolean = false
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var widgetData: WidgetData = WidgetData()
    private var latestNote: WriteNote? = null
    private var customWidgets: Map<String, CustomWidgetSpec> = emptyMap()
    private var hasCustomClock: Boolean = false
    private var noteCount: Int = 0
    private var resumed: Boolean = false
    private var hasClockTile: Boolean = false
    private var hasRemindersTile: Boolean = false
    private var pagerBusy: Boolean = false
    private var today: LocalDate = LocalDate.now()

    private var geo = StartGeometry(1080f, 4)
    private var contentHeight = 0f
    private var scrollOffset = 0f

    private val visuals = HashMap<String, TileVisual>(48)
    private val ghosts = ArrayList<GhostTile>(4)
    private val torchAnim = FloatAnim(0f)
    private val detoxBlendAnim = FloatAnim(0f)
    private var detoxLastActive: Boolean? = null

    private val drawer = TileTextDrawer(fonts)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fastBlitPaint = Paint()
    private val tiltBlitPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val solidPaint = Paint()
    private val fadePaint = Paint()
    private val camera = Camera()
    private val matrix3d = Matrix()
    private val dstRect = RectF()
    private val clipBoundsRect = Rect()
    private val tileCanvas = Canvas()
    private var fadeFilterBg = 0
    private val fadeFilters = arrayOfNulls<LightingColorFilter>(32)
    private var clockTileKey: String? = null
    private var hasMusicTile: Boolean = false
    private var musicWavePhase: Float = 0f
    private var musicWaveStep: Int = 0
    private var lastWaveMs: Long = 0L
    private val failedIcons = HashSet<String>(8)
    private var occupiedCells: Array<BooleanArray> = emptyArray()
    private val tileCache = object : LruCache<String, CachedTileBitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: CachedTileBitmap): Int = value.bmp.byteCount
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: CachedTileBitmap, newValue: CachedTileBitmap?) {
            if (newValue == null || oldValue.bmp !== newValue.bmp) {
                if (!oldValue.bmp.isRecycled) oldValue.bmp.recycle()
            }
        }
    }

    fun trimRenderCache() {
        mainHandler.removeCallbacks(musicWaveTick)
        clearVariants()
        tileCache.evictAll()
    }

    private fun clearVariants() {
        for (v in variants.values) if (!v.bmp.isRecycled) v.bmp.recycle()
        variants.clear()
    }

    private fun variantFor(key: String, base: Bitmap, sc: Float, alphaInt: Int): Bitmap {
        val gen = base.generationId
        val v = variants[key]
        if (v != null && v.base === base && v.baseGen == gen && v.sc == sc && v.alphaInt == alphaInt && !v.bmp.isRecycled) return v.bmp
        val vw = (base.width * sc).roundToInt().coerceAtLeast(1)
        val vh = (base.height * sc).roundToInt().coerceAtLeast(1)
        val bmp = if (v != null && !v.bmp.isRecycled && v.bmp.width == vw && v.bmp.height == vh) {
            v.bmp
        } else {
            if (v != null && !v.bmp.isRecycled) v.bmp.recycle()
            Bitmap.createBitmap(vw, vh, Bitmap.Config.RGB_565)
        }
        variantCanvas.setBitmap(bmp)
        variantCanvas.drawColor(metro.bg)
        variantRect.set(0f, 0f, vw.toFloat(), vh.toFloat())
        variantPaint.colorFilter = if (alphaInt < 252) fadeFilterFor(alphaInt) else null
        variantCanvas.drawBitmap(base, null, variantRect, variantPaint)
        variantPaint.colorFilter = null
        variantCanvas.setBitmap(null)
        variants[key] = TileVariant(bmp, base, base.generationId, sc, alphaInt)
        return bmp
    }

    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var velocityTracker: VelocityTracker? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var downTileKey: String? = null
    private var downTileIndex: Int = -1
    private var downBadge: Int = 0
    private var dragKey: String? = null
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var dragScroll0 = 0f
    private var dragTarget = -1
    private var dragCell = Long.MIN_VALUE
    private var dragPreview: StartGrid? = null
    private var dragEdgeSpeed = 0f
    private var dragScrolling = false
    private var lastDragTickMs = 0L
    private val variants = HashMap<String, TileVariant>(32)
    private val variantCanvas = Canvas()
    private val variantPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val variantRect = RectF()
    private var scrolling = false
    private var swipingNotes = false
    private var notesSwipeDx = 0f
    private var slidingTorch = false
    private var torchStartLevel = 1
    private var torchLastLevel = 1
    private var longPressed = false

    private val clockTick = object : Runnable {
        override fun run() {
            if (!resumed || (!hasClockTile && !hasCustomClock) || !isAttachedToWindow) return
            today = LocalDate.now()
            invalidate()
            val now = System.currentTimeMillis()
            mainHandler.postDelayed(this, (1000L - now % 1000L).coerceAtLeast(16L))
        }
    }

    fun setPagerBusy(busy: Boolean) {
        if (pagerBusy == busy) return
        pagerBusy = busy
        if (busy) {
            mainHandler.removeCallbacks(musicWaveTick)
        } else {
            updateMusicWaveSchedule()
        }
    }

    private val musicWaveTick = object : Runnable {
        override fun run() {
            if (!resumed || pagerBusy || exiting || !hasMusicTile || !widgetData.music.isPlaying || widgetData.music.title.isBlank() || !isAttachedToWindow) return
            val now = SystemClock.uptimeMillis()
            if (!scrolling && scroller.isFinished && dragKey == null && !exiting) {
                val dt = if (lastWaveMs == 0L) 33L else (now - lastWaveMs).coerceIn(16L, 80L)
                lastWaveMs = now
                musicWavePhase = (musicWavePhase + dt * 0.0026f) % (Math.PI.toFloat() * 200f)
                musicWaveStep++
                invalidate()
            }
            mainHandler.postDelayed(this, 33L)
        }
    }

    private fun updateMusicWaveSchedule() {
        mainHandler.removeCallbacks(musicWaveTick)
        lastWaveMs = 0L
        if (resumed && hasMusicTile && widgetData.music.isPlaying && widgetData.music.title.isNotBlank() && isAttachedToWindow) {
            postInvalidateOnAnimation()
        }
    }

    private val longPressRunnable = Runnable {
        if (scrolling || swipingNotes || slidingTorch || downBadge != 0) return@Runnable
        longPressed = true
        val key = downTileKey
        if (key != null) {
            visuals[key]?.tilt?.release()
            onEdit?.invoke(key)
            dragKey = key
            dragOffsetX = 0f
            dragOffsetY = 0f
            dragScroll0 = scrollOffset
            dragTarget = tiles.indexOfFirst { it.first.key == key }
            dragCell = Long.MIN_VALUE
            dragPreview = null
            parent?.requestDisallowInterceptTouchEvent(true)
            invalidate()
        } else if (editKey == null) {
            onBackgroundLongPress?.invoke()
        }
    }

    fun setInsets(top: Int, bottom: Int) {
        if (topInsetPx == top && bottomInsetPx == bottom) return
        topInsetPx = top
        bottomInsetPx = bottom
        syncLayoutPositions(animate = false)
        invalidate()
    }

    fun setTheme(m: Metro) {
        if (metro == m) return
        metro = m
        invalidate()
    }

    fun setResumed(active: Boolean) {
        resumed = active
        today = LocalDate.now()
        mainHandler.removeCallbacks(clockTick)
        if (active && (hasClockTile || hasCustomClock) && isAttachedToWindow) {
            mainHandler.post(clockTick)
        }
        updateMusicWaveSchedule()
        invalidate()
    }

    fun setWidgetState(data: WidgetData, note: WriteNote?, count: Int) {
        val torchTarget = if (data.torchOn) 1f else 0f
        if (torchTarget != torchAnim.target) {
            torchAnim.animateTo(torchTarget, 180L)
        }
        widgetData = data
        latestNote = note
        noteCount = count
        updateMusicWaveSchedule()
        invalidate()
    }

    fun setCustomWidgets(list: List<CustomWidgetSpec>) {
        customWidgets = list.associateBy { it.tileKey }
        hasCustomClock = tiles.any { (customWidgets[it.first.key]?.clockSeconds ?: 0) > 0 }
        mainHandler.removeCallbacks(clockTick)
        if (resumed && (hasClockTile || hasCustomClock) && isAttachedToWindow) {
            mainHandler.post(clockTick)
        }
        invalidate()
    }

    fun notifyDetoxChanged() {
        syncDetoxAnim(animate = true)
        invalidate()
    }

    fun tileCenter(key: String): Pair<Float, Float>? {
        val p = grid.placed.firstOrNull { it.tile.key == key } ?: return null
        val vis = visuals[key]
        val w = geo.span(p.tile.size.w)
        val h = geo.span(p.tile.size.h)
        val cx = (vis?.ax?.value ?: (geo.margin + geo.at(p.col))) + w / 2f
        val cy = (vis?.ay?.value ?: (topInsetPx + geo.margin + geo.at(p.row))) - scrollOffset + h / 2f
        return cx to cy
    }

    private fun syncDetoxAnim(animate: Boolean) {
        val active = com.krnl.launcher.detox.DetoxHub.peek()?.state?.value?.isActivelyProtecting == true
        val prev = detoxLastActive
        detoxLastActive = active
        val target = if (active) 1f else 0f
        if (!animate || prev == null) {
            detoxBlendAnim.snap(target)
            return
        }
        if (prev != active) {
            detoxBlendAnim.animateTo(target, 280L, SystemClock.uptimeMillis(), MetroEase)
        }
    }

    fun setTiles(nextTiles: List<Pair<StartTile, AppEntry?>>, cols: Int) {
        val prevGrid = grid
        val prevApps = appsByKey
        val prevCols = columns
        tiles = nextTiles
        columns = cols
        appsByKey = nextTiles.associate { it.first.key to it.second }
        grid = StartLayout.place(nextTiles.map { it.first }, cols)
        clockTileKey = nextTiles.firstOrNull { it.second != null && LiveTiles.faceFor(it.second!!.packageName) == LiveFace.CLOCK }?.first?.key
        hasClockTile = clockTileKey != null
        hasCustomClock = nextTiles.any { (customWidgets[it.first.key]?.clockSeconds ?: 0) > 0 }
        hasMusicTile = nextTiles.any { it.first.key == WidgetKind.MUSIC.key }
        if (detoxLastActive == null && nextTiles.any { it.first.key == WidgetKind.DETOX.key }) syncDetoxAnim(animate = false)
        hasRemindersTile = nextTiles.any { it.first.key == WidgetKind.REMINDERS.key }
        val occ = Array(grid.rows) { BooleanArray(cols) }
        for (p in grid.placed) {
            for (ry in p.row until (p.row + p.tile.size.h).coerceAtMost(grid.rows)) {
                val rowArr = occ[ry]
                for (cx in p.col until (p.col + p.tile.size.w).coerceAtMost(cols)) rowArr[cx] = true
            }
        }
        occupiedCells = occ

        val nowKeys = grid.placed.mapTo(HashSet()) { it.tile.key }
        if (prevGrid.placed.isNotEmpty() && nowKeys.isNotEmpty() && prevCols == cols && width > 0) {
            val gone = prevGrid.placed.filter { it.tile.key !in nowKeys }
            if (gone.size in 1..4) {
                val nowMs = SystemClock.uptimeMillis()
                for (p in gone) {
                    ghosts.add(
                        GhostTile(
                            p,
                            prevApps[p.tile.key],
                            geo.margin + geo.at(p.col),
                            topInsetPx + geo.margin + geo.at(p.row),
                            geo.span(p.tile.size.w),
                            geo.span(p.tile.size.h),
                            nowMs
                        )
                    )
                }
            }
        }
        visuals.keys.retainAll(nowKeys)
        val stale = variants.keys.filter { it !in nowKeys }
        for (k in stale) variants.remove(k)?.bmp?.let { if (!it.isRecycled) it.recycle() }
        syncLayoutPositions(animate = prevGrid.placed.isNotEmpty() && width > 0)

        mainHandler.removeCallbacks(clockTick)
        if (resumed && (hasClockTile || hasCustomClock) && isAttachedToWindow) mainHandler.post(clockTick)
        updateMusicWaveSchedule()
        failedIcons.clear()
        invalidate()
    }

    fun setEditKey(key: String?) {
        if (editKey == key) return
        editKey = key
        val editing = key != null
        val nowMs = SystemClock.uptimeMillis()
        for (p in grid.placed) {
            val vis = visuals[p.tile.key] ?: continue
            val sel = p.tile.key == key
            val ts = when {
                !editing -> 1f
                sel -> 1.04f
                else -> 0.9f
            }
            val ta = if (editing && !sel) 0.55f else 1f
            vis.scale.animateTo(ts, 220L, nowMs, MetroEase)
            vis.alpha.animateTo(ta, 220L, nowMs, null)
        }
        if (!editing) clearVariants()
        invalidate()
    }

    fun startExitTurnstile() {
        exiting = true
        mainHandler.removeCallbacks(musicWaveTick)
        val nowMs = SystemClock.uptimeMillis()
        for (p in grid.placed) {
            val vis = visuals[p.tile.key] ?: continue
            val order = p.row * columns + p.col
            val delay = (order * 12L).coerceAtMost(150L)
            vis.turn.animateTo(1f, 170L, nowMs, MetroExit, delay)
        }
        invalidate()
    }

    fun startEnterTurnstile() {
        exiting = false
        val nowMs = SystemClock.uptimeMillis()
        for (p in grid.placed) {
            val vis = visuals[p.tile.key] ?: continue
            val order = p.row * columns + p.col
            val delay = (order * 12L).coerceAtMost(150L)
            vis.turn.snap(1f)
            vis.turn.animateTo(0f, 260L, nowMs, MetroEase, delay)
        }
        updateMusicWaveSchedule()
        invalidate()
    }

    fun revealBottom() {
        mainHandler.postDelayed({
            val max = maxScrollY()
            val dy = (max - scrollOffset).roundToInt()
            if (dy > 0) {
                scroller.abortAnimation()
                scroller.startScroll(0, scrollOffset.roundToInt(), 0, dy, 320)
                postInvalidateOnAnimation()
            }
        }, 160L)
    }

    fun resetScroll() {
        scroller.abortAnimation()
        scrollOffset = 0f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (resumed && hasClockTile) mainHandler.post(clockTick)
        updateMusicWaveSchedule()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(clockTick)
        mainHandler.removeCallbacks(musicWaveTick)
        mainHandler.removeCallbacks(longPressRunnable)
        removeCallbacks(dragScrollTick)
        dragScrolling = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            syncLayoutPositions(animate = false)
            invalidate()
        }
    }

    private fun syncLayoutPositions(animate: Boolean) {
        if (width <= 0) return
        geo = StartGeometry(width.toFloat(), columns)
        val gridBottom = topInsetPx + geo.margin + if (grid.rows > 0) geo.span(grid.rows) else 0f
        contentHeight = gridBottom + bottomInsetPx + geo.margin * 2f
        scrollOffset = scrollOffset.coerceIn(0f, maxScrollY())

        val nowMs = SystemClock.uptimeMillis()
        val editing = editKey != null
        for (p in grid.placed) {
            val tx = geo.margin + geo.at(p.col)
            val ty = topInsetPx + geo.margin + geo.at(p.row)
            val app = appsByKey[p.tile.key]
            val existing = visuals[p.tile.key]
            val v = if (existing == null) {
                val created = TileVisual(p.tile.key, tx, ty)
                val sel = p.tile.key == editKey
                created.scale.snap(if (!editing) 1f else if (sel) 1.04f else 0.9f)
                created.alpha.snap(if (editing && !sel) 0.55f else 1f)
                visuals[p.tile.key] = created
                created
            } else {
                if (animate) {
                    existing.ax.animateTo(tx, 340L, nowMs, MetroEase)
                    existing.ay.animateTo(ty, 340L, nowMs, MetroEase)
                } else {
                    existing.ax.snap(tx)
                    existing.ay.snap(ty)
                }
                existing
            }
            v.app = app
            v.face = app?.let { LiveTiles.faceFor(it.packageName) }
            v.widgetKind = if (app == null) WidgetKind.of(p.tile.key) else null
            v.labelMaxW = -1f
        }
    }

    private fun maxScrollY(): Float = (contentHeight - height).coerceAtLeast(0f)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollOffset = scroller.currY.toFloat().coerceIn(0f, maxScrollY())
            postInvalidateOnAnimation()
        }
    }

    override fun isOpaque(): Boolean = true

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val nowMs = SystemClock.uptimeMillis()
        var animating = torchAnim.step(nowMs)
        if (detoxBlendAnim.step(nowMs)) animating = true
        if (!scroller.isFinished) animating = true

        val wallNowMs = if (hasClockTile || hasRemindersTile || hasCustomClock) System.currentTimeMillis() else 0L
        canvas.getClipBounds(clipBoundsRect)
        val viewTop = scrollOffset + clipBoundsRect.top - geo.margin
        val viewBottom = scrollOffset + clipBoundsRect.bottom + geo.margin

        for (i in grid.placed.indices) {
            val p = grid.placed[i]
            val vis = visuals[p.tile.key] ?: continue
            if (vis.ax.step(nowMs)) animating = true
            if (vis.ay.step(nowMs)) animating = true
            if (vis.scale.step(nowMs)) animating = true
            if (vis.alpha.step(nowMs)) animating = true
            if (vis.turn.step(nowMs)) animating = true
            if (vis.tilt.step(nowMs)) animating = true
        }

        if (resumed && !pagerBusy && !exiting && hasMusicTile && widgetData.music.isPlaying && widgetData.music.title.isNotBlank() && !scrolling && scroller.isFinished && dragKey == null) {
            val dt = if (lastWaveMs == 0L) 16L else (nowMs - lastWaveMs).coerceIn(8L, 64L)
            if (dt >= 16L) {
                lastWaveMs = nowMs
                musicWavePhase = (musicWavePhase + dt * 0.0026f) % (Math.PI.toFloat() * 200f)
                musicWaveStep++
            }
            animating = true
        }

        solidPaint.color = metro.bg
        canvas.drawRect(clipBoundsRect, solidPaint)

        var selectedIdx = -1
        var draggingIdx = -1

        for (i in grid.placed.indices) {
            val p = grid.placed[i]
            val k = p.tile.key
            val vis = visuals[k] ?: continue
            if (k == dragKey) {
                draggingIdx = i
                continue
            }
            if (k == editKey) {
                selectedIdx = i
                continue
            }
            drawPlacedTile(canvas, p, vis, false, false, viewTop, viewBottom, wallNowMs)
        }

        if (selectedIdx >= 0 && selectedIdx != draggingIdx) {
            val p = grid.placed[selectedIdx]
            visuals[p.tile.key]?.let { vis ->
                drawPlacedTile(canvas, p, vis, true, false, viewTop, viewBottom, wallNowMs)
            }
        }

        if (draggingIdx >= 0) {
            val p = grid.placed[draggingIdx]
            visuals[p.tile.key]?.let { vis ->
                drawPlacedTile(canvas, p, vis, p.tile.key == editKey, true, viewTop, viewBottom, wallNowMs)
            }
        }

        val gIter = ghosts.iterator()
        while (gIter.hasNext()) {
            val g = gIter.next()
            val active = g.progress.step(nowMs)
            val v = g.progress.value
            if (g.y + g.h >= viewTop && g.y <= viewBottom && v < 1f) {
                val sx = g.x
                val sy = g.y - scrollOffset
                val a = ((1f - v) * 255f).toInt().coerceIn(0, 255)
                if (a > 0) {
                    canvas.save()
                    canvas.concat3D(
                        camera, matrix3d,
                        sx + g.w / 2f, sy + g.h / 2f,
                        rotY = 50f * v,
                        rotZ = -14f * v,
                        scale = 1f - 0.7f * v,
                        cameraZ = -8f * fonts.density
                    )
                    canvas.translate(sx, sy)
                    drawTileContent(canvas, g.placed.tile, g.app, g.app?.let { LiveTiles.faceFor(it.packageName) }, if (g.app == null) WidgetKind.of(g.placed.tile.key) else null, null, g.w, g.h, wallNowMs)
                    if (a < 255) {
                        fadePaint.color = Color.argb(255 - a, Color.red(metro.bg), Color.green(metro.bg), Color.blue(metro.bg))
                        canvas.drawRect(0f, 0f, g.w, g.h, fadePaint)
                    }
                    canvas.restore()
                }
            }
            if (!active) gIter.remove() else animating = true
        }

        if (animating) postInvalidateOnAnimation()
    }

    private fun drawBackgroundGapsOnly(canvas: Canvas) {
        solidPaint.color = metro.bg
        val w = width.toFloat()
        val h = height.toFloat()
        val m = geo.margin
        val gridTop = topInsetPx + m - scrollOffset
        val gridBottom = gridTop + geo.span(grid.rows)

        if (gridTop > 0f) canvas.drawRect(0f, 0f, w, gridTop.coerceAtMost(h), solidPaint)
        if (gridBottom < h) canvas.drawRect(0f, gridBottom.coerceAtLeast(0f), w, h, solidPaint)

        val visTop = gridTop.coerceAtLeast(0f)
        val visBot = gridBottom.coerceAtMost(h)
        if (visBot <= visTop) return

        val visLeft = clipBoundsRect.left.toFloat()
        val visRight = clipBoundsRect.right.toFloat()
        if (visLeft < m) canvas.drawRect(visLeft, visTop, m.coerceAtMost(visRight), visBot, solidPaint)
        if (visRight > w - m) canvas.drawRect((w - m).coerceAtLeast(visLeft), visTop, visRight, visBot, solidPaint)

        val step = geo.unit + geo.gap
        val firstRow = (((visTop - gridTop) / step).toInt()).coerceIn(0, grid.rows)
        val lastRow = (((visBot - gridTop) / step).toInt() + 1).coerceIn(0, grid.rows)
        val firstCol = (((visLeft - m) / step).toInt()).coerceIn(0, columns)
        val lastCol = (((visRight - m) / step).toInt() + 1).coerceIn(0, columns)

        for (r in firstRow until lastRow) {
            val ry = gridTop + geo.at(r)
            if (r + 1 < grid.rows) {
                canvas.drawRect(m.coerceAtLeast(visLeft), ry + geo.unit, (w - m).coerceAtMost(visRight), ry + step, solidPaint)
            }
            val occRow = occupiedCells[r]
            for (c in firstCol until lastCol) {
                val cx = m + geo.at(c)
                if (c + 1 < columns) {
                    canvas.drawRect(cx + geo.unit, ry, cx + step, ry + geo.unit, solidPaint)
                }
                if (!occRow[c]) {
                    canvas.drawRect(cx, ry, cx + geo.unit, ry + geo.unit, solidPaint)
                }
            }
        }
    }

    private fun drawPlacedTile(
        canvas: Canvas,
        placed: PlacedTile,
        vis: TileVisual,
        selected: Boolean,
        dragging: Boolean,
        viewTop: Float,
        viewBottom: Float,
        wallNowMs: Long
    ) {
        val tile = placed.tile
        val w = geo.span(tile.size.w)
        val h = geo.span(tile.size.h)
        val rawX = vis.ax.value + if (dragging) dragOffsetX else 0f
        val rawY = vis.ay.value + if (dragging) dragOffsetY + scrollOffset - dragScroll0 else 0f
        if (!dragging && (rawY + h < viewTop || rawY > viewBottom || rawX + w < clipBoundsRect.left || rawX > clipBoundsRect.right)) return

        val sx = if (dragging || vis.ax.active) rawX else rawX.roundToInt().toFloat()
        val sy = if (dragging || vis.ay.active) (rawY - scrollOffset) else (rawY - scrollOffset).roundToInt().toFloat()
        val turn = vis.turn.value
        val turnAlpha = 1f - turn * turn
        val totalAlpha = (vis.alpha.value * turnAlpha).coerceIn(0f, 1f)
        if (totalAlpha <= 0.005f) return

        val app = vis.app
        if (app == null && vis.widgetKind == null && !customWidgets.containsKey(tile.key)) return

        val sc = vis.scale.value
        val useFilter = !vis.tilt.isIdentity
        val alphaInt = (totalAlpha * 255f).toInt()
        val badges = selected && !dragging
        val fast = turn == 0f && vis.tilt.isIdentity && !vis.scale.active && !vis.alpha.active && (sc != 1f || alphaInt < 252)

        if (fast) {
            val base = ensureCachedBitmap(tile, app, vis.face, vis.widgetKind, vis, w, h, wallNowMs)
            val vb = variantFor(tile.key, base, sc, alphaInt)
            val vx = (sx + w / 2f - vb.width / 2f).roundToInt().toFloat()
            val vy = (sy + h / 2f - vb.height / 2f).roundToInt().toFloat()
            fastBlitPaint.alpha = 255
            fastBlitPaint.colorFilter = null
            canvas.drawBitmap(vb, vx, vy, fastBlitPaint)
            if (!badges) return
        }

        canvas.save()
        if (turn > 0f) {
            canvas.concat3D(camera, matrix3d, sx, sy + h / 2f, rotY = -82f * turn, cameraZ = -6f * fonts.density)
        }
        if (sc != 1f) {
            canvas.scale(sc, sc, sx + w / 2f, sy + h / 2f)
        }
        if (!vis.tilt.isIdentity) {
            canvas.concat3D(
                camera, matrix3d,
                sx + w / 2f, sy + h / 2f,
                rotX = vis.tilt.rx.value,
                rotY = vis.tilt.ry.value,
                scale = vis.tilt.sc.value,
                cameraZ = -9f * fonts.density
            )
        }

        canvas.translate(sx, sy)
        if (!fast) drawCachedTile(canvas, tile, app, vis.face, vis.widgetKind, vis, w, h, wallNowMs, useFilter, alphaInt)

        if (badges) {
            val badgeSize = fonts.dp(30f)
            val badgeOffset = fonts.dp(3f)
            drawer.paint.reset()
            canvas.drawRoundGlyph(Glyph.UNPIN, w - badgeOffset, badgeOffset, badgeSize, metro.fg, metro.bg, drawer.paint, drawer.path)
            canvas.drawRoundGlyph(
                Glyph.RESIZE, w - badgeOffset, h - badgeOffset, badgeSize, metro.fg, metro.bg, drawer.paint, drawer.path,
                rotationDeg = if (tile.size == TileSize.SMALL) 0f else 180f
            )
            canvas.drawRoundGlyph(Glyph.MORE, badgeOffset, h - badgeOffset, badgeSize, metro.fg, metro.bg, drawer.paint, drawer.path)
        }
        canvas.restore()
    }

    private fun ensureCachedBitmap(
        tile: StartTile,
        app: AppEntry?,
        face: LiveFace?,
        widgetKind: WidgetKind?,
        vis: TileVisual,
        w: Float,
        h: Float,
        wallNowMs: Long
    ): Bitmap {
        val bw = w.roundToInt().coerceAtLeast(1)
        val bh = h.roundToInt().coerceAtLeast(1)
        val cached = tileCache.get(tile.key)
        val icon = if (app != null) {
            val p = peekIcon(app)
            if (p == null && app.key !in failedIcons) {
                loadIconAsync(app) { loaded ->
                    if (loaded == null) {
                        failedIcons.add(app.key)
                    } else {
                        invalidate()
                    }
                }
            }
            p
        } else {
            null
        }
        if (app != null && icon == null && face == null && cached != null && !cached.bmp.isRecycled && cached.bmp.width == bw && cached.bmp.height == bh) {
            return cached.bmp
        }
        var stamp = (bw.toLong() shl 48) xor (bh.toLong() shl 32) xor metro.accent.toLong() xor (if (metro.appColors) 1L else 0L) xor (if (metro.rounded) 2L else 0L) xor (metro.bg.toLong() shl 8)
        if (app != null) {
            stamp = stamp * 31L + (icon?.color ?: 0)
            stamp = stamp * 31L + (if (icon != null) System.identityHashCode(icon.bitmap) else 0)
            stamp = stamp * 31L + app.label.hashCode()
            when (face) {
                LiveFace.CLOCK -> stamp = stamp * 31L + (wallNowMs / 1000L)
                LiveFace.CALENDAR -> stamp = stamp * 31L + today.toEpochDay()
                null -> Unit
            }
        } else if (widgetKind != null) {
            stamp = stamp * 31L + widgetKind.ordinal
            when (widgetKind) {
                WidgetKind.WELLBEING -> {
                    stamp = stamp * 31L + widgetData.screenTimeMs
                    stamp = stamp * 31L + (if (widgetData.usageAllowed) 1 else 0)
                    stamp = stamp * 31L + widgetData.topApps.hashCode()
                }
                WidgetKind.NOTES -> {
                    stamp = stamp * 31L + (latestNote?.id?.hashCode() ?: 0)
                    stamp = stamp * 31L + (latestNote?.updatedAtMs ?: 0L)
                    stamp = stamp * 31L + noteCount
                }
                WidgetKind.MUSIC -> {
                    stamp = stamp * 31L + widgetData.music.hashCode()
                    stamp = stamp * 31L + musicWaveStep
                }
                WidgetKind.ALARM -> stamp = stamp * 31L + widgetData.nextAlarmMs
                WidgetKind.TORCH -> {
                    stamp = stamp * 31L + (if (widgetData.torchOn) 1 else 0)
                    stamp = stamp * 31L + (torchAnim.value * 255f).toInt()
                    stamp = stamp * 31L + widgetData.torchLevel * 7 + widgetData.torchMax
                }
                WidgetKind.REMINDERS -> {
                    stamp = stamp * 31L + widgetData.reminders.hashCode()
                    stamp = stamp * 31L + (wallNowMs / 60_000L)
                }
                WidgetKind.PAY -> {
                    stamp = stamp * 31L + widgetData.payApp.hashCode()
                    stamp = stamp * 31L + widgetData.payLabel.hashCode()
                }
                WidgetKind.ASSISTANT -> {
                    val hub = com.krnl.launcher.ai.AiHub.peek()
                    val st = hub?.state?.value
                    val agent = hub?.lastAgent.orEmpty()
                    val thread = st?.latestThread(agent)
                    stamp = stamp * 31L + agent.hashCode()
                    stamp = stamp * 31L + (thread?.id?.hashCode() ?: 0)
                    stamp = stamp * 31L + (if (thread != null && thread.id in st.running) 1 else 0)
                    stamp = stamp * 31L + (thread?.lines?.lastOrNull()?.hashCode() ?: 0)
                    stamp = stamp * 31L + (if (st?.anyReady == true) 1 else 0)
                }
                WidgetKind.NAV -> {
                    val nav = widgetData.nav
                    stamp = stamp * 31L + (if (nav.active) 1 else 0)
                    stamp = stamp * 31L + nav.title.hashCode()
                    stamp = stamp * 31L + nav.text.hashCode()
                    stamp = stamp * 31L + nav.sub.hashCode()
                    stamp = stamp * 31L + System.identityHashCode(nav.arrow)
                }
                WidgetKind.DETOX -> {
                    val ds = com.krnl.launcher.detox.DetoxHub.peek()?.state?.value
                    stamp = stamp * 31L + (if (ds?.enabled == true) 1 else 0)
                    stamp = stamp * 31L + (if (ds?.serviceConnected == true) 1 else 0)
                    stamp = stamp * 31L + (ds?.blockedToday ?: 0)
                    stamp = stamp * 31L + (ds?.streakDays ?: 0)
                    stamp = stamp * 31L + (detoxBlendAnim.value * 255f).toInt()
                }
            }
        } else if (app == null) {
            val cw = customWidgets[tile.key]
            stamp = stamp * 31L + (cw?.stamp() ?: 0L)
            stamp = stamp * 31L + tile.size.ordinal
            stamp = stamp * 31L + when (cw?.clockSeconds) {
                1 -> wallNowMs / 1000L
                60 -> wallNowMs / 60_000L
                else -> 0L
            }
        }

        if (cached != null && cached.stamp == stamp && !cached.bmp.isRecycled && cached.bmp.width == bw && cached.bmp.height == bh) {
            return cached.bmp
        }
        val target = if (cached != null && !cached.bmp.isRecycled && cached.bmp.width == bw && cached.bmp.height == bh) {
            cached.bmp
        } else {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
        }
        tileCanvas.setBitmap(target)
        drawTileContent(tileCanvas, tile, app, face, widgetKind, vis, bw.toFloat(), bh.toFloat(), wallNowMs)
        tileCanvas.setBitmap(null)
        tileCache.put(tile.key, CachedTileBitmap(target, stamp))
        return target
    }

    private fun fadeFilterFor(alphaInt: Int): LightingColorFilter {
        if (fadeFilterBg != metro.bg) {
            fadeFilterBg = metro.bg
            fadeFilters.fill(null)
        }
        val bucket = (alphaInt ushr 3).coerceIn(0, 31)
        return fadeFilters[bucket] ?: run {
            val a = (bucket * 255) / 31
            val inv = 255 - a
            val addR = (Color.red(metro.bg) * inv) / 255
            val addG = (Color.green(metro.bg) * inv) / 255
            val addB = (Color.blue(metro.bg) * inv) / 255
            LightingColorFilter(Color.rgb(a, a, a), Color.rgb(addR, addG, addB)).also {
                fadeFilters[bucket] = it
            }
        }
    }

    private fun drawCachedTile(
        canvas: Canvas,
        tile: StartTile,
        app: AppEntry?,
        face: LiveFace?,
        widgetKind: WidgetKind?,
        vis: TileVisual,
        w: Float,
        h: Float,
        wallNowMs: Long,
        useFilter: Boolean,
        alphaInt: Int
    ) {
        val bmp = ensureCachedBitmap(tile, app, face, widgetKind, vis, w, h, wallNowMs)
        val p = if (useFilter) tiltBlitPaint else fastBlitPaint
        p.alpha = 255
        p.colorFilter = if (alphaInt < 252) fadeFilterFor(alphaInt) else null
        canvas.drawBitmap(bmp, 0f, 0f, p)
        if (p.colorFilter != null) p.colorFilter = null
    }

    private fun drawTileContent(
        canvas: Canvas,
        tile: StartTile,
        app: AppEntry?,
        face: LiveFace?,
        widgetKind: WidgetKind?,
        vis: TileVisual?,
        w: Float,
        h: Float,
        wallNowMs: Long
    ) {
        if (app == null) {
            val kind = widgetKind
            if (kind != null) {
                drawer.drawWidgetTile(context, canvas, kind, tile.size, w, h, metro, widgetData, latestNote, noteCount, torchAnim.value, musicWavePhase, detoxBlendAnim.value)
                if (metro.rounded) canvas.bakeCorners(w, h, fonts.dp(CORNER_DP), metro.bg)
                return
            }
            val custom = customWidgets[tile.key] ?: return
            CustomWidgetRenderer.draw(context, canvas, custom, w, h, metro, fonts, wallNowMs, tile.size)
            if (metro.rounded) canvas.bakeCorners(w, h, fonts.dp(CORNER_DP), metro.bg)
            return
        }

        val icon = peekIcon(app)
        if (icon == null && app.key !in failedIcons) {
            loadIconAsync(app) { loaded ->
                if (loaded == null) failedIcons.add(app.key) else invalidate()
            }
        }
        val medium = if (tile.size == TileSize.WIDE) w / 2f else w
        val iconSize = if (tile.size == TileSize.SMALL) w * 0.62f else medium * 0.44f

        solidPaint.color = metro.tileFor(icon)
        canvas.drawRect(0f, 0f, w, h, solidPaint)

        val yOff = if (tile.size == TileSize.SMALL) 0f else -(medium * 0.04f)
        when {
            face == LiveFace.CLOCK -> {
                val cs = if (tile.size == TileSize.SMALL) w * 0.66f else medium * 0.5f
                drawer.drawClockFace(canvas, w / 2f, h / 2f + yOff, cs, wallNowMs)
            }
            face == LiveFace.CALENDAR -> {
                drawer.drawCalendarFace(canvas, tile.size, w, h, today)
            }
            icon != null -> {
                val drawSz = if (icon.glyph) iconSize else iconSize * 0.9f
                val left = (w - drawSz) / 2f
                val top = (h - drawSz) / 2f + yOff
                dstRect.set(left, top, left + drawSz, top + drawSz)
                canvas.drawBitmap(icon.bitmap, null, dstRect, bmpPaint)
            }
        }

        if (tile.size == TileSize.WIDE || (tile.size == TileSize.MEDIUM && face != LiveFace.CALENDAR)) {
            val pad = medium * 0.065f
            val rightPad = if (face == LiveFace.CALENDAR) medium * 0.9f else pad
            val maxW = (w - pad - rightPad).coerceAtLeast(0f)
            val ts = drawer.spPx(medium * 0.092f)
            drawer.textPaint.typeface = fonts.regular
            drawer.textPaint.textSize = ts
            drawer.textPaint.letterSpacing = 0f
            drawer.textPaint.color = Color.WHITE
            val fm = drawer.textPaint.fontMetrics
            val text: CharSequence = if (vis != null) {
                if (vis.labelMaxW != maxW || vis.labelTextSize != ts) {
                    vis.labelMaxW = maxW
                    vis.labelTextSize = ts
                    vis.clippedLabel = TextUtils.ellipsize(app.label, drawer.textPaint, maxW, TextUtils.TruncateAt.END)
                }
                vis.clippedLabel
            } else {
                TextUtils.ellipsize(app.label, drawer.textPaint, maxW, TextUtils.TruncateAt.END)
            }
            canvas.drawText(text, 0, text.length, pad, h - medium * 0.05f - fm.descent, drawer.textPaint)
        }
        if (metro.rounded) canvas.bakeCorners(w, h, fonts.dp(CORNER_DP), metro.bg)
    }

    private fun hitTestBadge(x: Float, y: Float): Int {
        val key = editKey ?: return 0
        if (dragKey != null) return 0
        val p = grid.placed.firstOrNull { it.tile.key == key } ?: return 0
        val vis = visuals[key] ?: return 0
        val w = geo.span(p.tile.size.w)
        val h = geo.span(p.tile.size.h)
        val sx = vis.ax.value
        val sy = vis.ay.value - scrollOffset
        val sc = vis.scale.value
        val cx = sx + w / 2f
        val cy = sy + h / 2f
        val lx = (x - cx) / sc + w / 2f
        val ly = (y - cy) / sc + h / 2f
        val hitR = fonts.dp(24f)
        val off = fonts.dp(3f)
        if (hypot((lx - (w - off)).toDouble(), (ly - off).toDouble()) <= hitR) return 1
        if (hypot((lx - (w - off)).toDouble(), (ly - (h - off)).toDouble()) <= hitR) return 2
        if (hypot((lx - off).toDouble(), (ly - (h - off)).toDouble()) <= hitR) return 3
        return 0
    }

    private fun hitTestTile(x: Float, y: Float): Int {
        val cy = y + scrollOffset
        for (i in grid.placed.indices) {
            val p = grid.placed[i]
            val vis = visuals[p.tile.key] ?: continue
            val tx = vis.ax.value
            val ty = vis.ay.value
            val tw = geo.span(p.tile.size.w)
            val th = geo.span(p.tile.size.h)
            if (x >= tx && x <= tx + tw && cy >= ty && cy <= ty + th) return i
        }
        return -1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                downX = ev.x
                downY = ev.y
                lastY = ev.y
                scrolling = false
                swipingNotes = false
                notesSwipeDx = 0f
                slidingTorch = false
                longPressed = false
                downBadge = hitTestBadge(ev.x, ev.y)
                downTileIndex = if (downBadge == 0) hitTestTile(ev.x, ev.y) else -1
                downTileKey = if (downTileIndex >= 0) grid.placed[downTileIndex].tile.key else null

                if (downBadge == 0 && downTileKey != null && editKey == null) {
                    val p = grid.placed[downTileIndex]
                    val vis = visuals[downTileKey]
                    if (vis != null) {
                        val lx = ev.x - vis.ax.value
                        val ly = ev.y + scrollOffset - vis.ay.value
                        vis.tilt.press(lx, ly, geo.span(p.tile.size.w), geo.span(p.tile.size.h), fonts.density)
                        invalidate()
                    }
                }
                mainHandler.removeCallbacks(longPressRunnable)
                if (downBadge == 0) {
                    mainHandler.postDelayed(longPressRunnable, longPressMs)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (dragKey != null) {
                    dragOffsetX = dx
                    dragOffsetY = dy
                    updateDragEdge(ev.y)
                    updateDragPreview()
                    invalidate()
                    return true
                }
                if (downBadge != 0) return true

                if (!scrolling && !swipingNotes && !slidingTorch) {
                    val isSwipeTile = (downTileKey == WidgetKind.NOTES.key || downTileKey == WidgetKind.DETOX.key) && editKey == null
                    val isTorch = downTileKey == WidgetKind.TORCH.key && editKey == null && widgetData.torchMax > 1
                    if (isSwipeTile && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        swipingNotes = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        downTileKey?.let { visuals[it]?.tilt?.release() }
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (isTorch && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        slidingTorch = true
                        torchStartLevel = if (widgetData.torchOn) widgetData.torchLevel else 0
                        torchLastLevel = torchStartLevel
                        mainHandler.removeCallbacks(longPressRunnable)
                        downTileKey?.let { visuals[it]?.tilt?.release() }
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                        scrolling = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        downTileKey?.let { visuals[it]?.tilt?.release() }
                        lastY = ev.y
                    } else if (abs(dx) > touchSlop) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        downTileKey?.let { visuals[it]?.tilt?.release() }
                    }
                }

                if (swipingNotes) {
                    notesSwipeDx = dx
                    return true
                }

                if (slidingTorch) {
                    val step = geo.unit * 0.42f
                    val level = (torchStartLevel + (dx / step).roundToInt()).coerceIn(1, widgetData.torchMax)
                    if (level != torchLastLevel) {
                        torchLastLevel = level
                        onTorchLevel?.invoke(level)
                    }
                    return true
                }

                if (scrolling) {
                    val deltaY = lastY - ev.y
                    lastY = ev.y
                    scrollOffset = (scrollOffset + deltaY).coerceIn(0f, maxScrollY())
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                downTileKey?.let { visuals[it]?.tilt?.release() }

                val dk = dragKey
                if (dk != null) {
                    finishDrag(dk)
                } else if (swipingNotes) {
                    val idx = downTileIndex
                    if (idx in grid.placed.indices) {
                        val tile = grid.placed[idx].tile
                        val tw = geo.span(tile.size.w)
                        if (abs(notesSwipeDx) > tw * 0.18f) {
                            if (tile.key == WidgetKind.DETOX.key) {
                                onSwipeDetox?.invoke()
                            } else {
                                onSwipeNotes?.invoke(tile)
                            }
                        }
                    }
                } else if (slidingTorch) {
                    Unit
                } else if (scrolling) {
                    val vt = velocityTracker
                    vt?.computeCurrentVelocity(1000)
                    val vy = -(vt?.yVelocity ?: 0f).roundToInt()
                    scroller.fling(0, scrollOffset.roundToInt(), 0, vy, 0, 0, 0, maxScrollY().roundToInt())
                    postInvalidateOnAnimation()
                } else if (!longPressed) {
                    handleTap()
                }

                resetTouch()
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                downTileKey?.let { visuals[it]?.tilt?.release() }
                if (dragKey != null) {
                    stopDragScroll()
                    dragKey = null
                    dragOffsetX = 0f
                    dragOffsetY = 0f
                    dragTarget = -1
                    dragPreview = null
                    settleTo(grid, null)
                }
                resetTouch()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun handleTap() {
        val ek = editKey
        if (downBadge != 0 && ek != null) {
            when (downBadge) {
                1 -> onUnpin?.invoke(ek)
                2 -> onResize?.invoke(ek)
                3 -> onMore?.invoke(ek)
            }
            return
        }
        val idx = downTileIndex
        if (idx !in grid.placed.indices) {
            if (ek != null) onEdit?.invoke(null)
            return
        }
        val placed = grid.placed[idx]
        val tile = placed.tile
        val app = appsByKey[tile.key]
        when {
            ek == null -> {
                if (app == null && tile.key == WidgetKind.MUSIC.key) {
                    val vis = visuals[tile.key]
                    val action = if (vis != null && widgetData.music.title.isNotBlank() && tile.size != TileSize.SMALL) {
                        val tw = geo.span(tile.size.w)
                        val th = geo.span(tile.size.h)
                        val lx = downX - vis.ax.value
                        val ly = downY + scrollOffset - vis.ay.value
                        val medium = if (tile.size == TileSize.WIDE) tw / 2f else tw
                        val pad = medium * 0.065f
                        if (tile.size == TileSize.WIDE) {
                            val step = medium * 0.24f
                            val gs = medium * 0.155f
                            val ctrlStart = tw - pad - gs - step * 2f - medium * 0.05f
                            if (ly >= th * 0.50f && lx >= ctrlStart) {
                                val rel = ((lx - ctrlStart) / (tw - ctrlStart)).coerceIn(0f, 0.999f)
                                when ((rel * 3f).toInt()) {
                                    0 -> MusicAction.PREV
                                    1 -> MusicAction.TOGGLE
                                    else -> MusicAction.NEXT
                                }
                            } else {
                                MusicAction.OPEN
                            }
                        } else {
                            if (ly >= th * 0.52f && ly <= th * 0.86f) {
                                val slotW = (tw - pad * 2f) / 3f
                                val rel = ((lx - pad) / (slotW * 3f)).coerceIn(0f, 0.999f)
                                when ((rel * 3f).toInt()) {
                                    0 -> MusicAction.PREV
                                    1 -> MusicAction.TOGGLE
                                    else -> MusicAction.NEXT
                                }
                            } else {
                                MusicAction.OPEN
                            }
                        }
                    } else {
                        MusicAction.OPEN
                    }
                    onMusicAction?.invoke(action)
                } else if (app == null && tile.key == WidgetKind.PAY.key && tile.size == TileSize.WIDE) {
                    val vis = visuals[tile.key]
                    val tw = geo.span(tile.size.w)
                    val th = geo.span(tile.size.h)
                    val lx = if (vis != null) downX - vis.ax.value else 0f
                    val ly = if (vis != null) downY + scrollOffset - vis.ay.value else 0f
                    onPayTap?.invoke(
                        when {
                            lx < tw / 2f -> PayTap.SCAN
                            ly < th / 2f -> PayTap.SEND
                            else -> PayTap.BALANCE
                        }
                    )
                } else if (app == null && customWidgets.containsKey(tile.key) && onCustomTap != null) {
                    val vis = visuals[tile.key]
                    val tw = geo.span(tile.size.w)
                    val th = geo.span(tile.size.h)
                    val lx = if (vis != null) downX - vis.ax.value else tw / 2f
                    val ly = if (vis != null) downY + scrollOffset - vis.ay.value else th / 2f
                    onCustomTap?.invoke(tile, (lx / tw).coerceIn(0f, 1f), (ly / th).coerceIn(0f, 1f), tw, th)
                } else {
                    onTap?.invoke(tile, app)
                }
            }
            ek == tile.key -> onEdit?.invoke(null)
            else -> onEdit?.invoke(tile.key)
        }
    }

    private val dragScrollTick = object : Runnable {
        override fun run() {
            if (dragKey == null || dragEdgeSpeed == 0f) {
                dragScrolling = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastDragTickMs).coerceIn(1L, 48L)
            lastDragTickMs = now
            val before = scrollOffset
            scrollOffset = (scrollOffset + dragEdgeSpeed * dt).coerceIn(0f, maxScrollY())
            if (scrollOffset != before) {
                updateDragPreview()
                invalidate()
            }
            postOnAnimation(this)
        }
    }

    private fun updateDragEdge(y: Float) {
        val zone = fonts.dp(80f)
        val topEdge = topInsetPx + zone
        val bottomEdge = height - bottomInsetPx - zone
        val maxSpeed = fonts.dp(1.4f)
        dragEdgeSpeed = when {
            y < topEdge -> -((topEdge - y) / zone).coerceIn(0.15f, 1f) * maxSpeed
            y > bottomEdge -> ((y - bottomEdge) / zone).coerceIn(0.15f, 1f) * maxSpeed
            else -> 0f
        }
        if (dragEdgeSpeed != 0f && !dragScrolling) {
            dragScrolling = true
            lastDragTickMs = SystemClock.uptimeMillis()
            postOnAnimation(dragScrollTick)
        }
    }

    private fun stopDragScroll() {
        dragEdgeSpeed = 0f
        dragScrolling = false
        removeCallbacks(dragScrollTick)
    }

    private fun updateDragPreview() {
        val key = dragKey ?: return
        val from = tiles.indexOfFirst { it.first.key == key }
        if (from < 0) return
        val vis = visuals[key] ?: return
        val unitPx = geo.unit + geo.gap
        val left = vis.ax.value + dragOffsetX
        val top = vis.ay.value + dragOffsetY + scrollOffset - dragScroll0
        val wantCol = (left - geo.margin) / unitPx
        val wantRow = (top - topInsetPx - geo.margin) / unitPx
        val cell = ((wantCol * 2f).roundToInt().toLong() shl 32) xor ((wantRow * 2f).roundToInt().toLong() and 0xffffffffL)
        if (cell == dragCell) return
        dragCell = cell
        val keys = tiles.map { it.first }
        var best = from
        var bestScore = Float.MAX_VALUE
        var bestGrid: StartGrid? = null
        for (i in keys.indices) {
            val g = if (i == from) grid else StartLayout.place(StartLayout.move(keys, key, i), columns)
            val p = g.placed.firstOrNull { it.tile.key == key } ?: continue
            val dc = p.col - wantCol
            val dr = p.row - wantRow
            val score = dc * dc + dr * dr + abs(i - from) * 0.0001f
            if (score < bestScore) {
                bestScore = score
                best = i
                bestGrid = g
            }
        }
        val g = bestGrid ?: return
        if (best == dragTarget && dragPreview != null) return
        val changed = dragTarget != best
        dragTarget = best
        dragPreview = g
        settleTo(g, key)
        if (changed) onDragShift?.invoke()
    }

    private fun settleTo(g: StartGrid, skipKey: String?) {
        val nowMs = SystemClock.uptimeMillis()
        for (p in g.placed) {
            if (p.tile.key == skipKey) continue
            val v = visuals[p.tile.key] ?: continue
            v.ax.animateTo(geo.margin + geo.at(p.col), 280L, nowMs, MetroEase)
            v.ay.animateTo(topInsetPx + geo.margin + geo.at(p.row), 280L, nowMs, MetroEase)
        }
        postInvalidateOnAnimation()
    }

    private fun finishDrag(key: String) {
        stopDragScroll()
        updateDragPreview()
        val from = tiles.indexOfFirst { it.first.key == key }
        val target = dragTarget
        val preview = dragPreview
        val dropDx = dragOffsetX
        val dropDy = dragOffsetY + scrollOffset - dragScroll0
        dragKey = null
        dragOffsetX = 0f
        dragOffsetY = 0f
        dragTarget = -1
        dragPreview = null
        val vis = visuals[key] ?: return
        vis.ax.snap(vis.ax.value + dropDx)
        vis.ay.snap(vis.ay.value + dropDy)
        if (from >= 0 && target >= 0 && target != from && preview != null) {
            settleTo(preview, null)
            onMove?.invoke(key, target)
        } else {
            settleTo(grid, null)
        }
    }

    private fun resetTouch() {
        downTileKey = null
        downTileIndex = -1
        downBadge = 0
        scrolling = false
        swipingNotes = false
        notesSwipeDx = 0f
        slidingTorch = false
        longPressed = false
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
