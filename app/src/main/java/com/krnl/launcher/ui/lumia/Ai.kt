package com.krnl.launcher.ui.lumia

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.ai.AgentInfo
import com.krnl.launcher.ai.AiHub
import com.krnl.launcher.ai.AiState
import com.krnl.launcher.ai.ChatLine
import com.krnl.launcher.ai.ChatThread
import com.krnl.launcher.ai.ModelOption
import com.krnl.launcher.data.repository.CustomWidgetHost
import com.krnl.launcher.data.repository.CustomWidgetStore
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.TileSize
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun FrameLayout.side() = (resources.displayMetrics.widthPixels * 0.05f).toInt()

private fun header(context: Context, fonts: MetroFonts, metro: Metro, col: LinearLayout, small: String, big: String, side: Int) {
    col.addView(TextView(context).apply {
        text = small
        typeface = fonts.semibold
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(metro.fg)
    })
    col.addView(TextView(context).apply {
        text = big
        typeface = fonts.light
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
        letterSpacing = -1f / 56f
        setTextColor(metro.fg)
        translationX = -fonts.dp(2f)
        setPadding(0, fonts.dpi(2f), 0, side)
        includeFontPadding = false
    })
}

class AiSetupView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val hub: AiHub,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onRequestPermission: () -> Unit,
    private val onOpenChat: (String) -> Unit,
    private val onToast: (String) -> Unit,
    private val onSettings: (() -> Unit)? = null
) : FrameLayout(context) {

    private var st: AiState = hub.state.value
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

    fun update(next: AiState, nextMetro: Metro) {
        if (next == st && nextMetro == metro) return
        st = next
        metro = nextMetro
        setBackgroundColor(metro.bg)
        val y = scroll.scrollY
        render()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun render() {
        scroll.removeAllViews()
        val side = side()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(context).apply {
            text = "LUMO"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (onSettings != null) {
            topRow.addView(TextView(context).apply {
                text = "settings"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(metro.accent)
                setPadding(fonts.dpi(10f), fonts.dpi(6f), 0, fonts.dpi(6f))
                isClickable = true
                setOnClickListener { onSettings.invoke() }
            })
        }
        col.addView(topRow)
        col.addView(TextView(context).apply {
            text = "ai mode"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        col.addView(TextView(context).apply {
            text = "Run Claude Code and Antigravity on this phone with your own accounts. They live in Termux, can search the web, and can use your phone for you when you ask."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, side)
        })

        section(col, "SET UP")
        val termuxDone = st.termux
        step(col, 1, "termux", when {
            termuxDone -> "installed" to State.DONE
            else -> "tap to download it, tap install (allow your browser if asked), then open termux once" to State.TODO
        }) { hub.openTermuxPage() }

        step(col, 2, "let lumo use termux", when {
            !termuxDone -> "after termux" to State.WAIT
            st.permitted -> "allowed" to State.DONE
            else -> "tap, then allow" to State.TODO
        }) { if (termuxDone && !st.permitted) onRequestPermission() }

        val linkSub = when {
            !st.permitted -> "after the step above" to State.WAIT
            st.checking && !st.linked -> "checking…" to State.BUSY
            st.needsPaste -> "tap to copy one line, paste it in termux, press enter, come back" to State.TODO
            st.preparing -> "setting up termux, this takes a minute…" to State.BUSY
            st.linked && st.prepared -> "connected" to State.DONE
            st.linked -> "tap to finish setting up" to State.TODO
            else -> "tap to connect" to State.TODO
        }
        step(col, 3, "connect", linkSub) {
            when {
                !st.permitted -> Unit
                st.needsPaste -> {
                    hub.copyPasteLine()
                    onToast("copied, paste it in termux")
                    hub.openTermux()
                }
                else -> hub.refresh(force = st.linked && !st.prepared)
            }
        }

        step(col, 4, "phone control", if (st.control) "on, agents can read the screen and tap for you" to State.DONE
        else "tap, find Lumo phone control, turn it on" to State.TODO) { hub.openAccessibilitySettings() }

        if (!st.control && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            col.addView(TextView(context).apply {
                text = "blocked as a restricted setting? tap here → tap ⋮ top right → allow restricted settings"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(metro.accent)
                setPadding(fonts.dpi(24f), 0, 0, fonts.dpi(10f))
                isClickable = true
                setOnClickListener { hub.openAppInfo() }
            })
        }

        step(col, 5, "keep agents running", "tap, then set termux battery to unrestricted" to State.OPTIONAL) { hub.openTermuxBattery() }

        section(col, "AGENTS")
        for (a in st.agents) agentRow(col, a)

        section(col, "SAFETY")
        val ask = hub.askBeforeRisky
        row(col, "ask before sending", if (ask) "on, lumo checks with you before an agent sends, pays, deletes or calls" else "off, agents act without asking", if (ask) metro.accent else metro.subtle) {
            hub.setAskBeforeRisky(!ask)
            render()
        }

        if (st.note.isNotBlank()) {
            col.addView(TextView(context).apply {
                text = st.note
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(metro.subtle)
                setPadding(0, side, 0, 0)
            })
        }

        if (st.anyReady) {
            val first = st.agents.first { it.ready }.id
            col.addView(TextView(context).apply {
                text = "open chat"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setBackgroundColor(metro.accent)
                setPadding(0, fonts.dpi(14f), 0, fonts.dpi(14f))
                isClickable = true
                attachTilt()
                setOnClickListener { onOpenChat(if (st.agent(hub.lastAgent)?.ready == true) hub.lastAgent else first) }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = side })
        }
        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private enum class State { DONE, TODO, BUSY, WAIT, OPTIONAL }

    private fun section(col: LinearLayout, label: String) {
        col.addView(TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(18f), 0, fonts.dpi(2f))
        })
    }

    private fun step(col: LinearLayout, n: Int, title: String, sub: Pair<String, State>, onTap: () -> Unit) {
        val (text, state) = sub
        val subColor = when (state) {
            State.DONE -> metro.subtle
            State.TODO, State.BUSY -> metro.accent
            State.WAIT, State.OPTIONAL -> metro.subtle
        }
        val mark = when (state) {
            State.DONE -> "✓  "
            else -> "$n  "
        }
        row(col, mark + title, text, subColor, dim = state == State.WAIT, onTap = onTap)
    }

    private fun agentRow(col: LinearLayout, a: AgentInfo) {
        val canAct = st.linked && st.prepared
        val busyCheck = (st.checking || st.preparing) && !a.installed
        val (sub, color) = when {
            !canAct && (st.checking || st.preparing) -> "checking…" to metro.subtle
            !canAct -> "finish set up first" to metro.subtle
            a.installing -> (a.progress.ifBlank { "installing…" }) to metro.accent
            busyCheck -> "checking…" to metro.subtle
            !a.installed && a.error.isNotBlank() -> "install failed: ${a.error.take(120)} · tap to retry" to metro.accent
            !a.installed -> (if (a.id == "claude") "not installed, about 250 MB · tap to install" else "not installed, about 120 MB · tap to install") to metro.accent
            !a.signedIn -> "installed ${a.version} · tap to sign in" to metro.accent
            else -> "ready ${a.version} · tap to chat, hold to sign in again" to metro.subtle
        }
        val box = row(col, a.name, sub, color, dim = !canAct || busyCheck) {
            if (!canAct || a.installing || busyCheck) return@row
            when {
                !a.installed -> hub.install(a.id)
                !a.signedIn -> hub.login(a.id)
                else -> onOpenChat(a.id)
            }
        }
        box.setOnLongClickListener {
            if (canAct && a.installed) hub.login(a.id)
            true
        }
    }

    private fun row(col: LinearLayout, title: String, sub: String, subColor: Int, dim: Boolean = false, onTap: () -> Unit): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            isLongClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }
        box.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(if (dim) metro.disabled else metro.fg)
            includeFontPadding = false
        })
        box.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (dim) metro.disabled else subColor)
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, 0)
        })
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return box
    }
}

