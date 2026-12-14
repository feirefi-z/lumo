package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.data.model.AppEntry
import com.krnl.launcher.detox.DetoxHub
import com.krnl.launcher.domain.DetoxAppSpec
import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.domain.DetoxOptionKind
import com.krnl.launcher.domain.DetoxPresets
import com.krnl.launcher.domain.DetoxState
import kotlin.math.hypot
import kotlin.math.max

class DetoxRippleView(
    context: Context,
    private val fonts: MetroFonts,
    private val originX: Float,
    private val originY: Float,
    private val accent: Int,
    private val onDone: () -> Unit
) : View(context) {

    private val startMs = SystemClock.uptimeMillis()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val brightAccent = blendArgb(accent, Color.WHITE, 0.38f)
    private var finished = false

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val elapsed = SystemClock.uptimeMillis() - startMs
        val raw = (elapsed.toFloat() / DURATION_MS.toFloat()).coerceIn(0f, 1f)
        val eased = 1f - (1f - raw) * (1f - raw) * (1f - raw)
        val maxR = hypot(max(originX, w - originX).toDouble(), max(originY, h - originY).toDouble()).toFloat() * 1.06f
        val r = maxR * eased
        val fade = (1f - raw) * (1f - raw)

        val washAlpha = (36f * fade).toInt().coerceIn(0, 48)
        if (washAlpha > 0) {
            fillPaint.color = Color.argb(washAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(originX, originY, r, fillPaint)
        }

        val edgeAlpha = (225f * fade).toInt().coerceIn(0, 235)
        if (edgeAlpha > 1) {
            ringPaint.strokeWidth = fonts.dp(3.4f - 2.0f * raw)
            ringPaint.color = Color.argb(edgeAlpha, Color.red(brightAccent), Color.green(brightAccent), Color.blue(brightAccent))
            canvas.drawCircle(originX, originY, r, ringPaint)
        }

        val echoAlpha = (95f * fade).toInt().coerceIn(0, 110)
        if (echoAlpha > 1 && r > fonts.dp(24f)) {
            ringPaint.strokeWidth = fonts.dp(1.4f)
            ringPaint.color = Color.argb(echoAlpha, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(originX, originY, r * 0.88f, ringPaint)
        }

        if (raw < 1f) {
            postInvalidateOnAnimation()
        } else if (!finished) {
            finished = true
            post { onDone() }
        }
    }

    private companion object {
        const val DURATION_MS = 740L
    }
}

class DetoxOverlayView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val hub: DetoxHub,
    private var apps: List<AppEntry>,
    private var tilePinned: Boolean,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onEnableAccessibility: () -> Unit,
    private val onPinTile: () -> Unit,
    private val onTriggerRipple: (Float, Float) -> Unit,
    private val onToast: (String) -> Unit
) : FrameLayout(context) {

    private var state: DetoxState = hub.state.value
    private var pickingApp = false
    private var filterText = ""
    private var searchInput: EditText? = null
    private var pickerListBox: LinearLayout? = null
    private val main = Handler(Looper.getMainLooper())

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

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        render()
    }

    fun update(nextState: DetoxState, nextMetro: Metro, nextApps: List<AppEntry>, pinned: Boolean) {
        val prevMetro = metro
        state = nextState
        metro = nextMetro
        apps = nextApps
        tilePinned = pinned
        if (prevMetro != metro) setBackgroundColor(metro.bg)
        if (pickingApp && prevMetro == metro) {
            renderPickerList()
            return
        }
        val y = scroll.scrollY
        render()
        scroll.post { scroll.scrollTo(0, y) }
    }

    fun handleBack(): Boolean {
        if (!pickingApp) return false
        closePicker()
        return true
    }

    private fun closePicker() {
        hideKeyboard()
        pickingApp = false
        filterText = ""
        searchInput = null
        pickerListBox = null
        render()
    }

    private fun hideKeyboard() {
        val v = searchInput ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null)
        hideKeyboard()
        super.onDetachedFromWindow()
    }

    private fun side() = (resources.displayMetrics.widthPixels * 0.055f).toInt()

    private fun installedPackages(): Set<String> = apps.mapTo(HashSet()) { it.packageName }

    private fun appLabel(pkg: String): String =
        apps.firstOrNull { it.packageName == pkg }?.label ?: runCatching {
            val ai = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

    private fun render() {
        scroll.removeAllViews()
        if (pickingApp) {
            renderAppPicker()
            return
        }
        val side = side()
        val active = state.isActivelyProtecting
        val installed = installedPackages()

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }

        col.addView(TextView(context).apply {
            text = "LUMO"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(context).apply {
            text = "detox"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(12f))
            includeFontPadding = false
        })

        addMasterRow(col, active)

        if (state.blockedToday > 0 || state.streakDays > 0) {
            val parts = ArrayList<String>(3)
            if (state.blockedToday > 0) {
                parts += "${state.blockedToday} closed today"
                parts += "${DetoxLogic.formatSaved(state.savedMinutesToday())} saved"
            }
            if (state.streakDays > 0) parts += "${state.streakDays}d streak"
            col.addView(TextView(context).apply {
                text = parts.joinToString("  ·  ")
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(metro.accent)
                setPadding(0, fonts.dpi(4f), 0, fonts.dpi(10f))
            })
        }

        val installedSpecs = DetoxPresets.ALL.filter { r -> r.packages.any { it in installed } }
        val installedCustom = state.customPackages.filter { it in installed }.sortedBy { appLabel(it).lowercase() }

        addSection(col, "APPS")
        for (spec in installedSpecs) addInstalledAppRow(col, spec)
        for (pkg in installedCustom) addCustomAppRow(col, pkg)

        if (installedSpecs.isEmpty() && installedCustom.isEmpty()) {
            col.addView(TextView(context).apply {
                text = "no video or social apps found yet — add any app below"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(metro.subtle)
                setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
            })
        }

        addActionRow(col, "+ add another app", "block any installed app during detox", accentTitle = true) {
            pickingApp = true
            filterText = ""
            render()
        }

        addSection(col, "OPTIONS")
        addSwitchRow(
            col,
            title = "block in browsers",
            sub = if (state.blockBrowsers) "closes shorts & reels in chrome, firefox, brave" else "off",
            on = state.blockBrowsers
        ) {
            hub.setBlockBrowsers(!state.blockBrowsers)
        }
        addSwitchRow(
            col,
            title = "strict mode",
            sub = if (state.strictMode) "hold 4 seconds to turn detox off" else "instant toggle",
            on = state.strictMode
        ) {
            if (state.strictMode && active) {
                onToast("turn detox off first to disable strict mode")
            } else {
                hub.setStrictMode(!state.strictMode)
            }
        }
        if (!tilePinned) {
            addActionRow(col, "pin detox tile", "add the detox tile to your start screen", accentTitle = false) {
                onPinTile()
                onToast("detox tile pinned to start")
            }
        }

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addMasterRow(col: LinearLayout, active: Boolean) {
        val strictLock = active && state.strictMode
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(8f), 0, fonts.dpi(10f))
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val stateTv = TextView(context).apply {
            text = when {
                !state.serviceConnected -> "Off"
                strictLock -> "On · hold 4s to turn off"
                active -> "On"
                else -> "Off"
            }
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(if (active) metro.accent else metro.fg)
            includeFontPadding = false
        }
        val sw = MetroSwitchView(context, fonts, metro, active)
        row.addView(stateTv, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        wrap.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val subTv = TextView(context).apply {
            text = when {
                !state.serviceConnected -> "tap to enable phone control permission"
                active -> "blocking selected feeds and apps"
                else -> "tap to turn on"
            }
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (!state.serviceConnected) metro.accent else metro.subtle)
            setPadding(0, fonts.dpi(4f), 0, 0)
            includeFontPadding = false
        }
        wrap.addView(subTv)

        val holdBar = View(context).apply {
            setBackgroundColor(metro.accent)
            pivotX = 0f
            scaleX = 0f
            visibility = if (strictLock) View.VISIBLE else View.GONE
        }
        wrap.addView(holdBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(3f)).apply {
            topMargin = fonts.dpi(8f)
        })

        fun triggerToggle(anchor: View) {
            if (!state.serviceConnected) {
                if (!state.enabled) hub.setEnabled(true)
                onEnableAccessibility()
                return
            }
            val next = !state.enabled
            hub.setEnabled(next)
            if (next) {
                val loc = IntArray(2)
                anchor.getLocationInWindow(loc)
                onTriggerRipple(loc[0] + anchor.width / 2f, loc[1] + anchor.height / 2f)
            }
        }

        if (strictLock) {
            var holding = false
            var startAt = 0L
            val tick = object : Runnable {
                override fun run() {
                    if (!holding) return
                    val elapsed = SystemClock.uptimeMillis() - startAt
                    val frac = (elapsed.toFloat() / STRICT_HOLD_MS.toFloat()).coerceIn(0f, 1f)
                    holdBar.scaleX = frac
                    if (frac >= 1f) {
                        holding = false
                        hub.setEnabled(false)
                        onToast("detox off")
                    } else {
                        val rem = ((STRICT_HOLD_MS - elapsed + 999L) / 1000L).coerceAtLeast(1L)
                        stateTv.text = "keep holding… ${rem}s"
                        main.postDelayed(this, 16L)
                    }
                }
            }
            wrap.isClickable = true
            wrap.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holding = true
                        startAt = SystemClock.uptimeMillis()
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        main.removeCallbacks(tick)
                        main.post(tick)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (holding) {
                            holding = false
                            main.removeCallbacks(tick)
                            holdBar.animate().scaleX(0f).setDuration(140L).start()
                            stateTv.text = "On · hold 4s to turn off"
                        }
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> holding
                }
            }
        } else {
            wrap.isClickable = true
            wrap.setOnClickListener { triggerToggle(sw) }
            sw.setOnClickListener { triggerToggle(sw) }
        }

        col.addView(wrap, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addSection(col: LinearLayout, title: String) {
        col.addView(TextView(context).apply {
            text = title
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(20f), 0, fonts.dpi(4f))
        })
    }

    private fun addInstalledAppRow(col: LinearLayout, spec: DetoxAppSpec) {
        if (spec.options.size == 1) {
            val opt = spec.options.first()
            val on = opt.id in state.enabledOptions
            addSwitchRow(col, spec.label, if (on) "blocking whole app" else "off", on) {
                hub.toggleOption(opt.id)
            }
            return
        }

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(12f))
        }
        box.addView(TextView(context).apply {
            text = spec.label
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })

        val wholeOpt = spec.options.firstOrNull { it.kind == DetoxOptionKind.WHOLE_APP }
        val feedOpts = spec.options.filter { it.kind == DetoxOptionKind.FEED }

        val modes = ArrayList<Pair<String, Set<String>>>()
        modes += "off" to emptySet()
        if (feedOpts.size == 1) {
            modes += feedOpts[0].label.lowercase() to setOf(feedOpts[0].id)
        } else if (feedOpts.size >= 2) {
            modes += feedOpts[0].label.lowercase() to setOf(feedOpts[0].id)
            modes += "${feedOpts[0].label.lowercase()} + ${feedOpts[1].label.lowercase()}" to setOf(feedOpts[0].id, feedOpts[1].id)
        }
        if (wholeOpt != null) {
            modes += "whole app" to setOf(wholeOpt.id)
        }

        val currentForApp = spec.options.filter { it.id in state.enabledOptions }.mapTo(HashSet()) { it.id }
        val activeIndex = when {
            wholeOpt != null && wholeOpt.id in currentForApp -> modes.lastIndex
            currentForApp.isEmpty() -> 0
            feedOpts.size >= 2 && feedOpts[1].id in currentForApp -> 2
            else -> 1
        }

        val strip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, fonts.dpi(6f), 0, 0)
        }
        modes.forEachIndexed { idx, (label, targetSet) ->
            val selected = idx == activeIndex
            strip.addView(TextView(context).apply {
                text = label
                typeface = if (selected) fonts.semibold else fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(if (selected) (if (idx == 0) metro.fg else metro.accent) else metro.subtle)
                setPadding(0, fonts.dpi(4f), fonts.dpi(22f), fonts.dpi(4f))
                isClickable = true
                setOnClickListener { hub.setAppOptions(spec.id, targetSet) }
            })
        }
        box.addView(strip)
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addCustomAppRow(col: LinearLayout, pkg: String) {
        addSwitchRow(col, appLabel(pkg), "blocking whole app", true) {
            hub.toggleCustomPackage(pkg)
        }
    }

    private fun addSwitchRow(col: LinearLayout, title: String, sub: String, on: Boolean, onTap: () -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            setOnClickListener { onTap() }
        }
        val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        txt.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(if (on) metro.accent else metro.subtle)
            includeFontPadding = false
        })
        row.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = fonts.dpi(10f) })
        val sw = MetroSwitchView(context, fonts, metro, on)
        sw.setOnClickListener { onTap() }
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addActionRow(col: LinearLayout, title: String, sub: String, accentTitle: Boolean, onTap: () -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }
        box.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(if (accentTitle) metro.accent else metro.fg)
            includeFontPadding = false
        })
        box.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(metro.subtle)
            includeFontPadding = false
        })
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun renderAppPicker() {
        val side = side()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }
        col.addView(TextView(context).apply {
            text = "DETOX"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(context).apply {
            text = "block apps"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 48f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(14f))
            includeFontPadding = false
        })

        val input = EditText(context).apply {
            hint = "search apps"
            setText(filterText)
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(metro.fg)
            setHintTextColor(metro.subtle)
            setSingleLine(true)
            background = GradientDrawable().apply {
                setColor(metro.chrome)
                setStroke(fonts.dpi(1.5f), metro.accent)
            }
            setPadding(fonts.dpi(14f), fonts.dpi(12f), fonts.dpi(14f), fonts.dpi(12f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    filterText = s?.toString().orEmpty()
                    renderPickerList()
                }
            })
        }
        searchInput = input
        col.addView(input, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = fonts.dpi(14f)
        })

        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        pickerListBox = listBox
        col.addView(listBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        renderPickerList()

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun renderPickerList() {
        val box = pickerListBox ?: return
        box.removeAllViews()
        val q = filterText.trim().lowercase()
        val candidates = apps
            .distinctBy { it.packageName }
            .filter {
                it.packageName != context.packageName &&
                    it.packageName !in DetoxPresets.ALL_PRESET_PACKAGES &&
                    (q.isEmpty() || it.label.lowercase().contains(q))
            }
            .sortedWith(compareByDescending<AppEntry> { it.packageName in state.customPackages }.thenBy { it.label.lowercase() })

        if (candidates.isEmpty()) {
            box.addView(TextView(context).apply {
                text = "no matching apps"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(metro.subtle)
                setPadding(0, fonts.dpi(12f), 0, 0)
            })
            return
        }

        for (app in candidates) {
            val blocked = app.packageName in state.customPackages
            addSwitchRow(box, app.label, if (blocked) "blocked during detox" else "allowed", blocked) {
                hub.toggleCustomPackage(app.packageName)
            }
        }
    }

    private companion object {
        const val STRICT_HOLD_MS = 4_000L
    }
}
