package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.AppEntryPoints
import com.krnl.launcher.util.ReleaseInfo
import com.krnl.launcher.util.Updater

class UpdateOverlayView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private val updater: Updater,
    private var topInsetPx: Int,
    private var bottomInsetPx: Int,
    private val onAllowNotify: () -> Unit
) : FrameLayout(context) {

    private var state: Updater.State = updater.state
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

    fun update(nextState: Updater.State, nextMetro: Metro) {
        state = nextState
        metro = nextMetro
        setBackgroundColor(metro.bg)
        val y = scroll.scrollY
        render()
        scroll.post { scroll.scrollTo(0, y) }
    }

    fun refresh() {
        state = updater.state
        render()
    }

    private fun side() = (resources.displayMetrics.widthPixels * 0.055f).toInt()

    private fun render() {
        scroll.removeAllViews()
        val side = side()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + side * 2)
        }

        val appTitle = AppEntryPoints.APP_TITLE
        col.addView(TextView(context).apply {
            text = appTitle.uppercase()
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(context).apply {
            text = "updates"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(4f))
            includeFontPadding = false
        })
        col.addView(TextView(context).apply {
            text = "installed · v${updater.current}"
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setPadding(0, 0, 0, side)
        })

        val info: ReleaseInfo? = updater.latestInfo
        when (val st = state) {
            is Updater.State.Checking -> {
                addCard(col, "checking github…", "looking for a newer version of $appTitle", accentBar = true)
            }
            is Updater.State.Available -> {
                renderReleaseCard(col, st.info, side)
                addPrimaryButton(col, "download & install v${st.version}", side) { updater.update() }
            }
            is Updater.State.Downloading -> {
                if (info != null) renderReleaseCard(col, info, side)
                addProgressBar(col, "downloading v${st.version} · ${st.percent}%", st.percent)
            }
            is Updater.State.NeedsPermission -> {
                if (info != null) renderReleaseCard(col, info, side)
                addCard(
                    col,
                    "allow ${appTitle.lowercase()} to install updates",
                    "Tap the button below, turn on \"Allow from this source\", then come back — the update installs automatically.",
                    accentBar = true
                )
                addPrimaryButton(col, "allow installs", side) { updater.update() }
            }
            is Updater.State.Installing -> {
                if (info != null) renderReleaseCard(col, info, side)
                addProgressBar(col, "installing update · restarting ${appTitle.lowercase()}…", 100)
            }
            is Updater.State.Failed -> {
                if (info != null) renderReleaseCard(col, info, side)
                addCard(col, "couldn't update", st.message, accentBar = true)
                addPrimaryButton(col, if (info != null) "try again" else "check again", side) {
                    if (info != null) updater.update() else updater.check()
                }
            }
            is Updater.State.Latest, is Updater.State.Idle -> {
                addCard(
                    col,
                    "✓  you're up to date",
                    "$appTitle v${updater.current} is the latest release.",
                    accentBar = false
                )
                addOutlineButton(col, "check for updates", side) { updater.check() }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifyOn = LumoPerms.hasNotify(context)
            col.addView(TextView(context).apply {
                text = "UPDATE ALERTS"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(metro.subtle)
                setPadding(0, side + fonts.dpi(12f), 0, fonts.dpi(4f))
            })
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, fonts.dpi(8f), 0, fonts.dpi(8f))
                isClickable = true
                attachTilt()
                setOnClickListener { onAllowNotify() }
            }
            row.addView(TextView(context).apply {
                text = if (notifyOn) "✓  notify me on new updates" else "turn on update notifications"
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                setTextColor(metro.fg)
                includeFontPadding = false
            })
            row.addView(TextView(context).apply {
                text = if (notifyOn) "on · you'll get a notification whenever a new version drops"
                else "off · tap to allow notifications so you know right away when a new version is out"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                setTextColor(if (notifyOn) metro.subtle else metro.accent)
                includeFontPadding = false
                setPadding(0, fonts.dpi(3f), 0, 0)
            })
            col.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun renderReleaseCard(col: LinearLayout, info: ReleaseInfo, side: Int) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(metro.chrome)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
        }
        box.addView(View(context).apply { setBackgroundColor(metro.accent) },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(4f)))

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = fonts.dpi(16f)
            setPadding(pad, pad, pad, pad)
        }
        val sizeStr = if (info.sizeBytes > 0L) "  ·  ${formatBytes(info.sizeBytes)}" else ""
        inner.addView(TextView(context).apply {
            text = "NEW VERSION$sizeStr"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(metro.accent)
        })
        inner.addView(TextView(context).apply {
            text = "${AppEntryPoints.APP_TITLE} v${info.version}"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            setTextColor(metro.fg)
            includeFontPadding = false
            setPadding(0, fonts.dpi(2f), 0, fonts.dpi(12f))
        })

        val bullets = Updater.parseReleaseNotes(info.notes)
        if (bullets.isNotEmpty()) {
            inner.addView(TextView(context).apply {
                text = "WHAT'S NEW"
                typeface = fonts.semibold
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(metro.subtle)
                setPadding(0, 0, 0, fonts.dpi(6f))
            })
            for (b in bullets) {
                val line = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, fonts.dpi(3f), 0, fonts.dpi(3f))
                }
                line.addView(TextView(context).apply {
                    text = "•"
                    typeface = fonts.semibold
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(metro.accent)
                    setPadding(0, 0, fonts.dpi(8f), 0)
                })
                line.addView(TextView(context).apply {
                    text = b
                    typeface = fonts.regular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(metro.fg)
                    setLineSpacing(fonts.dp(1f), 1.1f)
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                inner.addView(line)
            }
        } else {
            inner.addView(TextView(context).apply {
                text = "Bug fixes and improvements."
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(metro.subtle)
            })
        }
        box.addView(inner)
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = side
        })
    }

    private fun addCard(col: LinearLayout, title: String, sub: String, accentBar: Boolean) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(metro.chrome)
                if (metro.rounded) cornerRadius = fonts.dp(CORNER_DP * 0.75f)
            }
        }
        if (accentBar) {
            box.addView(View(context).apply { setBackgroundColor(metro.accent) },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(3f)))
        }
        val pad = fonts.dpi(16f)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        inner.addView(TextView(context).apply {
            text = title
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(metro.fg)
            includeFontPadding = false
        })
        inner.addView(TextView(context).apply {
            text = sub
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
            setLineSpacing(fonts.dp(1f), 1.1f)
            setPadding(0, fonts.dpi(4f), 0, 0)
        })
        box.addView(inner)
        col.addView(box, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = fonts.dpi(14f)
        })
    }

    private fun addProgressBar(col: LinearLayout, label: String, percent: Int) {
        col.addView(TextView(context).apply {
            text = label
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.accent)
            setPadding(0, fonts.dpi(4f), 0, fonts.dpi(8f))
        })
        val track = FrameLayout(context).apply {
            setBackgroundColor(metro.chrome)
        }
        val fill = View(context).apply { setBackgroundColor(metro.accent) }
        val w = (resources.displayMetrics.widthPixels - side() * 2) * (percent.coerceIn(2, 100) / 100f)
        track.addView(fill, LayoutParams(w.toInt(), LayoutParams.MATCH_PARENT))
        col.addView(track, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, fonts.dpi(6f)).apply {
            bottomMargin = fonts.dpi(14f)
        })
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
            bottomMargin = side / 2
        })
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024f * 1024f))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}
