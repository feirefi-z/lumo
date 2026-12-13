package com.krnl.launcher.ui.lumia

import android.app.AlarmManager
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

data class WelcomePerm(
    val id: String,
    val title: String,
    val why: String,
    val granted: Boolean
)

object LumoPerms {
    const val HOME = "home"
    const val NOTIFY = "notify"
    const val USAGE = "usage"
    const val MEDIA = "media"
    const val REMIND = "remind"
    const val UPDATES = "updates"

    fun list(context: Context): List<WelcomePerm> = listOf(
        WelcomePerm(HOME, "default home screen", "so the home button always brings you back to Start", isHome(context)),
        WelcomePerm(NOTIFY, "notifications", "alerts for new Lumo updates, reminders, and AI replies", hasNotify(context)),
        WelcomePerm(USAGE, "screen time", "lets the screen time tile count how long you use each app", hasUsage(context)),
        WelcomePerm(MEDIA, "now playing", "lets the music tile show and control what's playing", hasMedia(context)),
        WelcomePerm(UPDATES, "install updates", "lets Lumo install its own updates in one tap", canInstall(context))
    )

    fun isHome(context: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        return info?.activityInfo?.packageName == context.packageName
    }

    fun hasUsage(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasMedia(context: Context): Boolean {
        val prefix = "${context.packageName}/"
        return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty()
            .split(':')
            .any { it.startsWith(prefix) }
    }

    fun hasNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun hasExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return true
        return am.canScheduleExactAlarms()
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun hasRemind(context: Context): Boolean = hasNotify(context) && hasExact(context)

    fun openAppInfo(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openSettings(context: Context, action: String, withPackage: Boolean = false) {
        runCatching {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (withPackage) intent.data = Uri.parse("package:${context.packageName}")
            context.startActivity(intent)
        }.onFailure { openAppInfo(context) }
    }

    fun openNotificationSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { openAppInfo(context) }
    }
}

class PermissionGuideView(
    context: Context,
    fonts: MetroFonts,
    metro: Metro,
    bottomInsetPx: Int,
    title: String,
    steps: String,
    restrictedHint: Boolean,
    openLabel: String,
    onOpen: () -> Unit,
    onAppInfo: (() -> Unit)?,
    onDismiss: () -> Unit
) : FrameLayout(context) {

    init {
        setBackgroundColor(SCRIM_40)
        isClickable = true
        setOnClickListener { onDismiss() }

        val pad = (resources.displayMetrics.widthPixels * 0.055f).toInt()
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (metro.light) Color.WHITE else 0xFF1A1A1A.toInt())
            setPadding(pad, fonts.dpi(22f), pad, fonts.dpi(18f) + bottomInsetPx)
            isClickable = true
        }
        sheet.addView(TextView(context).apply {
            text = "QUICK SETUP"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(metro.accent)
        })
        sheet.addView(TextView(context).apply {
            text = title
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(metro.fg)
            includeFontPadding = false
            setPadding(0, fonts.dpi(4f), 0, fonts.dpi(10f))
        })
        sheet.addView(TextView(context).apply {
            text = steps
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(metro.fg)
            setLineSpacing(fonts.dp(2f), 1.12f)
            setPadding(0, 0, 0, fonts.dpi(12f))
        })
        if (restrictedHint && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sheet.addView(TextView(context).apply {
                text = "If Android says \"Restricted setting\": tap \"open app info\" below → tap ⋮ at the top right → \"Allow restricted settings\", then come back."
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(metro.subtle)
                setLineSpacing(fonts.dp(1f), 1.12f)
                setPadding(fonts.dpi(12f), fonts.dpi(10f), fonts.dpi(12f), fonts.dpi(10f))
                background = GradientDrawable().apply {
                    setColor(metro.chrome)
                    if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.5f)
                }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = fonts.dpi(14f)
            })
        }

        sheet.addView(TextView(context).apply {
            text = openLabel
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.6f)
            }
            setPadding(0, fonts.dpi(13f), 0, fonts.dpi(13f))
            isClickable = true
            attachTilt()
            setOnClickListener {
                onDismiss()
                onOpen()
            }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (restrictedHint && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && onAppInfo != null) {
            sheet.addView(TextView(context).apply {
                text = "open app info (for restricted settings)"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                setTextColor(metro.fg)
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(fonts.dpi(1.5f), metro.subtle)
                    if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.6f)
                }
                setPadding(0, fonts.dpi(11f), 0, fonts.dpi(11f))
                isClickable = true
                attachTilt()
                setOnClickListener {
                    onDismiss()
                    onAppInfo()
                }
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = fonts.dpi(10f)
            })
        }

        sheet.addView(TextView(context).apply {
            text = "not now"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(12f), 0, fonts.dpi(4f))
            isClickable = true
            setOnClickListener { onDismiss() }
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = fonts.dpi(4f)
        })

        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }
}

