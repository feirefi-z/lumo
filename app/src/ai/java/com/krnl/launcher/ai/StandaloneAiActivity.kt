package com.krnl.launcher.ai

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.krnl.launcher.ui.lumia.Accents
import com.krnl.launcher.ui.lumia.AiSetupView
import com.krnl.launcher.ui.lumia.ChatView
import com.krnl.launcher.ui.lumia.LumoPerms
import com.krnl.launcher.ui.lumia.Metro
import com.krnl.launcher.ui.lumia.MetroEase
import com.krnl.launcher.ui.lumia.MetroFonts
import com.krnl.launcher.ui.lumia.PermissionGuideView
import com.krnl.launcher.ui.lumia.UpdateOverlayView
import com.krnl.launcher.ui.lumia.attachTilt
import com.krnl.launcher.ui.lumia.metroFor
import com.krnl.launcher.util.Updater

class StandaloneAiActivity : Activity() {

    private lateinit var app: AiApplication
    private lateinit var fonts: MetroFonts
    private lateinit var hub: AiHub
    private lateinit var updater: Updater
    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var chatView: ChatView
    private lateinit var statusBarScrim: View

    private var setupOverlay: AiSetupView? = null
    private var settingsOverlay: FrameLayout? = null
    private var accentOverlay: FrameLayout? = null
    private var updateOverlay: UpdateOverlayView? = null
    private var permGuideOverlay: PermissionGuideView? = null
    private var toastView: TextView? = null

    private var accentName = "cobalt"
    private var lightTheme = false
    private var rounded = false
    private var metro: Metro = metroFor("cobalt", false)

    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var imeBottomPx = 0
    private var resumed = false
    private var lastLightBar: Boolean? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val unsubs = ArrayList<() -> Unit>(2)
    private var backCallback: OnBackInvokedCallback? = null

    private val toastDismiss = Runnable {
        toastView?.let { root.removeView(it) }
        toastView = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as AiApplication
        fonts = MetroFonts(this)
        hub = AiHub.get(this)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        updater = Updater(this, app.ioExecutor)

        accentName = prefs.getString(K_ACCENT, null) ?: "cobalt"
        lightTheme = prefs.getBoolean(K_LIGHT, false)
        rounded = prefs.getBoolean(K_ROUNDED, false)
        metro = metroFor(accentName, lightTheme, true, rounded)
        hub.accentColor = metro.accent

        window.setFormat(PixelFormat.OPAQUE)
        configureEdgeToEdge()
        window.setBackgroundDrawable(ColorDrawable(metro.bg))

        val initialAgent = resolveAgent(intent)
        hub.lastAgent = initialAgent

        root = FrameLayout(this)
        chatView = ChatView(
            this, fonts, metro, hub, initialAgent, topInsetPx, bottomInsetPx,
            onSetup = { openSetup() },
            onAgent = { a ->
                hub.lastAgent = a
                if (resumed && setupOverlay == null) hub.chatVisible = a
            },
            onToast = { showToast(it) },
            onSettings = { openSettings() }
        )
        statusBarScrim = View(this).apply { setBackgroundColor(metro.bg) }
        root.addView(chatView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(statusBarScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            val ime: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = safe.top
                bottom = safe.bottom
                ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                ime = 0
            }
            if (top != topInsetPx || bottom != bottomInsetPx) {
                topInsetPx = top
                bottomInsetPx = bottom
                statusBarScrim.layoutParams = (statusBarScrim.layoutParams as FrameLayout.LayoutParams).apply { height = top }
                chatView.setInsets(top, bottom)
                setupOverlay?.setInsets(top, bottom)
                updateOverlay?.setInsets(top, bottom)
                if (settingsOverlay != null) renderSettingsOverlay()
                if (accentOverlay != null) renderAccentOverlay()
            }
            if (ime != imeBottomPx) {
                imeBottomPx = ime
                chatView.setImeBottom(ime)
            }
            insets
        }

        setContentView(root)
        applySystemBarAppearance(metro.light)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { handleBack() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }

        unsubs += hub.state.observe { st ->
            chatView.update(st, metro)
            setupOverlay?.update(st, metro)
        }
        unsubs += updater.observe { st ->
            updateOverlay?.update(st, metro)
            if (settingsOverlay != null) renderSettingsOverlay()
            if (st is Updater.State.Available) {
                if (prefs.getString(K_UPDATE_TOLD, null) != st.version) {
                    prefs.edit().putString(K_UPDATE_TOLD, st.version).apply()
                    showToast("lumo ai v${st.version} is out — open settings to update")
                }
            }
        }

        when (intent?.action) {
            Updater.ACTION_UPDATE -> mainHandler.post { openUpdate() }
            AiHub.ACTION_SETUP, "${packageName}.AI_SETUP" -> mainHandler.post { openSetup() }
            AiHub.ACTION_CHAT -> Unit
            else -> if (!hub.state.value.anyReady) mainHandler.post { openSetup(immediate = true) }
        }
        val updatedVer = intent?.getStringExtra(Updater.EXTRA_JUST_UPDATED)?.takeIf { it.isNotBlank() }
            ?: updater.consumeJustUpdated()
        if (updatedVer != null) {
            mainHandler.postDelayed({ showToast("updated to v$updatedVer") }, 350L)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !LumoPerms.hasNotify(this) &&
            !prefs.getBoolean(K_ASKED_NOTIFY_PROMPT, false)
        ) {
            mainHandler.postDelayed({ promptUpdateNotificationsOnce() }, 1000L)
        }
    }

