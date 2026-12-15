package com.krnl.launcher.ai

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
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
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.krnl.launcher.KrnlApplication
import com.krnl.launcher.MainActivity
import com.krnl.launcher.R
import com.krnl.launcher.data.repository.CustomWidgetStore
import com.krnl.launcher.domain.StartLayout
import com.krnl.launcher.ui.lumia.ChatView
import com.krnl.launcher.ui.lumia.Metro
import com.krnl.launcher.ui.lumia.MetroFonts
import com.krnl.launcher.ui.lumia.metroFor

class AiChatActivity : Activity() {

    private lateinit var krnl: KrnlApplication
    private lateinit var fonts: MetroFonts
    private lateinit var hub: AiHub
    private lateinit var root: FrameLayout
    private lateinit var chatView: ChatView
    private lateinit var statusBarScrim: View
    private var metro: Metro = metroFor("cobalt", false)
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var imeBottomPx = 0
    private var resumed = false
    private var lastLightBar: Boolean? = null
    private var toastView: TextView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val unsubs = ArrayList<() -> Unit>(2)
    private var backCallback: OnBackInvokedCallback? = null

    private val toastDismiss = Runnable {
        toastView?.let { root.removeView(it) }
        toastView = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        krnl = application as KrnlApplication
        fonts = MetroFonts(this)
        hub = AiHub.get(this)

        val prefs = krnl.startRepository.state.value
        metro = metroFor(prefs.accent, prefs.light, prefs.appColors, prefs.rounded)

        window.setFormat(PixelFormat.OPAQUE)
        configureEdgeToEdge()
        window.setBackgroundDrawable(ColorDrawable(metro.bg))
        applyTaskDescription()

        val initialAgent = resolveInitialAgent(intent)
        hub.lastAgent = initialAgent

        val initialWidgetMaker = intent?.getBooleanExtra(EXTRA_WIDGET_MAKER, false) == true
        val initialEditWidgetId = intent?.getStringExtra(EXTRA_EDIT_WIDGET_ID)
        if (initialWidgetMaker) hub.newChat(initialAgent)
        root = FrameLayout(this)
        chatView = ChatView(
            this, fonts, metro, hub, initialAgent, topInsetPx, bottomInsetPx,
            onSetup = {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .setAction(AiHub.ACTION_SETUP)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            },
            onAgent = { a ->
                hub.lastAgent = a
                if (resumed) hub.chatVisible = a
            },
            onToast = { showToast(it) },
            onPinWidget = { spec ->
                val cur = krnl.startRepository.state.value.tiles
                if (cur.any { it.key == spec.tileKey }) {
                    false
                } else if (cur.size >= StartLayout.MAX_TILES) {
                    showToast("start is full")
                    false
                } else {
                    krnl.startRepository.updateTiles { StartLayout.pin(it, spec.tileKey, spec.size) }
                    true
                }
            },
            isWidgetPinned = { key -> krnl.startRepository.state.value.tiles.any { it.key == key } },
            initialWidgetMaker = initialWidgetMaker,
            initialEditWidgetId = initialEditWidgetId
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

        unsubs += krnl.startRepository.state.observe { p ->
            val next = metroFor(p.accent, p.light, p.appColors, p.rounded)
            if (next != metro) {
                metro = next
                hub.accentColor = metro.accent
                window.setBackgroundDrawable(ColorDrawable(metro.bg))
                statusBarScrim.setBackgroundColor(metro.bg)
                applySystemBarAppearance(metro.light)
                applyTaskDescription()
                chatView.update(hub.state.value, metro)
            }
        }
        unsubs += hub.state.observe { st ->
            chatView.update(st, metro)
        }
        unsubs += CustomWidgetStore.get(this).widgets.observe {
            chatView.refreshWidgetCards()
        }
    }

    private fun applyTaskDescription() {
        runCatching {
            val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder()
                    .setLabel("Lumo AI")
                    .setIcon(R.mipmap.ic_launcher)
                    .setPrimaryColor(metro.bg)
                    .build()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription("Lumo AI", R.mipmap.ic_launcher, metro.bg)
            } else {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription("Lumo AI", null, metro.bg)
            }
            setTaskDescription(desc)
        }
    }

    private fun resolveInitialAgent(intent: Intent?): String {
        val threadId = intent?.getStringExtra(AiHub.EXTRA_THREAD)
        if (!threadId.isNullOrBlank()) {
            hub.selectThread(threadId)?.let { return it }
        }
        return intent?.getStringExtra(AiHub.EXTRA_AGENT)?.takeIf { a -> AiHub.AGENTS.any { it.first == a } } ?: hub.lastAgent
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val agent = resolveInitialAgent(intent)
        hub.lastAgent = agent
        chatView.switchToAgent(agent)
        if (intent.getBooleanExtra(EXTRA_WIDGET_MAKER, false)) {
            chatView.setWidgetMakerMode(true, startFresh = true, targetWidgetId = intent.getStringExtra(EXTRA_EDIT_WIDGET_ID))
        }
        if (resumed) hub.chatVisible = agent
        hub.status()
    }

    private fun handleBack() {
        if (chatView.handleBack()) return
        chatView.hideKeyboard()
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hub.chatVisible = chatView.currentAgent
        hub.refresh()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        super.onDestroy()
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

    companion object {
        const val EXTRA_WIDGET_MAKER = "widget_maker"
        const val EXTRA_EDIT_WIDGET_ID = "edit_widget_id"

        fun launch(
            context: Context,
            agent: String? = null,
            threadId: String? = null,
            widgetMaker: Boolean = false,
            editWidgetId: String? = null
        ) {
            val intent = Intent(context, AiChatActivity::class.java)
                .setAction(AiHub.ACTION_CHAT)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (!agent.isNullOrBlank()) intent.putExtra(AiHub.EXTRA_AGENT, agent)
            if (!threadId.isNullOrBlank()) intent.putExtra(AiHub.EXTRA_THREAD, threadId)
            if (widgetMaker) intent.putExtra(EXTRA_WIDGET_MAKER, true)
            if (!editWidgetId.isNullOrBlank()) intent.putExtra(EXTRA_EDIT_WIDGET_ID, editWidgetId)
            context.startActivity(intent)
        }
    }
}
