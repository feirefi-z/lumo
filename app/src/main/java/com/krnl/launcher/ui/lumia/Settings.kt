package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.data.repository.StartPrefs

class SettingsOverlayView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var prefs: StartPrefs,
    private val topInsetPx: Int,
    private val bottomInsetPx: Int,
    private val onPicking: (Boolean) -> Unit,
    private val onAccent: (String) -> Unit,
    private val onLight: (Boolean) -> Unit,
    private val onMoreTiles: (Boolean) -> Unit,
    private val onHaptics: (Boolean) -> Unit,
    private val onAppColors: (Boolean) -> Unit,
    private val onAiMode: () -> Unit,
    private val detoxLabel: () -> String,
    private val onDetox: () -> Unit,
    private val onRounded: (Boolean) -> Unit,
    private val upiLabel: () -> String,
    private val onUpiApp: () -> Unit,
    private val onDefaultHome: () -> Unit,
    private val barLabel: () -> String,
    private val onBarMode: () -> Unit,
    private val updateLabel: () -> String,
    private val updateBanner: () -> String?,
    private val onUpdate: () -> Unit,
    private val onPermissions: () -> Unit,
    private val onGuide: () -> Unit
) : FrameLayout(context) {

    private var picking = false
    private var bannerBox: LinearLayout? = null
    private var bannerSub: TextView? = null
    private var bgSub: TextView? = null
    private var accentSub: TextView? = null
    private var appColorsState: TextView? = null
    private var roundedState: TextView? = null
    private var roundedSwitch: MetroSwitchView? = null
    private var upiSub: TextView? = null
    private var barSub: TextView? = null
    private var updSub: TextView? = null
    private var detoxSub: TextView? = null
    private var appColorsSwitch: MetroSwitchView? = null
    private var moreTilesState: TextView? = null
    private var moreTilesSwitch: MetroSwitchView? = null
    private var hapticsState: TextView? = null
    private var hapticsSwitch: MetroSwitchView? = null
    private var pickerView: FrameLayout? = null
    private val mainScroll: ScrollView

    init {
        setBackgroundColor(metro.bg)
        isClickable = true
        mainScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        addView(mainScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildMainContent()
    }

    fun update(nextPrefs: StartPrefs, nextMetro: Metro, nextPicking: Boolean) {
        val themeChanged = nextMetro.light != metro.light || nextMetro.accent != metro.accent
        prefs = nextPrefs
        metro = nextMetro
        setBackgroundColor(metro.bg)
        if (themeChanged) {
            buildMainContent()
        } else {
            syncValues()
        }
        if (nextPicking != picking) {
            picking = nextPicking
            if (picking) showPicker() else hidePicker()
        }
    }

    fun refreshLabels() {
        syncValues()
    }

    private fun buildMainContent() {
        mainScroll.removeAllViews()
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }

        col.addView(TextView(context).apply {
            text = "SETTINGS"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(context).apply {
            text = "start+theme"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        val bBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.65f)
            }
            val p = fonts.dpi(14f)
            setPadding(p, p, p, p)
            isClickable = true
            attachTilt()
            setOnClickListener { onUpdate() }
        }
        bBox.addView(TextView(context).apply {
            text = "UPDATE AVAILABLE"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(WHITE_70)
        })
        val bSub = TextView(context).apply {
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, 0)
        }
        bBox.addView(bSub)
        bannerBox = bBox
        bannerSub = bSub
        val bannerText = updateBanner()
        bBox.visibility = if (bannerText != null) View.VISIBLE else View.GONE
        if (bannerText != null) bSub.text = bannerText
        col.addView(bBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = fonts.dpi(10f)
        })

        addSection(col, "APPEARANCE")
        bgSub = addItem(col, "background", if (prefs.light) "light" else "dark", false) { onLight(!prefs.light) }
        accentSub = addItem(col, "accent colour", prefs.accent, true) { onPicking(true) }

        val (acLabel, acSw) = addToggle(col, "app colours", "let apps paint their tiles in their own colour", prefs.appColors) {
            onAppColors(!prefs.appColors)
        }
        appColorsState = acLabel; appColorsSwitch = acSw

        val (rdLabel, rdSw) = addToggle(col, "rounded corners", "soften the corners of every tile", prefs.rounded) {
            onRounded(!prefs.rounded)
        }
        roundedState = rdLabel; roundedSwitch = rdSw

        addSection(col, "START & CONTROLS")
        val (mtLabel, mtSw) = addToggle(col, "show more tiles", "fit three medium tiles across Start", prefs.moreTiles) {
            onMoreTiles(!prefs.moreTiles)
        }
        moreTilesState = mtLabel; moreTilesSwitch = mtSw

        val (hpLabel, hpSw) = addToggle(col, "vibrate on touch", "a short tick when tiles are pressed", prefs.haptics) {
            onHaptics(!prefs.haptics)
        }
        hapticsState = hpLabel; hapticsSwitch = hpSw

        barSub = addItem(col, "bottom bar", barLabel(), true) {
            onBarMode()
            barSub?.let { it.text = barLabel() }
        }

        addSection(col, "FEATURES")
        addItem(col, "ai mode", "claude and antigravity on your phone", true) { onAiMode() }
        detoxSub = addItem(col, "detox mode", detoxLabel(), true) { onDetox() }
        if (com.krnl.launcher.domain.WidgetKind.PAY.available) {
            upiSub = addItem(col, "payments app", upiLabel(), true) {
                onUpiApp()
                upiSub?.let { it.text = upiLabel() }
            }
        }

        addSection(col, "SYSTEM")
        updSub = addItem(col, "updates", updateLabel(), true) {
            onUpdate()
            updSub?.let { it.text = updateLabel() }
        }
        addItem(col, "permissions & setup", "screen time, now playing, notifications, updates", false) { onPermissions() }
        addItem(col, "default home", "make lumo your start screen", false) { onDefaultHome() }
        addItem(col, "guided tour", "a quick 3-step walk through Start", false) { onGuide() }

        col.addView(TextView(context).apply {
            text = "Selawik font © Microsoft, SIL Open Font License 1.1"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setPadding(0, side, 0, 0)
        })

        mainScroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun syncValues() {
        bgSub?.text = if (prefs.light) "light" else "dark"
        accentSub?.text = prefs.accent
        accentSub?.setTextColor(metro.accent)
        upiSub?.let { it.text = upiLabel() }
        barSub?.let { it.text = barLabel() }
        updSub?.let { it.text = updateLabel() }
        detoxSub?.let { it.text = detoxLabel() }
        val bannerText = updateBanner()
        bannerBox?.visibility = if (bannerText != null) View.VISIBLE else View.GONE
        if (bannerText != null) bannerSub?.text = bannerText
        appColorsState?.text = if (prefs.appColors) "On" else "Off"
        appColorsSwitch?.setChecked(prefs.appColors, animate = true)
        roundedState?.text = if (prefs.rounded) "On" else "Off"
        roundedSwitch?.setChecked(prefs.rounded, animate = true)
        moreTilesState?.text = if (prefs.moreTiles) "On" else "Off"
        moreTilesSwitch?.setChecked(prefs.moreTiles, animate = true)
        hapticsState?.text = if (prefs.haptics) "On" else "Off"
        hapticsSwitch?.setChecked(prefs.haptics, animate = true)
    }

    private fun addSection(parent: LinearLayout, label: String) {
        parent.addView(TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(18f), 0, fonts.dpi(2f))
        })
    }

    private fun addItem(parent: LinearLayout, title: String, sub: String, accentSub: Boolean, onTap: () -> Unit): TextView {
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        val subTv = TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (accentSub) metro.accent else metro.subtle)
            includeFontPadding = false
        }
        box.addView(subTv)
        parent.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return subTv
    }

    private fun addToggle(
        parent: LinearLayout,
        title: String,
        sub: String,
        on: Boolean,
        onToggle: () -> Unit
    ): Pair<TextView, MetroSwitchView> {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            setOnClickListener { onToggle() }
        }
        box.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        box.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            includeFontPadding = false
        })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(8f), 0, 0)
        }
        val stateTv = TextView(context).apply {
            text = if (on) "On" else "Off"
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            includeFontPadding = false
        }
        val sw = MetroSwitchView(context, fonts, metro, on)
        row.addView(stateTv, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw, LinearLayout.LayoutParams(fonts.dpi(72f), fonts.dpi(30f)))
        box.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        parent.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return stateTv to sw
    }

    private fun showPicker() {
        pickerView?.let { removeView(it) }
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val gap = (screenW * 0.025f).toInt()
        val cell = (screenW - side * 2 - gap * 3) / 4

        val wrap = FrameLayout(context).apply {
            setBackgroundColor(metro.bg)
            isClickable = true
            alpha = 0f
            translationY = resources.displayMetrics.heightPixels / 6f
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + side, side, bottomInsetPx + side)
        }
        col.addView(TextView(context).apply {
            text = "ACCENTS"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
            setPadding(0, 0, 0, side)
        })

        val chunks = Accents.chunked(4)
        chunks.forEachIndexed { rIdx, line ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            line.forEachIndexed { cIdx, accent ->
                val selected = accent.name == prefs.accent
                val swatch = FrameLayout(context).apply {
                    if (selected) {
                        setBackgroundColor(metro.fg)
                        val p = fonts.dpi(3f)
                        setPadding(p, p, p, p)
                    }
                    isClickable = true
                    attachTilt()
                    setOnClickListener {
                        onAccent(accent.name)
                        onPicking(false)
                    }
                }
                if (selected) {
                    val innerBg = FrameLayout(context).apply {
                        setBackgroundColor(metro.bg)
                        val p = fonts.dpi(2f)
                        setPadding(p, p, p, p)
                    }
                    innerBg.addView(View(context).apply { setBackgroundColor(accent.color) }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    swatch.addView(innerBg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                } else {
                    swatch.setBackgroundColor(accent.color)
                }
                val lp = LinearLayout.LayoutParams(cell, cell).apply {
                    if (cIdx > 0) marginStart = gap
                }
                row.addView(swatch, lp)
            }
            val rlp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (rIdx > 0) topMargin = gap
            }
            col.addView(row, rlp)
        }

        col.addView(TextView(context).apply {
            text = prefs.accent
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.fg)
            setPadding(0, side, 0, 0)
        })

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        wrap.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        pickerView = wrap
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wrap.animate().alpha(1f).translationY(0f).setDuration(300L).setInterpolator(MetroEase).start()
    }

    private fun hidePicker() {
        val view = pickerView ?: return
        pickerView = null
        view.animate().alpha(0f).setDuration(120L).withEndAction { removeView(view) }.start()
    }
}

