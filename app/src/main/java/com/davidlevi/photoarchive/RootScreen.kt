package com.davidlevi.photoarchive

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/** The bottom of the back stack: photos, favorites and "manage", switched by the bar at the bottom. */
class RootScreen(a: MainActivity) : Screen(a) {
    private class Tab(val title: String, val icon: Int, val make: () -> Screen)

    private val tabs = listOf(
        Tab(tr("תמונות", "Photos"), R.drawable.ic_photos) { GalleryScreen(a, ArchiveLibrary(a), root = true) },
        Tab(tr("מועדפים", "Favorites"), R.drawable.ic_heart) { GalleryScreen(a, FavoritesLibrary(a), root = true) },
        Tab(tr("ניהול", "Manage"), R.drawable.ic_manage) { HomeScreen(a) }
    )
    private val screens = arrayOfNulls<Screen>(tabs.size)
    private val first = if (a.archive.startOnManage) MANAGE else 0
    private var now = first

    private val content = FrameLayout(a)
    private val labels: List<TextView> = tabs.mapIndexed { i, t ->
        a.label(t.title, 13f, pal.text2, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, a.dpi(8), 0, a.dpi(8))
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, t.icon, 0, 0)
            compoundDrawablePadding = a.dpi(2)
            setOnClickListener { if (i == now) current().onReselect() else show(i) }
        }
    }

    override val view: View = a.vbox().apply {
        addView(content, lp(MATCH, 0, 1f))
        addView(View(a).apply { setBackgroundColor(pal.line) }, lp(MATCH, a.dpi(1)))
        addView(a.hbox().apply {
            setBackgroundColor(pal.card)
            for (l in labels) addView(l, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP))
    }

    init {
        place(first)
    }

    private fun current(): Screen = screens[now] ?: tabs[now].make().also { screens[now] = it }

    private fun place(i: Int) {
        now = i
        content.removeAllViews()
        content.addView(current().view, FrameLayout.LayoutParams(MATCH, MATCH))
        paint()
    }

    private fun show(i: Int) {
        current().onHide()
        place(i)
        current().onShow()
    }

    /** The chosen tab in the accent color; "manage" turns red while a backup is overdue. */
    private fun paint() {
        val late = BackupConfig(a).backupLate
        for ((i, l) in labels.withIndex()) {
            val warn = i == MANAGE && late
            val c = if (i == now) pal.accent else if (warn) pal.warn else pal.text2
            l.text = if (warn) "${tabs[i].title} ⚠" else tabs[i].title
            l.setTextColor(c)
            l.compoundDrawableTintList = ColorStateList.valueOf(c)
        }
    }

    override fun onShow() {
        paint()
        current().onShow()
    }

    override fun onHide() = current().onHide()

    /** Back ends a selection first, then returns to the opening tab, and only then leaves the app. */
    override fun onBack(): Boolean {
        if (current().onBack()) return true
        if (now == first) return false
        show(first)
        return true
    }

    private companion object {
        const val MANAGE = 2
    }
}
