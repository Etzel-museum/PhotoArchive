package com.davidlevi.photoarchive

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** A soft background with the color of what is on it. */
class Tint(val bg: Int, val fg: Int)

/** Screen colors for light and dark mode. */
class Palette(val dark: Boolean) {
    val bg = if (dark) 0xFF17191C.toInt() else 0xFFF6F8FC.toInt()
    val card = if (dark) 0xFF24272C.toInt() else 0xFFFFFFFF.toInt()
    val text = if (dark) 0xFFEDF0F4.toInt() else 0xFF1F2328.toInt()
    val text2 = if (dark) 0xFFB3BAC4.toInt() else 0xFF59636E.toInt()
    val muted = if (dark) 0xFF9AA2AD.toInt() else 0xFF66707B.toInt()
    val line = if (dark) 0x26FFFFFF else 0x16000000
    val accent = if (dark) 0xFF85B7EB.toInt() else 0xFF185FA5.toInt()
    /** Button fills; white text reads on both in light and dark mode. */
    val accentFill = if (dark) 0xFF2B73BC.toInt() else 0xFF185FA5.toInt()

    private fun tint(lightBg: Long, lightFg: Long, darkBg: Long, darkFg: Long) =
        if (dark) Tint(darkBg.toInt(), darkFg.toInt()) else Tint(lightBg.toInt(), lightFg.toInt())

    // One color for each subject, the same on every screen.
    val blue = tint(0xFFE6F1FB, 0xFF185FA5, 0xFF0C447C, 0xFFB5D4F4) // backup
    val amber = tint(0xFFFAEEDA, 0xFF854F0B, 0xFF633806, 0xFFFAC775) // moving to the archive
    val green = tint(0xFFEAF3DE, 0xFF3B6D11, 0xFF27500A, 0xFFC0DD97) // WhatsApp
    val purple = tint(0xFFEEEDFE, 0xFF534AB7, 0xFF3C3489, 0xFFCECBF6) // Google Photos
    val coral = tint(0xFFFAECE7, 0xFF993C1D, 0xFF712B13, 0xFFF5C4B3) // trash
    val gray = tint(0xFFEDEFF2, 0xFF444C56, 0xFF3A3F46, 0xFFD5DAE1) // settings, help
    /** Everything is fine / needs attention. */
    val good = tint(0xFFE1F5EE, 0xFF0F6E56, 0xFF085041, 0xFF9FE1CB)
    val bad = tint(0xFFFCEBEB, 0xFFA32D2D, 0xFF791F1F, 0xFFF7C1C1)
    val dangerFill = 0xFFA32D2D.toInt()
    /** Text that needs attention (no backup yet, an error). */
    val warn = if (dark) 0xFFF09595.toInt() else 0xFFA32D2D.toInt()

    companion object {
        fun of(ctx: Context) = Palette(
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        )
    }
}

fun Context.dp(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

fun Context.dpi(v: Int): Int = dp(v.toFloat()).toInt()

fun Context.label(text: String, sizeSp: Float = 15f, color: Int, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

/** A big tappable button. With [fill] it is a solid colored button, otherwise an outlined one. */
fun Context.button(text: String, pal: Palette, fill: Int? = null, onClick: () -> Unit): TextView =
    label(text, 16f, if (fill != null) Color.WHITE else pal.accent, bold = true).apply {
        gravity = Gravity.CENTER
        background = if (fill != null) roundRect(fill, dp(24f))
        else roundRect(pal.card, dp(24f), pal.line, dpi(1))
        setPadding(dpi(16), dpi(12), dpi(16), dpi(12))
        ripple(dp(24f))
        setOnClickListener { onClick() }
    }

/** Shows every touch at once, also when the action behind it takes a moment. */
fun View.ripple(radiusPx: Float) {
    foreground = RippleDrawable(ColorStateList.valueOf(0x40888888), null, roundRect(Color.WHITE, radiusPx))
}

fun roundRect(color: Int, radiusPx: Float, strokeColor: Int = Color.TRANSPARENT, strokePx: Int = 0) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

fun Context.vbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun Context.hbox(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

fun View.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    (layoutParams as? LinearLayout.LayoutParams)?.setMargins(l, t, r, b)
}

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> String.format(Locale.US, "%.1fGB", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> String.format(Locale.US, "%.0fMB", b / (1L shl 20).toDouble())
    else -> String.format(Locale.US, "%.0fKB", b / 1024.0)
}

fun fmtCount(n: Int): String = String.format(Locale.US, "%,d", n)

fun zoned(t: Long): ZonedDateTime = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())

/** "12.3.2019", or "12 Mar 2019" in English. */
fun fmtDate(t: Long): String = zoned(t).let {
    tr("${it.dayOfMonth}.${it.monthValue}.${it.year}", "${it.dayOfMonth} ${MONTHS_EN[it.monthValue - 1].take(3)} ${it.year}")
}

/** "היום, 13:20", "אתמול, 13:20" or the date. */
fun fmtWhen(t: Long): String {
    val d = zoned(t)
    val time = String.format(Locale.US, "%02d:%02d", d.hour, d.minute)
    return when (d.toLocalDate()) {
        LocalDate.now() -> tr("היום, $time", "Today, $time")
        LocalDate.now().minusDays(1) -> tr("אתמול, $time", "Yesterday, $time")
        else -> fmtDate(t)
    }
}

/** "12.3.2019 02:00". */
fun fmtDateTime(t: Long): String =
    zoned(t).let { String.format(Locale.US, "%s %02d:%02d", fmtDate(t), it.hour, it.minute) }

private val MONTHS_EN = arrayOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December"
)

/** [month]: 1–12. */
fun monthName(month: Int): String = tr(MONTHS_HE[month - 1], MONTHS_EN[month - 1])

private val MONTHS_HE = arrayOf(
    "ינואר", "פברואר", "מרץ", "אפריל", "מאי", "יוני",
    "יולי", "אוגוסט", "ספטמבר", "אוקטובר", "נובמבר", "דצמבר"
)
