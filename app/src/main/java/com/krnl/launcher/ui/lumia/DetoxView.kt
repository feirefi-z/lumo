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
import com.krnl.launcher.domain.DetoxOption
import com.krnl.launcher.domain.DetoxOptionKind
import com.krnl.launcher.domain.DetoxPresets
import com.krnl.launcher.domain.DetoxState
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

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
    private val onToast: (String) -> Unit
) : FrameLayout(context) {

    private var state: DetoxState = hub.state.value
    private var pickingApp = false
    private var filterText = ""
    private val expandedApps = HashSet<String>()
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
        val installed = apps.mapTo(HashSet()) { it.packageName }
        for (spec in DetoxPresets.ALL) {
            if (spec.options.size > 1 && spec.packages.any { it in installed }) {
                expandedApps.add(spec.id)
            }
        }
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
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(4f))
            includeFontPadding = false
        })
        col.addView(TextView(context).apply {
            text = "choose what to block inside each app — chats stay open"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, side)
        })

        if (!state.serviceConnected) {
            addPermissionCard(col, side)
        } else {
            addMasterToggle(col, side, active)
        }

        addStatsAndChart(col, side)

        val installedSpecs = DetoxPresets.ALL.filter { r -> r.packages.any { it in installed } }
        val missingSpecs = DetoxPresets.ALL.filter { r -> r.packages.none { it in installed } }

        addSection(col, "APPS")
        for (spec in installedSpecs) addAppCard(col, spec, installed = true)
        for (pkg in state.customPackages.sortedBy { appLabel(it).lowercase() }) {
            addCustomAppRow(col, pkg)
        }

        addOutlineButton(col, "+ block any other app", side) {
            pickingApp = true
            filterText = ""
            render()
        }

        if (missingSpecs.isNotEmpty()) {
            addSection(col, "PROTECTED ONCE INSTALLED")
            for (spec in missingSpecs) addAppCard(col, spec, installed = false)
        }

        addSection(col, "OPTIONS")
        addOptionToggle(
            col,
            title = "block in browsers",
            sub = if (state.blockBrowsers) "on · closes shorts, reels & tiktok in chrome, firefox, brave" else "off",
            on = state.blockBrowsers,
            accentSub = state.blockBrowsers
        ) {
            hub.setBlockBrowsers(!state.blockBrowsers)
        }
        addOptionToggle(
            col,
            title = "strict mode",
            sub = if (state.strictMode) "on · hold 4 seconds to turn detox off" else "off · instant toggle",
            on = state.strictMode,
            accentSub = state.strictMode
        ) {
            if (state.strictMode && active) {
                onToast("turn detox off first to disable strict mode")
            } else {
                hub.setStrictMode(!state.strictMode)
            }
        }

        if (!tilePinned) {
            addPrimaryButton(col, "pin detox tile to start", side) {
                onPinTile()
                onToast("detox tile pinned to start")
            }
        }

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addPermissionCard(col: LinearLayout, side: Int) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(metro.chrome)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
        }
        box.addView(View(context).apply { setBackgroundColor(metro.accent) },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(4f)))
        val pad = fonts.dpi(16f)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        inner.addView(TextView(context).apply {
            text = "ONE PERMISSION NEEDED"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(metro.accent)
        })
        inner.addView(TextView(context).apply {
            text = "turn on phone control"
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(6f))
        })
        inner.addView(TextView(context).apply {
            text = "Lumo uses Android Accessibility to spot Shorts, Reels or blocked apps and close them instantly. Everything stays on your phone."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(1f), 1.15f)
        })
        box.addView(inner)
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = fonts.dpi(12f)
        })
        addPrimaryButton(col, "enable protection", side) {
            if (!state.enabled) hub.setEnabled(true)
            onEnableAccessibility()
        }
    }

    private fun addMasterToggle(col: LinearLayout, side: Int, active: Boolean) {
        val strictLock = active && state.strictMode
        val card = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(if (active) metro.accent else metro.chrome)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
            clipChildren = true
        }

        val holdFill = View(context).apply {
            setBackgroundColor(0x4D000000)
            pivotX = 0f
            scaleX = 0f
            visibility = if (strictLock) View.VISIBLE else View.GONE
        }
        card.addView(holdFill, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = fonts.dpi(16f)
            setPadding(p, p, p, p)
        }
        val txtCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txtCol.addView(TextView(context).apply {
            text = if (active) "DETOX ACTIVE" else "DETOX OFF"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (active) WHITE_70 else metro.accent)
        })
        val statusTv = TextView(context).apply {
            text = when {
                strictLock -> "hold 4s to turn off"
                active -> "protection is on"
                else -> "tap to enable"
            }
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(if (active) Color.WHITE else metro.fg)
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, 0)
        }
        txtCol.addView(statusTv)
        row.addView(txtCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val sw = MetroSwitchView(
            context, fonts,
            if (active) metro.copy(accent = Color.WHITE, fg = Color.WHITE, bg = metro.accent) else metro,
            active
        )
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        card.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (strictLock) {
            var holding = false
            var startAt = 0L
            val tick = object : Runnable {
                override fun run() {
                    if (!holding) return
                    val elapsed = SystemClock.uptimeMillis() - startAt
                    val frac = (elapsed.toFloat() / STRICT_HOLD_MS.toFloat()).coerceIn(0f, 1f)
                    holdFill.scaleX = frac
                    if (frac >= 1f) {
                        holding = false
                        hub.setEnabled(false)
                        onToast("detox protection off")
                    } else {
                        val rem = ((STRICT_HOLD_MS - elapsed + 999L) / 1000L).coerceAtLeast(1L)
                        statusTv.text = "keep holding… ${rem}s"
                        main.postDelayed(this, 16L)
                    }
                }
            }
            card.isClickable = true
            card.setOnTouchListener { v, ev ->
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
                            holdFill.animate().scaleX(0f).setDuration(140L).start()
                            statusTv.text = "hold 4s to turn off"
                        }
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> holding
                }
            }
        } else {
            card.isClickable = true
            card.attachTilt()
            card.setOnClickListener {
                val next = !state.enabled
                hub.setEnabled(next)
                onToast(if (next) "detox protection on" else "detox protection off")
            }
        }

        col.addView(card, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = fonts.dpi(12f)
        })
    }

    private fun addStatsAndChart(col: LinearLayout, side: Int) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(metro.chrome)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
            val p = fonts.dpi(14f)
            setPadding(p, p, p, p)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun stat(value: String, label: String) {
            val s = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            s.addView(TextView(context).apply {
                text = value
                typeface = fonts.light
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                letterSpacing = -1f / 56f
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            s.addView(TextView(context).apply {
                text = label
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(metro.subtle)
                includeFontPadding = false
            })
            row.addView(s, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        stat(state.blockedToday.toString(), "blocked today")
        stat(DetoxLogic.formatSaved(state.savedMinutesToday()), "saved today")
        stat("${state.streakDays}d", "streak")
        box.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val weekTotal = state.weekTotal()
        box.addView(TextView(context).apply {
            text = if (weekTotal > 0) "LAST 7 DAYS · $weekTotal blocks · ${DetoxLogic.formatSaved(weekTotal * DetoxLogic.MINUTES_SAVED_PER_BLOCK)} saved" else "LAST 7 DAYS"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(14f), 0, fonts.dpi(6f))
        })
        box.addView(
            WeekBarChartView(context, fonts, metro, state.weekCounts),
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(68f))
        )

        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = side / 2
        })
    }

    private fun addSection(col: LinearLayout, title: String) {
        col.addView(TextView(context).apply {
            text = title
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(18f), 0, fonts.dpi(4f))
        })
    }

    private fun addAppCard(col: LinearLayout, spec: DetoxAppSpec, installed: Boolean) {
        val multi = spec.options.size > 1
        val singleOpt = if (!multi) spec.options.first() else null
        val expanded = multi && spec.id in expandedApps
        val summary = DetoxLogic.summaryForApp(spec, state.enabledOptions)
        val anyOn = spec.options.any { it.id in state.enabledOptions }

        val wrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener {
                if (singleOpt != null) {
                    hub.toggleOption(singleOpt.id)
                } else {
                    if (spec.id in expandedApps) expandedApps.remove(spec.id) else expandedApps.add(spec.id)
                    val y = scroll.scrollY
                    render()
                    scroll.post { scroll.scrollTo(0, y) }
                }
            }
        }
        val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(context).apply {
            text = spec.label
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
            setTextColor(if (installed) metro.fg else metro.subtle)
            includeFontPadding = false
        })
        val subText = when {
            !installed && anyOn -> "$summary · auto-blocks once installed"
            !installed -> "not installed · tap to configure"
            else -> summary
        }
        txt.addView(TextView(context).apply {
            text = subText
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(if (anyOn && installed) metro.accent else metro.subtle)
            includeFontPadding = false
        })
        head.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        if (singleOpt != null) {
            val sw = MetroSwitchView(context, fonts, metro, singleOpt.id in state.enabledOptions)
            sw.setOnClickListener { hub.toggleOption(singleOpt.id) }
            head.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        } else {
            head.addView(TextView(context).apply {
                text = if (expanded) "−" else "+"
                typeface = fonts.light
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                setTextColor(if (anyOn) metro.accent else metro.subtle)
                setPadding(fonts.dpi(12f), 0, fonts.dpi(4f), 0)
            })
        }
        wrap.addView(head, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (expanded) {
            val wholeOn = spec.options.any { it.kind == DetoxOptionKind.WHOLE_APP && it.id in state.enabledOptions }
            val subBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(metro.chrome)
                    if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.5f)
                }
                setPadding(fonts.dpi(14f), fonts.dpi(6f), fonts.dpi(14f), fonts.dpi(6f))
            }
            for (opt in spec.options) {
                addSubOptionRow(subBox, opt, overriddenByWhole = wholeOn && opt.kind != DetoxOptionKind.WHOLE_APP)
            }
            wrap.addView(subBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = fonts.dpi(6f)
            })
        }

        col.addView(wrap, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addSubOptionRow(parent: LinearLayout, opt: DetoxOption, overriddenByWhole: Boolean) {
        val on = opt.id in state.enabledOptions
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
            isClickable = true
            setOnClickListener { hub.toggleOption(opt.id) }
        }
        val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(context).apply {
            text = opt.label
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(if (overriddenByWhole) metro.subtle else metro.fg)
            includeFontPadding = false
        })
        txt.addView(TextView(context).apply {
            text = if (overriddenByWhole) "included (whole app is blocked)" else opt.description
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(if (on && !overriddenByWhole) metro.accent else metro.subtle)
            includeFontPadding = false
        })
        row.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = fonts.dpi(10f) })
        val sw = MetroSwitchView(context, fonts, metro, on)
        sw.setOnClickListener { hub.toggleOption(opt.id) }
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        parent.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addOptionToggle(col: LinearLayout, title: String, sub: String, on: Boolean, accentSub: Boolean, onTap: () -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }
        val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        txt.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(if (accentSub) metro.accent else metro.subtle)
            includeFontPadding = false
        })
        row.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = fonts.dpi(10f) })
        val sw = MetroSwitchView(context, fonts, metro, on)
        sw.setOnClickListener { onTap() }
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun addCustomAppRow(col: LinearLayout, pkg: String) {
        val label = appLabel(pkg)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            attachTilt()
            setOnClickListener { hub.toggleCustomPackage(pkg) }
        }
        val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(context).apply {
            text = label
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        txt.addView(TextView(context).apply {
            text = "blocking whole app · tap to remove"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(metro.accent)
            includeFontPadding = false
        })
        row.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val sw = MetroSwitchView(context, fonts, metro, true)
        sw.setOnClickListener { hub.toggleCustomPackage(pkg) }
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.5f)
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
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
                isClickable = true
                attachTilt()
                setOnClickListener { hub.toggleCustomPackage(app.packageName) }
            }
            val txt = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            txt.addView(TextView(context).apply {
                text = app.label
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            txt.addView(TextView(context).apply {
                text = if (blocked) "blocked during detox" else "allowed"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (blocked) metro.accent else metro.subtle)
                includeFontPadding = false
            })
            row.addView(txt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val sw = MetroSwitchView(context, fonts, metro, blocked)
            sw.setOnClickListener { hub.toggleCustomPackage(app.packageName) }
            row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
            box.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun addPrimaryButton(col: LinearLayout, label: String, side: Int, onTap: () -> Unit) {
        col.addView(TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.65f)
            }
            setPadding(0, fonts.dpi(14f), 0, fonts.dpi(14f))
            isClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = fonts.dpi(12f)
            bottomMargin = side / 2
        })
    }

    private fun addOutlineButton(col: LinearLayout, label: String, side: Int, onTap: () -> Unit) {
        col.addView(TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setTextColor(metro.fg)
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(fonts.dpi(2f), metro.subtle)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.65f)
            }
            setPadding(0, fonts.dpi(12f), 0, fonts.dpi(12f))
            isClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = fonts.dpi(12f)
            bottomMargin = side / 2
        })
    }

    private companion object {
        const val STRICT_HOLD_MS = 4_000L
    }
}

