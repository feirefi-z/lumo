package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import com.krnl.launcher.data.model.AppEntry
import com.krnl.launcher.data.repository.TileIcon
import com.krnl.launcher.domain.AppGroups
import com.krnl.launcher.data.repository.PayRepository
import com.krnl.launcher.domain.FuzzyMatcher
import com.krnl.launcher.domain.WidgetKind
import kotlin.math.abs
import kotlin.math.roundToInt

private sealed interface ListRow {
    data class Header(val letter: String) : ListRow
    data class App(val app: AppEntry) : ListRow
    data object SettingsRow : ListRow
    data class Pay(val vpa: String, val amount: String?) : ListRow
}

class AppListView(
    context: Context,
    private val fonts: MetroFonts,
    private val peekIcon: (AppEntry) -> TileIcon?,
    private val loadIconAsync: (AppEntry, (TileIcon?) -> Unit) -> Unit
) : FrameLayout(context) {

    var onLaunch: ((AppEntry) -> Unit)? = null
    var onPin: ((AppEntry) -> Unit)? = null
    var onUnpin: ((AppEntry) -> Unit)? = null
    var onUninstall: ((AppEntry) -> Unit)? = null
    var onInfo: ((AppEntry) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onOpenWidgets: (() -> Unit)? = null
    var onHold: (() -> Unit)? = null
    var onPay: ((String, String?) -> Unit)? = null

    private var metro: Metro = metroFor("cobalt", false)
    private var groups: List<Pair<String, List<AppEntry>>> = emptyList()
    private var pinned: Set<String> = emptySet()
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var query: String = ""
    private var searching: Boolean = false
    private var menuFor: AppEntry? = null

    private val mainColumn: LinearLayout
    private val topBarHolder: FrameLayout
    private val listCanvas: AppListCanvas
    private var searchButton: RoundGlyphView? = null
    private var widgetsButton: RoundGlyphView? = null
    private var settingsButton: RoundGlyphView? = null
    private var searchRow: LinearLayout? = null
    private var searchInput: EditText? = null
    private var jumpOverlay: JumpListView? = null
    private var menuOverlay: FrameLayout? = null

    init {
        mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        topBarHolder = FrameLayout(context).apply { setBackgroundColor(metro.bg) }
        listCanvas = AppListCanvas(context, fonts, peekIcon, loadIconAsync).apply {
            onTapHeader = { openJumpList() }
            onTapApp = { app ->
                if (menuFor != null) {
                    closeContextMenu()
                } else {
                    onLaunch?.invoke(app)
                }
            }
            onLongPressApp = { app ->
                onHold?.invoke()
                openContextMenu(app)
            }
            onTapSettings = { onOpenSettings?.invoke() }
            onTapPay = { vpa, amount -> onPay?.invoke(vpa, amount) }
            onScrollStart = { if (searching) hideKeyboard() }
        }
        mainColumn.addView(topBarHolder, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        mainColumn.addView(listCanvas, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(mainColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rebuildTopBar()
    }

    fun hasOverlay(): Boolean = menuFor != null || jumpOverlay != null || searching

    fun handleBack(): Boolean {
        return when {
            menuFor != null -> {
                closeContextMenu()
                true
            }
            jumpOverlay != null -> {
                closeJumpList()
                true
            }
            searching -> {
                setSearching(false)
                true
            }
            else -> false
        }
    }

    fun reset() {
        closeContextMenu()
        closeJumpListImmediate()
        if (searching) setSearching(false) else if (query.isNotEmpty()) {
            query = ""
            rebuildRows()
        }
        listCanvas.scrollToTop()
    }

    fun searchTarget(): View? = searchButton

    fun widgetsTarget(): View? = widgetsButton

    fun settingsTarget(): View? = settingsButton

    fun openSearch() {
        setSearching(true)
    }

    fun setInsets(top: Int, bottom: Int) {
        if (topInsetPx == top && bottomInsetPx == bottom) return
        topInsetPx = top
        bottomInsetPx = bottom
        applyTopPadding()
        listCanvas.setBottomInset(bottom)
    }

    fun setTheme(m: Metro) {
        if (metro == m) return
        metro = m
        topBarHolder.setBackgroundColor(m.bg)
        listCanvas.setTheme(m)
        rebuildTopBar()
        jumpOverlay?.setTheme(m)
    }

    fun setData(nextGroups: List<Pair<String, List<AppEntry>>>, nextPinned: Set<String>) {
        groups = nextGroups
        pinned = nextPinned
        rebuildRows()
    }

    fun trimRenderCache() {
        listCanvas.trimRenderCache()
    }

    fun prewarmTopRows() {
        listCanvas.prewarmTopRows()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != oldw) {
            post {
                applyTopPadding()
                rebuildTopBar()
            }
        }
    }

    private fun sidePx(): Int {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        return (w * 0.05f).toInt()
    }

    private fun tilePx(): Int {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        val min = fonts.dp(44f)
        val max = fonts.dp(64f)
        return (w * 0.128f).coerceIn(min, max).toInt()
    }

    private fun applyTopPadding() {
        val side = sidePx()
        topBarHolder.setPadding(side, topInsetPx + (side * 0.6f).toInt(), side, (side * 0.6f).toInt())
    }

    private fun rebuildTopBar() {
        topBarHolder.removeAllViews()
        applyTopPadding()
        if (!searching) {
            searchRow = null
            searchInput = null
            val sz = (tilePx() * 0.78f).toInt()
            val btn = RoundGlyphView(context, Glyph.SEARCH, metro.fg, metro.bg).apply {
                isClickable = true
                attachTilt()
                setOnClickListener { setSearching(true) }
            }
            searchButton = btn
            topBarHolder.addView(btn, LayoutParams(sz, sz, Gravity.START or Gravity.CENTER_VERTICAL))
            val ends = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val add = RoundGlyphView(context, Glyph.ADD, metro.fg, metro.bg).apply {
                isClickable = true
                attachTilt()
                setOnClickListener { onOpenWidgets?.invoke() }
            }
            val gear = RoundGlyphView(context, Glyph.SETTINGS, metro.fg, metro.bg).apply {
                isClickable = true
                attachTilt()
                setOnClickListener { onOpenSettings?.invoke() }
            }
            widgetsButton = add
            settingsButton = gear
            ends.addView(add, LinearLayout.LayoutParams(sz, sz))
            ends.addView(gear, LinearLayout.LayoutParams(sz, sz).apply { marginStart = (sz * 0.35f).toInt() })
            topBarHolder.addView(ends, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        } else {
            searchButton = null
            widgetsButton = null
            settingsButton = null
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val box = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(fonts.dpi(2f), metro.accent)
                }
                setPadding(fonts.dpi(10f), fonts.dpi(8f), fonts.dpi(10f), fonts.dpi(8f))
            }
            val et = EditText(context).apply {
                background = null
                setTextColor(Color.BLACK)
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setSingleLine(true)
                imeOptions = EditorInfo.IME_ACTION_GO
                setPadding(0, 0, 0, 0)
                setText(query)
                setSelection(query.length)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        val next = s?.toString().orEmpty()
                        if (next != query) {
                            query = next
                            rebuildRows()
                        }
                    }
                })
                setOnEditorActionListener { _, actionId, ev ->
                    if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEARCH || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                        val pay = if (WidgetKind.PAY.available) PayRepository.parsePayQuery(query) else null
                        if (pay != null) onPay?.invoke(pay.first, pay.second) else listCanvas.firstApp()?.let { onLaunch?.invoke(it) }
                        true
                    } else {
                        false
                    }
                }
            }
            box.addView(et, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            row.addView(box, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            val backSz = fonts.dpi(36f)
            val back = RoundGlyphView(context, Glyph.BACK, metro.fg, metro.bg).apply {
                isClickable = true
                setOnClickListener { setSearching(false) }
            }
            val backLp = LinearLayout.LayoutParams(backSz, backSz).apply { marginStart = fonts.dpi(10f) }
            row.addView(back, backLp)

            searchRow = row
            searchInput = et
            topBarHolder.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            et.post {
                et.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun setSearching(on: Boolean) {
        if (searching == on) return
        if (!on) {
            hideKeyboard()
            query = ""
        }
        searching = on
        rebuildTopBar()
        rebuildRows()
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val target = searchInput ?: this
        imm?.hideSoftInputFromWindow(target.windowToken, 0)
    }

    private fun rebuildRows() {
        val rows = ArrayList<ListRow>(128)
        if (query.isBlank()) {
            for ((letter, apps) in groups) {
                rows.add(ListRow.Header(letter))
                for (a in apps) rows.add(ListRow.App(a))
            }
            rows.add(ListRow.SettingsRow)
        } else {
            if (WidgetKind.PAY.available) PayRepository.parsePayQuery(query)?.let { rows.add(ListRow.Pay(it.first, it.second)) }
            val scored = ArrayList<Pair<AppEntry, Int>>(64)
            for ((_, apps) in groups) {
                for (a in apps) {
                    val s = FuzzyMatcher.score(query, a.label)
                    if (s > 0) scored.add(a to s)
                }
            }
            scored.sortByDescending { it.second }
            for (p in scored) rows.add(ListRow.App(p.first))
        }
        listCanvas.setRows(rows)
    }

    private fun openJumpList() {
        if (jumpOverlay != null) return
        hideKeyboard()
        val available = listCanvas.availableHeaders()
        val view = JumpListView(
            context, fonts, metro, available, topInsetPx,
            onPick = { letter ->
                closeJumpList()
                listCanvas.scrollToHeader(letter)
            },
            onDismiss = { closeJumpList() }
        ).apply {
            alpha = 0f
            scaleX = 1.15f
            scaleY = 1.15f
        }
        jumpOverlay = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L).setInterpolator(MetroEase).start()
    }

    private fun closeJumpList() {
        val view = jumpOverlay ?: return
        jumpOverlay = null
        view.animate()
            .alpha(0f)
            .scaleX(1.1f)
            .scaleY(1.1f)
            .setDuration(140L)
            .withEndAction { removeView(view) }
            .start()
    }

    private fun closeJumpListImmediate() {
        val view = jumpOverlay ?: return
        jumpOverlay = null
        view.animate().cancel()
        removeView(view)
    }

    private fun openContextMenu(app: AppEntry) {
        closeContextMenu()
        hideKeyboard()
        searchInput?.clearFocus()
        menuFor = app
        listCanvas.setDimmedExcept(app.key)
        val items = buildList<Pair<String, () -> Unit>> {
            if (app.key in pinned) add("unpin from start" to { onUnpin?.invoke(app); Unit }) else add("pin to start" to { onPin?.invoke(app); Unit })
            add("app info" to { onInfo?.invoke(app); Unit })
            add("uninstall" to { onUninstall?.invoke(app); Unit })
        }
        val wrap = FrameLayout(context).apply {
            isClickable = true
            setOnClickListener { closeContextMenu() }
        }
        val sheet = ContextMenuView(context, fonts, metro, items) { closeContextMenu() }
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = bottomInsetPx
        }
        wrap.addView(sheet, lp)
        menuOverlay = wrap
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun closeContextMenu() {
        menuFor = null
        listCanvas.setDimmedExcept(null)
        menuOverlay?.let { removeView(it) }
        menuOverlay = null
    }
}

private class AppListCanvas(
    context: Context,
    private val fonts: MetroFonts,
    private val peekIcon: (AppEntry) -> TileIcon?,
    private val loadIconAsync: (AppEntry, (TileIcon?) -> Unit) -> Unit
) : View(context) {

    var onTapHeader: (() -> Unit)? = null
    var onTapApp: ((AppEntry) -> Unit)? = null
    var onLongPressApp: ((AppEntry) -> Unit)? = null
    var onTapSettings: (() -> Unit)? = null
    var onTapPay: ((String, String?) -> Unit)? = null
    var onScrollStart: (() -> Unit)? = null

    private var metro: Metro = metroFor("cobalt", false)
    private var rows: List<ListRow> = emptyList()
    private var rowTops = FloatArray(0)
    private var rowHeights = FloatArray(0)
    private var cachedLabels = emptyArray<CharSequence?>()
    private var headerIndex = HashMap<String, Int>()
    private var dimmedExceptKey: String? = null
    private var bottomInsetPx: Int = 0
    private var contentHeight: Float = 0f
    private var scrollOffset: Float = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fastBlitPaint = Paint()
    private val path = Path()
    private val dstRect = RectF()
    private val clipBoundsRect = Rect()
    private val sqCanvas = Canvas()
    private val failedIcons = HashSet<String>(8)
    private val squareCache = object : LruCache<String, Bitmap>(3 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) oldValue.recycle()
        }
    }

    fun trimRenderCache() {
        squareCache.evictAll()
    }

    private fun getOrBakeLetterSquare(letter: String, tileI: Int): Bitmap {
        val key = "h:$letter:$tileI:${metro.bg}:${metro.accent}:${metro.rounded}"
        var baked = squareCache.get(key)
        if (baked == null || baked.isRecycled) {
            baked = Bitmap.createBitmap(tileI, tileI, Bitmap.Config.RGB_565)
            sqCanvas.setBitmap(baked)
            sqCanvas.drawColor(metro.bg)
            drawLetterTile(sqCanvas, letter, 0f, 0f, tileI.toFloat(), metro, filled = false, enabled = true, fonts, paint, textPaint, path)
            sqCanvas.setBitmap(null)
            squareCache.put(key, baked)
        }
        return baked
    }

    private fun bakeAppSquare(app: AppEntry, icon: TileIcon, tileI: Int): Bitmap {
        val cacheKey = "${app.key}:${tileI}:${metro.tileFor(icon)}:${System.identityHashCode(icon.bitmap)}:${metro.rounded}:${metro.bg}"
        var baked = squareCache.get(cacheKey)
        if (baked == null || baked.isRecycled) {
            baked = Bitmap.createBitmap(tileI, tileI, Bitmap.Config.RGB_565)
            sqCanvas.setBitmap(baked)
            sqCanvas.drawColor(metro.tileFor(icon))
            val sz = if (icon.glyph) tileI * 0.72f else tileI * 0.62f
            val o = (tileI - sz) / 2f
            dstRect.set(o, o, o + sz, o + sz)
            sqCanvas.drawBitmap(icon.bitmap, null, dstRect, bmpPaint)
            if (metro.rounded) sqCanvas.bakeCorners(tileI.toFloat(), tileI.toFloat(), fonts.dp(CORNER_DP * 0.75f), metro.bg)
            sqCanvas.setBitmap(null)
            squareCache.put(cacheKey, baked)
        }
        return baked
    }

    fun prewarmTopRows() {
        if (rows.isEmpty()) return
        val tileI = tilePx().roundToInt().coerceAtLeast(1)
        var count = 0
        for (r in rows) {
            when (r) {
                is ListRow.Header -> getOrBakeLetterSquare(r.letter, tileI)
                is ListRow.App -> {
                    val app = r.app
                    val icon = peekIcon(app)
                    if (icon == null) {
                        if (app.key !in failedIcons) {
                            loadIconAsync(app) { loaded ->
                                if (loaded == null) {
                                    failedIcons.add(app.key)
                                } else if (isAttachedToWindow) {
                                    bakeAppSquare(app, loaded, tileI)
                                }
                            }
                        }
                    } else {
                        bakeAppSquare(app, icon, tileI)
                    }
                    if (++count >= 14) break
                }
                is ListRow.SettingsRow, is ListRow.Pay -> Unit
            }
        }
    }
    private val camera = Camera()
    private val matrix3d = Matrix()

    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var velocityTracker: VelocityTracker? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var downY = 0f
    private var lastY = 0f
    private var downRow = -1
    private var scrolling = false
    private var longPressed = false
    private var tiltRow = -1
    private val tilt = TiltAnim()

    private val longPressRunnable = Runnable {
        if (scrolling || downRow !in rows.indices) return@Runnable
        val row = rows[downRow]
        if (row is ListRow.App) {
            longPressed = true
            tilt.release()
            onLongPressApp?.invoke(row.app)
            invalidate()
        }
    }

    fun setTheme(m: Metro) {
        metro = m
        squareCache.evictAll()
        invalidate()
    }

    fun setBottomInset(bottom: Int) {
        bottomInsetPx = bottom
        layoutRows()
        invalidate()
    }

    fun setDimmedExcept(key: String?) {
        dimmedExceptKey = key
        invalidate()
    }

    fun setRows(next: List<ListRow>) {
        rows = next
        headerIndex.clear()
        for (i in next.indices) {
            val r = next[i]
            if (r is ListRow.Header) headerIndex[r.letter] = i
        }
        layoutRows()
        scrollOffset = scrollOffset.coerceIn(0f, maxScrollY())
        failedIcons.clear()
        invalidate()
    }

    fun availableHeaders(): Set<String> = headerIndex.keys

    fun firstApp(): AppEntry? = (rows.firstOrNull { it is ListRow.App } as? ListRow.App)?.app

    fun scrollToTop() {
        scroller.abortAnimation()
        scrollOffset = 0f
        invalidate()
    }

    fun scrollToHeader(letter: String) {
        val idx = headerIndex[letter] ?: return
        if (idx !in rowTops.indices) return
        scroller.abortAnimation()
        scrollOffset = rowTops[idx].coerceIn(0f, maxScrollY())
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            layoutRows()
            invalidate()
        }
    }

    private fun sidePx(): Float = (if (width > 0) width else resources.displayMetrics.widthPixels) * 0.05f
    private fun tilePx(): Float {
        val w = if (width > 0) width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
        return (w * 0.128f).coerceIn(fonts.dp(44f), fonts.dp(64f))
    }

    private fun layoutRows() {
        val n = rows.size
        if (rowTops.size < n) {
            rowTops = FloatArray(n)
            rowHeights = FloatArray(n)
        }
        val tile = tilePx()
        val side = sidePx()
        cachedLabels = arrayOfNulls(n)
        var y = 0f
        for (i in 0 until n) {
            rowTops[i] = y
            val h = when (rows[i]) {
                is ListRow.Header -> tile * 0.22f + tile + tile * 0.14f
                is ListRow.App -> tile * 0.08f + tile + tile * 0.08f
                is ListRow.SettingsRow -> tile * 0.5f + tile
                is ListRow.Pay -> tile * 0.08f + tile + tile * 0.08f
            }
            rowHeights[i] = h
            y += h
        }
        contentHeight = y + bottomInsetPx + side * 2f
    }

    override fun isOpaque(): Boolean = true

    private fun maxScrollY(): Float = (contentHeight - height).coerceAtLeast(0f)

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollOffset = scroller.currY.toFloat().coerceIn(0f, maxScrollY())
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.getClipBounds(clipBoundsRect)
        bgPaint.color = metro.bg
        if (rows.isEmpty()) {
            canvas.drawRect(clipBoundsRect, bgPaint)
            return
        }
        val nowMs = SystemClock.uptimeMillis()
        var animating = tilt.step(nowMs)
        if (!scroller.isFinished) animating = true

        val side = sidePx()
        val tile = tilePx()
        val sqLeft = side.roundToInt().toFloat()
        val sqRight = sqLeft + tile.roundToInt().toFloat()
        val cLeft = clipBoundsRect.left.toFloat()
        val cRight = clipBoundsRect.right.toFloat()
        val cTop = clipBoundsRect.top.toFloat()
        val cBot = clipBoundsRect.bottom.toFloat()

        if (tilt.isIdentity) {
            if (cLeft < sqLeft) canvas.drawRect(cLeft, cTop, sqLeft.coerceAtMost(cRight), cBot, bgPaint)
            if (cRight > sqRight) canvas.drawRect(sqRight.coerceAtLeast(cLeft), cTop, cRight, cBot, bgPaint)
        } else {
            canvas.drawRect(clipBoundsRect, bgPaint)
        }

        val viewTop = scrollOffset + clipBoundsRect.top
        val viewBottom = scrollOffset + clipBoundsRect.bottom
        val startIdx = findFirstVisible(viewTop)
        val n = rows.size
        var lastSqBottom = cTop

        for (i in startIdx until n) {
            val top = rowTops[i]
            if (top > viewBottom) break
            val h = rowHeights[i]
            val sy = top - scrollOffset
            val applyTilt = i == tiltRow && !tilt.isIdentity

            if (applyTilt) {
                canvas.save()
                canvas.concat3D(
                    camera, matrix3d,
                    width / 2f, sy + h / 2f,
                    rotX = tilt.rx.value,
                    rotY = tilt.ry.value,
                    scale = tilt.sc.value,
                    cameraZ = -9f * fonts.density
                )
            }

            when (val r = rows[i]) {
                is ListRow.Header -> {
                    val boxTop = (sy + tile * 0.22f).roundToInt().toFloat()
                    val tileI = tile.roundToInt().coerceAtLeast(1)
                    if (tilt.isIdentity && cRight > sqLeft && cLeft < sqRight) {
                        if (boxTop > lastSqBottom) {
                            canvas.drawRect(sqLeft.coerceAtLeast(cLeft), lastSqBottom.coerceAtLeast(cTop), sqRight.coerceAtMost(cRight), boxTop.coerceAtMost(cBot), bgPaint)
                        }
                        lastSqBottom = boxTop + tileI
                    }
                    val baked = getOrBakeLetterSquare(r.letter, tileI)
                    canvas.drawBitmap(baked, sqLeft, boxTop, fastBlitPaint)
                }
                is ListRow.App -> {
                    val app = r.app
                    val boxTop = (sy + tile * 0.08f).roundToInt().toFloat()
                    val tileI = tile.roundToInt().coerceAtLeast(1)
                    if (tilt.isIdentity && cRight > sqLeft && cLeft < sqRight) {
                        if (boxTop > lastSqBottom) {
                            canvas.drawRect(sqLeft.coerceAtLeast(cLeft), lastSqBottom.coerceAtLeast(cTop), sqRight.coerceAtMost(cRight), boxTop.coerceAtMost(cBot), bgPaint)
                        }
                        lastSqBottom = boxTop + tileI
                    }
                    val icon = peekIcon(app)
                    if (icon == null && app.key !in failedIcons) {
                        loadIconAsync(app) { loaded ->
                            if (loaded == null) failedIcons.add(app.key) else invalidate()
                        }
                    }
                    if (icon != null) {
                        val baked = bakeAppSquare(app, icon, tileI)
                        canvas.drawBitmap(baked, side.roundToInt().toFloat(), boxTop, fastBlitPaint)
                    } else {
                        paint.reset()
                        paint.style = Paint.Style.FILL
                        paint.color = metro.tileFor(null)
                        if (metro.rounded) {
                            val r = fonts.dp(CORNER_DP * 0.75f)
                            canvas.drawRoundRect(side, boxTop, side + tile, boxTop + tile, r, r, paint)
                        } else {
                            canvas.drawRect(side, boxTop, side + tile, boxTop + tile, paint)
                        }
                    }

                    val dimmed = dimmedExceptKey != null && dimmedExceptKey != app.key
                    textPaint.typeface = fonts.semilight
                    textPaint.textSize = fonts.sp(21f)
                    textPaint.letterSpacing = 0f
                    textPaint.color = if (dimmed) metro.disabled else metro.fg
                    val fm = textPaint.fontMetrics
                    val textX = side + tile + tile * 0.24f
                    val baseY = boxTop + tile / 2f - (fm.ascent + fm.descent) / 2f
                    val clipped = if (i < cachedLabels.size) {
                        cachedLabels[i] ?: TextUtils.ellipsize(app.label, textPaint, (width - side - textX).coerceAtLeast(0f), TextUtils.TruncateAt.END).also {
                            cachedLabels[i] = it
                        }
                    } else {
                        app.label
                    }
                    canvas.drawText(clipped, 0, clipped.length, textX, baseY, textPaint)
                }
                is ListRow.SettingsRow -> {
                    val boxTop = sy + tile * 0.5f
                    if (tilt.isIdentity && cRight > sqLeft && cLeft < sqRight) {
                        if (boxTop > lastSqBottom) {
                            canvas.drawRect(sqLeft.coerceAtLeast(cLeft), lastSqBottom.coerceAtLeast(cTop), sqRight.coerceAtMost(cRight), boxTop.coerceAtMost(cBot), bgPaint)
                        }
                        lastSqBottom = boxTop + tile
                    }
                    paint.reset()
                    paint.style = Paint.Style.FILL
                    paint.color = metro.accent
                    if (metro.rounded) {
                        val r = fonts.dp(CORNER_DP * 0.75f)
                        canvas.drawRoundRect(side, boxTop, side + tile, boxTop + tile, r, r, paint)
                    } else {
                        canvas.drawRect(side, boxTop, side + tile, boxTop + tile, paint)
                    }
                    val gs = tile * 0.6f
                    canvas.drawGlyph(Glyph.SETTINGS, side + (tile - gs) / 2f, boxTop + (tile - gs) / 2f, gs, Color.WHITE, 0.075f, paint, path)

                    textPaint.typeface = fonts.semilight
                    textPaint.textSize = fonts.sp(21f)
                    textPaint.letterSpacing = 0f
                    textPaint.color = metro.fg
                    val fm = textPaint.fontMetrics
                    val textX = side + tile + tile * 0.24f
                    val baseY = boxTop + tile / 2f - (fm.ascent + fm.descent) / 2f
                    canvas.drawText("start+theme", textX, baseY, textPaint)
                }
                is ListRow.Pay -> {
                    val boxTop = sy + tile * 0.08f
                    if (tilt.isIdentity && cRight > sqLeft && cLeft < sqRight) {
                        if (boxTop > lastSqBottom) {
                            canvas.drawRect(sqLeft.coerceAtLeast(cLeft), lastSqBottom.coerceAtLeast(cTop), sqRight.coerceAtMost(cRight), boxTop.coerceAtMost(cBot), bgPaint)
                        }
                        lastSqBottom = boxTop + tile
                    }
                    paint.reset()
                    paint.style = Paint.Style.FILL
                    paint.color = metro.accent
                    if (metro.rounded) {
                        val r = fonts.dp(CORNER_DP * 0.75f)
                        canvas.drawRoundRect(side, boxTop, side + tile, boxTop + tile, r, r, paint)
                    } else {
                        canvas.drawRect(side, boxTop, side + tile, boxTop + tile, paint)
                    }
                    val gs = tile * 0.56f
                    canvas.drawGlyph(Glyph.SEND, side + (tile - gs) / 2f, boxTop + (tile - gs) / 2f, gs, Color.WHITE, 0.08f, paint, path)
                    textPaint.typeface = fonts.semilight
                    textPaint.textSize = fonts.sp(21f)
                    textPaint.letterSpacing = 0f
                    textPaint.color = metro.fg
                    val fm = textPaint.fontMetrics
                    val textX = side + tile + tile * 0.24f
                    val label = if (r.amount != null) "pay ₹${r.amount} to ${r.vpa}" else "pay ${r.vpa}"
                    val clipped = TextUtils.ellipsize(label, textPaint, (width - side - textX).coerceAtLeast(0f), TextUtils.TruncateAt.END)
                    canvas.drawText(clipped, 0, clipped.length, textX, boxTop + tile / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
                }
            }

            if (applyTilt) canvas.restore()
        }

        if (tilt.isIdentity && lastSqBottom < cBot && cRight > sqLeft && cLeft < sqRight) {
            canvas.drawRect(sqLeft.coerceAtLeast(cLeft), lastSqBottom.coerceAtLeast(cTop), sqRight.coerceAtMost(cRight), cBot, bgPaint)
        }

        if (animating) postInvalidateOnAnimation()
    }

    private fun findFirstVisible(y: Float): Int {
        var lo = 0
        var hi = rows.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (rowTops[mid] + rowHeights[mid] < y) lo = mid + 1 else hi = mid - 1
        }
        return lo.coerceIn(0, rows.size)
    }

    private fun hitTestRow(y: Float): Int {
        val cy = y + scrollOffset
        var lo = 0
        var hi = rows.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val t = rowTops[mid]
            val b = t + rowHeights[mid]
            when {
                cy < t -> hi = mid - 1
                cy >= b -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                downY = ev.y
                lastY = ev.y
                scrolling = false
                longPressed = false
                downRow = hitTestRow(ev.y)
                if (downRow in rows.indices) {
                    tiltRow = downRow
                    val rowTop = rowTops[downRow] - scrollOffset
                    tilt.press(ev.x, ev.y - rowTop, width.toFloat(), rowHeights[downRow], fonts.density)
                    invalidate()
                    mainHandler.removeCallbacks(longPressRunnable)
                    mainHandler.postDelayed(longPressRunnable, longPressMs)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.y - downY
                if (!scrolling && abs(dy) > touchSlop) {
                    scrolling = true
                    onScrollStart?.invoke()
                    mainHandler.removeCallbacks(longPressRunnable)
                    tilt.release()
                    lastY = ev.y
                }
                if (scrolling) {
                    val delta = lastY - ev.y
                    lastY = ev.y
                    scrollOffset = (scrollOffset + delta).coerceIn(0f, maxScrollY())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(longPressRunnable)
                tilt.release()
                if (scrolling) {
                    val vt = velocityTracker
                    vt?.computeCurrentVelocity(1000)
                    val vy = -(vt?.yVelocity ?: 0f).roundToInt()
                    scroller.fling(0, scrollOffset.roundToInt(), 0, vy, 0, 0, 0, maxScrollY().roundToInt())
                    postInvalidateOnAnimation()
                } else if (!longPressed && downRow in rows.indices) {
                    when (val r = rows[downRow]) {
                        is ListRow.Header -> onTapHeader?.invoke()
                        is ListRow.App -> onTapApp?.invoke(r.app)
                        is ListRow.SettingsRow -> onTapSettings?.invoke()
                        is ListRow.Pay -> onTapPay?.invoke(r.vpa, r.amount)
                    }
                }
                downRow = -1
                scrolling = false
                longPressed = false
                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                tilt.release()
                downRow = -1
                scrolling = false
                longPressed = false
                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

private fun drawLetterTile(
    canvas: Canvas,
    letter: String,
    left: Float,
    top: Float,
    size: Float,
    metro: Metro,
    filled: Boolean,
    enabled: Boolean,
    fonts: MetroFonts,
    paint: Paint,
    textPaint: TextPaint,
    path: Path
) {
    val ink = when {
        !enabled -> metro.disabled
        filled -> Color.WHITE
        else -> metro.accent
    }
    paint.reset()
    paint.isAntiAlias = true
    if (filled) {
        paint.style = Paint.Style.FILL
        paint.color = if (enabled) metro.accent else metro.chrome
        if (metro.rounded) {
            val r = fonts.dp(CORNER_DP * 0.75f)
            canvas.drawRoundRect(left, top, left + size, top + size, r, r, paint)
        } else {
            canvas.drawRect(left, top, left + size, top + size, paint)
        }
    } else {
        val sw = fonts.dp(2f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = sw
        paint.color = if (enabled) metro.accent else metro.disabled
        val half = sw / 2f
        if (metro.rounded) {
            val r = fonts.dp(CORNER_DP * 0.75f) - half
            canvas.drawRoundRect(left + half, top + half, left + size - half, top + size - half, r, r, paint)
        } else {
            canvas.drawRect(left + half, top + half, left + size - half, top + size - half, paint)
        }
    }

    if (letter == AppGroups.OTHER) {
        val gs = size * 0.5f
        canvas.drawGlyph(Glyph.GLOBE, left + size * 0.1f, top + size - size * 0.1f - gs, gs, ink, 0.075f, paint, path)
    } else {
        textPaint.typeface = fonts.light
        textPaint.textSize = fonts.sp(30f) * ((size / fonts.density) / 50f)
        textPaint.letterSpacing = 0f
        textPaint.color = ink
        val fm = textPaint.fontMetrics
        canvas.drawText(letter, left + size * 0.12f, top + size - size * 0.02f - fm.descent, textPaint)
    }
}

private class JumpListView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val available: Set<String>,
    private val topInsetPx: Int,
    private val onPick: (String) -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val camera = Camera()
    private val matrix3d = Matrix()
    private var pressedIdx = -1
    private val tilt = TiltAnim()

    fun setTheme(m: Metro) {
        metro = m
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val nowMs = SystemClock.uptimeMillis()
        val animating = tilt.step(nowMs)

        val scrim = Color.argb((255 * 0.92f).toInt(), Color.red(metro.bg), Color.green(metro.bg), Color.blue(metro.bg))
        canvas.drawColor(scrim)

        val side = width * 0.05f
        val gap = width * 0.025f
        val cell = (width - side * 2f - gap * 3f) / 4f
        val keys = AppGroups.JUMP_KEYS
        val startY = topInsetPx + side

        for (i in keys.indices) {
            val col = i % 4
            val row = i / 4
            val x = side + col * (cell + gap)
            val y = startY + row * (cell + gap)
            val key = keys[i]
            val on = key in available
            val doTilt = i == pressedIdx && on && !tilt.isIdentity
            if (doTilt) {
                canvas.save()
                canvas.concat3D(camera, matrix3d, x + cell / 2f, y + cell / 2f, tilt.rx.value, tilt.ry.value, scale = tilt.sc.value, cameraZ = -9f * fonts.density)
            }
            drawLetterTile(canvas, key, x, y, cell, metro, filled = true, enabled = on, fonts, paint, textPaint, path)
            if (doTilt) canvas.restore()
        }
        if (animating) postInvalidateOnAnimation()
    }

    private fun hitIndex(x: Float, y: Float): Int {
        val side = width * 0.05f
        val gap = width * 0.025f
        val cell = (width - side * 2f - gap * 3f) / 4f
        val startY = topInsetPx + side
        val relX = x - side
        val relY = y - startY
        if (relX < 0f || relY < 0f) return -1
        val step = cell + gap
        val col = (relX / step).toInt()
        val row = (relY / step).toInt()
        if (col !in 0..3) return -1
        if (relX - col * step > cell || relY - row * step > cell) return -1
        val idx = row * 4 + col
        return if (idx in AppGroups.JUMP_KEYS.indices) idx else -1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val idx = hitIndex(ev.x, ev.y)
                pressedIdx = idx
                if (idx >= 0 && AppGroups.JUMP_KEYS[idx] in available) {
                    val side = width * 0.05f
                    val gap = width * 0.025f
                    val cell = (width - side * 2f - gap * 3f) / 4f
                    val lx = ev.x - (side + (idx % 4) * (cell + gap))
                    val ly = ev.y - (topInsetPx + side + (idx / 4) * (cell + gap))
                    tilt.press(lx, ly, cell, cell, fonts.density)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                tilt.release()
                val idx = hitIndex(ev.x, ev.y)
                if (idx >= 0 && idx == pressedIdx) {
                    val key = AppGroups.JUMP_KEYS[idx]
                    if (key in available) onPick(key) else onDismiss()
                } else {
                    onDismiss()
                }
                pressedIdx = -1
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                tilt.release()
                pressedIdx = -1
                invalidate()
                return true
            }
        }
        return true
    }
}

class ContextMenuView(
    context: Context,
    fonts: MetroFonts,
    metro: Metro,
    items: List<Pair<String, () -> Unit>>,
    onDismiss: () -> Unit
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val menuBg = if (metro.light) 0xFF1F1F1F.toInt() else Color.WHITE
        val menuFg = if (metro.light) Color.WHITE else Color.BLACK
        setBackgroundColor(menuBg)
        val vPad = fonts.dpi(14f)
        setPadding(0, vPad, 0, vPad)
        isClickable = true
        val hItem = fonts.dpi(24f)
        val vItem = fonts.dpi(12f)
        for ((label, action) in items) {
            addView(TextView(context).apply {
                text = label
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(menuFg)
                setPadding(hItem, vItem, hItem, vItem)
                isClickable = true
                setOnClickListener {
                    onDismiss()
                    action()
                }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }
}