class PermissionsOverlayView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onPerm: (String) -> Unit
) : FrameLayout(context) {

    private var perms: List<WelcomePerm> = LumoPerms.list(context)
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

    fun setTheme(next: Metro) {
        if (next == metro) return
        metro = next
        setBackgroundColor(metro.bg)
        render()
    }

    fun refreshPerms() {
        val next = LumoPerms.list(context)
        if (next == perms) return
        perms = next
        render()
    }

    private fun side() = (resources.displayMetrics.widthPixels * 0.05f).toInt()

    private fun render() {
        scroll.removeAllViews()
        val side = side()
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
            text = "permissions"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })
        col.addView(TextView(context).apply {
            text = "Everything here is optional. Tap any item to turn it on with a quick guide."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(1f), 1.1f)
            setPadding(0, 0, 0, side)
        })
        for (p in perms) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
                isClickable = true
                attachTilt()
                setOnClickListener { onPerm(p.id) }
            }
            box.addView(TextView(context).apply {
                text = if (p.granted) "✓  ${p.title}" else p.title
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            box.addView(TextView(context).apply {
                text = if (p.granted) "allowed" else "${p.why} · tap to turn on"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setTextColor(if (p.granted) metro.subtle else metro.accent)
                includeFontPadding = false
                setPadding(0, fonts.dpi(2f), 0, 0)
            })
            col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
}

class WelcomeView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onLight: (Boolean) -> Unit,
    private val onAccent: (String) -> Unit,
    private val onPerm: (String) -> Unit,
    private val onDone: () -> Unit
) : FrameLayout(context) {

    private var page = 0
    private var isHome = LumoPerms.isHome(context)
    private var hasNotify = LumoPerms.hasNotify(context)
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }
    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        setBackgroundColor(metro.bg)
        isClickable = true
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        render()
    }

    fun setInsets(top: Int, bottom: Int) {
        if (top == topInsetPx && bottom == bottomInsetPx) return
        topInsetPx = top
        bottomInsetPx = bottom
        render()
    }

    fun setTheme(next: Metro) {
        if (next == metro) return
        metro = next
        setBackgroundColor(metro.bg)
        render()
    }

    fun refreshPerms() {
        val nextHome = LumoPerms.isHome(context)
        val nextNotify = LumoPerms.hasNotify(context)
        if (nextHome == isHome && nextNotify == hasNotify) return
        isHome = nextHome
        hasNotify = nextNotify
        if (page == PAGES - 1) render()
    }

    fun back(): Boolean {
        if (page == 0) return false
        go(page - 1)
        return true
    }

    private fun side() = (resources.displayMetrics.widthPixels * 0.055f).toInt()

    private fun go(next: Int) {
        val dir = if (next > page) 1 else -1
        page = next
        scroll.animate().cancel()
        scroll.alpha = 0f
        scroll.translationX = dir * resources.displayMetrics.widthPixels / 6f
        render()
        scroll.scrollTo(0, 0)
        scroll.animate().alpha(1f).translationX(0f).setDuration(260L).setInterpolator(MetroEase).start()
    }

    private fun render() {
        scroll.removeAllViews()
        val side = side()
        val barH = fonts.dpi(76f)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + barH + side)
        }
        when (page) {
            0 -> lookPage(col, side)
            else -> homePage(col, side)
        }
        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        renderBar(side, barH)
    }

    private fun header(col: LinearLayout, side: Int, small: String, big: String) {
        col.addView(TextView(context).apply {
            text = small
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.accent)
        })
        col.addView(TextView(context).apply {
            text = big
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(12f))
            includeFontPadding = false
        })
    }

    private fun lookPage(col: LinearLayout, side: Int) {
        header(col, side, "WELCOME TO LUMO", "make it yours")
        col.addView(TextView(context).apply {
            text = "A lightweight Lumia-style Start screen. Pick your theme and accent colour — you can change everything anytime."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(2f), 1.12f)
            setPadding(0, 0, 0, side)
        })

        col.addView(TextView(context).apply {
            text = "BACKGROUND"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, fonts.dpi(10f))
        })

        val bgRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun modeBtn(label: String, selected: Boolean, onTap: () -> Unit) = TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setTextColor(if (selected) Color.WHITE else metro.fg)
            background = GradientDrawable().apply {
                setColor(if (selected) metro.accent else Color.TRANSPARENT)
                setStroke(fonts.dpi(2f), if (selected) metro.accent else metro.disabled)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.6f)
            }
            setPadding(0, fonts.dpi(12f), 0, fonts.dpi(12f))
            isClickable = true
            attachTilt()
            setOnClickListener { onTap() }
        }
        val gap = fonts.dpi(10f)
        bgRow.addView(modeBtn("dark", !metro.light) { onLight(false) }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap / 2 })
        bgRow.addView(modeBtn("light", metro.light) { onLight(true) }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap / 2 })
        col.addView(bgRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = side })

        col.addView(TextView(context).apply {
            text = "ACCENT COLOUR"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, fonts.dpi(10f))
        })

        val picks = FEATURED_ACCENTS.map { accentFor(it) }
        val screenW = resources.displayMetrics.widthPixels
        val cell = (screenW - side * 2 - gap * 3) / 4
        for ((rIdx, line) in picks.chunked(4).withIndex()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            line.forEachIndexed { cIdx, acc ->
                val sel = acc.name == metro.accentName
                val sw = FrameLayout(context).apply {
                    if (sel) {
                        setBackgroundColor(metro.fg)
                        val p = fonts.dpi(3f)
                        setPadding(p, p, p, p)
                    } else {
                        setBackgroundColor(acc.color)
                    }
                    isClickable = true
                    attachTilt()
                    setOnClickListener { onAccent(acc.name) }
                }
                if (sel) {
                    val inner = FrameLayout(context).apply {
                        setBackgroundColor(metro.bg)
                        val p = fonts.dpi(2f)
                        setPadding(p, p, p, p)
                    }
                    inner.addView(View(context).apply { setBackgroundColor(acc.color) }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    sw.addView(inner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                }
                row.addView(sw, LinearLayout.LayoutParams(cell, (cell * 0.72f).toInt()).apply {
                    if (cIdx > 0) marginStart = gap
                })
            }
            col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (rIdx > 0) topMargin = gap
            })
        }
    }

    private fun homePage(col: LinearLayout, side: Int) {
        header(col, side, "ALMOST READY", "one quick step")
        col.addView(TextView(context).apply {
            text = "Set Lumo as your home screen so pressing Home always brings you back to Start. You can switch back anytime in Android settings."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(2f), 1.12f)
            setPadding(0, 0, 0, side)
        })

        val homeBtn = TextView(context).apply {
            text = if (isHome) "✓  lumo is your home screen" else "set lumo as home screen"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            gravity = Gravity.CENTER
            setTextColor(if (isHome) metro.fg else Color.WHITE)
            background = GradientDrawable().apply {
                setColor(if (isHome) metro.chrome else metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.6f)
            }
            setPadding(fonts.dpi(16f), fonts.dpi(15f), fonts.dpi(16f), fonts.dpi(15f))
            isClickable = true
            attachTilt()
            setOnClickListener { onPerm(LumoPerms.HOME) }
        }
        col.addView(homeBtn, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifyBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, fonts.dpi(22f), 0, fonts.dpi(10f))
                isClickable = true
                attachTilt()
                setOnClickListener { onPerm(LumoPerms.NOTIFY) }
            }
            notifyBox.addView(TextView(context).apply {
                text = if (hasNotify) "✓  update & reminder alerts" else "allow update & reminder alerts"
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            notifyBox.addView(TextView(context).apply {
                text = if (hasNotify) "on · you'll know when a new version is out" else "optional · get notified when a new Lumo update or reminder is ready"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setTextColor(if (hasNotify) metro.subtle else metro.accent)
                includeFontPadding = false
                setPadding(0, fonts.dpi(3f), 0, 0)
            })
            col.addView(notifyBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        col.addView(TextView(context).apply {
            text = "Everything else — screen time, now playing, and AI mode — stays off until you tap it, and guides you step by step."
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(1f), 1.12f)
            setPadding(0, side, 0, 0)
        })
    }

    private fun renderBar(side: Int, barH: Int) {
        bar.removeAllViews()
        bar.setBackgroundColor(metro.bg)
        bar.setPadding(side, 0, side, bottomInsetPx)
        bar.layoutParams = (bar.layoutParams as LayoutParams).apply { height = barH + bottomInsetPx }
        val last = page == PAGES - 1
        bar.addView(TextView(context).apply {
            text = if (last) "back" else "skip"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(metro.subtle)
            setPadding(0, fonts.dpi(12f), fonts.dpi(16f), fonts.dpi(12f))
            isClickable = true
            setOnClickListener { if (last) go(0) else onDone() }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val dots = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (i in 0 until PAGES) {
            dots.addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (i == page) metro.fg else metro.disabled)
                }
            }, LinearLayout.LayoutParams(fonts.dpi(7f), fonts.dpi(7f)).apply {
                leftMargin = fonts.dpi(4f)
                rightMargin = fonts.dpi(4f)
            })
        }
        bar.addView(dots, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(context).apply {
            text = when {
                !last -> "next"
                isHome -> "start"
                else -> "try it first"
            }
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(metro.accent)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
            minWidth = fonts.dpi(96f)
            setPadding(fonts.dpi(20f), fonts.dpi(11f), fonts.dpi(20f), fonts.dpi(11f))
            isClickable = true
            attachTilt()
            setOnClickListener { if (last) onDone() else go(page + 1) }
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    private companion object {
        const val PAGES = 2
        val FEATURED_ACCENTS = listOf("cobalt", "cyan", "teal", "emerald", "crimson", "orange", "violet", "magenta")
    }
}