class ChatView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val hub: AiHub,
    private var agent: String,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onSetup: () -> Unit,
    private val onAgent: (String) -> Unit,
    private val onToast: (String) -> Unit = {},
    private val onSettings: (() -> Unit)? = null,
    private val onPinWidget: ((CustomWidgetSpec) -> Boolean)? = null,
    private val isWidgetPinned: ((String) -> Boolean)? = null,
    initialWidgetMaker: Boolean = false,
    initialEditWidgetId: String? = null
) : FrameLayout(context) {

    private var st: AiState = hub.state.value
    private var imeBottomPx = 0
    private var widgetMaker = initialWidgetMaker
    private var editWidgetId: String? = initialEditWidgetId
    private val rendered = ArrayList<ChatLine>()
    private val lineViews = ArrayList<View>()
    private var renderedThreadId: String? = null

    private val widgetUi = object : CustomWidgetHost.Ui {
        override fun toast(msg: String) = onToast(msg)
        override fun prompt(text: String) {
            if (st.anyReady) hub.send(agent, text) else onSetup()
        }
    }

    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val topLabel = TextView(context)
    private val historyBtn = TextView(context)
    private val newBtn = TextView(context)
    private val pivots = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    private val modelRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val modelTag = TextView(context)
    private val modelValue = TextView(context)
    private val modeRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val modeTag = TextView(context)
    private val modeChatBtn = TextView(context)
    private val modeSep = TextView(context)
    private val modeWidgetBtn = TextView(context)
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
    }
    private val messages = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val statusRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val statusDot = View(context)
    private val status = TextView(context)
    private val emptyBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val field = EditText(context)
    private val sendBtn = RoundGlyphView(context, Glyph.SEND, Color.WHITE, Color.BLACK)
    private val stopBtn = TextView(context)

    private var historyOverlay: FrameLayout? = null
    private var modelOverlay: FrameLayout? = null
    private var historyMenu: FrameLayout? = null
    private var pulseAnim: ValueAnimator? = null

    private var lastPivotKey = ""
    private var lastReady: Boolean? = null

    init {
        isClickable = true
        build()
        applyTheme()
        sync(force = true)
    }

    val currentAgent: String get() = agent

    fun setWidgetMakerMode(enabled: Boolean, startFresh: Boolean = false, targetWidgetId: String? = null) {
        widgetMaker = enabled
        editWidgetId = if (enabled) targetWidgetId else null
        if (enabled && startFresh) {
            hub.newChat(agent)
            renderedThreadId = null
            rendered.clear()
            lineViews.clear()
            messages.removeAllViews()
        }
        updateModeUi()
        renderEmpty(st.agent(agent))
        if (enabled && startFresh) sync(force = true)
    }

    fun refreshWidgetCards() {
        for (i in rendered.indices) {
            if (rendered[i].role == 'w') {
                val nextView = createLineView(rendered[i])
                messages.removeViewAt(i)
                messages.addView(nextView, i, lineParams(rendered[i]))
                lineViews[i] = nextView
            }
        }
    }

    private fun updateModeUi() {
        modeTag.setTextColor(metro.subtle)
        modeSep.setTextColor(metro.subtle)
        modeChatBtn.setTextColor(if (!widgetMaker) metro.accent else metro.subtle)
        modeChatBtn.typeface = if (!widgetMaker) fonts.semibold else fonts.regular
        modeWidgetBtn.setTextColor(if (widgetMaker) metro.accent else metro.subtle)
        modeWidgetBtn.typeface = if (widgetMaker) fonts.semibold else fonts.regular
        field.hint = if (widgetMaker) "describe any widget you want" else "ask anything"
    }

    fun switchToAgent(nextAgent: String) {
        if (agent == nextAgent) {
            sync(force = true)
            return
        }
        agent = nextAgent
        renderedThreadId = null
        rendered.clear()
        lineViews.clear()
        messages.removeAllViews()
        sync(force = true)
    }

    fun handleBack(): Boolean {
        if (historyMenu != null) {
            dismissHistoryMenu()
            return true
        }
        if (modelOverlay != null) {
            closeModelPicker()
            return true
        }
        if (historyOverlay != null) {
            closeHistory()
            return true
        }
        return false
    }

    fun update(next: AiState, nextMetro: Metro) {
        val themeChanged = nextMetro != metro
        st = next
        metro = nextMetro
        if (themeChanged) {
            applyTheme()
            sync(force = true)
            if (historyOverlay != null) renderHistoryOverlay()
            if (modelOverlay != null) renderModelOverlay()
        } else {
            sync(force = false)
            if (historyOverlay != null) renderHistoryOverlay()
            if (modelOverlay != null) renderModelOverlay()
        }
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        val side = side()
        column.setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, column.paddingBottom)
        layoutPads()
        if (historyOverlay != null) renderHistoryOverlay()
        if (modelOverlay != null) renderModelOverlay()
    }

    fun setImeBottom(px: Int) {
        if (imeBottomPx == px) return
        imeBottomPx = px
        layoutPads()
        scrollToEnd()
    }

    fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun build() {
        val side = side()
        column.setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, 0)
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLabel.apply {
            text = "LUMO"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        historyBtn.apply {
            text = "history"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(fonts.dpi(10f), fonts.dpi(6f), fonts.dpi(10f), fonts.dpi(6f))
            isClickable = true
            setOnClickListener {
                hideKeyboard()
                openHistory()
            }
        }
        newBtn.apply {
            text = "new chat"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(fonts.dpi(10f), fonts.dpi(6f), 0, fonts.dpi(6f))
            isClickable = true
            setOnClickListener {
                hub.newChat(agent)
                renderedThreadId = null
                rendered.clear()
                lineViews.clear()
                messages.removeAllViews()
                sync(force = true)
            }
        }
        top.addView(topLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        top.addView(historyBtn)
        top.addView(newBtn)
        column.addView(top)
        column.addView(pivots, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        modelTag.apply {
            text = "model  "
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
        }
        modelValue.apply {
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
        }
        modelRow.apply {
            setPadding(0, 0, fonts.dpi(12f), fonts.dpi(4f))
            isClickable = true
            attachTilt()
            setOnClickListener {
                hideKeyboard()
                openModelPicker()
            }
            addView(modelTag)
            addView(modelValue)
        }
        column.addView(modelRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        modeTag.apply {
            text = "mode  "
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
        }
        modeChatBtn.apply {
            text = "chat"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
            setPadding(0, fonts.dpi(4f), fonts.dpi(4f), fonts.dpi(4f))
            isClickable = true
            setOnClickListener { setWidgetMakerMode(false) }
        }
        modeSep.apply {
            text = "  ·  "
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
        }
        modeWidgetBtn.apply {
            text = "widget maker"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            includeFontPadding = false
            setPadding(fonts.dpi(4f), fonts.dpi(4f), fonts.dpi(8f), fonts.dpi(4f))
            isClickable = true
            setOnClickListener { if (!widgetMaker) setWidgetMakerMode(true, startFresh = true) }
        }
        modeRow.apply {
            setPadding(0, 0, 0, fonts.dpi(8f))
            addView(modeTag)
            addView(modeChatBtn)
            addView(modeSep)
            addView(modeWidgetBtn)
        }
        column.addView(modeRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        messages.setPadding(0, fonts.dpi(6f), 0, side)
        statusRow.setPadding(0, fonts.dpi(8f), 0, fonts.dpi(12f))
        val dotSz = fonts.dpi(7f)
        statusRow.addView(statusDot, LinearLayout.LayoutParams(dotSz, dotSz).apply { marginEnd = fonts.dpi(8f) })
        status.apply {
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        statusRow.addView(status)

        val inner = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(emptyBox)
        inner.addView(messages)
        inner.addView(statusRow)
        scroll.addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        column.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        field.apply {
            background = null
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            hint = "ask anything"
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setHorizontallyScrolling(false)
            maxLines = 5
            setPadding(side, fonts.dpi(12f), fonts.dpi(8f), fonts.dpi(12f))
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    submit()
                    true
                } else {
                    false
                }
            }
        }
        sendBtn.apply {
            isClickable = true
            attachTilt()
            setOnClickListener { submit() }
        }
        stopBtn.apply {
            text = "stop"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(fonts.dpi(16f), fonts.dpi(10f), fonts.dpi(16f), fonts.dpi(10f))
            isClickable = true
            setOnClickListener { hub.stop(agent) }
        }
        bar.addView(field, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(stopBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = fonts.dpi(8f) })
        val sz = fonts.dpi(44f)
        bar.addView(sendBtn, LinearLayout.LayoutParams(sz, sz).apply { marginEnd = side })
        bar.addOnLayoutChangeListener { _, _, topB, _, bottomB, _, oldTop, _, oldBottom ->
            val h = bottomB - topB
            if (h != oldBottom - oldTop && column.paddingBottom != h) {
                column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, h)
                scrollToEnd()
            }
        }
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        layoutPads()
    }

    private fun layoutPads() {
        val bottom = maxOf(bottomInsetPx, imeBottomPx)
        bar.setPadding(0, fonts.dpi(6f), 0, fonts.dpi(6f) + bottom)
        bar.post {
            column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, bar.height)
        }
    }

    private fun applyTheme() {
        setBackgroundColor(metro.bg)
        topLabel.setTextColor(metro.fg)
        historyBtn.setTextColor(metro.subtle)
        newBtn.setTextColor(metro.accent)
        modelTag.setTextColor(metro.subtle)
        modelValue.setTextColor(metro.accent)
        updateModeUi()
        bar.setBackgroundColor(metro.chrome)
        field.setTextColor(metro.fg)
        field.setHintTextColor(metro.subtle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            field.textCursorDrawable = GradientDrawable().apply {
                setColor(metro.accent)
                setSize(fonts.dpi(2f), fonts.dpi(24f))
            }
        }
        sendBtn.fg = metro.fg
        sendBtn.bg = metro.chrome
        sendBtn.invalidate()
        stopBtn.setTextColor(metro.fg)
        stopBtn.background = GradientDrawable().apply { setStroke(fonts.dpi(2f), metro.fg) }
        statusDot.setBackgroundColor(metro.accent)
        status.setTextColor(metro.subtle)
        rendered.clear()
        lineViews.clear()
        messages.removeAllViews()
    }

    private fun renderPivots() {
        pivots.removeAllViews()
        for ((id, name) in AiHub.AGENTS) {
            val active = id == agent
            val busy = st.isAnyRunningFor(id)
            pivots.addView(TextView(context).apply {
                text = if (busy && !active) "$name ·" else name
                typeface = fonts.light
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (active) 44f else 30f)
                letterSpacing = -1f / 56f
                setTextColor(if (active) metro.fg else metro.subtle)
                includeFontPadding = false
                setPadding(0, fonts.dpi(4f), fonts.dpi(18f), fonts.dpi(4f))
                gravity = Gravity.BOTTOM
                isClickable = true
                setOnClickListener {
                    if (agent != id) {
                        val other = st.activeThread(id)
                        if (widgetMaker && other != null && other.id !in st.running && other.lines.none { it.role == 'w' }) hub.newChat(id)
                        agent = id
                        onAgent(id)
                        renderedThreadId = null
                        rendered.clear()
                        lineViews.clear()
                        messages.removeAllViews()
                        sync(force = true)
                    }
                }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.BOTTOM })
        }
    }

    private fun sync(force: Boolean) {
        val pivotKey = "$agent:${AiHub.AGENTS.joinToString(",") { st.isAnyRunningFor(it.first).toString() }}"
        if (force || lastPivotKey != pivotKey) {
            lastPivotKey = pivotKey
            renderPivots()
        }
        val info = st.agent(agent)
        val ready = info?.ready == true
        val thread = st.activeThread(agent)
        val running = thread != null && thread.id in st.running
        modelValue.text = st.modelLabel(agent)
        modelRow.visibility = if (ready) View.VISIBLE else View.GONE
        modeRow.visibility = if (ready) View.VISIBLE else View.GONE

        val totalThreads = st.threads.size
        historyBtn.text = if (totalThreads > 0) "history ($totalThreads)" else "history"
        historyBtn.visibility = View.VISIBLE

        if (force || lastReady != ready) {
            lastReady = ready
            renderEmpty(info)
        }

        val lines = thread?.lines.orEmpty()
        var changed = false
        var follow = nearBottom()
        if (renderedThreadId != thread?.id || rendered.size > lines.size) {
            follow = true
            renderedThreadId = thread?.id
            if (!widgetMaker && lines.any { it.role == 'w' }) {
                widgetMaker = true
                updateModeUi()
            }
            rendered.clear()
            lineViews.clear()
            messages.removeAllViews()
            changed = true
        }
        for (i in lines.indices) {
            if (i < rendered.size) {
                if (rendered[i] != lines[i]) {
                    val prevRole = rendered[i].role
                    val nextRole = lines[i].role
                    if (prevRole == 'w' || nextRole == 'w') {
                        val nextView = createLineView(lines[i])
                        messages.removeViewAt(i)
                        messages.addView(nextView, i, lineParams(lines[i]))
                        lineViews[i] = nextView
                    } else {
                        val v = lineViews[i]
                        if (prevRole != nextRole) {
                            v.layoutParams = lineParams(lines[i])
                        }
                        bindLineView(v, lines[i])
                    }
                    rendered[i] = lines[i]
                    changed = true
                }
            } else {
                val v = createLineView(lines[i])
                messages.addView(v, lineParams(lines[i]))
                lineViews.add(v)
                rendered.add(lines[i])
                changed = true
            }
        }
        emptyBox.visibility = if (lines.isEmpty()) View.VISIBLE else View.GONE
        statusRow.visibility = if (running) View.VISIBLE else View.GONE
        status.text = if (running) "${info?.name ?: agent} is working, you can switch apps" else ""
        setPulse(running)
        stopBtn.visibility = if (running) View.VISIBLE else View.GONE
        sendBtn.visibility = if (running) View.GONE else View.VISIBLE
        field.isEnabled = ready
        newBtn.visibility = if (lines.isNotEmpty()) View.VISIBLE else View.GONE
        if (force || (changed && follow)) scrollToEnd()
    }

    private fun nearBottom(): Boolean {
        val child = scroll.getChildAt(0) ?: return true
        if (scroll.height <= 0) return true
        return scroll.scrollY + scroll.height >= child.height - fonts.dpi(96f)
    }

    private fun setPulse(on: Boolean) {
        if (on) {
            if (pulseAnim == null) {
                pulseAnim = ValueAnimator.ofFloat(0.25f, 1f).apply {
                    duration = 750L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { statusDot.alpha = it.animatedValue as Float }
                    start()
                }
            }
        } else {
            pulseAnim?.cancel()
            pulseAnim = null
            statusDot.alpha = 1f
        }
    }

    override fun onDetachedFromWindow() {
        setPulse(false)
        super.onDetachedFromWindow()
    }

    private fun renderEmpty(info: AgentInfo?) {
        emptyBox.removeAllViews()
        val ready = info?.ready == true
        emptyBox.addView(TextView(context).apply {
            text = when {
                !ready -> "${info?.name ?: agent} isn't set up yet"
                widgetMaker && !editWidgetId.isNullOrBlank() -> {
                    val name = CustomWidgetStore.get(context).get(editWidgetId!!)?.title ?: editWidgetId!!
                    "tell ${info?.name ?: agent} how to update $name"
                }
                widgetMaker -> "describe any widget to build it"
                else -> "ask ${info?.name} to do something"
            }
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(metro.subtle)
            setPadding(0, side(), 0, fonts.dpi(4f))
        })
        if (!ready) {
            emptyBox.addView(TextView(context).apply {
                text = "tap here to set it up"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(metro.accent)
                setPadding(0, fonts.dpi(4f), 0, fonts.dpi(12f))
                isClickable = true
                setOnClickListener { onSetup() }
            })
            return
        }
        if (widgetMaker) return
        emptyBox.addView(TextView(context).apply {
            text = "TRY ASKING"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(18f), 0, fonts.dpi(6f))
        })
        val starters = listOf(
            "what's the weather today?",
            "open whatsapp and check my latest message",
            "summarize what's on my screen"
        )
        for (s in starters) {
            emptyBox.addView(TextView(context).apply {
                text = s
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(metro.fg)
                setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
                isClickable = true
                attachTilt()
                setOnClickListener {
                    field.setText(s)
                    field.setSelection(s.length)
                    field.requestFocus()
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
                }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun lineParams(l: ChatLine): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(
            if (l.role == 'u') LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = when (l.role) {
            'u' -> fonts.dpi(16f)
            't' -> fonts.dpi(2f)
            else -> fonts.dpi(8f)
        }
        if (l.role == 'u') {
            lp.gravity = Gravity.END
            lp.marginStart = fonts.dpi(48f)
        }
        return lp
    }

    private fun createLineView(l: ChatLine): View {
        if (l.role == 'w') return createWidgetCard(l.text)
        val tv = TextView(context)
        bindLineView(tv, l)
        return tv
    }

    private fun createWidgetCard(widgetId: String): View {
        val store = CustomWidgetStore.get(context)
        val spec = store.get(widgetId) ?: return TextView(context).apply {
            text = "widget removed ($widgetId)"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.subtle)
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(8f), 0, fonts.dpi(10f))
        }
        val previewW = when (spec.size) {
            TileSize.SMALL -> fonts.dpi(96f)
            TileSize.WIDE -> fonts.dpi(264f)
            TileSize.MEDIUM -> fonts.dpi(148f)
        }
        val previewH = when (spec.size) {
            TileSize.SMALL -> fonts.dpi(96f)
            TileSize.WIDE -> fonts.dpi(132f)
            TileSize.MEDIUM -> fonts.dpi(148f)
        }
        val preview = CustomWidgetPreviewView(context, fonts, metro, spec).apply {
            isClickable = true
            attachTilt()
            setOnClickListener {
                val latest = store.get(spec.id) ?: return@setOnClickListener
                val w = width.toFloat()
                val h = height.toFloat()
                val size = if (w > h * 1.5f) TileSize.WIDE else latest.size
                val env = CustomWidgetRenderer.env(context, metro, w, h, size)
                CustomWidgetHost.tap(context, store, latest.id, lastTouchX, lastTouchY, env, w, h, widgetUi)
            }
        }
        card.addView(preview, LinearLayout.LayoutParams(previewW, previewH))

        val meta = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, fonts.dpi(8f), 0, 0)
        }
        meta.addView(TextView(context).apply {
            text = "${spec.title}  ·  ${spec.size.name.lowercase()}"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.subtle)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        if (onPinWidget != null) {
            val pinned = isWidgetPinned?.invoke(spec.tileKey) == true
            val pinBtn = TextView(context).apply {
                text = if (pinned) "on start ✓" else "add to start"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (pinned) metro.subtle else Color.WHITE)
                setBackgroundColor(if (pinned) metro.chrome else metro.accent)
                setPadding(fonts.dpi(14f), fonts.dpi(7f), fonts.dpi(14f), fonts.dpi(7f))
                isClickable = true
                attachTilt()
            }
            pinBtn.setOnClickListener {
                val added = onPinWidget.invoke(spec)
                if (added) {
                    pinBtn.text = "on start ✓"
                    pinBtn.setTextColor(metro.subtle)
                    pinBtn.setBackgroundColor(metro.chrome)
                    onToast("added ${spec.title} to start")
                }
            }
            meta.addView(pinBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = fonts.dpi(10f)
            })
        }
        card.addView(meta, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun bindLineView(v: View, l: ChatLine) {
        val tv = v as TextView
        tv.setTextIsSelectable(l.role == 'a')
        tv.setOnLongClickListener(null)
        tv.setLineSpacing(0f, 1f)
        tv.maxLines = Int.MAX_VALUE
        tv.ellipsize = null
        when (l.role) {
            'u' -> {
                tv.text = l.text
                tv.typeface = fonts.semilight
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                tv.setTextColor(Color.WHITE)
                tv.background = GradientDrawable().apply {
                    setColor(metro.accent)
                    if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
                }
                tv.setPadding(fonts.dpi(12f), fonts.dpi(8f), fonts.dpi(12f), fonts.dpi(10f))
                tv.setOnLongClickListener {
                    copyText(l.text)
                    true
                }
            }
            'a' -> {
                tv.text = formatAssistant(l.text)
                tv.typeface = fonts.semilight
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                tv.setTextColor(metro.fg)
                tv.background = null
                tv.setPadding(0, 0, 0, 0)
                tv.setLineSpacing(0f, 1.06f)
            }
            't' -> {
                tv.text = "›  ${l.text}"
                tv.typeface = fonts.regular
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                tv.setTextColor(metro.subtle)
                tv.background = null
                tv.setPadding(0, 0, 0, 0)
                tv.maxLines = 2
                tv.ellipsize = TextUtils.TruncateAt.END
            }
            else -> {
                tv.text = l.text
                tv.typeface = fonts.regular
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                tv.setTextColor(metro.accent)
                tv.background = null
                tv.setPadding(0, 0, 0, 0)
            }
        }
    }

    private fun copyText(text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText("lumo", text))
        onToast("copied")
    }

    private fun formatAssistant(raw: String): CharSequence {
        val cleaned = raw
            .replace(Regex("(?m)^#{1,6}\\s+(.+)$"), "**$1**")
            .replace(Regex("(?m)^\\s*[-*]\\s+"), "• ")
            .trim()
        val sb = SpannableStringBuilder()
        var i = 0
        val n = cleaned.length
        while (i < n) {
            if (i + 1 < n && cleaned[i] == '*' && cleaned[i + 1] == '*') {
                val end = cleaned.indexOf("**", i + 2)
                if (end > i + 2) {
                    val start = sb.length
                    sb.append(cleaned, i + 2, end)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            if (cleaned[i] == '`') {
                val end = cleaned.indexOf('`', i + 1)
                if (end > i + 1 && cleaned.indexOf('\n', i + 1).let { it < 0 || it > end }) {
                    val start = sb.length
                    sb.append(cleaned, i + 1, end)
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }
            sb.append(cleaned[i])
            i++
        }
        return sb
    }

    private fun openModelPicker() {
        if (modelOverlay != null) return
        val wrap = FrameLayout(context).apply {
            setBackgroundColor(metro.bg)
            isClickable = true
            alpha = 0f
            translationY = resources.displayMetrics.heightPixels / 6f
        }
        modelOverlay = wrap
        renderModelOverlay()
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wrap.animate().alpha(1f).translationY(0f).setDuration(280L).setInterpolator(MetroEase).start()
    }

    private fun closeModelPicker() {
        val view = modelOverlay ?: return
        modelOverlay = null
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(130L).withEndAction { removeView(view) }.start()
    }

    private fun renderModelOverlay() {
        val wrap = modelOverlay ?: return
        wrap.removeAllViews()
        wrap.setBackgroundColor(metro.bg)
        val side = side()
        val options: List<ModelOption> = st.agent(agent)?.models ?: AiHub.defaultModelsFor(agent)
        val current = st.modelFor(agent)

        val scrollPick = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }
        header(context, fonts, metro, col, agent.uppercase(), "model", side)

        for (opt in options) {
            val selected = opt.id == current
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
                isClickable = true
                attachTilt()
                setOnClickListener {
                    hub.setModel(agent, opt.id)
                    closeModelPicker()
                    onToast("using ${opt.label}")
                }
            }
            item.addView(TextView(context).apply {
                text = opt.label
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                setTextColor(if (selected) metro.accent else metro.fg)
                includeFontPadding = false
            })
            val subText = if (selected && opt.note.isNotBlank() && opt.note != opt.label) {
                "selected · ${opt.note}"
            } else if (selected) {
                "selected"
            } else if (opt.note.isNotBlank() && opt.note != opt.label) {
                opt.note
            } else {
                ""
            }
            if (subText.isNotEmpty()) {
                item.addView(TextView(context).apply {
                    text = subText
                    typeface = fonts.regular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(if (selected) metro.accent else metro.subtle)
                    includeFontPadding = false
                    setPadding(0, fonts.dpi(2f), 0, 0)
                })
            }
            col.addView(item, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        scrollPick.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        wrap.addView(scrollPick, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun openHistory() {
        if (historyOverlay != null) return
        val wrap = FrameLayout(context).apply {
            setBackgroundColor(metro.bg)
            isClickable = true
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        historyOverlay = wrap
        renderHistoryOverlay()
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wrap.animate().alpha(1f).translationX(0f).setDuration(260L).setInterpolator(MetroEase).start()
    }

    private fun closeHistory() {
        dismissHistoryMenu()
        val view = historyOverlay ?: return
        historyOverlay = null
        view.animate().cancel()
        view.animate().alpha(0f).translationX(resources.displayMetrics.widthPixels / 8f).setDuration(150L)
            .withEndAction { removeView(view) }.start()
    }

    private fun renderHistoryOverlay() {
        val wrap = historyOverlay ?: return
        wrap.removeAllViews()
        wrap.setBackgroundColor(metro.bg)
        val side = side()
        val scrollHist = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(context).apply {
            text = "LUMO"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (onSettings != null) {
            topRow.addView(TextView(context).apply {
                text = "settings"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(metro.subtle)
                setPadding(fonts.dpi(10f), fonts.dpi(6f), fonts.dpi(10f), fonts.dpi(6f))
                isClickable = true
                setOnClickListener {
                    closeHistory()
                    onSettings.invoke()
                }
            })
        }
        topRow.addView(TextView(context).apply {
            text = "ai setup"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.subtle)
            setPadding(fonts.dpi(10f), fonts.dpi(6f), fonts.dpi(10f), fonts.dpi(6f))
            isClickable = true
            setOnClickListener {
                closeHistory()
                onSetup()
            }
        })
        topRow.addView(TextView(context).apply {
            text = "new chat"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.accent)
            setPadding(fonts.dpi(10f), fonts.dpi(6f), 0, fonts.dpi(6f))
            isClickable = true
            setOnClickListener {
                hub.newChat(agent)
                renderedThreadId = null
                rendered.clear()
                lineViews.clear()
                messages.removeAllViews()
                closeHistory()
                sync(force = true)
            }
        })
        col.addView(topRow)
        col.addView(TextView(context).apply {
            text = "history"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        val threads = st.threads
        if (threads.isEmpty()) {
            col.addView(TextView(context).apply {
                text = "no chats yet"
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(metro.subtle)
            })
        } else {
            val activeId = st.activeThreads[agent]
            for (t in threads) {
                col.addView(historyRow(t, t.id == activeId), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        scrollHist.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        wrap.addView(scrollHist, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun historyRow(t: ChatThread, isActive: Boolean): LinearLayout {
        val running = t.id in st.running
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
            isClickable = true
            isLongClickable = true
            attachTilt()
            setOnClickListener {
                val a = hub.selectThread(t.id) ?: t.agent
                agent = a
                onAgent(a)
                renderedThreadId = null
                rendered.clear()
                lineViews.clear()
                messages.removeAllViews()
                closeHistory()
                sync(force = true)
            }
            setOnLongClickListener {
                showHistoryMenu(t)
                true
            }
        }
        box.addView(TextView(context).apply {
            text = t.title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(if (isActive) metro.accent else metro.fg)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        })
        val preview = t.lines.lastOrNull { it.role == 'a' || it.role == 'u' }?.text?.replace('\n', ' ')?.trim().orEmpty()
        val metaParts = ArrayList<String>(4)
        metaParts += t.agent
        if (t.model.isNotBlank()) metaParts += t.model
        if (running) metaParts += "working" else metaParts += relativeWhen(t.updatedAtMs)
        val subLine = if (preview.isNotEmpty() && preview != t.title) {
            "${metaParts.filter { it.isNotBlank() }.joinToString(" · ")}  ·  $preview"
        } else {
            metaParts.filter { it.isNotBlank() }.joinToString(" · ")
        }
        box.addView(TextView(context).apply {
            text = subLine
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (running) metro.accent else metro.subtle)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, 0)
        })
        return box
    }

    private fun showHistoryMenu(t: ChatThread) {
        dismissHistoryMenu()
        val host = historyOverlay ?: return
        val wrap = FrameLayout(context).apply {
            setBackgroundColor(SCRIM_40)
            isClickable = true
            setOnClickListener { dismissHistoryMenu() }
        }
        val items = buildList {
            add("open" to {
                val a = hub.selectThread(t.id) ?: t.agent
                agent = a
                onAgent(a)
                renderedThreadId = null
                rendered.clear()
                lineViews.clear()
                messages.removeAllViews()
                closeHistory()
                sync(force = true)
            })
            if (t.id !in st.running) {
                add("delete" to {
                    hub.deleteThread(t.id)
                    renderHistoryOverlay()
                })
            }
        }
        val sheet = ContextMenuView(context, fonts, metro, items) { dismissHistoryMenu() }
        wrap.addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = bottomInsetPx
        })
        historyMenu = wrap
        host.addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun dismissHistoryMenu() {
        val m = historyMenu ?: return
        (m.parent as? FrameLayout)?.removeView(m)
        historyMenu = null
    }

    private fun relativeWhen(ms: Long): String {
        if (ms <= 0L) return ""
        val diff = System.currentTimeMillis() - ms
        val mins = diff / 60_000L
        if (mins < 1L) return "just now"
        if (mins < 60L) return "${mins}m ago"
        val hrs = mins / 60L
        if (hrs < 24L) return "${hrs}h ago"
        val zone = ZoneId.systemDefault()
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        if (at.toLocalDate() == LocalDate.now(zone).minusDays(1)) return "yesterday"
        return at.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())).lowercase(Locale.getDefault())
    }

    private fun submit() {
        val text = field.text?.toString().orEmpty().trim()
        if (text.isEmpty() || st.isRunning(agent)) return
        if (st.agent(agent)?.ready != true) {
            onSetup()
            return
        }
        field.setText("")
        val targetEdit = editWidgetId
        editWidgetId = null
        hub.send(agent, text, widgetMaker = widgetMaker, editWidgetId = targetEdit)
        scrollToEnd()
    }

    private fun scrollToEnd() {
        scroll.post { scroll.getChildAt(0)?.let { scroll.scrollTo(0, it.height) } }
    }
}
