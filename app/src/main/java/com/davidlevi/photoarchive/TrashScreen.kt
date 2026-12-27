package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * What is in the trash, last deleted first. A tap selects (that is what one comes here for),
 * a long press shows the photo full screen; the selected ones are restored or deleted for good.
 */
class TrashScreen(a: MainActivity) : Screen(a) {
    private var items: List<Archive.Trashed> = emptyList()
    private val selected = HashSet<String>()
    private var loaded = false

    private val span = 3
    private val cellPx = a.resources.displayMetrics.widthPixels / span

    private val info = a.label(tr("טוען…", "Loading…"), 15f, pal.text2)
    private val allBtn = a.label("", 15f, pal.accent, bold = true).apply {
        setPadding(a.dpi(10), a.dpi(6), a.dpi(10), a.dpi(6))
        setOnClickListener { toggleAll() }
    }
    private val emptyBtn = a.label(tr("ריקון האשפה", "Empty trash"), 15f, pal.accent, bold = true).apply {
        setPadding(a.dpi(10), a.dpi(6), a.dpi(10), a.dpi(6))
        setOnClickListener { confirmEmpty() }
    }
    private val restoreBtn = a.button(tr("שחזור", "Restore"), pal, pal.accentFill) { restore() }
    private val deleteBtn = a.button(tr("מחיקה לתמיד", "Delete forever"), pal, pal.dangerFill) { confirmDelete() }
    private val bar = a.hbox().apply {
        setBackgroundColor(pal.card)
        setPadding(a.dpi(16), a.dpi(10), a.dpi(16), a.dpi(12))
        addView(restoreBtn, lp(0, WRAP, 1f))
        addView(View(a), lp(a.dpi(10), 1))
        addView(deleteBtn, lp(0, WRAP, 1f))
    }
    private val adapter = Adapter()

    override val view: View = a.vbox().apply {
        addView(a.topBar(tr("אשפה", "Trash")).apply { addView(emptyBtn) })
        addView(a.hbox().apply {
            setPaddingRelative(a.dpi(16), 0, a.dpi(8), a.dpi(8))
            addView(info, lp(0, WRAP, 1f))
            addView(allBtn)
        })
        addView(RecyclerView(a).apply {
            layoutManager = GridLayoutManager(a, span)
            adapter = this@TrashScreen.adapter
        }, lp(MATCH, 0, 1f))
        addView(bar, lp(MATCH, WRAP))
    }

    init {
        refresh()
        load()
    }

    private fun load() {
        a.async({ a.archive.trashed() }) {
            items = it
            loaded = true
            selected.retainAll(it.mapTo(HashSet()) { t -> t.name })
            refresh()
        }
    }

    override fun onBack(): Boolean {
        if (selected.isEmpty()) return false
        selected.clear()
        refresh()
        return true
    }

    private fun chosen() = items.filter { it.name in selected }

