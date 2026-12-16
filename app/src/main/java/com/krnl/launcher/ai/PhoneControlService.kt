package com.krnl.launcher.ai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.krnl.launcher.AppEntryPoints
import com.krnl.launcher.detox.DetoxHub
import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.domain.DetoxMatch
import com.krnl.launcher.domain.FuzzyMatcher
import com.krnl.launcher.ui.lumia.MetroFonts
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PhoneControlService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastEventAt = 0L
    @Volatile private var watching = false
    @Volatile private var detoxWatchingFeed = false
    private var lastDetoxBlockAt = 0L
    private var lastDetoxScanAt = 0L
    private var detoxRecheckPkg = ""
    private val detoxBounds = Rect()
    private val detoxVisible = Rect()
    private val detoxScreen = Rect()
    private val detoxRecheck = Runnable { runDetoxRecheck() }
    private val nodes = ArrayList<AccessibilityNodeInfo>(128)
    private var fonts: MetroFonts? = null
    private var overlay: ActionOverlay? = null
    private val approved = HashSet<String>()

    private val stopWatching = Runnable { setWatching(false) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        watching = false
        detoxWatchingFeed = false
        applyEventMask()
        AppEntryPoints.onControlChanged(this, true)
        DetoxHub.get(this).onServiceChanged(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        main.removeCallbacks(detoxRecheck)
        overlay?.hide(immediate = true)
        instance = null
        AppEntryPoints.onControlChanged(this, false)
        DetoxHub.peek()?.onServiceChanged(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        main.removeCallbacks(detoxRecheck)
        overlay?.hide(immediate = true)
        instance = null
        AppEntryPoints.onControlChanged(this, false)
        DetoxHub.peek()?.onServiceChanged(false)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = SystemClock.uptimeMillis()
        lastEventAt = now
        if (event == null || watching) return
        val evPkg = event.packageName?.toString()
        if (evPkg == "com.android.systemui" || evPkg == packageName) {
            val activePkg = rootInActiveWindow?.packageName?.toString()
            if (activePkg != null && activePkg != "com.android.systemui" && DetoxHub.get(this).matchForPackage(activePkg) == null) {
                if (detoxWatchingFeed) setDetoxWatchingFeed(false)
                cancelDetoxRecheck()
            }
            return
        }
        val pkg = evPkg ?: return
        val hub = DetoxHub.get(this)
        val match = hub.matchForPackage(pkg)
        if (match == null) {
            val activePkg = rootInActiveWindow?.packageName?.toString()
            if (activePkg == null || activePkg == pkg || DetoxHub.get(this).matchForPackage(activePkg) == null) {
                if (detoxWatchingFeed) setDetoxWatchingFeed(false)
                cancelDetoxRecheck()
            }
            return
        }
        when (match) {
            is DetoxMatch.WholeApp -> {
                if (detoxWatchingFeed) setDetoxWatchingFeed(false)
                cancelDetoxRecheck()
                if (now - lastDetoxBlockAt < 1000L) return
                lastDetoxBlockAt = now
                hub.recordBlock(match.label)
                flashDetox(match.actionLabel)
                closeBlockedApp(pkg)
            }
            is DetoxMatch.Feed -> {
                if (!detoxWatchingFeed) setDetoxWatchingFeed(true)
                val cooldown = if (match.exitTabId.isNotEmpty()) 650L else 1100L
                val sinceBlock = now - lastDetoxBlockAt
                if (sinceBlock < cooldown) {
                    scheduleDetoxRecheck(pkg, (cooldown - sinceBlock + 60L).coerceAtLeast(180L))
                    return
                }
                val isTransitionEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                    event.eventType == AccessibilityEvent.TYPE_VIEW_SELECTED ||
                    event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                    event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                val sinceScan = now - lastDetoxScanAt
                if (!isTransitionEvent && sinceScan < 140L) {
                    scheduleDetoxRecheck(pkg, 180L)
                    return
                }
                lastDetoxScanAt = now
                if (!scanFeedNow(pkg, match, hub) && isTransitionEvent) {
                    scheduleDetoxRecheck(pkg, 260L)
                }
            }
            is DetoxMatch.Browser -> {
                if (!detoxWatchingFeed) setDetoxWatchingFeed(true)
                val sinceBlock = now - lastDetoxBlockAt
                if (sinceBlock < 1400L) {
                    scheduleDetoxRecheck(pkg, (1400L - sinceBlock + 60L).coerceAtLeast(240L))
                    return
                }
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && now - lastDetoxScanAt < 240L) {
                    scheduleDetoxRecheck(pkg, 280L)
                    return
                }
                lastDetoxScanAt = now
                scanBrowserNow(pkg, match, hub)
            }
        }
    }

    private fun scheduleDetoxRecheck(pkg: String, delayMs: Long) {
        detoxRecheckPkg = pkg
        main.removeCallbacks(detoxRecheck)
        main.postDelayed(detoxRecheck, delayMs)
    }

    private fun cancelDetoxRecheck() {
        detoxRecheckPkg = ""
        main.removeCallbacks(detoxRecheck)
    }

    private fun runDetoxRecheck() {
        if (watching) return
        val pkg = detoxRecheckPkg
        if (pkg.isEmpty()) return
        val hub = DetoxHub.get(this)
        val match = hub.matchForPackage(pkg) ?: return
        val now = SystemClock.uptimeMillis()
        lastDetoxScanAt = now
        when (match) {
            is DetoxMatch.Feed -> {
                val cooldown = if (match.exitTabId.isNotEmpty()) 650L else 1100L
                if (now - lastDetoxBlockAt >= cooldown) scanFeedNow(pkg, match, hub)
            }
            is DetoxMatch.Browser -> {
                if (now - lastDetoxBlockAt >= 1400L) scanBrowserNow(pkg, match, hub)
            }
            is DetoxMatch.WholeApp -> Unit
        }
    }

    private fun scanFeedNow(pkg: String, match: DetoxMatch.Feed, hub: DetoxHub): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != pkg) return false
        if (!isFeedVisible(root, match)) return false
        lastDetoxBlockAt = SystemClock.uptimeMillis()
        exitBlockedFeed(root, match.exitTabId)
        hub.recordBlock(match.label)
        flashDetox(match.actionLabel)
        return true
    }

    private fun scanBrowserNow(pkg: String, match: DetoxMatch.Browser, hub: DetoxHub): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != pkg) return false
        if (!isBlockedBrowserUrl(root, match.urlBarIds, match.blockedNeedles)) return false
        lastDetoxBlockAt = SystemClock.uptimeMillis()
        performGlobalAction(GLOBAL_ACTION_BACK)
        hub.recordBlock(match.label)
        flashDetox(match.actionLabel)
        return true
    }

    private fun isBlockedBrowserUrl(root: AccessibilityNodeInfo, urlBarIds: List<String>, needles: List<String>): Boolean {
        for (id in urlBarIds) {
            val found = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull() ?: continue
            for (n in found) {
                if (!n.isVisibleToUser || n.isFocused) continue
                val t = n.text?.toString().orEmpty()
                if (DetoxLogic.matchesBlockedUrl(t, needles)) return true
            }
        }
        return false
    }

    private fun isNodeSelected(node: AccessibilityNodeInfo): Boolean {
        if (node.isSelected) return true
        val count = node.childCount.coerceAtMost(6)
        for (i in 0 until count) {
            if (node.getChild(i)?.isSelected == true) return true
        }
        return false
    }

    private fun isFeedVisible(root: AccessibilityNodeInfo, match: DetoxMatch.Feed): Boolean {
        val dm = resources.displayMetrics
        detoxScreen.set(0, 0, dm.widthPixels, dm.heightPixels)

        if (match.exitTabId.isNotEmpty()) {
            val homeTabs = runCatching { root.findAccessibilityNodeInfosByViewId(match.exitTabId) }.getOrNull()
            if (homeTabs != null && homeTabs.any { it.isVisibleToUser && isNodeSelected(it) }) {
                return false
            }
        }

        for (tabId in match.selectedTabIds) {
            val tabs = runCatching { root.findAccessibilityNodeInfosByViewId(tabId) }.getOrNull() ?: continue
            for (t in tabs) {
                if (t.isVisibleToUser && isNodeSelected(t)) return true
            }
        }

        val minH = (dm.heightPixels * 0.45f).toInt()
        val minW = (dm.widthPixels * 0.60f).toInt()
        for (id in match.fullViewIds) {
            val found = runCatching { root.findAccessibilityNodeInfosByViewId(id) }.getOrNull() ?: continue
            if (found.isEmpty()) continue
            val isThinIndicator = id.endsWith("reel_progress_bar") ||
                id.endsWith("reel_vod_link") ||
                id.endsWith("explore_action_bar") ||
                id.endsWith("explore_action_bar_container")
            for (n in found) {
                if (!n.isVisibleToUser) continue
                n.getBoundsInScreen(detoxBounds)
                if (!detoxVisible.setIntersect(detoxBounds, detoxScreen)) continue
                if (isThinIndicator) {
                    if (detoxVisible.width() >= minW && detoxVisible.height() >= 8) return true
                } else if (detoxVisible.height() >= minH && detoxVisible.width() >= minW) {
                    return true
                }
            }
        }
        return false
    }

    private fun exitBlockedFeed(root: AccessibilityNodeInfo, exitTabId: String) {
        if (exitTabId.isNotEmpty()) {
            val homeTabs = runCatching { root.findAccessibilityNodeInfosByViewId(exitTabId) }.getOrNull()
            val tab = homeTabs?.firstOrNull { it.isVisibleToUser }
            if (tab != null) {
                if (tab.isClickable && tab.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                tab.getBoundsInScreen(detoxBounds)
                if (!detoxBounds.isEmpty) {
                    val p = Path().apply { moveTo(detoxBounds.centerX().toFloat(), detoxBounds.centerY().toFloat()) }
                    val stroke = GestureDescription.StrokeDescription(p, 0L, 40L)
                    if (runCatching { dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null) }.getOrDefault(false)) return
                }
            }
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun closeBlockedApp(pkg: String) {
        val isMediaApp = pkg in MEDIA_PIP_PACKAGES
        if (isMediaApp) {
            pauseMediaPlayback()
            main.postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
                main.postDelayed({ dismissPipIfPresent(pkg) }, 380L)
                main.postDelayed({ dismissPipIfPresent(pkg) }, 900L)
            }, 120L)
        } else {
            performGlobalAction(GLOBAL_ACTION_HOME)
            main.postDelayed({ dismissPipIfPresent(pkg) }, 420L)
        }
    }

    private fun pauseMediaPlayback() {
        val am = getSystemService(AudioManager::class.java) ?: return
        if (!am.isMusicActive) return
        val t = SystemClock.uptimeMillis()
        runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }
    }

    private fun dismissPipIfPresent(pkg: String) {
        val dm = resources.displayMetrics
        val maxW = (dm.widthPixels * 0.85f).toInt()
        val maxH = (dm.heightPixels * 0.65f).toInt()
        val list = runCatching { windows }.getOrNull() ?: return
        for (w in list) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val wPkg = runCatching { w.root?.packageName?.toString() }.getOrNull() ?: continue
            if (wPkg != pkg) continue
            w.getBoundsInScreen(detoxBounds)
            if (detoxBounds.width() in 60..maxW && detoxBounds.height() in 60..maxH) {
                pauseMediaPlayback()
                val startX = detoxBounds.centerX().toFloat()
                val startY = detoxBounds.centerY().toFloat()
                val endX = dm.widthPixels * 0.5f
                val endY = dm.heightPixels * 0.93f
                val drag = Path().apply {
                    moveTo(startX, startY)
                    lineTo(endX, endY)
                }
                val stroke = GestureDescription.StrokeDescription(drag, 0L, 320L)
                runCatching { dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null) }
                return
            }
        }
    }

    private fun flashDetox(label: String) {
        val o = overlay ?: ActionOverlay(this, font()).also { overlay = it }
        o.flashPill("detox", label, accent(), 1600L)
    }

    fun syncDetoxWatch() {
        main.post {
            val pkg = rootInActiveWindow?.packageName?.toString().orEmpty()
            val m = if (pkg.isNotEmpty()) DetoxHub.get(this).matchForPackage(pkg) else null
            setDetoxWatchingFeed(m is DetoxMatch.Feed || m is DetoxMatch.Browser)
        }
    }

    override fun onInterrupt() = Unit

    private fun setDetoxWatchingFeed(on: Boolean) {
        if (detoxWatchingFeed == on) return
        detoxWatchingFeed = on
        applyEventMask()
    }

    private fun setWatching(on: Boolean) {
        if (watching == on) return
        watching = on
        applyEventMask()
    }

    private fun applyEventMask() {
        val info = serviceInfo ?: return
        info.eventTypes = when {
            watching -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED
            detoxWatchingFeed -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_SELECTED
            else -> AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        info.notificationTimeout = when {
            watching -> 80L
            detoxWatchingFeed -> 120L
            else -> 400L
        }
        serviceInfo = info
    }

    private fun awake() {
        main.removeCallbacks(stopWatching)
        main.post { setWatching(true) }
        main.postDelayed(stopWatching, 8_000L)
    }

    private fun settle(minMs: Long = 130L, quietMs: Long = 140L, maxMs: Long = 1_400L) {
        val start = SystemClock.uptimeMillis()
        Thread.sleep(minMs)
        while (SystemClock.uptimeMillis() - start < maxMs) {
            if (SystemClock.uptimeMillis() - lastEventAt >= quietMs) return
            Thread.sleep(30L)
        }
    }

    private fun font(): MetroFonts = fonts ?: MetroFonts(this).also { fonts = it }

    private fun accent(): Int = AppEntryPoints.controlAccent()

    private fun announce(who: String, label: String) {
        val o = overlay ?: ActionOverlay(this, font()).also { overlay = it }
        o.show(who, label, accent())
        AppEntryPoints.onControlAction(who, label)
    }

    private fun ripple(x: Float, y: Float) {
        (overlay ?: ActionOverlay(this, font()).also { overlay = it }).ripple(x, y)
    }

    fun endRun() {
        synchronized(approved) { approved.clear() }
        overlay?.hide()
    }

    private fun short(s: String, n: Int = 28): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length > n) one.take(n - 1).trimEnd() + "…" else one
    }

    private fun labelFor(cmd: String, args: List<String>): String? = when (cmd) {
        "screen" -> "looking at the screen"
        "type" -> "typing “${short(args.firstOrNull().orEmpty())}”"
        "enter" -> "pressing enter"
        "scroll" -> if (args.firstOrNull()?.lowercase() == "up") "scrolling up" else "scrolling down"
        "swipe" -> "swiping"
        "back" -> "going back"
        "home" -> "going home"
        "recents" -> "opening recent apps"
        "notifications" -> "checking notifications"
        "url" -> "opening ${short(Uri.parse(args.firstOrNull().orEmpty()).let { it.host ?: it.scheme ?: "a link" })}"
        "wait" -> if (args.firstOrNull().isNullOrBlank()) "waiting" else "waiting for “${short(args.first())}”"
        "apps" -> "checking your apps"
        else -> null
    }

    fun handle(cmd: String, args: List<String>, who: String): Pair<Boolean, String> {
        awake()
        labelFor(cmd, args)?.let { announce(who, it) }
        return try {
            when (cmd) {
                "screen" -> true to screen()
                "tap" -> tapCmd(args, who, long = false)
                "tap-text" -> tapTextCmd(args.joinToString(" "), who, long = false)
                "hold" -> tapCmd(args, who, long = true)
                "type" -> typeCmd(args)
                "enter" -> enterCmd()
                "scroll" -> scrollCmd(args)
                "swipe" -> swipeCmd(args)
                "back" -> global(GLOBAL_ACTION_BACK)
                "home" -> global(GLOBAL_ACTION_HOME)
                "recents" -> global(GLOBAL_ACTION_RECENTS)
                "notifications" -> global(GLOBAL_ACTION_NOTIFICATIONS)
                "open" -> openCmd(args.joinToString(" "), who)
                "url" -> urlCmd(args.firstOrNull().orEmpty(), who)
                "wait" -> waitCmd(args)
                "do" -> batchCmd(args, who)
                "apps" -> true to apps()
                "ask" -> askCmd(args.joinToString(" "), who)
                else -> false to "unknown command \"$cmd\". Run: lumo help"
            }
        } catch (t: Throwable) {
            false to "failed: ${t.javaClass.simpleName} ${t.message.orEmpty()}".trim()
        }
    }

    private fun after(note: String, minMs: Long = 130L, quietMs: Long = 140L, maxMs: Long = 1_400L): Pair<Boolean, String> {
        settle(minMs, quietMs, maxMs)
        return true to "$note\n\n${screen()}"
    }

    private fun rootNode(): AccessibilityNodeInfo? {
        rootInActiveWindow?.let { return it }
        return windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root
    }

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    @Synchronized
    fun screen(): String {
        nodes.clear()
        val root = rootNode() ?: return "screen: nothing readable right now (locked screen or a protected app)"
        val pkg = root.packageName?.toString().orEmpty()
        val sb = StringBuilder(2048)
        sb.append("app: ").append(appLabel(pkg)).append(" (").append(pkg).append(")\n")
        val ime = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        if (ime) sb.append("keyboard: open\n")
        walk(root, sb, 0)
        if (nodes.isEmpty()) sb.append("(no readable items, try lumo shot)\n")
        if (nodes.size >= MAX_NODES) sb.append("(list cut at $MAX_NODES items, scroll or be more specific)\n")
        return sb.toString().trimEnd()
    }

    private fun walk(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 60 || nodes.size >= MAX_NODES) return
        if (!n.isVisibleToUser) return
        val label = labelOf(n)
        val editable = n.isEditable
        val scrollable = n.isScrollable
        val clickable = n.isClickable || n.isLongClickable
        if (label.isNotEmpty() || editable || (scrollable && n.childCount > 0)) {
            val role = roleOf(n)
            nodes.add(n)
            sb.append('[').append(nodes.size).append("] ").append(role)
            if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
            if (n.isFocused || n.isAccessibilityFocused && editable) sb.append(" focused")
            if (n.isCheckable) sb.append(if (n.isChecked) " on" else " off")
            if (n.isSelected) sb.append(" selected")
            if (!n.isEnabled) sb.append(" disabled")
            if (role == "text" && (clickable || clickableAncestor(n) != null)) sb.append(" tap")
            if (scrollable) sb.append(" scrolls")
            sb.append('\n')
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, sb, depth + 1)
        }
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return if ((n.text?.length ?: 0) > 0) "••••" else (hint(n) ?: "password")
        val raw = n.text?.toString()?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            ?: hint(n)
            ?: if (n.isClickable || n.isEditable) n.viewIdResourceName?.substringAfter(":id/")?.replace('_', ' ') else null
        val one = raw?.replace('\n', ' ')?.replace('"', '\'')?.trim().orEmpty()
        return if (one.length > 90) one.take(87) + "..." else one
    }

    private fun hint(n: AccessibilityNodeInfo): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString()?.takeIf { it.isNotBlank() } else null

    private fun roleOf(n: AccessibilityNodeInfo): String {
        val cls = n.className?.toString().orEmpty()
        return when {
            n.isEditable || cls.endsWith("EditText") -> "field"
            n.isCheckable && (cls.contains("Switch") || cls.contains("Toggle")) -> "switch"
            n.isCheckable -> "checkbox"
            cls.endsWith("Button") || cls.endsWith("ImageButton") -> "button"
            cls.endsWith("ImageView") || cls.endsWith("Image") -> if (n.isClickable) "button" else "image"
            n.isScrollable && n.childCount > 0 -> "list"
            cls.endsWith("TextView") || cls.endsWith("Text") -> "text"
            n.isClickable -> "button"
            else -> "text"
        }
    }

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p: AccessibilityNodeInfo? = n
        var hops = 0
        while (p != null && hops < 8) {
            if (p.isClickable) return p
            p = p.parent
            hops++
        }
        return null
    }

    private fun longClickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p: AccessibilityNodeInfo? = n
        var hops = 0
        while (p != null && hops < 8) {
            if (p.isLongClickable) return p
            p = p.parent
            hops++
        }
        return null
    }

    private fun node(arg: String?): AccessibilityNodeInfo? {
        val i = arg?.trim()?.toIntOrNull() ?: return null
        synchronized(this) {
            if (i < 1 || i > nodes.size) return null
            val n = nodes[i - 1]
            n.refresh()
            return n
        }
    }

    private fun center(n: AccessibilityNodeInfo): Pair<Float, Float> {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r.exactCenterX() to r.exactCenterY()
    }

    private fun tapCmd(args: List<String>, who: String, long: Boolean): Pair<Boolean, String> {
        if (args.size >= 2 && args[0].toFloatOrNull() != null && args[1].toFloatOrNull() != null) {
            val x = args[0].toFloat()
            val y = args[1].toFloat()
            announce(who, if (long) "pressing and holding" else "tapping")
            if (!gesture(x, y, x, y, if (long) 700L else 60L)) return false to "the tap did not go through"
            return after("tapped $x,$y")
        }
        val n = node(args.firstOrNull()) ?: return false to "no item ${args.firstOrNull()} on the last screen. Run lumo screen first."
        val label = labelOf(n)
        val target = if (long) longClickableAncestor(n) ?: clickableAncestor(n) else clickableAncestor(n)
        val risky = riskyLabel(n, target)
        val pkg = n.packageName?.toString().orEmpty()
        if (risky != null && !confirm(who, "${if (long) "press and hold" else "tap"} “$risky” in ${appLabel(pkg)}", "$pkg|${risky.lowercase()}")) {
            return false to "the user said no to tapping \"$risky\". Stop and tell the user."
        }
        announce(who, "${if (long) "holding" else "tapping"} “${short(label.ifBlank { risky ?: "item" })}”")
        center(target ?: n).let { (cx, cy) -> ripple(cx, cy) }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val done = (target ?: n).performAction(action)
        if (!done) {
            val (x, y) = center(n)
            if (!gesture(x, y, x, y, if (long) 700L else 60L)) return false to "could not tap \"$label\""
        }
        return after("${if (long) "held" else "tapped"} \"$label\"")
    }

    private fun tapTextCmd(query: String, who: String, long: Boolean): Pair<Boolean, String> {
        val q = query.trim()
        if (q.isEmpty()) return false to "usage: lumo tap-text \"label\""
        screen()
        var bestIdx = -1
        var bestScore = 0
        synchronized(this) {
            for (i in nodes.indices) {
                val n = nodes[i]
                val lbl = labelOf(n)
                if (lbl.isEmpty()) continue
                val base = when {
                    lbl.equals(q, ignoreCase = true) -> 10_000
                    lbl.contains(q, ignoreCase = true) -> 6_000 - (lbl.length - q.length).coerceAtLeast(0) * 10
                    else -> FuzzyMatcher.score(q, lbl)
                }
                if (base <= 0) continue
                val bonus = if (n.isClickable || clickableAncestor(n) != null || n.isEditable) 400 else 0
                val total = base + bonus
                if (total > bestScore) {
                    bestScore = total
                    bestIdx = i + 1
                }
            }
        }
        if (bestIdx < 1) return false to "no item matching \"$q\" on screen.\n\n${screen()}"
        return tapCmd(listOf(bestIdx.toString()), who, long)
    }

    private fun splitStepArgs(step: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quote = '\u0000'
        var i = 0
        while (i < step.length) {
            val ch = step[i]
            when {
                quote != '\u0000' -> {
                    if (ch == quote) {
                        quote = '\u0000'
                    } else if (ch == '\\' && i + 1 < step.length) {
                        i++
                        cur.append(step[i])
                    } else {
                        cur.append(ch)
                    }
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch.isWhitespace() -> {
                    if (cur.isNotEmpty()) {
                        out += cur.toString()
                        cur.setLength(0)
                    }
                }
                else -> cur.append(ch)
            }
            i++
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun batchCmd(steps: List<String>, who: String): Pair<Boolean, String> {
        if (steps.isEmpty()) return false to "usage: lumo do \"open youtube\" \"tap-text Search\" \"type lofi\" \"enter\""
        val log = ArrayList<String>(steps.size)
        for (raw in steps.take(10)) {
            val parts = splitStepArgs(raw.trim())
            if (parts.isEmpty()) continue
            val sub = parts[0].lowercase()
            if (sub == "do") continue
            val subArgs = parts.drop(1)
            val (ok, res) = handle(sub, subArgs, who)
            val summary = res.lineSequence().firstOrNull().orEmpty()
            log += if (ok) "ok: $sub -> $summary" else "failed: $sub -> $summary"
            if (!ok) {
                return false to (log.joinToString("\n") + "\n\n${screen()}")
            }
        }
        return true to (log.joinToString("\n") + "\n\n${screen()}")
    }

    private fun riskyLabel(n: AccessibilityNodeInfo, target: AccessibilityNodeInfo?): String? {
        if (!AppEntryPoints.askBeforeRisky()) return null
        val candidates = ArrayList<String>(4)
        fun add(x: AccessibilityNodeInfo?) {
            x ?: return
            x.text?.toString()?.let(candidates::add)
            x.contentDescription?.toString()?.let(candidates::add)
            x.viewIdResourceName?.substringAfter(":id/")?.replace('_', ' ')?.let(candidates::add)
        }
        add(n)
        if (target != null && target != n) add(target)
        for (c in candidates) {
            if (c.length <= 40 && RISKY.containsMatchIn(c)) return c.trim().take(40)
        }
        return null
    }

    private fun lumoInFront(): Boolean = rootNode()?.packageName?.toString() == packageName

    private val inFrontMsg = "Lumo is in front right now (the user is looking at your chat), so nothing was typed. Run lumo open <app> to go back to the app, then try again."

    private fun typeCmd(args: List<String>): Pair<Boolean, String> {
        val text = args.firstOrNull() ?: return false to "usage: lumo type \"text\" [n]"
        if (lumoInFront()) return false to inFrontMsg
        val target = if (args.size > 1) node(args[1]) else null
        val field = target
            ?: rootNode()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: synchronized(this) { nodes.firstOrNull { it.isEditable } }
            ?: return false to "no text field is focused. Tap a field first or pass its number."
        if (!field.isFocused) {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val b = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) return false to "that field did not accept text"
        return after("typed into \"${labelOf(field)}\"", minMs = 70L, quietMs = 90L, maxMs = 800L)
    }

    private fun enterCmd(): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false to "enter needs Android 11 or newer"
        if (lumoInFront()) return false to inFrontMsg
        val field = rootNode()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false to "no focused field"
        if (!field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return false to "the field ignored enter"
        return after("pressed enter", minMs = 110L, quietMs = 130L, maxMs = 1_100L)
    }

    private fun scrollCmd(args: List<String>): Pair<Boolean, String> {
        val up = args.firstOrNull()?.lowercase() == "up"
        val target = node(args.getOrNull(1)) ?: largestScrollable()
        val action = if (up) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        if (target?.performAction(action) == true) return after("scrolled ${if (up) "up" else "down"}")
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val (y1, y2) = if (up) dm.heightPixels * 0.3f to dm.heightPixels * 0.75f else dm.heightPixels * 0.75f to dm.heightPixels * 0.3f
        if (!gesture(x, y1, x, y2, 320L)) return false to "could not scroll"
        return after("swiped ${if (up) "up" else "down"}")
    }

    private fun largestScrollable(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        val r = Rect()
        synchronized(this) {
            for (n in nodes) {
                if (!n.isScrollable) continue
                n.getBoundsInScreen(r)
                val a = r.width() * r.height()
                if (a > bestArea) { bestArea = a; best = n }
            }
        }
        if (best == null) {
            screen()
            synchronized(this) {
                for (n in nodes) {
                    if (!n.isScrollable) continue
                    n.getBoundsInScreen(r)
                    val a = r.width() * r.height()
                    if (a > bestArea) { bestArea = a; best = n }
                }
            }
        }
        return best
    }

    private fun swipeCmd(args: List<String>): Pair<Boolean, String> {
        val v = args.mapNotNull { it.toFloatOrNull() }
        if (v.size < 4) return false to "usage: lumo swipe x1 y1 x2 y2 [ms]"
        ripple(v[0], v[1])
        if (!gesture(v[0], v[1], v[2], v[3], (v.getOrNull(4) ?: 300f).toLong())) return false to "could not swipe"
        ripple(v[2], v[3])
        return after("swiped")
    }

    private fun global(action: Int): Pair<Boolean, String> {
        if (!performGlobalAction(action)) return false to "the phone ignored that"
        return after("done")
    }

    private fun openCmd(query: String, who: String): Pair<Boolean, String> {
        if (query.isBlank()) return false to "usage: lumo open <app name>"
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val acts = pm.queryIntentActivities(launcher, 0)
        var bestPkg: String? = null
        var bestScore = 0
        for (ri in acts) {
            val pkg = ri.activityInfo.packageName
            if (pkg == packageName) continue
            val label = ri.loadLabel(pm).toString()
            val s = if (pkg.equals(query, true)) 10_000 else FuzzyMatcher.score(query, label)
            if (s > bestScore) { bestScore = s; bestPkg = pkg }
        }
        val pkg = bestPkg ?: return false to "no app matches \"$query\". Run lumo apps."
        val intent = pm.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_TASK_ON_HOME)
            ?: return false to "${appLabel(pkg)} cannot be opened"
        announce(who, "opening ${appLabel(pkg)}")
        startActivity(intent)
        settle(minMs = 320L, quietMs = 180L, maxMs = 2_400L)
        return true to "opened ${appLabel(pkg)}\n\n${screen()}"
    }

    private fun urlCmd(raw: String, who: String): Pair<Boolean, String> {
        if (raw.isBlank()) return false to "usage: lumo url <uri>"
        val uri = Uri.parse(raw.trim())
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "intent") return false to "intent: links are not allowed"
        if (scheme in setOf("tel", "sms", "smsto", "mms", "upi", "mailto") &&
            !confirm(who, "open $scheme link: ${raw.take(80)}", "url|$raw")
        ) return false to "the user said no to opening that link. Stop and tell the user."
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_TASK_ON_HOME)
        if (intent.resolveActivity(packageManager) == null) return false to "nothing on the phone opens that link"
        startActivity(intent)
        settle(minMs = 320L, quietMs = 180L, maxMs = 2_400L)
        return true to "opened $raw\n\n${screen()}"
    }

    private fun waitCmd(args: List<String>): Pair<Boolean, String> {
        val text = args.firstOrNull()?.trim().orEmpty()
        val secs = (args.getOrNull(1)?.toIntOrNull() ?: 10).coerceIn(1, 120)
        val end = SystemClock.uptimeMillis() + secs * 1000L
        while (SystemClock.uptimeMillis() < end) {
            awake()
            val s = screen()
            if (text.isEmpty() || s.contains(text, ignoreCase = true)) return true to "found \"$text\"\n\n$s"
            Thread.sleep(150L)
        }
        return false to "\"$text\" did not appear within $secs s\n\n${screen()}"
    }

    private fun apps(): String {
        val pm = packageManager
        val acts = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        return acts.map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
            .joinToString("\n") { "${it.first} (${it.second})" }
    }

    private fun askCmd(question: String, who: String): Pair<Boolean, String> {
        if (question.isBlank()) return false to "usage: lumo ask \"question\""
        return true to if (ask(who, question, "yes", "no", 180L)) "yes" else "no"
    }

    private fun confirm(who: String, what: String, key: String): Boolean {
        if (synchronized(approved) { key in approved }) return true
        announce(who, "waiting for you to allow")
        val ok = ask(who, "$who wants to $what", "allow", "deny", 90L)
        if (ok) synchronized(approved) { approved.add(key) }
        return ok
    }

    private fun ask(who: String, text: String, yes: String, no: String, timeoutS: Long): Boolean {
        val latch = CountDownLatch(1)
        val answer = AtomicBoolean(false)
        val shown = AtomicReference<LinearLayout?>(null)
        val wm = getSystemService(WindowManager::class.java)
        main.post {
            val f = font()
            val accent = accent()
            val pad = f.dpi(20f)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                background = GradientDrawable().apply { setColor(0xFF1F1F1F.toInt()) }
                elevation = f.dp(12f)
            }
            box.addView(TextView(this).apply {
                setText(who.uppercase())
                typeface = f.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(accent)
            })
            box.addView(TextView(this).apply {
                setText(text)
                typeface = f.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(0, f.dpi(6f), 0, f.dpi(16f))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun button(label: String, filled: Boolean, value: Boolean) = TextView(this).apply {
                setText(label)
                typeface = f.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply {
                    if (filled) setColor(accent) else setStroke(f.dpi(2f), 0xFFFFFFFF.toInt())
                }
                setPadding(0, f.dpi(12f), 0, f.dpi(12f))
                setOnClickListener {
                    answer.set(value)
                    latch.countDown()
                }
            }
            row.addView(button(yes, true, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = f.dpi(8f) })
            row.addView(button(no, false, false), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = f.dpi(8f) })
            box.addView(row)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM
                y = f.dpi(64f)
            }
            runCatching { wm.addView(box, lp); shown.set(box) }.onFailure { latch.countDown() }
        }
        val got = latch.await(timeoutS, TimeUnit.SECONDS)
        main.post { shown.get()?.let { v -> runCatching { wm.removeView(v) } } }
        return got && answer.get()
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply {
            moveTo(x1.coerceAtLeast(0f), y1.coerceAtLeast(0f))
            if (x1 != x2 || y1 != y2) lineTo(x2.coerceAtLeast(0f), y2.coerceAtLeast(0f))
        }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, ms.coerceIn(1L, 5_000L))).build()
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val sent = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { ok.set(true); latch.countDown() }
            override fun onCancelled(gestureDescription: GestureDescription?) { latch.countDown() }
        }, main)
        if (!sent) return false
        latch.await(ms + 2_000L, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    fun screenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        val out = AtomicReference<String?>(null)
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                Thread {
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        result.hardwareBuffer.close()
                        if (hw != null) {
                            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            if (soft != null) {
                                val w = 720
                                val scaled = if (soft.width > w) Bitmap.createScaledBitmap(soft, w, (soft.height * w / soft.width.toFloat()).toInt(), true) else soft
                                val bos = ByteArrayOutputStream(160_000)
                                scaled.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                                if (scaled !== soft) scaled.recycle()
                                soft.recycle()
                                out.set(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        latch.countDown()
                    }
                }.start()
            }
            override fun onFailure(errorCode: Int) { latch.countDown() }
        })
        latch.await(6, TimeUnit.SECONDS)
        return out.get()
    }

    companion object {
        @Volatile var instance: PhoneControlService? = null
            private set
        private const val MAX_NODES = 160
        private val MEDIA_PIP_PACKAGES = setOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.zhiliaoapp.musically.go",
            "com.instagram.android",
            "com.facebook.katana",
            "com.snapchat.android",
            "tv.twitch.android.app",
            "com.netflix.mediaclient"
        )
        private val RISKY = Regex(
            "\\b(send|sent|pay|pay now|post|publish|tweet|delete|remove|uninstall|buy|purchase|order|checkout|confirm|transfer|call|submit|book|unsubscribe|reset)\\b",
            RegexOption.IGNORE_CASE
        )

        val active: Boolean get() = instance != null
    }
}