private class WeekBarChartView(
    context: Context,
    private val fonts: MetroFonts,
    private val metro: Metro,
    counts: List<Int>
) : View(context) {

    private val values = DetoxLogic.normalizeWeek(counts)
    private val labels: List<String> = run {
        val today = LocalDate.now()
        (6 downTo 0).map { back ->
            today.minusDays(back.toLong()).dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
        }
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = fonts.semibold
        textSize = fonts.sp(11f)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val maxVal = values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val fm = textPaint.fontMetrics
        val labelH = fm.descent - fm.ascent + fonts.dp(4f)
        val chartH = (h - labelH - fonts.dp(4f)).coerceAtLeast(fonts.dp(8f))
        val slotW = w / 7f
        val barW = (slotW * 0.48f).coerceAtLeast(fonts.dp(6f))
        val minBarH = fonts.dp(3f)

        for (i in 0 until 7) {
            val v = values[i]
            val isToday = i == 6
            val cx = slotW * i + slotW / 2f
            val bh = if (v == 0) minBarH else (minBarH + (chartH - minBarH) * (v.toFloat() / maxVal.toFloat()))
            val top = chartH - bh
            barPaint.color = when {
                isToday && v > 0 -> metro.accent
                v > 0 -> (metro.accent and 0x00FFFFFF) or 0x80000000.toInt()
                else -> (metro.subtle and 0x00FFFFFF) or 0x44000000
            }
            canvas.drawRect(cx - barW / 2f, top, cx + barW / 2f, chartH, barPaint)

            textPaint.color = if (isToday) metro.fg else metro.subtle
            canvas.drawText(labels[i], cx, h - fm.descent, textPaint)
        }
    }
}