    private fun refresh() {
        val sel = chosen()
        info.text = when {
            !loaded -> tr("טוען…", "Loading…")
            items.isEmpty() -> tr("האשפה ריקה", "The trash is empty")
            sel.isEmpty() -> tr(
                "פריטים נמחקים לתמיד אחרי ${Archive.TRASH_DAYS} יום. לחיצה ארוכה פותחת פריט.",
                "Items are deleted forever after ${Archive.TRASH_DAYS} days. Touch and hold to open an item."
            )
            else -> tr("${fmtCount(sel.size)} נבחרו", "${fmtCount(sel.size)} selected") + " · ${fmtSize(sel.sumOf { it.item.size })}"
        }
        allBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        allBtn.text = if (items.isNotEmpty() && sel.size == items.size) tr("ביטול הבחירה", "Deselect all") else tr("בחירת הכול", "Select all")
        bar.visibility = if (sel.isEmpty()) View.GONE else View.VISIBLE
        emptyBtn.visibility = if (items.isEmpty() || sel.isNotEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun toggle(t: Archive.Trashed) {
        if (!selected.remove(t.name)) selected += t.name
        refresh()
    }

    private fun toggleAll() {
        if (selected.size == items.size) selected.clear() else items.mapTo(selected) { it.name }
        refresh()
    }

    private fun restore() {
        val names = chosen().mapTo(HashSet()) { it.name }
        if (names.isEmpty()) return
        a.waiting(tr("משחזר…", "Restoring…"), { a.archive.restore(names) }) { paths ->
            a.rescan(paths)
            a.toast(
                if (paths.size == names.size) tr("${nItems(paths.size)} שוחזרו", "${nItems(paths.size)} restored")
                else tr(
                    "שוחזרו ${fmtCount(paths.size)} מתוך ${fmtCount(names.size)}. השאר נשארו באשפה.",
                    "${fmtCount(paths.size)} of ${fmtCount(names.size)} restored. The rest stay in the trash."
                )
            )
            selected.clear()
            load()
        }
    }

    private fun confirmDelete() {
        val sel = chosen()
        if (sel.isEmpty()) return
        AlertDialog.Builder(a)
            .setTitle(tr("למחוק לתמיד?", "Delete forever?"))
            .setMessage(tr(
                "${nItems(sel.size)} (${fmtSize(sel.sumOf { it.item.size })}) יימחקו מהטלפון. אי אפשר לשחזר אותם אחר כך.",
                "${nItems(sel.size)} (${fmtSize(sel.sumOf { it.item.size })}) will be deleted from the phone. They can't be restored afterwards."
            ))
            .setPositiveButton(tr("מחיקה לתמיד", "Delete forever")) { _, _ ->
                a.waiting(tr("מוחק…", "Deleting…"), { a.archive.deleteTrashed(sel.mapTo(HashSet()) { it.name }) }) { n ->
                    a.toast(tr("${nItems(n)} נמחקו לתמיד", "${nItems(n)} deleted forever"))
                    selected.clear()
                    load()
                }
            }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    /** Counted from the files themselves, so what the message says is exactly what goes. */
    private fun confirmEmpty() {
        a.async({ a.archive.trashInfo() }) { t ->
            if (t.count == 0) return@async
            AlertDialog.Builder(a)
                .setTitle(tr("לרוקן את האשפה?", "Empty the trash?"))
                .setMessage(tr(
                    "${nItems(t.count)} (${fmtSize(t.bytes)}) יימחקו מהטלפון. אי אפשר לשחזר אותם אחר כך.",
                    "${nItems(t.count)} (${fmtSize(t.bytes)}) will be deleted from the phone. They can't be restored afterwards."
                ))
                .setPositiveButton(tr("ריקון", "Empty")) { _, _ ->
                    a.waiting(tr("מוחק…", "Deleting…"), { a.archive.emptyTrash() }) {
                        a.toast(tr("האשפה רוקנה", "The trash is empty"))
                        selected.clear()
                        load()
                    }
                }
                .setNegativeButton(CANCEL, null)
                .show()
        }
    }

    private fun daysLeft(t: Archive.Trashed): String {
        val left = Archive.TRASH_DAYS - ((System.currentTimeMillis() - t.deletedAt) / 86_400_000L).toInt()
        return if (left <= 1) tr("יום אחרון", "Last day") else tr("$left ימים", "$left days")
    }

    private inner class Adapter : RecyclerView.Adapter<Cell>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Cell(SquareFrame(a))
        override fun onBindViewHolder(holder: Cell, position: Int) = holder.bind(position)
    }

    private inner class Cell(val box: SquareFrame) : RecyclerView.ViewHolder(box) {
        val img = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(pal.line)
        }
        val shade = View(a).apply { setBackgroundColor(0x66000000) }
        val text = a.label("", 12f, Color.WHITE, bold = true).apply {
            setBackgroundColor(0x66000000)
            setPadding(a.dpi(6), a.dpi(2), a.dpi(6), a.dpi(2))
        }
        val check = a.label("", 14f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }

        init {
            box.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            box.setPadding(a.dpi(1), a.dpi(1), a.dpi(1), a.dpi(1))
            box.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(text, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            box.addView(check, FrameLayout.LayoutParams(a.dpi(26), a.dpi(26), Gravity.TOP or Gravity.END).apply {
                setMargins(a.dpi(6), a.dpi(6), a.dpi(6), 0)
            })
        }

        fun bind(i: Int) {
            val t = items[i]
            val on = t.name in selected
            a.thumbs.load(t.item, img, cellPx)
            text.text = (if (t.item.video) "▶ " else "") + daysLeft(t)
            shade.visibility = if (on) View.VISIBLE else View.GONE
            check.text = if (on) "✓" else ""
            check.background = if (on) roundRect(pal.accentFill, a.dp(13f))
            else roundRect(0x33000000, a.dp(13f), Color.WHITE, a.dpi(2))
            box.setOnClickListener { toggle(t) }
            box.setOnLongClickListener {
                val at = items.indexOf(t)
                if (at >= 0) a.push(ViewerScreen(a, items.mapTo(ArrayList()) { it.item }, at, null))
                true
            }
        }
    }
}
