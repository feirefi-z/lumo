package com.krnl.launcher

import android.app.Activity
import android.app.role.RoleManager
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.krnl.launcher.ai.AiChatActivity
import com.krnl.launcher.ai.AiHub
import com.krnl.launcher.ai.Termux
import com.krnl.launcher.data.model.AppEntry
import com.krnl.launcher.data.repository.CustomWidgetHost
import com.krnl.launcher.data.repository.CustomWidgetRefresher
import com.krnl.launcher.data.repository.CustomWidgetStore
import com.krnl.launcher.detox.DetoxHub
import com.krnl.launcher.domain.CustomWidgetKeys
import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.data.repository.ReminderRepository
import com.krnl.launcher.data.repository.WidgetData
import com.krnl.launcher.domain.Reminder
import com.krnl.launcher.domain.StartTile
import com.krnl.launcher.domain.WidgetKind
import com.krnl.launcher.domain.WriteNote
import com.krnl.launcher.ui.StartController
import com.krnl.launcher.ui.StartUi
import com.krnl.launcher.ui.lumia.AiSetupView
import com.krnl.launcher.ui.lumia.AppListView
import com.krnl.launcher.ui.lumia.CoachStep
import com.krnl.launcher.ui.lumia.CoachView
import com.krnl.launcher.ui.lumia.CustomWidgetRenderer
import com.krnl.launcher.ui.lumia.DetoxOverlayView
import com.krnl.launcher.ui.lumia.DetoxRippleView
import com.krnl.launcher.ui.lumia.LumoPerms
import com.krnl.launcher.ui.lumia.PermissionGuideView
import com.krnl.launcher.ui.lumia.PermissionsOverlayView
import com.krnl.launcher.ui.lumia.UpdateOverlayView
import com.krnl.launcher.ui.lumia.WelcomeView
import com.krnl.launcher.ui.lumia.ContextMenuView
import com.krnl.launcher.ui.lumia.Glyph
import com.krnl.launcher.ui.lumia.Metro
import com.krnl.launcher.ui.lumia.MetroEase
import com.krnl.launcher.ui.lumia.MetroFonts
import com.krnl.launcher.ui.lumia.MetroPagerView
import com.krnl.launcher.ui.lumia.MusicAction
import com.krnl.launcher.ui.lumia.NotesOverlayView
import com.krnl.launcher.ui.lumia.RemindersOverlayView
import com.krnl.launcher.ui.lumia.SCRIM_40
import com.krnl.launcher.ui.lumia.SettingsOverlayView
import com.krnl.launcher.ui.lumia.StartView
import com.krnl.launcher.ui.lumia.WidgetPickerView
import com.krnl.launcher.ui.lumia.drawGlyph
import com.krnl.launcher.ui.lumia.metroFor
import com.krnl.launcher.util.Haptics
import com.krnl.launcher.util.Updater

class MainActivity : Activity() {

    private lateinit var krnl: KrnlApplication
    private lateinit var ctrl: StartController
    private lateinit var fonts: MetroFonts
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var pager: MetroPagerView
    private lateinit var startView: StartView
    private lateinit var appListView: AppListView
    private lateinit var statusBarScrim: View
    private lateinit var navBar: NavBarView

    private var moreOverlay: FrameLayout? = null
    private var widgetsOverlay: WidgetPickerView? = null
    private var notesOverlay: NotesOverlayView? = null
    private var remindersOverlay: RemindersOverlayView? = null
    private var remindersList: List<Reminder> = emptyList()
    private var settingsOverlay: SettingsOverlayView? = null
    private var aiSetupOverlay: AiSetupView? = null
    private var welcomeOverlay: WelcomeView? = null
    private var permissionsOverlay: PermissionsOverlayView? = null
    private var permGuideOverlay: PermissionGuideView? = null
    private var updateOverlay: UpdateOverlayView? = null
    private var detoxOverlay: DetoxOverlayView? = null
    private var detoxRippleOverlay: DetoxRippleView? = null
    private var coachOverlay: CoachView? = null
    private lateinit var hub: AiHub
    private lateinit var detox: DetoxHub
    private lateinit var updater: Updater
    private var toastView: TextView? = null

    private var uiState: StartUi = StartUi()
    private var metro: Metro = metroFor("cobalt", false)
    private var widgetData: WidgetData = WidgetData()
    private var notesList: List<WriteNote> = emptyList()

    private var topInsetPx: Int = 0
    private var systemBottomPx: Int = 0
    private var imeBottomPx: Int = 0
    private var threeButtonNav: Boolean = false
    private var barShown: Boolean = true

    private var editKey: String? = null
    private var moreFor: String? = null
    private var widgetsOpen: Boolean = false
    private var notesOpen: Boolean = false
    private var remindersOpen: Boolean = false
    private var noteId: String? = null
    private var settingsOpen: Boolean = false
    private var pickingAccent: Boolean = false
    private var exiting: Boolean = false
    private var resumed: Boolean = false
    private var lastLightBar: Boolean? = null
    private var lastBgApplied: Int = 0
    private var lastWidgetKinds: Set<WidgetKind> = emptySet()

    private val unsubs = ArrayList<() -> Unit>(4)
    private var backCallback: OnBackInvokedCallback? = null

    private val widgetRefreshTick = object : Runnable {
        override fun run() {
            if (!resumed) return
            ctrl.refreshWidgets()
            if (WidgetKind.REMINDERS in lastWidgetKinds) startView.invalidate()
            mainHandler.postDelayed(this, 60_000L)
        }
    }

    private val toastDismiss = Runnable {
        toastView?.let { root.removeView(it) }
        toastView = null
    }

    private val bgTrimGc = Runnable {
        if (!resumed) {
            startView.trimRenderCache()
            appListView.trimRenderCache()
            System.gc()
        }
    }

    private fun buzz() {
        if (uiState.prefs.haptics) Haptics.tick(this, true)
    }

