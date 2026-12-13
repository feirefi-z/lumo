package com.krnl.launcher.ui.lumia

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.TypedValue
import com.krnl.launcher.R
import com.krnl.launcher.data.repository.TileIcon

data class Accent(val name: String, val color: Int)

val Accents: List<Accent> = listOf(
    Accent("lime", 0xFFA4C400.toInt()),
    Accent("green", 0xFF60A917.toInt()),
    Accent("emerald", 0xFF008A00.toInt()),
    Accent("teal", 0xFF00ABA9.toInt()),
    Accent("cyan", 0xFF1BA1E2.toInt()),
    Accent("cobalt", 0xFF3E65FF.toInt()),
    Accent("indigo", 0xFF6A00FF.toInt()),
    Accent("violet", 0xFFAA00FF.toInt()),
    Accent("pink", 0xFFF472D0.toInt()),
    Accent("magenta", 0xFFD80073.toInt()),
    Accent("crimson", 0xFFA20025.toInt()),
    Accent("red", 0xFFE51400.toInt()),
    Accent("orange", 0xFFFA6800.toInt()),
    Accent("amber", 0xFFF0A30A.toInt()),
    Accent("yellow", 0xFFE3C800.toInt()),
    Accent("brown", 0xFF825A2C.toInt()),
    Accent("olive", 0xFF6D8764.toInt()),
    Accent("steel", 0xFF647687.toInt()),
    Accent("mauve", 0xFF76608A.toInt()),
    Accent("taupe", 0xFF87794E.toInt()),
    Accent("fall", 0xFFA85832.toInt())
)

fun accentFor(name: String): Accent = Accents.firstOrNull { it.name == name } ?: Accents[5]

data class Metro(
    val accent: Int,
    val accentName: String,
    val light: Boolean,
    val bg: Int,
    val fg: Int,
    val subtle: Int,
    val chrome: Int,
    val disabled: Int,
    val appColors: Boolean = true,
    val rounded: Boolean = false
) {
    fun tileFor(icon: TileIcon?): Int =
        if (appColors && icon != null && icon.color != 0) icon.color else accent
}

fun metroFor(accentName: String, light: Boolean, appColors: Boolean = true, rounded: Boolean = false): Metro {
    val a = accentFor(accentName)
    return if (light) {
        Metro(a.color, a.name, true, Color.WHITE, Color.BLACK, 0xFF666666.toInt(), 0xFFDDDDDD.toInt(), 0xFFCCCCCC.toInt(), appColors, rounded)
    } else {
        Metro(a.color, a.name, false, Color.BLACK, Color.WHITE, 0xFF999999.toInt(), 0xFF1F1F1F.toInt(), 0xFF333333.toInt(), appColors, rounded)
    }
}

private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
private val cornerPath = Path()

fun Canvas.bakeCorners(w: Float, h: Float, radius: Float, bg: Int) {
    if (radius <= 0f) return
    cornerPath.rewind()
    cornerPath.fillType = Path.FillType.EVEN_ODD
    cornerPath.addRect(-1f, -1f, w + 1f, h + 1f, Path.Direction.CW)
    cornerPath.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)
    cornerPaint.color = bg
    drawPath(cornerPath, cornerPaint)
}

class MetroFonts(context: Context) {
    val light: Typeface = context.resources.getFont(R.font.selawik_light)
    val semilight: Typeface = context.resources.getFont(R.font.selawik_semilight)
    val regular: Typeface = context.resources.getFont(R.font.selawik_regular)
    val semibold: Typeface = context.resources.getFont(R.font.selawik_semibold)

    private val dm = context.resources.displayMetrics
    val density: Float = dm.density
    val scaledDensity: Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, dm)

    fun dp(v: Float): Float = v * density
    fun dpi(v: Float): Int = (v * density + 0.5f).toInt()
    fun sp(v: Float): Float = v * scaledDensity
}

const val WHITE_70: Int = 0xB3FFFFFF.toInt()
const val SCRIM_40: Int = 0x66000000
