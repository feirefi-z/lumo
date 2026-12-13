package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.krnl.launcher.domain.WriteNote
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class NotesOverlayView(
    context: Context,
    private val fonts: MetroFonts,
    private var metro: Metro,
    private var notes: List<WriteNote>,
    private var openId: String?,
    private val topInsetPx: Int,
    private val bottomInsetPx: Int,
    private val onOpen: (String) -> Unit,
    private val onNew: () -> Unit,
    private val onChange: (String, String) -> Unit,
    private val onDelete: (String) -> Unit
) : FrameLayout(context) {

    private var imeBottomPx: Int = 0
    private var editorContainer: LinearLayout? = null
    private var editorField: EditText? = null
    private var wordCountView: TextView? = null
    private var menuOverlay: FrameLayout? = null

    init {
        setBackgroundColor(metro.bg)
        isClickable = true
        render()
    }

    fun update(nextNotes: List<WriteNote>, nextOpenId: String?, nextMetro: Metro) {
        val modeChanged = openId != nextOpenId || metro != nextMetro
        notes = nextNotes
        openId = nextOpenId
        metro = nextMetro
        setBackgroundColor(metro.bg)
        if (modeChanged || openId == null) {
            render()
        }
    }

    fun setImeBottom(px: Int) {
        if (imeBottomPx == px) return
        imeBottomPx = px
        val side = (resources.displayMetrics.widthPixels * 0.05f).toInt()
        editorContainer?.setPadding(
            side,
            topInsetPx + (side * 0.8f).toInt(),
            side,
            maxOf(bottomInsetPx, imeBottomPx, side)
        )
    }

    fun dismissMenu(): Boolean {
        val m = menuOverlay ?: return false
        removeView(m)
        menuOverlay = null
        return true
    }

    private fun render() {
        removeAllViews()
        editorContainer = null
        editorField = null
        wordCountView = null
        menuOverlay = null
        val id = openId
        if (id != null) {
            renderEditor(notes.firstOrNull { it.id == id }, id)
        } else {
            hideKeyboard()
            renderList()
        }
    }

    private fun renderList() {
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val bar = fonts.dpi(72f)
        val sorted = notes.filter { it.content.isNotBlank() }.sortedByDescending { it.updatedAtMs }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, bottomInsetPx + bar + side)
        }

        col.addView(TextView(context).apply {
            text = "LUMO"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        })
        col.addView(TextView(context).apply {
            text = "notes"
            typeface = fonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 56f)
            letterSpacing = -1f / 56f
            setTextColor(metro.fg)
            translationX = -fonts.dp(2f)
            setPadding(0, fonts.dpi(2f), 0, side)
            includeFontPadding = false
        })

        if (sorted.isEmpty()) {
            col.addView(TextView(context).apply {
                text = "nothing here yet"
                typeface = fonts.semilight
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setTextColor(metro.subtle)
            })
            col.addView(TextView(context).apply {
                text = "tap + below, or swipe the notes tile on start"
                typeface = fonts.regular
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(metro.subtle)
            })
        } else {
            for (note in sorted) {
                val item = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, fonts.dpi(10f), 0, fonts.dpi(10f))
                    isClickable = true
                    isLongClickable = true
                    attachTilt()
                    setOnClickListener { onOpen(note.id) }
                    setOnLongClickListener {
                        showDeleteMenu(note.id)
                        true
                    }
                }
                item.addView(TextView(context).apply {
                    text = note.title
                    typeface = fonts.semilight
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    setTextColor(metro.fg)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                })
                item.addView(TextView(context).apply {
                    text = listOf(preview(note), whenLabel(note.updatedAtMs)).filter { it.isNotEmpty() }.joinToString("  ·  ")
                    typeface = fonts.regular
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(metro.subtle)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                })
                col.addView(item, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }

        scroll.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val barBox = FrameLayout(context).apply {
            setBackgroundColor(metro.chrome)
            setPadding(0, 0, 0, bottomInsetPx)
        }
        val addBtn = RoundGlyphView(context, Glyph.ADD, metro.fg, metro.chrome).apply {
            isClickable = true
            attachTilt()
            setOnClickListener { onNew() }
        }
        val btnSz = fonts.dpi(44f)
        barBox.addView(addBtn, LayoutParams(btnSz, btnSz, Gravity.CENTER))
        addView(barBox, LayoutParams(LayoutParams.MATCH_PARENT, bar + bottomInsetPx, Gravity.BOTTOM))
    }

    private fun showDeleteMenu(id: String) {
        menuOverlay?.let { removeView(it) }
        val wrap = FrameLayout(context).apply {
            setBackgroundColor(SCRIM_40)
            isClickable = true
            setOnClickListener {
                menuOverlay?.let { removeView(it) }
                menuOverlay = null
            }
        }
        val sheet = ContextMenuView(context, fonts, metro, listOf("delete" to { onDelete(id) })) {
            menuOverlay?.let { removeView(it) }
            menuOverlay = null
        }
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            bottomMargin = bottomInsetPx
        }
        wrap.addView(sheet, lp)
        menuOverlay = wrap
        addView(wrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun renderEditor(note: WriteNote?, id: String) {
        val screenW = resources.displayMetrics.widthPixels
        val side = (screenW * 0.05f).toInt()
        val initial = note?.content ?: ""

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, topInsetPx + (side * 0.8f).toInt(), side, maxOf(bottomInsetPx, imeBottomPx, side))
        }
        editorContainer = root

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(context).apply {
            text = "NOTE  ·  ${whenLabel(note?.updatedAtMs ?: System.currentTimeMillis()).uppercase(Locale.getDefault())}"
            typeface = fonts.semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(metro.fg)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val wordsView = TextView(context).apply {
            typeface = fonts.regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(metro.subtle)
        }
        wordCountView = wordsView
        headerRow.addView(wordsView)
        root.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        fun updateWords(text: String) {
            val w = text.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.count { t -> t.any { it.isLetterOrDigit() } } ?: 0
            wordsView.text = if (w == 1) "1 word" else "$w words"
        }
        updateWords(initial)

        val field = EditText(context).apply {
            background = null
            gravity = Gravity.TOP or Gravity.START
            typeface = fonts.semilight
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setLineSpacing(fonts.sp(4f), 1f)
            setTextColor(metro.fg)
            setHintTextColor(metro.subtle)
            hint = "write something…"
            setPadding(0, side, 0, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                textCursorDrawable = GradientDrawable().apply {
                    setColor(metro.accent)
                    setSize(fonts.dpi(2f), fonts.dpi(24f))
                }
            }
            setText(initial)
            setSelection(initial.length)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val txt = s?.toString().orEmpty()
                    updateWords(txt)
                    onChange(id, txt)
                }
            })
        }
        editorField = field
        root.addView(field, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        field.postDelayed({
            if (field.isAttachedToWindow) {
                field.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 120L)
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun preview(note: WriteNote): String =
        note.content.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).firstOrNull().orEmpty()

    private fun whenLabel(ms: Long): String {
        if (ms <= 0L) return ""
        val zone = ZoneId.systemDefault()
        val at = Instant.ofEpochMilli(ms).atZone(zone)
        return if (at.toLocalDate() == LocalDate.now(zone)) {
            at.format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())).lowercase(Locale.getDefault())
        } else {
            at.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())).lowercase(Locale.getDefault())
        }
    }
}