    private val prewarmAppList = Runnable {
        if (resumed) appListView.prewarmTopRows()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        krnl = application as KrnlApplication
        ctrl = krnl.controller
        fonts = MetroFonts(this)
        hub = AiHub.get(this)
        detox = DetoxHub.get(this)

        window.setFormat(PixelFormat.OPAQUE)
        configureEdgeToEdge()

        root = FrameLayout(this)
        pager = MetroPagerView(this)
        startView = StartView(this, fonts, ctrl::peekIcon, ctrl::loadIconAsync).apply {
            onTap = { tile, app ->
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                val kind = WidgetKind.of(tile.key)
                if (app == null) {
                    when (kind) {
                        WidgetKind.WELLBEING -> if (!widgetData.usageAllowed) showPermissionGuide(LumoPerms.USAGE) else ctrl.widgetTap(kind)
                        WidgetKind.NOTES -> {
                            noteId = null
                            openNotes()
                        }
                        WidgetKind.REMINDERS -> openReminders(editor = false)
                        WidgetKind.ASSISTANT -> if (hub.state.value.anyReady) openChat(hub.lastAgent) else openAiSetup()
                        WidgetKind.DETOX -> openDetox()
                        null -> Unit
                        else -> ctrl.widgetTap(kind)
                    }
                } else {
                    ctrl.launch(app)
                }
            }
            onCustomTap = { tile, nx, ny, w, h ->
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                handleCustomWidgetTap(tile, nx, ny, w, h)
            }
            onTorchLevel = { level ->
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                ctrl.setTorchLevel(level)
            }
            onPayTap = { tap ->
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                ctrl.payTap(tap)
            }
            onSwipeNotes = {
                setEditKeyState(null)
                noteId = ctrl.newNote()
                openNotes()
            }
            onSwipeDetox = {
                setEditKeyState(null)
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                val st = detox.state.value
                when {
                    !st.serviceConnected -> openDetox()
                    st.enabled && st.strictMode -> {
                        openDetox()
                        showToast("strict mode on — hold to turn detox off")
                    }
                    else -> {
                        val next = !st.enabled
                        detox.setEnabled(next)
                        if (next) {
                            val center = startView.tileCenter(WidgetKind.DETOX.key)
                            playDetoxRipple(
                                center?.first ?: (resources.displayMetrics.widthPixels * 0.5f),
                                center?.second ?: (resources.displayMetrics.heightPixels * 0.5f)
                            )
                        }
                        showToast(if (next) "detox on" else "detox off")
                    }
                }
            }
            onMusicAction = { action ->
                if (uiState.prefs.haptics) Haptics.tick(this@MainActivity, true)
                if (!widgetData.music.hasPermission) {
                    showPermissionGuide(LumoPerms.MEDIA)
                } else {
                    when (action) {
                        MusicAction.PREV -> ctrl.musicPrev()
                        MusicAction.TOGGLE -> ctrl.musicToggle()
                        MusicAction.NEXT -> ctrl.musicNext()
                        MusicAction.OPEN -> ctrl.musicOpenApp()
                    }
                }
            }
            onEdit = { key ->
                if (key != null && editKey == null && uiState.prefs.haptics) Haptics.heavy(this@MainActivity, true)
                setEditKeyState(key)
            }
            onUnpin = { key ->
                ctrl.unpin(key)
                setEditKeyState(null)
            }
            onResize = { key -> ctrl.resize(key) }
            onMore = { key -> openMoreMenu(key) }
            onMove = { key, toIndex -> ctrl.move(key, toIndex) }
            onDragShift = { buzz() }
            onBackgroundLongPress = { openSettings() }
        }

        appListView = AppListView(this, fonts, ctrl::peekIcon, ctrl::loadIconAsync).apply {
            onLaunch = {
                buzz()
                ctrl.launch(it)
            }
            onHold = { if (uiState.prefs.haptics) Haptics.heavy(this@MainActivity, true) }
            onPin = { app ->
                ctrl.pin(app)
                pager.setPage(0, animate = true)
            }
            onUnpin = { ctrl.unpin(it.key) }
            onUninstall = { ctrl.uninstall(it) }
            onInfo = { ctrl.appInfo(it) }
            onOpenSettings = { openSettings() }
            onOpenWidgets = {
                setEditKeyState(null)
                openWidgets()
            }
            onPay = { vpa, amount -> ctrl.payTo(vpa, amount) }
        }

        pager.addView(startView)
        pager.addView(appListView)
        pager.onPageChanged = { page ->
            startView.setPagerBusy(page != 0)
            if (page == 1) ctrl.resolveAllLabels() else appListView.reset()
        }
        pager.onPagerScrolling = { busy ->
            startView.setPagerBusy(busy || pager.currentPage != 0)
        }

        statusBarScrim = View(this).apply { setBackgroundColor(metro.bg) }
        navBar = NavBarView(
            this, fonts,
            onWidgets = {
                buzz()
                setEditKeyState(null)
                openWidgets()
            },
            onStart = {
                buzz()
                when {
                    editKey != null -> setEditKeyState(null)
                    pager.currentPage == 0 -> pager.setPage(1, animate = true)
                    else -> pager.setPage(0, animate = true)
                }
            },
            onSearch = {
                buzz()
                setEditKeyState(null)
                pager.setPage(1, animate = true)
                appListView.openSearch()
            }
        )

        root.addView(pager, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(statusBarScrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0, Gravity.TOP))
        root.addView(navBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, fonts.dpi(NAV_BAR_DP), Gravity.BOTTOM))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            val ime: Int
            val tappable: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = safe.top
                bottom = safe.bottom
                ime = insets.getInsets(WindowInsets.Type.ime()).bottom
                tappable = insets.getInsets(WindowInsets.Type.tappableElement()).bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                ime = 0
                tappable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    insets.tappableElementInsets.bottom
                } else {
                    bottom
                }
            }
            threeButtonNav = tappable > fonts.dpi(24f)
            applyInsets(top, bottom, ime)
            insets
        }

        setContentView(root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = OnBackInvokedCallback { handleBackNavigation() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }

        updater = Updater(this, krnl.ioExecutor)
        unsubs += updater.observe { onUpdateState(it) }
        unsubs += ctrl.ui.observe { onUiChanged(it) }
        unsubs += ctrl.notes.observe { list ->
            notesList = list
            syncWidgetsToStart()
            notesOverlay?.update(notesList, noteId, metro)
        }
        unsubs += ctrl.widgetData.observe { data ->
            widgetData = data
            syncWidgetsToStart()
        }
        unsubs += ctrl.observeMessages { showToast(it) }
        unsubs += ctrl.reminders.observe { list ->
            remindersList = list
            remindersOverlay?.update(list, metro)
        }
        unsubs += hub.state.observe { st ->
            aiSetupOverlay?.update(st, metro)
            if (WidgetKind.ASSISTANT in lastWidgetKinds) startView.invalidate()
        }
        unsubs += detox.state.observe { st ->
            detoxOverlay?.update(st, metro, allApps(), WidgetKind.DETOX.key in uiState.pinned)
            if (WidgetKind.DETOX in lastWidgetKinds) startView.notifyDetoxChanged()
            settingsOverlay?.update(uiState.prefs, metro, pickingAccent)
        }
        val customStore = CustomWidgetStore.get(this)
        hub.pinWidgetHandler = { spec -> ctrl.pinCustomWidget(spec) }
        unsubs += customStore.widgets.observe { list ->
            startView.setCustomWidgets(list)
            widgetsOverlay?.updateData(uiState.pinned, list)
            syncCustomTick()
        }
        when (intent?.action) {
            ReminderRepository.ACTION_OPEN -> mainHandler.post { openReminders(editor = false) }
            AiHub.ACTION_CHAT -> mainHandler.post { openChat(intent.getStringExtra(AiHub.EXTRA_AGENT) ?: hub.lastAgent, intent.getStringExtra(AiHub.EXTRA_THREAD)) }
            AiHub.ACTION_SETUP -> mainHandler.post { openAiSetup() }
            Updater.ACTION_UPDATE -> mainHandler.post { handleUpdateIntent() }
        }
        val updatedVer = intent?.getStringExtra(Updater.EXTRA_JUST_UPDATED)?.takeIf { it.isNotBlank() }
            ?: updater.consumeJustUpdated()
        if (updatedVer != null) {
            mainHandler.postDelayed({ showToast("updated to v$updatedVer") }, 350L)
        }
        val welcomePrefs = getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE)
        if (!welcomePrefs.getBoolean(WELCOME_DONE, false)) {
            mainHandler.post { openWelcome() }
        } else if (!welcomePrefs.getBoolean(COACH_DONE, false)) {
            mainHandler.postDelayed({ openCoach() }, 600L)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !LumoPerms.hasNotify(this) &&
            !welcomePrefs.getBoolean(ASKED_NOTIFY_PROMPT, false)
        ) {
            mainHandler.postDelayed({ promptUpdateNotificationsOnce() }, 900L)
        }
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
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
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

    private fun updateLabel(): String = when (val st = updater.state) {
        is Updater.State.Checking -> "checking..."
        is Updater.State.Available -> "v${st.version} is out, tap to see what's new"
        is Updater.State.Downloading -> "downloading v${st.version}, ${st.percent}%"
        is Updater.State.NeedsPermission -> "allow lumo to install updates, then come back"
        is Updater.State.Installing -> "installing..."
        is Updater.State.Failed -> "${st.message}, tap to open"
        is Updater.State.Latest -> "v${updater.current}, up to date"
        is Updater.State.Idle -> "v${updater.current}, tap to check"
    }

    private fun updateBanner(): String? = updater.latestInfo?.let {
        "Lumo v${it.version} is out · tap to see what's new"
    }

    private fun onUpdateState(st: Updater.State) {
        settingsOverlay?.refreshLabels()
        updateOverlay?.update(st, metro)
        if (st is Updater.State.Available) {
            val prefs = getSharedPreferences(UI_PREFS, MODE_PRIVATE)
            if (prefs.getString(UPDATE_TOLD, null) != st.version) {
                prefs.edit().putString(UPDATE_TOLD, st.version).apply()
                showToast("lumo v${st.version} is out — open settings to update")
            }
        }
    }

    private fun barMode(): String = getSharedPreferences(UI_PREFS, MODE_PRIVATE).getString(BAR_MODE, BAR_AUTO) ?: BAR_AUTO

    private fun barLabel(): String = when (barMode()) {
        BAR_ON -> "always show"
        BAR_OFF -> "hidden"
        else -> if (threeButtonNav) "auto, hidden since your phone has its own buttons" else "auto, shown"
    }

    private fun cycleBarMode() {
        val next = when (barMode()) {
            BAR_AUTO -> BAR_ON
            BAR_ON -> BAR_OFF
            else -> BAR_AUTO
        }
        getSharedPreferences(UI_PREFS, MODE_PRIVATE).edit().putString(BAR_MODE, next).apply()
        layoutBars(force = true)
    }

    private fun wantBar(): Boolean = when (barMode()) {
        BAR_ON -> true
        BAR_OFF -> false
        else -> !threeButtonNav
    }

    private fun barPx(): Int = if (barShown) fonts.dpi(NAV_BAR_DP) else 0

    private fun layoutBars(force: Boolean) {
        val want = wantBar()
        if (!force && want == barShown) return
        barShown = want
        val navPx = barPx()
        navBar.setBottomInset(systemBottomPx)
        navBar.layoutParams = (navBar.layoutParams as FrameLayout.LayoutParams).apply { height = navPx + systemBottomPx }
        startView.setInsets(topInsetPx, systemBottomPx + navPx)
        appListView.setInsets(topInsetPx, systemBottomPx + navPx)
    }

    private fun applyInsets(top: Int, bottom: Int, ime: Int) {
        if (topInsetPx != top || systemBottomPx != bottom) {
            topInsetPx = top
            systemBottomPx = bottom
            statusBarScrim.layoutParams = (statusBarScrim.layoutParams as FrameLayout.LayoutParams).apply { height = top }
            layoutBars(force = true)
            aiSetupOverlay?.setInsets(top, bottom)
            welcomeOverlay?.setInsets(top, bottom)
            permissionsOverlay?.setInsets(top, bottom)
            updateOverlay?.setInsets(top, bottom)
            detoxOverlay?.setInsets(top, bottom)
            coachOverlay?.setInsets(top, bottom)
        } else {
            layoutBars(force = false)
        }
        if (imeBottomPx != ime) {
            imeBottomPx = ime
            notesOverlay?.setImeBottom(ime)
            remindersOverlay?.setImeBottom(ime)
        }
    }

    private fun onUiChanged(ui: StartUi) {
        uiState = ui
        val nextMetro = metroFor(ui.prefs.accent, ui.prefs.light, ui.prefs.appColors, ui.prefs.rounded)
        if (nextMetro != metro) {
            metro = nextMetro
            hub.accentColor = metro.accent
            statusBarScrim.setBackgroundColor(metro.bg)
            navBar.setTheme(metro)
            startView.setTheme(metro)
            appListView.setTheme(metro)
            welcomeOverlay?.setTheme(metro)
            permissionsOverlay?.setTheme(metro)
            updateOverlay?.update(updater.state, metro)
            detoxOverlay?.update(detox.state.value, metro, allApps(), WidgetKind.DETOX.key in uiState.pinned)
            coachOverlay?.setTheme(metro)
            applySystemBarAppearance(metro.light)
            if (lastBgApplied != metro.bg) {
                lastBgApplied = metro.bg
                window.setBackgroundDrawable(ColorDrawable(metro.bg))
                syncWallpaper(metro.bg)
            }
        }

        val cols = if (ui.prefs.moreTiles) 6 else 4
        startView.setTiles(ui.tiles, cols)
        appListView.setData(ui.groups, ui.pinned)
        widgetsOverlay?.updatePinned(ui.pinned)
        settingsOverlay?.update(ui.prefs, metro, pickingAccent)
        notesOverlay?.update(notesList, noteId, metro)
        remindersOverlay?.update(remindersList, metro)
        aiSetupOverlay?.update(hub.state.value, metro)
        detoxOverlay?.update(detox.state.value, metro, allApps(), WidgetKind.DETOX.key in ui.pinned)

        val kinds = ui.tiles.mapNotNullTo(HashSet()) { WidgetKind.of(it.first.key) }
        if (kinds != lastWidgetKinds) {
            lastWidgetKinds = kinds
            ctrl.refreshWidgets()
        }
    }

    private fun syncWallpaper(argb: Int) {
        if (ctrl.lastWallpaperArgb() == argb) return
        krnl.ioExecutor.execute {
            val ok = runCatching {
                val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(argb)
                WallpaperManager.getInstance(applicationContext)
                    .setBitmap(bmp, null, false, WallpaperManager.FLAG_SYSTEM)
                bmp.recycle()
                true
            }.getOrDefault(false)
            if (ok) ctrl.setLastWallpaperArgb(argb)
        }
    }

    private fun syncWidgetsToStart() {
        var latest: WriteNote? = null
        var count = 0
        for (n in notesList) {
            if (n.content.isNotBlank()) {
                count++
                if (latest == null || n.updatedAtMs > latest.updatedAtMs) latest = n
            }
        }
        startView.setWidgetState(widgetData, latest, count)
    }

    private fun syncPagerScrollEnabled() {
        pager.userScrollEnabled = editKey == null && !settingsOpen && !widgetsOpen && !notesOpen && !remindersOpen && aiSetupOverlay == null && detoxOverlay == null && welcomeOverlay == null && permissionsOverlay == null && permGuideOverlay == null && updateOverlay == null && coachOverlay == null && moreFor == null
    }

    private fun setEditKeyState(key: String?) {
        editKey = key
        startView.setEditKey(key)
        syncPagerScrollEnabled()
    }

    private fun openMoreMenu(key: String) {
        closeMoreMenu()
        moreFor = key
        syncPagerScrollEnabled()
        val app = ctrl.appFor(key)
        val items = buildList {
            if (key == WidgetKind.PAY.key) {
                for (action in ctrl.payActions()) {
                    add(action.label to {
                        setEditKeyState(null)
                        ctrl.runPay(action)
                    })
                }
            }
            if (app != null) {
                add("open" to {
                    setEditKeyState(null)
                    ctrl.launch(app)
                })
                add("app info" to { ctrl.appInfo(app) })
                add("uninstall" to {
                    setEditKeyState(null)
                    ctrl.uninstall(app)
                })
            }
            add("resize" to { ctrl.resize(key) })
            add("unpin from start" to {
                setEditKeyState(null)
                ctrl.unpin(key)
            })
            CustomWidgetKeys.idOf(key)?.let { cid ->
                add("edit with ai" to {
                    setEditKeyState(null)
                    if (hub.state.value.anyReady) {
                        AiChatActivity.launch(this@MainActivity, hub.lastAgent, widgetMaker = true, editWidgetId = cid)
                    } else {
                        openAiSetup()
                    }
                })
                add("delete widget" to {
                    setEditKeyState(null)
                    ctrl.deleteCustomWidget(cid)
                    showToast("widget deleted")
                })
            }
        }
        val wrap = FrameLayout(this).apply {
            setBackgroundColor(SCRIM_40)
            isClickable = true
            setOnClickListener { closeMoreMenu() }
        }
        val sheet = ContextMenuView(this, fonts, metro, items) { closeMoreMenu() }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = systemBottomPx
        }
        wrap.addView(sheet, lp)
        moreOverlay = wrap
        root.addView(wrap, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closeMoreMenu() {
        moreFor = null
        moreOverlay?.let { root.removeView(it) }
        moreOverlay = null
        syncPagerScrollEnabled()
    }

    private val widgetUi = object : CustomWidgetHost.Ui {
        override fun toast(msg: String) = showToast(msg)
        override fun prompt(text: String) {
            if (hub.state.value.anyReady) {
                val agent = hub.lastAgent
                if (hub.state.value.isRunning(agent)) {
                    showToast("$agent is still busy, try again when it finishes")
                    AiChatActivity.launch(this@MainActivity, agent)
                    return
                }
                hub.newChat(agent)
                AiChatActivity.launch(this@MainActivity, agent)
                hub.send(agent, text)
            } else {
                openAiSetup()
            }
        }
        override fun launch(query: String): Boolean {
            val match = allApps().firstOrNull { it.packageName.equals(query, ignoreCase = true) || it.label.equals(query, ignoreCase = true) }
                ?: allApps().firstOrNull { it.label.contains(query, ignoreCase = true) }
                ?: return false
            ctrl.launch(match)
            return true
        }
    }

    private fun handleCustomWidgetTap(tile: StartTile, nx: Float, ny: Float, w: Float, h: Float) {
        val id = CustomWidgetKeys.idOf(tile.key) ?: return
        val env = CustomWidgetRenderer.env(this, metro, w, h, tile.size)
        CustomWidgetHost.tap(this, CustomWidgetStore.get(this), id, nx, ny, env, w, h, widgetUi)
    }

    private val customTick = object : Runnable {
        override fun run() {
            if (!resumed) return
            val store = CustomWidgetStore.get(this@MainActivity)
            if (!CustomWidgetHost.hasTickers(store, uiState.pinned)) return
            CustomWidgetHost.tickDue(this@MainActivity, store, uiState.pinned, widgetUi)
            mainHandler.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
        }
    }

    private fun syncCustomTick() {
        mainHandler.removeCallbacks(customTick)
        if (resumed && CustomWidgetHost.hasTickers(CustomWidgetStore.get(this), uiState.pinned)) mainHandler.post(customTick)
    }

    private fun openWidgets() {
        if (widgetsOpen) return
        widgetsOpen = true
        syncPagerScrollEnabled()
        val customStore = CustomWidgetStore.get(this)
        val view = WidgetPickerView(
            this, fonts, metro, uiState.pinned, topInsetPx, systemBottomPx,
            customWidgets = customStore.list(),
            onPick = { kind ->
                val added = ctrl.toggleWidget(kind)
                if (added) {
                    closeWidgets()
                    startView.revealBottom()
                    if (pager.currentPage != 0) pager.setPage(0, animate = true)
                }
            },
            onPickCustom = { spec ->
                val added = ctrl.toggleCustomWidget(spec)
                if (added) {
                    closeWidgets()
                    startView.revealBottom()
                    if (pager.currentPage != 0) pager.setPage(0, animate = true)
                    if (spec.fetch.isNotEmpty()) CustomWidgetRefresher.refreshNow(customStore, spec.id)
                    syncCustomTick()
                }
            },
            onEditCustom = { spec ->
                closeWidgets(immediate = true)
                if (hub.state.value.anyReady) {
                    AiChatActivity.launch(this, hub.lastAgent, widgetMaker = true, editWidgetId = spec.id)
                } else {
                    openAiSetup()
                }
            },
            onDeleteCustom = { spec ->
                ctrl.deleteCustomWidget(spec.id)
                showToast("deleted ${spec.title}")
            },
            onMakeWithAi = {
                closeWidgets(immediate = true)
                if (hub.state.value.anyReady) {
                    AiChatActivity.launch(this, hub.lastAgent, widgetMaker = true)
                } else {
                    openAiSetup()
                }
            }
        ).apply {
            alpha = 0f
            translationY = resources.displayMetrics.heightPixels / 6f
        }
        widgetsOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationY(0f).setDuration(320L).setInterpolator(MetroEase).start()
    }

    private fun closeWidgets(immediate: Boolean = false) {
        widgetsOpen = false
        val view = widgetsOverlay
        widgetsOverlay = null
        syncPagerScrollEnabled()
        if (view == null) return
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate().alpha(0f).setDuration(140L).withEndAction { root.removeView(view) }.start()
        }
    }

    private fun openNotes() {
        if (notesOpen) {
            notesOverlay?.update(notesList, noteId, metro)
            return
        }
        notesOpen = true
        syncPagerScrollEnabled()
        val view = NotesOverlayView(
            this, fonts, metro, notesList, noteId, topInsetPx, systemBottomPx,
            onOpen = {
                noteId = it
                notesOverlay?.update(notesList, noteId, metro)
            },
            onNew = {
                noteId = ctrl.newNote()
                notesOverlay?.update(notesList, noteId, metro)
            },
            onChange = ctrl::saveNote,
            onDelete = ctrl::deleteNote
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
            setImeBottom(imeBottomPx)
        }
        notesOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(320L).setInterpolator(MetroEase).start()
    }

    private fun closeNoteEditor() {
        noteId?.let { ctrl.closeNote(it) }
        noteId = null
        notesOverlay?.update(notesList, null, metro)
    }

    private fun closeNotes(immediate: Boolean = false) {
        noteId?.let { ctrl.closeNote(it) }
        noteId = null
        notesOpen = false
        val view = notesOverlay
        notesOverlay = null
        syncPagerScrollEnabled()
        if (view == null) return
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate()
                .alpha(0f)
                .translationX(resources.displayMetrics.widthPixels / 8f)
                .setDuration(160L)
                .withEndAction { root.removeView(view) }
                .start()
        }
    }

    private fun openReminders(editor: Boolean) {
        if (remindersOpen) return
        remindersOpen = true
        syncPagerScrollEnabled()
        setEditKeyState(null)
        val view = RemindersOverlayView(
            this, fonts, metro, remindersList, topInsetPx, systemBottomPx, editor,
            onAdd = { text, at ->
                ctrl.addReminder(text, at)
                askNotificationPermission()
            },
            onDone = ctrl::doneReminder,
            onSnooze = ctrl::snoozeReminder,
            onToast = { showToast(it) }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
            setImeBottom(imeBottomPx)
        }
        remindersOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(320L).setInterpolator(MetroEase).start()
    }

    private fun closeReminders(immediate: Boolean = false) {
        remindersOpen = false
        val view = remindersOverlay
        remindersOverlay = null
        syncPagerScrollEnabled()
        if (view == null) return
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate()
                .alpha(0f)
                .translationX(resources.displayMetrics.widthPixels / 8f)
                .setDuration(160L)
                .withEndAction { root.removeView(view) }
                .start()
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        }
    }

    private fun openSettings() {
        if (settingsOpen) return
        settingsOpen = true
        pickingAccent = false
        syncPagerScrollEnabled()
        val view = SettingsOverlayView(
            this, fonts, metro, uiState.prefs, topInsetPx, systemBottomPx + barPx(),
            onPicking = {
                pickingAccent = it
                settingsOverlay?.update(uiState.prefs, metro, pickingAccent)
            },
            onAccent = ctrl::setAccent,
            onLight = ctrl::setLight,
            onMoreTiles = ctrl::setMoreTiles,
            onHaptics = ctrl::setHaptics,
            onAppColors = ctrl::setAppColors,
            onAiMode = {
                closeSettings(immediate = true)
                openAiSetup()
            },
            detoxLabel = ::detoxLabel,
            onDetox = {
                closeSettings(immediate = true)
                openDetox()
            },
            onRounded = ctrl::setRounded,
            upiLabel = ctrl::upiLabel,
            onUpiApp = ctrl::cycleUpiApp,
            onDefaultHome = { askPerm(LumoPerms.HOME) },
            barLabel = ::barLabel,
            onBarMode = ::cycleBarMode,
            updateLabel = ::updateLabel,
            updateBanner = ::updateBanner,
            onUpdate = { openUpdate() },
            onPermissions = { openPermissions() },
            onGuide = {
                closeSettings(immediate = true)
                openCoach()
            }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        settingsOverlay = view
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(320L).setInterpolator(MetroEase).start()
    }

    private fun closeSettings(immediate: Boolean = false) {
        pickingAccent = false
        settingsOpen = false
        val view = settingsOverlay
        settingsOverlay = null
        syncPagerScrollEnabled()
        if (view == null) return
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate()
                .alpha(0f)
                .translationX(resources.displayMetrics.widthPixels / 8f)
                .setDuration(160L)
                .withEndAction { root.removeView(view) }
                .start()
        }
    }

    private fun openAiSetup() {
        if (aiSetupOverlay != null) {
            hub.refresh()
            return
        }
        setEditKeyState(null)
        val view = AiSetupView(
            this, fonts, metro, hub, topInsetPx, systemBottomPx,
            onRequestPermission = {
                if (checkSelfPermission(Termux.PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Termux.PERMISSION), REQ_TERMUX)
                } else {
                    hub.refresh()
                }
            },
            onOpenChat = { agent ->
                closeAiSetup(immediate = true)
                openChat(agent)
            },
            onToast = { showToast(it) }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        aiSetupOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(320L).setInterpolator(MetroEase).start()
        hub.refresh()
    }

    private fun closeAiSetup(immediate: Boolean = false) {
        val view = aiSetupOverlay ?: return
        aiSetupOverlay = null
        syncPagerScrollEnabled()
        slideOut(view, immediate)
    }

    private fun openChat(agent: String, threadId: String? = null) {
        setEditKeyState(null)
        hub.lastAgent = agent
        AiChatActivity.launch(this, agent, threadId)
    }

    private fun allApps(): List<AppEntry> = uiState.groups.flatMap { it.second }

    private fun detoxLabel(): String {
        val st = detox.state.value
        return when {
            st.isActivelyProtecting && st.blockedToday > 0 -> "on · ${st.blockedToday} blocked today (${DetoxLogic.formatSaved(st.savedMinutesToday())} saved)"
            st.isActivelyProtecting -> "on · blocking reels & shorts"
            st.enabled && !st.serviceConnected -> "needs phone control permission"
            else -> "off · block reels, shorts and distracting apps"
        }
    }

    private fun openDetox() {
        detox.refreshClock()
        if (detoxOverlay != null) {
            detoxOverlay?.update(detox.state.value, metro, allApps(), WidgetKind.DETOX.key in uiState.pinned)
            return
        }
        setEditKeyState(null)
        val view = DetoxOverlayView(
            this, fonts, metro, detox, allApps(), WidgetKind.DETOX.key in uiState.pinned,
            topInsetPx, systemBottomPx,
            onEnableAccessibility = { showDetoxAccessibilityGuide() },
            onPinTile = { if (WidgetKind.DETOX.key !in uiState.pinned) ctrl.toggleWidget(WidgetKind.DETOX) },
            onTriggerRipple = { x, y -> playDetoxRipple(x, y) },
            onToast = { showToast(it) }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        detoxOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(300L).setInterpolator(MetroEase).start()
    }

    private fun closeDetox(immediate: Boolean = false) {
        val view = detoxOverlay ?: return
        detoxOverlay = null
        syncPagerScrollEnabled()
        slideOut(view, immediate)
    }

    private fun playDetoxRipple(originX: Float, originY: Float) {
        detoxRippleOverlay?.let { root.removeView(it) }
        lateinit var ripple: DetoxRippleView
        ripple = DetoxRippleView(this, fonts, originX, originY, metro.accent) {
            if (detoxRippleOverlay === ripple) detoxRippleOverlay = null
            root.removeView(ripple)
        }
        detoxRippleOverlay = ripple
        root.addView(ripple, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun showDetoxAccessibilityGuide() {
        closePermissionGuide()
        val view = PermissionGuideView(
            this, fonts, metro, systemBottomPx,
            title = "enable detox protection",
            steps = "1. Tap Open settings below.\n2. Open Installed apps → Lumo phone control.\n3. Turn it ON.\n\nIf Android shows \"Restricted setting\", tap Open app info below, tap ⋮ (top right) → Allow restricted settings, then come back.",
            restrictedHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            openLabel = "open accessibility settings",
            onOpen = { LumoPerms.openSettings(this, android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS) },
            onAppInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ({ LumoPerms.openAppInfo(this) }) else null,
            onDismiss = { closePermissionGuide() }
        )
        permGuideOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun openUpdate() {
        if (updateOverlay != null) {
            updateOverlay?.refresh()
            return
        }
        setEditKeyState(null)
        val view = UpdateOverlayView(
            this, fonts, metro, updater, topInsetPx, systemBottomPx,
            onAllowNotify = { askPerm(LumoPerms.NOTIFY) }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        updateOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(300L).setInterpolator(MetroEase).start()
        updater.check()
    }

    private fun closeUpdate(immediate: Boolean = false) {
        val view = updateOverlay ?: return
        updateOverlay = null
        syncPagerScrollEnabled()
        slideOut(view, immediate)
    }

    private fun handleUpdateIntent() {
        closeAllOverlays()
        openUpdate()
    }

    private fun slideOut(view: View, immediate: Boolean) {
        view.animate().cancel()
        if (immediate) {
            root.removeView(view)
        } else {
            view.animate()
                .alpha(0f)
                .translationX(resources.displayMetrics.widthPixels / 8f)
                .setDuration(160L)
                .withEndAction { root.removeView(view) }
                .start()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_TERMUX) hub.refresh()
        if (requestCode == REQ_NOTIFY) {
            welcomeOverlay?.refreshPerms()
            permissionsOverlay?.refreshPerms()
            updateOverlay?.refresh()
            updater.recheckNotification()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_HOME) {
            if (!LumoPerms.isHome(this)) ctrl.openHomeSettings()
            welcomeOverlay?.refreshPerms()
            permissionsOverlay?.refreshPerms()
        }
    }

    private fun openWelcome() {
        if (welcomeOverlay != null) return
        setEditKeyState(null)
        val view = WelcomeView(
            this, fonts, metro, topInsetPx, systemBottomPx,
            onLight = ctrl::setLight,
            onAccent = ctrl::setAccent,
            onPerm = { askPerm(it) },
            onDone = {
                val prefs = getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE)
                val firstCoach = !prefs.getBoolean(COACH_DONE, false)
                prefs.edit().putBoolean(WELCOME_DONE, true).apply()
                closeWelcome()
                if (firstCoach) mainHandler.postDelayed({ openCoach() }, 360L)
            }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        welcomeOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(320L).setInterpolator(MetroEase).start()
    }

    private fun closeWelcome() {
        val view = welcomeOverlay ?: return
        welcomeOverlay = null
        syncPagerScrollEnabled()
        slideOut(view, immediate = false)
    }

    private fun openPermissions() {
        if (permissionsOverlay != null) return
        val view = PermissionsOverlayView(
            this, fonts, metro, topInsetPx, systemBottomPx,
            onPerm = { id ->
                when (id) {
                    LumoPerms.USAGE, LumoPerms.MEDIA, LumoPerms.UPDATES -> showPermissionGuide(id)
                    else -> askPerm(id)
                }
            }
        ).apply {
            alpha = 0f
            translationX = resources.displayMetrics.widthPixels / 5f
        }
        permissionsOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        statusBarScrim.bringToFront()
        view.animate().alpha(1f).translationX(0f).setDuration(300L).setInterpolator(MetroEase).start()
    }

    private fun closePermissions(immediate: Boolean = false) {
        val view = permissionsOverlay ?: return
        permissionsOverlay = null
        syncPagerScrollEnabled()
        slideOut(view, immediate)
    }

    private fun promptUpdateNotificationsOnce() {
        if (!resumed || LumoPerms.hasNotify(this)) return
        if (settingsOpen || widgetsOpen || notesOpen || remindersOpen ||
            aiSetupOverlay != null || welcomeOverlay != null || permissionsOverlay != null ||
            updateOverlay != null || coachOverlay != null || permGuideOverlay != null
        ) return
        getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE).edit().putBoolean(ASKED_NOTIFY_PROMPT, true).apply()
        showPermissionGuide(LumoPerms.NOTIFY)
    }

    private fun showPermissionGuide(id: String) {
        closePermissionGuide()
        val (title, steps, restricted, openLabel) = when (id) {
            LumoPerms.NOTIFY -> Quad(
                "get update notifications",
                "Allow notifications so Lumo can let you know whenever a new version is out, and alert you for reminders or AI replies.",
                false,
                "allow notifications"
            )
            LumoPerms.USAGE -> Quad(
                "turn on screen time",
                "1. Tap \"open settings\" below.\n2. Find Lumo in the list and turn on usage access.\n\nYour usage stays on your phone.",
                false,
                "open usage access"
            )
            LumoPerms.MEDIA -> Quad(
                "turn on now playing",
                "1. Tap \"open settings\" below.\n2. Find Lumo under Notification access and turn it on so the music tile can see and control playback.",
                true,
                "open notification access"
            )
            else -> Quad(
                "allow lumo updates",
                "1. Tap \"open settings\" below.\n2. Turn on \"Allow from this source\" so Lumo can install its own updates in one tap.",
                false,
                "open install permission"
            )
        }
        val view = PermissionGuideView(
            this, fonts, metro, systemBottomPx,
            title = title,
            steps = steps,
            restrictedHint = restricted,
            openLabel = openLabel,
            onOpen = { askPerm(id) },
            onAppInfo = if (restricted) ({ LumoPerms.openAppInfo(this) }) else null,
            onDismiss = { closePermissionGuide() }
        )
        permGuideOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun closePermissionGuide() {
        val view = permGuideOverlay ?: return
        permGuideOverlay = null
        root.removeView(view)
        syncPagerScrollEnabled()
    }

    private fun navRect(i: Int): RectF? {
        if (!barShown || navBar.width == 0) return null
        val loc = IntArray(2)
        navBar.getLocationInWindow(loc)
        val r = navBar.buttonRect(i)
        r.offset(loc[0].toFloat(), loc[1].toFloat())
        return r
    }

    private fun viewRect(v: View?): RectF? {
        if (v == null || v.width == 0) return null
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        return RectF(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + v.width).toFloat(), (loc[1] + v.height).toFloat())
    }

    private fun coachSteps(): List<CoachStep> {
        val steps = ArrayList<CoachStep>(3)
        steps += CoachStep(
            "hold any tile",
            "tap a tile to open it. hold any tile to drag it, resize it, or unpin it. hold empty space for settings."
        )
        if (barShown) {
            steps += CoachStep(
                "add widgets",
                "tap + for notes, reminders, torch, now playing, and AI assistant.",
                target = { navRect(0) }
            )
            steps += CoachStep(
                "all apps & settings",
                "swipe left (or tap the centre button) for every app A–Z, search, and settings. hold any app to pin it.",
                page = 1,
                okLabel = "got it",
                target = { viewRect(appListView.settingsTarget()) }
            )
        } else {
            steps += CoachStep(
                "widgets & search",
                "swipe left on Start for all apps A–Z, search, and + to add widgets.",
                page = 1,
                target = { viewRect(appListView.widgetsTarget()) }
            )
            steps += CoachStep(
                "settings & pinning",
                "tap the gear for themes, updates, permissions and AI mode. hold any app in this list to pin it to Start.",
                page = 1,
                okLabel = "got it",
                target = { viewRect(appListView.settingsTarget()) }
            )
        }
        return steps
    }

    private fun openCoach() {
        if (coachOverlay != null) return
        closeAllOverlays()
        if (pager.currentPage != 0) pager.setPage(0, animate = false)
        val view = CoachView(
            this, fonts, metro, coachSteps(),
            onPage = { page ->
                if (pager.currentPage != page) {
                    pager.setPage(page, animate = true)
                    true
                } else {
                    false
                }
            },
            onFinish = { closeCoach() }
        ).apply { alpha = 0f }
        view.setInsets(topInsetPx, systemBottomPx)
        coachOverlay = view
        syncPagerScrollEnabled()
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        view.animate().alpha(1f).setDuration(220L).start()
    }

    private fun closeCoach() {
        val view = coachOverlay ?: return
        coachOverlay = null
        getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE).edit().putBoolean(COACH_DONE, true).apply()
        syncPagerScrollEnabled()
        if (pager.currentPage != 0) pager.setPage(0, animate = true)
        view.animate().alpha(0f).setDuration(160L).withEndAction { root.removeView(view) }.start()
    }

    private fun askPerm(id: String) {
        when (id) {
            LumoPerms.HOME -> {
                val rm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getSystemService(RoleManager::class.java) else null
                if (rm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)
                ) {
                    @Suppress("DEPRECATION")
                    runCatching { startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME) }
                        .onFailure { ctrl.openHomeSettings() }
                } else {
                    ctrl.openHomeSettings()
                }
            }
            LumoPerms.USAGE -> LumoPerms.openSettings(this, Settings.ACTION_USAGE_ACCESS_SETTINGS)
            LumoPerms.MEDIA -> LumoPerms.openSettings(this, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            LumoPerms.UPDATES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                LumoPerms.openSettings(this, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, withPackage = true)
            }
            LumoPerms.NOTIFY -> {
                if (!LumoPerms.hasNotify(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val prefs = getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE)
                    val asked = prefs.getBoolean(ASKED_NOTIFY, false)
                    if (asked && !shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) {
                        LumoPerms.openNotificationSettings(this)
                    } else {
                        prefs.edit().putBoolean(ASKED_NOTIFY, true).apply()
                        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
                    }
                } else {
                    LumoPerms.openNotificationSettings(this)
                }
            }
            LumoPerms.REMIND -> when {
                !LumoPerms.hasNotify(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    val prefs = getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE)
                    val asked = prefs.getBoolean(ASKED_NOTIFY, false)
                    if (asked && !shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) {
                        LumoPerms.openNotificationSettings(this)
                    } else {
                        prefs.edit().putBoolean(ASKED_NOTIFY, true).apply()
                        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
                    }
                }
                !LumoPerms.hasExact(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    LumoPerms.openSettings(this, Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, withPackage = true)
                else -> LumoPerms.openNotificationSettings(this)
            }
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
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = systemBottomPx + barPx() + fonts.dpi(24f)
        }
        toastView = tv
        root.addView(tv, lp)
        mainHandler.postDelayed(toastDismiss, 2200L)
    }

    private fun closeAllOverlays(keepFirstWelcome: Boolean = false) {
        coachOverlay?.let {
            coachOverlay = null
            root.removeView(it)
            syncPagerScrollEnabled()
        }
        val firstWelcome = keepFirstWelcome && !getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE).getBoolean(WELCOME_DONE, false)
        if (!firstWelcome) {
            welcomeOverlay?.let {
                welcomeOverlay = null
                it.animate().cancel()
                root.removeView(it)
                syncPagerScrollEnabled()
            }
        }
        closePermissionGuide()
        closeUpdate(immediate = true)
        closePermissions(immediate = true)
        closeMoreMenu()
        closeSettings(immediate = true)
        closeWidgets(immediate = true)
        closeNotes(immediate = true)
        closeReminders(immediate = true)
        closeAiSetup(immediate = true)
        closeDetox(immediate = true)
        setEditKeyState(null)
    }

    private fun handleBackNavigation() {
        when {
            permGuideOverlay != null -> closePermissionGuide()
            coachOverlay != null -> coachOverlay?.back()
            welcomeOverlay != null -> {
                if (welcomeOverlay?.back() == false && getSharedPreferences(WELCOME_PREFS, MODE_PRIVATE).getBoolean(WELCOME_DONE, false)) {
                    closeWelcome()
                }
            }
            moreFor != null -> closeMoreMenu()
            updateOverlay != null -> closeUpdate()
            permissionsOverlay != null -> closePermissions()
            pickingAccent -> {
                pickingAccent = false
                settingsOverlay?.update(uiState.prefs, metro, false)
            }
            settingsOpen -> closeSettings()
            widgetsOpen -> closeWidgets()
            aiSetupOverlay != null -> closeAiSetup()
            detoxOverlay?.handleBack() == true -> Unit
            detoxOverlay != null -> closeDetox()
            remindersOverlay?.dismissMenu() == true -> Unit
            remindersOverlay?.closeEditor() == true -> Unit
            remindersOpen -> closeReminders()
            notesOverlay?.dismissMenu() == true -> Unit
            noteId != null -> closeNoteEditor()
            notesOpen -> closeNotes()
            editKey != null -> setEditKeyState(null)
            pager.currentPage == 1 && appListView.handleBack() -> Unit
            pager.currentPage != 0 -> pager.setPage(0, animate = true)
            else -> Unit
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleBackNavigation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Updater.EXTRA_JUST_UPDATED)?.let { ver ->
            closeAllOverlays()
            val label = if (ver.isNotBlank()) "updated to v$ver" else "updated to v${updater.current}"
            mainHandler.postDelayed({ showToast(label) }, 250L)
            return
        }
        if (intent.action == Updater.ACTION_UPDATE) {
            handleUpdateIntent()
            return
        }
        if (intent.action == AiHub.ACTION_CHAT) {
            openChat(intent.getStringExtra(AiHub.EXTRA_AGENT) ?: hub.lastAgent, intent.getStringExtra(AiHub.EXTRA_THREAD))
            return
        }
        if (intent.action == AiHub.ACTION_SETUP) {
            closeAllOverlays()
            if (pager.currentPage != 0) pager.setPage(0, animate = false)
            openAiSetup()
            return
        }
        if (intent.action == ReminderRepository.ACTION_OPEN) {
            closeAllOverlays()
            if (pager.currentPage != 0) pager.setPage(0, animate = false)
            openReminders(editor = false)
            return
        }
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            closeAllOverlays(keepFirstWelcome = true)
            appListView.reset()
            if (pager.currentPage != 0) pager.setPage(0, animate = true)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        mainHandler.removeCallbacks(bgTrimGc)
        startView.setResumed(true)
        mainHandler.removeCallbacks(widgetRefreshTick)
        mainHandler.post(widgetRefreshTick)
        mainHandler.removeCallbacks(prewarmAppList)
        mainHandler.postDelayed(prewarmAppList, 450L)
        if (aiSetupOverlay != null) hub.refresh()
        CustomWidgetRefresher.refreshDue(CustomWidgetStore.get(this), uiState.pinned)
        syncCustomTick()
        detox.refreshClock()
        welcomeOverlay?.refreshPerms()
        permissionsOverlay?.refreshPerms()
        updateOverlay?.refresh()
        updater.onResume()
        updater.checkIfDue()
    }

    override fun onPause() {
        resumed = false
        startView.setResumed(false)
        mainHandler.removeCallbacks(widgetRefreshTick)
        mainHandler.removeCallbacks(prewarmAppList)
        mainHandler.removeCallbacks(customTick)
        CustomWidgetStore.peek()?.flush()
        super.onPause()
    }

    override fun onStop() {
        setEditKeyState(null)
        if (pickingAccent) {
            pickingAccent = false
            settingsOverlay?.update(uiState.prefs, metro, false)
        }
        closeMoreMenu()
        if (pager.currentPage != 0) pager.setPage(0, animate = false)
        startView.trimRenderCache()
        appListView.trimRenderCache()
        mainHandler.removeCallbacks(bgTrimGc)
        mainHandler.postDelayed(bgTrimGc, 400L)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        hub.pinWidgetHandler = null
        for (u in unsubs) u()
        unsubs.clear()
        updater.close()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        super.onDestroy()
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private companion object {
        const val NAV_BAR_DP = 48f
        const val REQ_TERMUX = 42
        const val REQ_NOTIFY = 43
        const val REQ_HOME = 44
        const val WELCOME_PREFS = "lumo_welcome"
        const val WELCOME_DONE = "done"
        const val ASKED_NOTIFY = "asked_notify"
        const val ASKED_NOTIFY_PROMPT = "asked_notify_prompt"
        const val COACH_DONE = "coach_done"
        const val UI_PREFS = "lumo_ui"
        const val BAR_MODE = "bar_mode"
        const val BAR_AUTO = "auto"
        const val BAR_ON = "on"
        const val BAR_OFF = "off"
        const val UPDATE_TOLD = "update_told"
    }
}