internal class MetroSwitchView(
    context: Context,
    private val fonts: MetroFonts,
    private val metro: Metro,
    initial: Boolean
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var checked = initial
    private val thumb = FloatAnim(if (initial) 1f else 0f)

    fun setChecked(on: Boolean, animate: Boolean) {
        if (checked == on) return
        checked = on
        if (animate) {
            thumb.animateTo(if (on) 1f else 0f, 160L, SystemClock.uptimeMillis(), MetroEase)
        } else {
            thumb.snap(if (on) 1f else 0f)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val nowMs = SystemClock.uptimeMillis()
        val active = thumb.step(nowMs)
        val w = width.toFloat()
        val h = height.toFloat()
        val border = fonts.dp(2f)
        val pad = fonts.dp(4f)

        if (checked) {
            paint.style = Paint.Style.FILL
            paint.color = metro.accent
            canvas.drawRect(pad, pad, w - pad, h - pad, paint)
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = border
        paint.color = metro.fg
        val half = border / 2f
        canvas.drawRect(half, half, w - half, h - half, paint)

        val thumbW = fonts.dp(16f)
        val thumbX = fonts.dp(52f) * thumb.value
        paint.style = Paint.Style.FILL
        paint.color = metro.fg
        canvas.drawRect(thumbX, 0f, thumbX + thumbW, h, paint)

        if (active) postInvalidateOnAnimation()
    }
}