    private fun resolveAgent(intent: Intent?): String {
        val threadId = intent?.getStringExtra(AiHub.EXTRA_THREAD)
        if (!threadId.isNullOrBlank()) {
            hub.selectThread(threadId)?.let { return it }
        }
        return intent?.getStringExtra(AiHub.EXTRA_AGENT)?.takeIf { a -> AiHub.AGENTS.any { it.first == a } } ?: hub.lastAgent
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Updater.EXTRA_JUST_UPDATED)?.let { ver ->
            closeUpdate(immediate = true)
            val label = if (ver.isNotBlank()) "updated to v$ver" else "updated to v${updater.current}"
            mainHandler.postDelayed({ showToast(label) }, 250L)
            return
        }
        when (intent.action) {
            Updater.ACTION_UPDATE -> openUpdate()
            AiHub.ACTION_SETUP, "${packageName}.AI_SETUP" -> {
                closeUpdate(immediate = true)
                closeSettings(immediate = true)
                openSetup()
            }
            AiHub.ACTION_CHAT -> {
                closeSetup(immediate = true)
                val agent = resolveAgent(intent)
                hub.lastAgent = agent
                chatView.switchToAgent(agent)
                if (resumed) hub.chatVisible = agent
            }
        }
        hub.refresh()
    }

    private fun applyThemeChange() {
        metro = metroFor(accentName, lightTheme, true, rounded)
        hub.accentColor = metro.accent
        window.setBackgroundDrawable(ColorDrawable(metro.bg))
        statusBarScrim.setBackgroundColor(metro.bg)
        applySystemBarAppearance(metro.light)
        chatView.update(hub.state.value, metro)
        setupOverlay?.update(hub.state.value, metro)
        updateOverlay?.update(updater.state, metro)
        if (settingsOverlay != null) renderSettingsOverlay()
        if (accentOverlay != null) renderAccentOverlay()
    }

    private fun openSetup(immediate: Boolean = false) {
        if (setupOverlay != null) {
            hub.refresh()
            return
        }
        chatView.hideKeyboard()
        hub.chatVisible = null
        val view = AiSetupView(
            this, fonts, metro, hub, topInsetPx, bottomInsetPx,
            onRequestPermission = {
                if (checkSelfPermission(Termux.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Termux.PERMISSION), REQ_TERMUX)
                } else {
                    hub.refresh()
                }
            },
            onOpenChat = { agent ->
                hub.lastAgent = agent
                chatView.switchToAgent(agent)
                closeSetup()
            },
            onToast = { showToast(it) },
            onSettings = { openSettings() }
        ).apply {
            if (!immediate) {
                alpha = 0f
                translationX = resources.displayMetrics.widthPixels / 5f
            }
        }
        setupOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        if (!immediate) view.animate().alpha(1f).translationX(0f).setDuration(280L).setInterpolator(MetroEase).start()
        hub.refresh()
    }

    private fun closeSetup(immediate: Boolean = false) {
        val view = setupOverlay ?: return
        setupOverlay = null
        if (resumed) hub.chatVisible = chatView.currentAgent
        slideOut(view, immediate)
    }

    private fun openSettings() {
        if (settingsOverlay != null) {
            renderSettingsOverlay()
            return
        }
        chatView.hideKeyboard()
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(metro.bg)
            isClickable = true
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        settingsOverlay = wrap
        renderSettingsOverlay()
        root.addView(wrap, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        wrap.animate().alpha(1f).translationX(0f).setDuration(280L).setInterpolator(MetroEase).start()
    }

    private fun closeSettings(immediate: Boolean = false) {
        closeAccentPicker(immediate = true)
        val view = settingsOverlay ?: return
        settingsOverlay = null
        slideOut(view, immediate)
    }

    private fun renderSettingsOverlay() {
        val wrap = settingsOverlay ?: return
        wrap.removeAllViews()
        wrap.setBackgroundColor(metro.bg)
        val side = (resources.displayMetrics.widthPixels * 0.05f).toInt()
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }
        col.addView(TextView(this).apply {
            text = "LUMO AI"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(this).apply {
            text = "settings"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        fun section(label: String) {
            col.addView(TextView(this).apply {
                text = label
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(metro.subtle)
                setPadding(0, fonts.dpi(18f), 0, fonts.dpi(2f))
            })
        }

        fun item(title: String, sub: String, accentSub: Boolean, onTap: () -> Unit) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
                isClickable = true
                attachTilt()
                setOnClickListener { onTap() }
            }
            box.addView(TextView(this).apply {
                text = title
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            box.addView(TextView(this).apply {
                text = sub
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(if (accentSub) metro.accent else metro.subtle)
                includeFontPadding = false
            })
            col.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        updater.latestInfo?.let { info ->
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(metro.accent)
                    if (metro.rounded) cornerRadius = fonts.dp(6f)
                }
                val p = fonts.dpi(14f)
                setPadding(p, p, p, p)
                isClickable = true
                attachTilt()
                setOnClickListener { openUpdate() }
            }
            banner.addView(TextView(this).apply {
                text = "UPDATE AVAILABLE"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(0xB3FFFFFF.toInt())
            })
            banner.addView(TextView(this).apply {
                text = "Lumo AI v${info.version} is out · tap to see what's new"
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(Color.WHITE)
                includeFontPadding = false
                setPadding(0, fonts.dpi(2f), 0, 0)
            })
            col.addView(banner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = fonts.dpi(10f)
            })
        }

        section("APPEARANCE")
        item("background", if (lightTheme) "light" else "dark", false) {
            lightTheme = !lightTheme
            prefs.edit().putBoolean(K_LIGHT, lightTheme).apply()
            applyThemeChange()
        }
        item("accent colour", accentName, true) { openAccentPicker() }
        item("rounded corners", if (rounded) "on" else "off", false) {
            rounded = !rounded
            prefs.edit().putBoolean(K_ROUNDED, rounded).apply()
            applyThemeChange()
        }

        section("AI MODE")
        item("ai setup & agents", "termux, phone control, claude and antigravity", true) {
            closeSettings(immediate = true)
            openSetup()
        }

        section("SYSTEM")
        item("updates", updateLabel(), true) { openUpdate() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifyOn = LumoPerms.hasNotify(this)
            item("notifications", if (notifyOn) "allowed" else "off · tap to allow update & reply alerts", !notifyOn) {
                askNotify()
            }
        }

        scroll.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        wrap.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun openAccentPicker() {
        if (accentOverlay != null) return
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(metro.bg)
            isClickable = true
            alpha = 0f
            translationY = resources.displayMetrics.heightPixels / 6f
        }
        accentOverlay = wrap
        renderAccentOverlay()
        root.addView(wrap, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        wrap.animate().alpha(1f).translationY(0f).setDuration(280L).setInterpolator(MetroEase).start()
    }

    private fun closeAccentPicker(immediate: Boolean = false) {
        val view = accentOverlay ?: return
        accentOverlay = null
        slideOut(view, immediate)
    }

    private fun renderAccentOverlay() {
        val wrap = accentOverlay ?: return
        wrap.removeAllViews()
        wrap.setBackgroundColor(metro.bg)
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val gap = (screenW * 0.025f).toInt()
        val cell = (screenW - side * 2 - gap * 3) / 4

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + side, side, bottomInsetPx + side)
        }
        col.addView(TextView(this).apply {
            text = "ACCENTS"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
            setPadding(0, 0, 0, side)
        })
        Accents.chunked(4).forEachIndexed { rIdx, line ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.forEachIndexed { cIdx, acc ->
                val sel = acc.name == accentName
                val sw = FrameLayout(this).apply {
                    if (sel) {
                        setBackgroundColor(metro.fg)
                        val p = fonts.dpi(3f)
                        setPadding(p, p, p, p)
                    } else {
                        setBackgroundColor(acc.color)
                    }
                    isClickable = true
                    attachTilt()
                    setOnClickListener {
                        accentName = acc.name
                        prefs.edit().putString(K_ACCENT, accentName).apply()
                        applyThemeChange()
                        closeAccentPicker()
                    }
                }
                if (sel) {
                    val inner = FrameLayout(this).apply {
                        setBackgroundColor(metro.bg)
                        val p = fonts.dpi(2f)
                        setPadding(p, p, p, p)
                    }
                    inner.addView(View(this).apply { setBackgroundColor(acc.color) }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    sw.addView(inner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                }
                row.addView(sw, LinearLayout.LayoutParams(cell, cell).apply { if (cIdx > 0) marginStart = gap })
            }
            col.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (rIdx > 0) topMargin = gap
            })
        }
        scroll.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        wrap.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun openUpdate() {
        if (updateOverlay != null) {
            updateOverlay?.refresh()
            return
        }
        chatView.hideKeyboard()
        val view = UpdateOverlayView(
            this, fonts, metro, updater, topInsetPx, bottomInsetPx,
            onAllowNotify = { askNotify() }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        updateOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(280L).setInterpolator(MetroEase).start()
        if (updater.state is Updater.State.Idle ||
            updater.state is Updater.State.Failed ||
            (updater.state is Updater.State.Available && updater.latestInfo?.notes.isNullOrBlank())
        ) {
            updater.check()
        }
    }

    private fun closeUpdate(immediate: Boolean = false) {
        val view = updateOverlay ?: return
        updateOverlay = null
        slideOut(view, immediate)
    }

    private fun promptUpdateNotificationsOnce() {
        if (!resumed || LumoPerms.hasNotify(this)) return
        if (permGuideOverlay != null || updateOverlay != null) return
        prefs.edit().putBoolean(K_ASKED_NOTIFY_PROMPT, true).apply()
        val view = PermissionGuideView(
            this, fonts, metro, bottomInsetPx,
            title = "get update notifications",
            steps = "Allow notifications so Lumo AI can alert you when a new version is out or when an agent finishes a task.",
            restrictedHint = false,
            openLabel = "allow notifications",
            onOpen = { askNotify() },
            onAppInfo = null,
            onDismiss = { closePermGuide() }
        )
        permGuideOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closePermGuide() {
        val view = permGuideOverlay ?: return
        permGuideOverlay = null
        root.removeView(view)
    }

    private fun askNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !LumoPerms.hasNotify(this)) {
            val asked = prefs.getBoolean(K_ASKED_NOTIFY, false)
            if (asked && !shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) {
                LumoPerms.openNotificationSettings(this)
            } else {
                prefs.edit().putBoolean(K_ASKED_NOTIFY, true).apply()
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            }
        } else {
            LumoPerms.openNotificationSettings(this)
        }
    }

    private fun updateLabel(): String = when (val st = updater.state) {
        is Updater.State.Checking -> "checking..."
        is Updater.State.Available -> "v${st.version} is out, tap to see what's new"
        is Updater.State.Downloading -> "downloading v${st.version}, ${st.percent}%"
        is Updater.State.NeedsPermission -> "allow lumo ai to install updates, then come back"
        is Updater.State.Installing -> "installing..."
        is Updater.State.Failed -> "${st.message}, tap to open"
        is Updater.State.Latest -> "v${updater.current}, up to date"
        is Updater.State.Idle -> "v${updater.current}, tap to check"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_TERMUX) hub.refresh()
        if (requestCode == REQ_NOTIFY) {
            updateOverlay?.refresh()
            if (settingsOverlay != null) renderSettingsOverlay()
            updater.recheckNotification()
        }
    }

    private fun handleBack() {
        when {
            permGuideOverlay != null -> closePermGuide()
            accentOverlay != null -> closeAccentPicker()
            updateOverlay != null -> closeUpdate()
            settingsOverlay != null -> closeSettings()
            setupOverlay != null && hub.state.value.anyReady -> closeSetup()
            setupOverlay != null -> finish()
            chatView.handleBack() -> Unit
            else -> {
                chatView.hideKeyboard()
                finish()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (setupOverlay == null) hub.chatVisible = chatView.currentAgent
        hub.refresh()
        updateOverlay?.refresh()
        if (settingsOverlay != null) renderSettingsOverlay()
        updater.onResume()
        updater.checkIfDue()
    }

    override fun onPause() {
        resumed = false
        hub.chatVisible = null
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        for (u in unsubs) u()
        unsubs.clear()
        updater.close()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        super.onDestroy()
    }

    private fun slideOut(view: View, immediate: Boolean) {
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate()
                .alpha(0f)
                .translationX(resources.displayMetrics.widthPixels / 8f)
                .setDuration(150L)
                .withEndAction { root.removeView(view) }
                .start()
        }
    }

    private fun showToast(msg: String) {
        mainHandler.removeCallbacks(toastDismiss)
        toastView?.let { root.removeView(it) }
        val tv = TextView(this).apply {
            text = msg
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.bg)
            setBackgroundColor(metro.fg)
            setPadding(fonts.dpi(16f), fonts.dpi(10f), fonts.dpi(16f), fonts.dpi(10f))
        }
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = maxOf(bottomInsetPx, imeBottomPx) + fonts.dpi(72f)
        }
        toastView = tv
        root.addView(tv, lp)
        mainHandler.postDelayed(toastDismiss, 2200L)
    }

    private fun configureEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    private fun applySystemBarAppearance(light: Boolean) {
        if (lastLightBar == light) return
        lastLightBar = light
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            runCatching { window.decorView.windowInsetsController?.setSystemBarsAppearance(if (light) mask else 0, mask) }
        } else {
            @Suppress("DEPRECATION")
            var flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            flags = if (light) flags or mask else flags and mask.inv()
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    private companion object {
        const val PREFS = "lumo_ai_ui"
        const val K_ACCENT = "accent"
        const val K_LIGHT = "light"
        const val K_ROUNDED = "rounded"
        const val K_UPDATE_TOLD = "update_told"
        const val K_ASKED_NOTIFY = "asked_notify"
        const val K_ASKED_NOTIFY_PROMPT = "asked_notify_prompt"
        const val REQ_TERMUX = 42
        const val REQ_NOTIFY = 43
    }
}