private class NavBarView(
    context: Context,
    private val fonts: MetroFonts,
    private val onWidgets: () -> Unit,
    private val onStart: () -> Unit,
    private val onSearch: () -> Unit
) : View(context) {

    private var metro: Metro = metroFor("cobalt", false)
    private var bottomInsetPx: Int = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun setTheme(m: Metro) {
        metro = m
        invalidate()
    }

    fun setBottomInset(bottom: Int) {
        bottomInsetPx = bottom
        invalidate()
    }

    override fun isOpaque(): Boolean = true

    fun buttonRect(i: Int): RectF {
        val barH = (height - bottomInsetPx).toFloat()
        val pad = fonts.dp(28f)
        val hitW = fonts.dp(48f * 1.6f)
        val cx = when (i) {
            0 -> pad + hitW / 2f
            1 -> width / 2f
            else -> width - pad - hitW / 2f
        }
        return RectF(cx - hitW / 2f, 0f, cx + hitW / 2f, barH)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(metro.bg)
        val barH = height - bottomInsetPx
        if (barH <= 0 || width <= 0) return
        val cy = barH / 2f
        val pad = fonts.dp(28f)
        val hitW = fonts.dp(48f * 1.6f)

        val addSz = fonts.dp(24f)
        val addCx = pad + hitW / 2f
        canvas.drawGlyph(Glyph.ADD, addCx - addSz / 2f, cy - addSz / 2f, addSz, metro.fg, 0.09f, paint, path)

        val listSz = fonts.dp(26f)
        val listCx = width / 2f
        canvas.drawGlyph(Glyph.LIST, listCx - listSz / 2f, cy - listSz / 2f, listSz, metro.fg, 0.09f, paint, path)

        val searchSz = fonts.dp(26f)
        val searchCx = width - pad - hitW / 2f
        canvas.drawGlyph(Glyph.SEARCH, searchCx - searchSz / 2f, cy - searchSz / 2f, searchSz, metro.fg, 0.09f, paint, path)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            val barH = height - bottomInsetPx
            if (ev.y <= barH) {
                val pad = fonts.dp(28f)
                val hitW = fonts.dp(48f * 1.6f)
                val x = ev.x
                when {
                    x >= pad && x <= pad + hitW -> onWidgets()
                    x >= width / 2f - hitW / 2f && x <= width / 2f + hitW / 2f -> onStart()
                    x >= width - pad - hitW && x <= width - pad -> onSearch()
                }
            }
        }
        return true
    }
}
