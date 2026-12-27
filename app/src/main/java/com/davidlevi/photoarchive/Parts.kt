package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

// The pieces the screens are built from: icons, section headings, lists of rows, switches.

/** A one-colored icon; the arrows among them turn with the language's direction. */
fun MainActivity.icon(res: Int, color: Int): ImageView = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
}

/** An icon on a soft rounded square in the color of its subject. */
fun MainActivity.tile(res: Int, t: Tint, size: Int = 40): View = FrameLayout(this).apply {
    background = roundRect(t.bg, dp(size * 0.3f))
    val inner = dpi(size * 11 / 20)
    addView(icon(res, t.fg), FrameLayout.LayoutParams(inner, inner, Gravity.CENTER))
}

/** The small title above a list. */
fun MainActivity.heading(text: String): TextView = label(text, 14f, pal.accent, bold = true).apply {
    setPaddingRelative(dpi(4), dpi(22), dpi(4), dpi(8))
}

/** A small explanation under a list. */
fun MainActivity.note(text: String): TextView = label(text, 13f, pal.muted).apply {
    setPaddingRelative(dpi(4), dpi(8), dpi(4), 0)
}

/** A card whose rows reach its edges; fill it with [addRow]. */
fun MainActivity.list(): LinearLayout = vbox().apply {
    background = roundRect(pal.card, dp(16f))
    clipToOutline = true
}

/** Adds [v] to a [MainActivity.list], with a thin line above it unless it is the first. */
fun LinearLayout.addRow(a: MainActivity, v: View) {
    if (childCount > 0) addView(View(a).apply { setBackgroundColor(a.pal.line) }, lp(MATCH, a.dpi(1)).apply {
        marginStart = a.dpi(16)
        marginEnd = a.dpi(16)
    })
    addView(v, lp(MATCH, WRAP))
}

/** One line of a list: an icon, a title, smaller text under it, and what is at its end (an arrow, a switch…). */
open class Row(
    protected val a: MainActivity, title: String, sub: String? = null, icon: Int = 0, tint: Tint = a.pal.blue, end: View? = null
) : LinearLayout(a) {
    private val subView = a.label("", 14f, a.pal.text2)

    /** The smaller text; null hides it. */
    var sub: String? = null
        set(v) {
            field = v
            subView.text = v ?: ""
            subView.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
    var subColor: Int = a.pal.text2
        set(v) { field = v; subView.setTextColor(v) }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = a.dpi(60)
        setPaddingRelative(a.dpi(16), a.dpi(10), a.dpi(12), a.dpi(10))
        if (icon != 0) addView(a.tile(icon, tint), lp(a.dpi(40), a.dpi(40)).apply { marginEnd = a.dpi(14) })
        addView(a.vbox().apply {
            addView(a.label(title, 16f, a.pal.text))
            addView(subView)
        }, lp(0, WRAP, 1f))
        if (end != null) addView(end, lp(WRAP, WRAP).apply { marginStart = a.dpi(10) })
        this.sub = sub
    }
}

/** A row that opens something. */
fun MainActivity.row(title: String, sub: String? = null, icon: Int = 0, tint: Tint = pal.blue, onClick: () -> Unit): Row =
    Row(this, title, sub, icon, tint, this.icon(R.drawable.ic_chevron, pal.muted)).apply {
        ripple(0f)
        setOnClickListener { onClick() }
    }

/** A row that turns something on or off; a tap anywhere on it does. [changed] is called only for a tap. */
class SwitchRow(
    a: MainActivity, title: String, sub: String?, on: Boolean, private val switch: Switch = Switch(a), changed: (Boolean) -> Unit
) : Row(a, title, sub, end = switch) {
    var on: Boolean
        get() = switch.isChecked
        set(v) { switch.isChecked = v }

    init {
        switch.isChecked = on
        switch.isClickable = false
        switch.isFocusable = false
        switch.contentDescription = title
        ripple(0f)
        setOnClickListener {
            val v = !switch.isChecked
            switch.isChecked = v
            changed(v)
        }
    }
}

/** Colored text that opens something, e.g. an explanation. */
fun MainActivity.link(text: String, onClick: () -> Unit): TextView = label(text, 15f, pal.accent, bold = true).apply {
    setPadding(dpi(4), dpi(12), dpi(4), dpi(12))
    setOnClickListener { onClick() }
}

/** A colored card with an icon that says how things stand. */
fun MainActivity.statusCard(t: Tint, icon: Int, title: String, sub: String?, onClick: (() -> Unit)? = null): View = hbox().apply {
    background = roundRect(t.bg, dp(16f))
    setPaddingRelative(dpi(16), dpi(14), dpi(14), dpi(14))
    addView(this@statusCard.icon(icon, t.fg), lp(dpi(28), dpi(28)).apply { marginEnd = dpi(14) })
    addView(vbox().apply {
        addView(label(title, 17f, t.fg, bold = true))
        if (!sub.isNullOrEmpty()) addView(label(sub, 14f, t.fg))
    }, lp(0, WRAP, 1f))
    if (onClick != null) {
        addView(this@statusCard.icon(R.drawable.ic_chevron, t.fg), lp(WRAP, WRAP))
        ripple(dp(16f))
        setOnClickListener { onClick() }
    }
}

/** A window that only says something. */
fun MainActivity.say(message: String, title: String? = null) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton(OK, null).show()
}

/** A row with an "x of y" bar: [parts] are sizes with their colors, over the background color for the rest. */
fun MainActivity.shareBar(parts: List<Pair<Long, Int>>, total: Long): View = hbox().apply {
    background = roundRect(pal.line, dp(4f))
    clipToOutline = true
    var left = 1f
    if (total > 0) for ((n, color) in parts) {
        val w = (n.toFloat() / total).coerceIn(0f, left)
        left -= w
        addView(View(this@shareBar).apply { setBackgroundColor(color) }, lp(0, MATCH, w))
    }
    addView(View(this@shareBar), lp(0, MATCH, left))
}

/** Puts [v] in a scrolling window's body, with the usual margins. */
fun MainActivity.dialogBody(vararg views: View): ScrollView = ScrollView(this).apply {
    addView(this@dialogBody.vbox().apply {
        setPadding(dpi(24), dpi(8), dpi(24), 0)
        for (v in views) addView(v, ViewGroup.LayoutParams(MATCH, WRAP))
    })
}

/** An icon with its name under it, for the bars at the bottom. */
fun MainActivity.iconButton(res: Int, text: String, color: Int, onClick: () -> Unit): TextView =
    label(text, 13f, color, bold = true).apply {
        gravity = Gravity.CENTER
        compoundDrawableTintList = ColorStateList.valueOf(color)
        compoundDrawablePadding = dpi(2)
        setPadding(dpi(4), dpi(8), dpi(4), dpi(8))
        setIcon(res, text)
        ripple(dp(16f))
        setOnClickListener { onClick() }
    }

/** Changes what an [iconButton] shows. */
fun TextView.setIcon(res: Int, name: String) {
    text = name
    setCompoundDrawablesRelativeWithIntrinsicBounds(0, res, 0, 0)
}
