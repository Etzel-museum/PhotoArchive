package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs

/** A set of photos/videos the gallery can show: the archive, or WhatsApp's folders. */
interface Library {
    val title: String
    /** Choices for the "source" filter. */
    val sources: List<Src>
    /** [fresh]: read every folder from the disk instead of reusing unchanged folders' lists. */
    fun load(fresh: Boolean = false): List<MediaItem>
    val emptyText: String
        get() = tr("אין עדיין תמונות\n\nמעבירים תמונות לכאן בניהול ← „העברה לארכיון“", "No photos yet\n\nMove photos here in Manage → \"Move to archive\"")
}

/**
 * The archive plus WhatsApp's media shown in place (not moved), so both can be cleaned from one screen.
 * A WhatsApp file that was copied to the archive is joined to its copy, so the photo shows once.
 */
class ArchiveLibrary(private val a: MainActivity) : Library {
    override val title = tr("תמונות", "Photos")
    override val sources = listOf(Src.CAMERA, Src.SCREENSHOT, Src.WHATSAPP, Src.OTHER)
    override fun load(fresh: Boolean): List<MediaItem> = allMedia(a.archive, fresh)
}

/** The archive's photos/videos and WhatsApp's, newest first, each WhatsApp file joined to its copy in the archive. */
fun allMedia(archive: Archive, fresh: Boolean = false): List<MediaItem> {
    val wa = WhatsApp.installs().flatMap { WhatsApp.mediaItems(it, archive, Src.WHATSAPP, fresh) }
    val own = archive.items(fresh)
    if (wa.isNotEmpty()) {
        val log = WhatsApp.copyLog(archive)
        val byRel = own.associateBy { archive.rel(it.file) }
        for (m in wa) {
            val copy = log.remote(m.file, m.size)?.let { byRel[it] } ?: continue
            // The same size too: the name may since have gone to another photo.
            if (copy.size != m.size) continue
            m.copied = true
            copy.twins += m
        }
    }
    return (own + wa).sortedByDescending { it.time }
}

/** The photos and videos marked with a heart. */
class FavoritesLibrary(private val a: MainActivity) : Library {
    private val all = ArchiveLibrary(a)
    override val title = tr("מועדפים", "Favorites")
    override val sources = all.sources
    override val emptyText = tr("אין עדיין מועדפים\n\nלוחצים על הלב בתמונה כדי להוסיף", "No favorites yet\n\nTap the heart on a photo to add it")
    override fun load(fresh: Boolean): List<MediaItem> {
        val f = a.archive.favorites()
        return all.load(fresh).filter { !it.copied && a.archive.isFavorite(it, f) }
    }
}

/** The location filter: everything, archive files, WhatsApp files shown in place, files from a Takeout export. */
private val PLACES: Array<String> get() = arrayOf(
    tr("כל המיקומים", "All locations"), tr("בארכיון", "In the archive"), tr("בוואטסאפ", "In WhatsApp"),
    tr("מ-Google Photos", "From Google Photos"), tr("גובו למחשב", "Backed up to the PC"), tr("לא גובו למחשב", "Not backed up to the PC")
)

private val TYPES: Array<String> get() =
    arrayOf(tr("תמונות וסרטונים", "Photos & videos"), tr("תמונות", "Photos"), tr("סרטונים", "Videos"))

/** Index of "גובה למחשב" in the location filter, for opening the gallery on it. */
const val PLACE_BACKED_UP = 4

/** Column counts the gallery can be pinched to; the last one shows months only, without days. */
private val SPANS = listOf(2, 3, 4, 6)

/** Payload: only the marks of a cell changed. */
private const val MARKS = "marks"

/** A frame as tall as it is wide. */
class SquareFrame(ctx: Context) : FrameLayout(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
}

/**
 * Grid by month and day with filters (year, photo/video, source, biggest first). Pinching changes the
 * number of columns; a handle at the side jumps between dates. A long press starts selecting, and
 * dragging on from it selects everything on the way; so do the circles beside months and days.
 * [root]: a tab of the main screen, without a back arrow.
 */
class GalleryScreen(
    a: MainActivity,
    private val lib: Library,
    initialPlace: Int = 0,
    initialGroup: String? = null,
    root: Boolean = false
) : Screen(a) {
    private sealed class Row {
        class Header(val label: String, val items: List<MediaItem>, val month: Boolean) : Row()
        /** [col]: its place in the line of cells. */
        class Cell(val item: MediaItem, val col: Int) : Row()
    }

    private var all: List<MediaItem> = emptyList()
    private var shown: List<MediaItem> = emptyList()
    private var rows: List<Row> = emptyList()
    private val selected = LinkedHashMap<String, MediaItem>()
    private var selecting = false
    private var loaded = false

    private var year: Int? = null
    private var type = 0 // 0 everything, 1 photos, 2 videos
    private var src: Src? = null
    /** null = all; "" = WhatsApp files whose chat is unknown; else a chat name. */
    private var group: String? = initialGroup
    private var place = initialPlace // index into PLACES
    private var kind = 0 // a Kind.CHOICES value
    private var bySize = false

    private var span = a.archive.columns.let { if (it in SPANS) it else 4 }
    private val cellPx get() = a.resources.displayMetrics.widthPixels / span

    private val title = a.label(lib.title, 20f, pal.text, bold = true)
    private val subtitle = a.label(tr("טוען…", "Loading…"), 14f, pal.muted)
    private val yearChip = chip { pickYear() }
    private val kindChip = chip { pickKind() }
    // Only year, content and "more" sit in the row; the other filters are inside "more".
    private val moreChip = chip { pickMore() }
    private val clearChip = chip { clearFilters() }
    private val empty = a.label("", 17f, pal.muted).apply {
        gravity = Gravity.CENTER
        setPadding(a.dpi(32), 0, a.dpi(32), 0)
        visibility = View.GONE
    }
    private val adapter = Adapter()
    private val lm = GridLayoutManager(a, span).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (rows.getOrNull(position) is Row.Header) span else 1
            // Known in advance; counting it from the top each time is slow in a long list.
            override fun getSpanIndex(position: Int, spanCount: Int) = (rows.getOrNull(position) as? Row.Cell)?.col ?: 0
        }
    }
    private val grid = RecyclerView(a).apply {
        layoutManager = lm
        itemAnimator = null
        adapter = this@GalleryScreen.adapter
    }

    private val favBtn = a.iconButton(R.drawable.ic_heart_off, tr("מועדפים", "Favorite"), pal.text) { favoriteSelected() }
    private val selInfo = a.label("", 16f, pal.text, bold = true)
    private val selBar = a.vbox().apply {
        setBackgroundColor(pal.card)
        setPadding(a.dpi(8), a.dpi(6), a.dpi(8), a.dpi(6))
        visibility = View.GONE
        addView(a.hbox().apply {
            addView(a.icon(R.drawable.ic_close, pal.text).apply {
                setPadding(a.dpi(10), a.dpi(10), a.dpi(10), a.dpi(10))
                contentDescription = CANCEL
                ripple(a.dp(22f))
                setOnClickListener { endSelection() }
            }, lp(a.dpi(44), a.dpi(44)).apply { marginEnd = a.dpi(6) })
            addView(selInfo, lp(0, WRAP, 1f))
            addView(textButton(tr("בחירת הכול", "Select all")) { selectAll() })
        })
        addView(a.hbox().apply {
            addView(a.iconButton(R.drawable.ic_share, tr("שיתוף", "Share"), pal.text) { a.share(selected.values.toList()) }, lp(0, WRAP, 1f))
            addView(favBtn, lp(0, WRAP, 1f))
            addView(a.iconButton(R.drawable.ic_trash, tr("מחיקה", "Delete"), pal.text) { confirmDelete() }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP))
    }

    override val view: View = a.vbox().apply {
        addView(a.hbox().apply {
            setPaddingRelative(a.dpi(if (root) 16 else 4), a.dpi(10), a.dpi(8), a.dpi(8))
            if (!root) addView(a.backArrow(pal.text), lp(a.dpi(48), a.dpi(48)).apply { marginEnd = a.dpi(4) })
            addView(a.vbox().apply { addView(title); addView(subtitle) }, lp(0, WRAP, 1f))
            addView(textButton(tr("סריקה", "Scan")) { load(fresh = true) })
        })
        addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            addView(a.hbox().apply {
                setPadding(a.dpi(12), 0, a.dpi(12), a.dpi(8))
                for (c in listOf(yearChip, kindChip, moreChip, clearChip)) {
                    addView(c, lp(WRAP, WRAP).apply { marginEnd = a.dpi(8) })
                }
            })
        })
        addView(FrameLayout(a).apply {
            addView(grid, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(FastScroller(a, grid, lm) { labelAt(it) }, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
        }, lp(MATCH, 0, 1f))
        addView(selBar, lp(MATCH, WRAP))
    }

    /** Grows with every load and delete, so a list that was read before them is dropped. */
    private var ticket = 0

    /**
     * [fresh] (the „סריקה“ button): every file is read from the disk again, e.g. before comparing with
     * Google Photos. [quiet]: on returning to the screen; shows only what changed meanwhile.
     */
    private fun load(fresh: Boolean = false, quiet: Boolean = false) {
        if (!quiet) subtitle.text = if (fresh) tr("סורק…", "Scanning…") else tr("טוען…", "Loading…")
        val t = ++ticket
        a.async({ lib.load(fresh).also { applyMarks(it) } }) { list ->
            if (t != ticket) {
                if (!quiet) refilter()
                return@async
            }
            if (quiet && same(all, list)) {
                repaint()
                return@async
            }
            all = list
            loaded = true
            val paths = list.mapTo(HashSet()) { it.file.path }
            selected.keys.retainAll(paths)
            if (selected.isEmpty()) selecting = false
            refilter()
            if (fresh) a.toast(tr("הסריקה הסתיימה", "Scan complete") + " · " + nItems(list.count { !it.copied }))
        }
    }

    private fun same(x: List<MediaItem>, y: List<MediaItem>): Boolean {
        if (x.size != y.size) return false
        for (i in x.indices) {
            val p = x[i]
            val q = y[i]
            if (p.file != q.file || p.size != q.size || p.time != q.time || p.kinds != q.kinds || p.group != q.group ||
                p.backedUp != q.backedUp || p.favorite != q.favorite || p.copied != q.copied || p.twins.size != q.twins.size
            ) return false
        }
        return true
    }

    /** Back from another screen (a backup, the trash, the viewer…): pick up what changed there. */
    override fun onShow() {
        if (loaded) load(quiet = true)
    }

    override fun onReselect() = grid.scrollToPosition(0)

    override fun onHide() = endDrag()

    /** Fills in the content kinds, "backed up" and favorites. */
    private fun applyMarks(list: List<MediaItem>) {
        val c = a.archive.content
        val favs = a.archive.favorites()
        // "Backed up" means: in the PC folder last connected to.
        val key = BackupConfig(a).pcDest
        for (m in list) {
            m.kinds = c.kinds(m)
            m.backedUp = key.isNotEmpty() && Backup.backedUp(a.archive, key, m.file, m.size) != null
            m.favorite = a.archive.isFavorite(m, favs)
        }
    }

    override fun onBack(): Boolean {
        if (!selecting) return false
        endSelection()
        return true
    }

    // ---- filters ----

    private fun chip(onClick: () -> Unit): TextView = a.label("", 14f, pal.text).apply {
        background = roundRect(pal.card, a.dp(18f), pal.line, a.dpi(1))
        ripple(a.dp(18f))
        setPadding(a.dpi(14), a.dpi(8), a.dpi(14), a.dpi(8))
        setOnClickListener { onClick() }
    }

    /** Colored while its filter is on. */
    private fun setChip(c: TextView, text: String, on: Boolean) {
        c.text = "$text ▾"
        c.setTextColor(if (on) pal.blue.fg else pal.text)
        c.background = if (on) roundRect(pal.blue.bg, a.dp(18f), pal.blue.bg, a.dpi(1))
        else roundRect(pal.card, a.dp(18f), pal.line, a.dpi(1))
    }

    private fun textButton(text: String, onClick: () -> Unit): TextView =
        a.label(text, 15f, pal.accent, bold = true).apply {
            setPadding(a.dpi(10), a.dpi(6), a.dpi(10), a.dpi(6))
            setOnClickListener { onClick() }
        }

    private fun placeMatch(m: MediaItem, p: Int) = when (p) {
        1 -> !m.inPlace
        2 -> m.inPlace
        // Elsewhere a photo that is both in the archive and in WhatsApp's folder shows once, as the archived one.
        3 -> !m.copied && m.fromGoogle
        4 -> !m.copied && m.backedUp
        5 -> !m.copied && !m.backedUp
        else -> !m.copied
    }

    private fun matches(
        m: MediaItem,
        checkYear: Boolean = true,
        checkSrc: Boolean = true,
        checkGroup: Boolean = true,
        checkPlace: Boolean = true,
        checkKind: Boolean = true
    ) =
        (!checkYear || year == null || m.ym / 100 == year) &&
            (type == 0 || (type == 2) == m.video) &&
            (!checkSrc || src == null || m.src == src) &&
            (!checkGroup || group == null || (m.isWhatsApp && (m.group ?: "") == group)) &&
            (!checkPlace || placeMatch(m, place)) &&
            (!checkKind || Kind.matches(m.kinds, kind))

    private fun refilter() {
        shown = all.filter { matches(it) }
        if (bySize) shown = shown.sortedByDescending { it.size }
        rows = makeRows(shown)
        // What the filter hides is no longer selected: nothing may be deleted without being seen.
        if (selected.isNotEmpty()) {
            selected.keys.retainAll(shown.mapTo(HashSet()) { it.file.path })
            if (selected.isEmpty()) selecting = false
        }

        setChip(yearChip, year?.toString() ?: tr("כל השנים", "All years"), year != null)
        setChip(kindChip, Kind.CHOICES.first { it.second == kind }.first, kind != 0)
        val more = listOf(place != 0, type != 0, src != null, group != null, bySize).count { it }
        setChip(moreChip, tr("סינון", "Filters") + if (more == 0) "" else " ($more)", more > 0)
        moreChip.visibility = if (more == 0 && a.archive.simple) View.GONE else View.VISIBLE
        clearChip.text = tr("ניקוי ✕", "Clear ✕")
        clearChip.visibility = if (more > 0 || year != null || kind != 0) View.VISIBLE else View.GONE
        // A content filter over photos that aren't sorted yet would look like there are hardly any.
        val unsorted = if (kind == 0 || kind == -2) 0 else unsorted()
        subtitle.text = "${nItems(shown.size)} · ${fmtSize(shown.sumOf { it.size })}" +
            if (unsorted == 0) "" else "\n" + tr("${nItems(unsorted)} עוד לא מוינו", "${nItems(unsorted)} not sorted yet")

        empty.text = if (all.isEmpty()) lib.emptyText
        else tr("אין תוצאות", "No results")
        empty.visibility = if (loaded && shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
        updateSelBar()
    }

    /** Month headers, day headers (unless the cells are tiny) and the items; [list] is newest first. */
    private fun makeRows(list: List<MediaItem>): List<Row> {
        if (bySize) return list.mapIndexed { i, m -> Row.Cell(m, i % span) }
        val out = ArrayList<Row>(list.size + list.size / 4 + 16)
        val today = LocalDate.now()
        fun cells(part: List<MediaItem>) = part.forEachIndexed { i, m -> out += Row.Cell(m, i % span) }
        var i = 0
        while (i < list.size) {
            val ym = list[i].ym
            var end = i
            while (end < list.size && list[end].ym == ym) end++
            val month = list.subList(i, end)
            out += Row.Header(monthLabel(ym), month, true)
            if (span == SPANS.last()) {
                cells(month)
                i = end
            }
            while (i < end) {
                val day = list[i].day
                var j = i
                while (j < end && list[j].day == day) j++
                val part = list.subList(i, j)
                out += Row.Header(dayLabel(day, today), part, false)
                cells(part)
                i = j
            }
        }
        return out
    }

    private fun monthLabel(ym: Int) = "${monthName(ym % 100)} ${ym / 100}"

    /** "היום", "אתמול", "יום שלישי, 12 במרץ"; the year is in the month header above. */
    private fun dayLabel(day: Int, today: LocalDate): String {
        val d = LocalDate.of(day / 10000, day / 100 % 100, day % 100)
        if (d == today) return tr("היום", "Today")
        if (d == today.minusDays(1)) return tr("אתמול", "Yesterday")
        val name = when (d.dayOfWeek) {
            DayOfWeek.SUNDAY -> tr("יום ראשון", "Sunday")
            DayOfWeek.MONDAY -> tr("יום שני", "Monday")
            DayOfWeek.TUESDAY -> tr("יום שלישי", "Tuesday")
            DayOfWeek.WEDNESDAY -> tr("יום רביעי", "Wednesday")
            DayOfWeek.THURSDAY -> tr("יום חמישי", "Thursday")
            DayOfWeek.FRIDAY -> tr("יום שישי", "Friday")
            else -> tr("שבת", "Saturday")
        }
        return tr("$name, ${d.dayOfMonth} ב${monthName(d.monthValue)}", "$name, ${d.dayOfMonth} ${monthName(d.monthValue)}")
    }

    /** Beside the fast-scroll handle: the month at that place, or the size when sorted by size. */
    private fun labelAt(pos: Int): String = when (val r = rows.getOrNull(pos)) {
        is Row.Header -> monthLabel(r.items[0].ym)
        is Row.Cell -> if (bySize) fmtSize(r.item.size) else monthLabel(r.item.ym)
        null -> ""
    }

    // ---- pinch, and selecting by dragging ----

    private fun setColumns(n: Int) {
        if (n == span) return
        val at = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
        val anchor = (at until rows.size).firstNotNullOfOrNull { (rows[it] as? Row.Cell)?.item }
        span = n
        a.archive.columns = n
        lm.spanCount = n
        rows = makeRows(shown)
        adapter.notifyDataSetChanged()
        val to = rows.indexOfFirst { it is Row.Cell && it.item === anchor }
        if (at > 0 && to >= 0) lm.scrollToPositionWithOffset(to, 0)
    }

    private val pinch = ScaleGestureDetector(a, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var total = 1f

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            total = 1f
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            total *= d.scaleFactor
            val i = SPANS.indexOf(span)
            val to = if (total > 1.3f) i - 1 else if (total < 0.75f) i + 1 else return true
            total = 1f
            SPANS.getOrNull(to)?.let { setColumns(it) }
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    /** Position where a drag-selection started, -1 = none. */
    private var dragFrom = -1
    private var dragTo = -1
    private var dragX = 0f
    private var dragY = 0f
    /** Where the finger was when the drag began, and whether it has really moved: only then edges scroll. */
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragMoved = false
    /** What was selected before the drag. */
    private var dragBase: Map<String, MediaItem> = emptyMap()

    private fun startDrag(pos: Int, m: MediaItem) {
        selecting = true
        selected[m.file.path] = m
        dragBase = LinkedHashMap(selected)
        dragFrom = pos
        dragTo = pos
        repaint()
        updateSelBar()
    }

    private fun endDrag() {
        dragFrom = -1
        grid.removeCallbacks(edgeScroll)
    }

    /** Selects everything between the start of the drag and the finger. */
    private fun dragUpdate() {
        val v = grid.findChildViewUnder(dragX, dragY) ?: return
        val pos = grid.getChildAdapterPosition(v)
        if (pos < 0 || pos == dragTo) return
        dragTo = pos
        selected.clear()
        selected.putAll(dragBase)
        for (i in minOf(dragFrom, pos)..maxOf(dragFrom, pos)) {
            val m = (rows.getOrNull(i) as? Row.Cell)?.item ?: continue
            selected[m.file.path] = m
        }
        repaint()
        updateSelBar()
    }

    /** While the finger is held near the top or bottom edge, the list moves on by itself. */
    private val edgeScroll: Runnable = object : Runnable {
        override fun run() {
            if (dragFrom < 0) return
            if (!dragMoved && maxOf(abs(dragX - dragStartX), abs(dragY - dragStartY)) > a.dpi(24)) dragMoved = true
            val edge = a.dpi(64)
            val by = when {
                !dragMoved -> 0f
                dragY < edge -> dragY - edge
                dragY > grid.height - edge -> dragY - (grid.height - edge)
                else -> 0f
            }
            if (by != 0f) {
                grid.scrollBy(0, (by / 3).toInt())
                dragUpdate()
            }
            grid.postOnAnimation(this)
        }
    }

    private val touches = object : RecyclerView.OnItemTouchListener {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) endDrag()
            pinch.onTouchEvent(e)
            if (e.pointerCount > 1) {
                endDrag()
                return true
            }
            if (dragFrom < 0) return false
            if (e.actionMasked == MotionEvent.ACTION_MOVE) {
                dragX = e.x
                dragY = e.y
                dragStartX = e.x
                dragStartY = e.y
                dragMoved = false
                grid.removeCallbacks(edgeScroll)
                grid.postOnAnimation(edgeScroll)
                return true
            }
            endDrag()
            return false
        }

        override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
            pinch.onTouchEvent(e)
            if (dragFrom < 0) return
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount == 1) {
                dragX = e.x
                dragY = e.y
                dragUpdate()
            } else endDrag()
        }

        override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
    }

    private fun pickYear() {
        val counts = all.filter { matches(it, checkYear = false) }.groupingBy { it.ym / 100 }.eachCount()
        val keys = listOf<Int?>(null) + counts.keys.sortedDescending()
        val labels = keys.map {
            if (it == null) tr("כל השנים", "All years") + " (${fmtCount(counts.values.sum())})" else "$it (${fmtCount(counts[it] ?: 0)})"
        }
        AlertDialog.Builder(a).setTitle(tr("שנה", "Year"))
            .setItems(labels.toTypedArray()) { _, i -> year = keys[i]; refilter() }.show()
    }

    private fun pickType() {
        AlertDialog.Builder(a).setTitle(tr("סוג", "Type"))
            .setItems(TYPES) { _, i -> type = i; refilter() }.show()
    }

    private fun pickSrc() {
        val counts = all.filter { matches(it, checkSrc = false) }.groupingBy { it.src }.eachCount()
        val keys = listOf<Src?>(null) + lib.sources
        val labels = keys.map {
            if (it == null) tr("כל המקורות", "All sources") + " (${fmtCount(counts.values.sum())})" else "${it.label} (${fmtCount(counts[it] ?: 0)})"
        }
        AlertDialog.Builder(a).setTitle(tr("מקור", "Source"))
            .setItems(labels.toTypedArray()) { _, i -> src = keys[i]; refilter() }.show()
    }

    /** "Came from Google Photos" counts duplicates too, so per year it can be compared with Google Photos itself. */
    private fun pickPlace() {
        val base = all.filter { matches(it, checkPlace = false) }
        val labels = PLACES.indices.map { p -> "${PLACES[p]} (${fmtCount(base.count { placeMatch(it, p) })})" }
        AlertDialog.Builder(a).setTitle(tr("מיקום", "Location"))
            .setItems(labels.toTypedArray()) { _, i -> place = i; refilter() }.show()
    }

    private fun unsorted(): Int = all.count { !it.copied && it.kinds < 0 }
    /** Content filter; the last choice opens the analysis, which is also offered while nothing was analysed. */
    private fun pickKind() {
        val base = all.filter { matches(it, checkKind = false) }
        if (all.none { it.kinds >= 0 }) {
            AlertDialog.Builder(a).setTitle(tr("מיון לפי תוכן", "Sort by content"))
                .setMessage(tr("כדי לסנן לפי אנשים, בעלי חיים, נוף, אוכל ומסמכים צריך קודם למיין את התמונות. המיון נעשה בטלפון.", "To filter by people, animals, nature, food and documents, the photos need to be sorted first. It is done on the phone."))
                .setPositiveButton(NEXT) { _, _ -> a.push(ContentScreen(a)) }
                .setNegativeButton(NOT_NOW, null).show()
            return
        }
        val labels = Kind.CHOICES.map { (label, k) -> "$label (${fmtCount(base.count { Kind.matches(it.kinds, k) })})" } +
            unsorted().let { n ->
                if (n == 0) tr("הגדרות המיון", "Sorting settings")
                else tr("למיין עוד ${nItems(n)}", "Sort ${nItems(n)} more")
            }
        AlertDialog.Builder(a).setTitle(tr("תוכן", "Content"))
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == Kind.CHOICES.size) a.push(ContentScreen(a)) else { kind = Kind.CHOICES[i].second; refilter() }
            }.show()
    }

    /** The less used filters in one list; each line shows its current choice. */
    private fun pickMore() {
        val items = mutableListOf<Pair<String, () -> Unit>>(
            tr("מיקום: ", "Location: ") + PLACES[place] to { pickPlace() },
            tr("סוג: ", "Type: ") + TYPES[type] to { pickType() },
            tr("מקור: ", "Source: ") + (src?.label ?: tr("כל המקורות", "All sources")) to { pickSrc() }
        )
        if (all.any { it.isWhatsApp }) items += (tr("קבוצת וואטסאפ: ", "WhatsApp group: ") + groupLabel(group)) to { pickGroup() }
        items += (tr("סדר: ", "Order: ") + if (bySize) tr("הגדולים קודם", "Largest first") else tr("לפי תאריך", "By date")) to { pickSort() }
        AlertDialog.Builder(a).setTitle(tr("סינון", "Filters"))
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun clearFilters() {
        year = null; kind = 0; place = 0; type = 0; src = null; group = null; bySize = false
        refilter()
    }

    private fun groupLabel(g: String?) = when (g) {
        null -> tr("כל הקבוצות", "All groups")
        "" -> tr("קבוצה לא ידועה", "Unknown group")
        else -> g
    }

    /** WhatsApp chats, biggest first; the chat of a file is known only after its chat was exported here. */
    private fun pickGroup() {
        val counts = all.filter { it.isWhatsApp && matches(it, checkGroup = false) }
            .groupingBy { it.group ?: "" }.eachCount()
        val keys = listOf<String?>(null) + counts.keys.filter { it.isNotEmpty() }.sortedByDescending { counts[it] } +
            (if (counts.containsKey("")) listOf("") else emptyList())
        val labels = keys.map {
            if (it == null) tr("כל הקבוצות", "All groups") else "${groupLabel(it)} (${fmtCount(counts[it] ?: 0)})"
        }
        if (counts.keys.none { it.isNotEmpty() }) {
            AlertDialog.Builder(a).setTitle(tr("קבוצת וואטסאפ", "WhatsApp group"))
                .setMessage(tr("עוד לא תויגו קבוצות. מתייגים בניהול ← וואטסאפ ← „לפי קבוצה“.", "No groups are tagged yet. Tag them in Manage → WhatsApp → \"By group\"."))
                .setPositiveButton(OK, null).show()
            return
        }
        AlertDialog.Builder(a).setTitle(tr("קבוצת וואטסאפ", "WhatsApp group"))
            .setItems(labels.toTypedArray()) { _, i -> group = keys[i]; refilter() }.show()
    }

    private fun pickSort() {
        AlertDialog.Builder(a).setTitle(tr("סדר", "Order"))
            .setItems(arrayOf(tr("לפי תאריך", "By date"), tr("הגדולים קודם", "Largest first"))) { _, i -> bySize = i == 1; refilter() }.show()
    }

    // ---- selection ----

    /** Redraws the check marks and hearts without loading the pictures again. */
    private fun repaint() = adapter.notifyItemRangeChanged(0, rows.size, MARKS)

    private fun toggle(m: MediaItem) {
        val k = m.file.path
        if (selected.remove(k) == null) selected[k] = m
        if (selected.isEmpty()) selecting = false
        repaint()
        updateSelBar()
    }

    private fun toggleGroup(items: List<MediaItem>, on: Boolean) {
        selecting = true
        for (m in items) if (on) selected[m.file.path] = m else selected.remove(m.file.path)
        if (selected.isEmpty()) selecting = false
        repaint()
        updateSelBar()
    }

    private fun selectAll() = toggleGroup(shown, true)

    private fun favoriteSelected() {
        val items = selected.values.toList()
        if (items.isEmpty()) return
        val on = items.any { !it.favorite }
        a.async({ a.archive.setFavorite(items, on) }) {
            for (m in items) m.favorite = on
            a.toast(if (on) tr("${nItems(items.size)} נוספו למועדפים", "${nItems(items.size)} added to favorites")
                else tr("${nItems(items.size)} הוסרו מהמועדפים", "${nItems(items.size)} removed from favorites"))
            endSelection()
            load(quiet = true)
        }
    }

    private fun endSelection() {
        selected.clear()
        selecting = false
        repaint()
        updateSelBar()
    }

    private fun updateSelBar() {
        selBar.visibility = if (selecting) View.VISIBLE else View.GONE
        if (selecting) favBtn.setIcon(
            if (selected.values.all { it.favorite }) R.drawable.ic_heart else R.drawable.ic_heart_off, tr("מועדפים", "Favorite")
        )
        selInfo.text = tr("${fmtCount(selected.size)} נבחרו", "${fmtCount(selected.size)} selected") + " · ${fmtSize(selected.values.sumOf { it.size })}"
    }

    private fun confirmDelete() {
        val items = selected.values.toList()
        if (items.isEmpty()) return
        val inChats = items.count { it.twins.isNotEmpty() }
        val twins = if (inChats == 0) "" else
            tr(
                "\n\nל-${fmtCount(inChats)} מהם יש עותק בוואטסאפ. גם הוא יימחק, והם יופיעו מטושטשים בצ'אט.",
                "\n\n${fmtCount(inChats)} of them have a copy in WhatsApp. It is deleted too, and they will look blurred in the chat."
            )
        AlertDialog.Builder(a)
            .setTitle(tr("להעביר ${nItems(items.size)} לאשפה?", "Move ${nItems(items.size)} to the trash?"))
            .setMessage(
                tr("יימחקו לתמיד אחרי ${Archive.TRASH_DAYS} יום. עד אז אפשר לשחזר מהאשפה.",
                    "Deleted forever after ${Archive.TRASH_DAYS} days. Until then you can restore from the trash.") + twins
            )
            .setPositiveButton(tr("העברה לאשפה", "Move to trash")) { _, _ -> delete(items) }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    private fun delete(items: List<MediaItem>) {
        subtitle.text = tr("מוחק…", "Deleting…")
        a.async({ a.archive.trash(items) }) { n ->
            a.rescan(items.flatMap { it.allPaths() })
            a.toast(tr("${nItems(n)} הועברו לאשפה", "${nItems(n)} moved to the trash"))
            endSelection()
            removeGone(items)
        }
    }

    /** Drops items whose files are gone (deleted here or in the viewer). */
    private fun removeGone(items: List<MediaItem>) {
        ticket++ // a list being read right now may still have them
        val gone = items.flatMapTo(HashSet()) { it.allPaths() }
        all = all.filter { it.file.path !in gone || it.file.exists() }
        refilter()
    }

    private fun openViewer(m: MediaItem) {
        val i = shown.indexOf(m)
        if (i < 0) return
        a.push(ViewerScreen(a, shown.toMutableList(), i) { removeGone(listOf(it)) })
    }

    // After every property above it, since loading and touches use them.
    init {
        grid.addOnItemTouchListener(touches)
        load()
    }

    // ---- grid ----

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) HeaderHolder(a.hbox()) else CellHolder(SquareFrame(a))

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder as HeaderHolder).bind(r)
                is Row.Cell -> (holder as CellHolder).bind(r.item)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            val r = rows[position]
            if (payloads.isNotEmpty() && r is Row.Cell && holder is CellHolder) holder.marks(r.item)
            else onBindViewHolder(holder, position)
        }
    }

    private inner class HeaderHolder(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val text = a.label("", 16f, pal.text, bold = true)
        /** The circle that selects the whole month or day. */
        val action = a.label("", 15f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        val area = FrameLayout(a).apply {
            setPadding(a.dpi(14), a.dpi(8), a.dpi(14), a.dpi(8))
            addView(action, FrameLayout.LayoutParams(a.dpi(24), a.dpi(24)))
        }

        init {
            box.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            box.addView(text, lp(0, WRAP, 1f))
            box.addView(area)
        }

        fun bind(h: Row.Header) {
            text.text = if (h.month) "${h.label} · ${fmtCount(h.items.size)}" else h.label
            text.textSize = if (h.month) 20f else 15f
            text.setTextColor(if (h.month) pal.text else pal.text2)
            box.setPaddingRelative(a.dpi(14), if (h.month) a.dpi(14) else 0, 0, 0)
            val allOn = h.items.all { selected.containsKey(it.file.path) }
            action.text = if (allOn) "✓" else ""
            action.background = if (allOn) roundRect(pal.accentFill, a.dp(12f))
            else roundRect(Color.TRANSPARENT, a.dp(12f), pal.muted, a.dpi(2))
            area.contentDescription = tr("בחירת ${h.label}", "Select ${h.label}")
            area.setOnClickListener { toggleGroup(h.items, !allOn) }
        }
    }

    private inner class CellHolder(val box: SquareFrame) : RecyclerView.ViewHolder(box) {
        val img = ImageView(a).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(pal.line)
        }
        val shade = View(a).apply { setBackgroundColor(0x66000000) }
        val play = a.label("▶", 13f, Color.WHITE, bold = true).apply { setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        val heart = a.label("♥", 14f, Color.WHITE, bold = true).apply { setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        val check = a.label("", 14f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }

        init {
            box.layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            box.setPadding(a.dpi(1), a.dpi(1), a.dpi(1), a.dpi(1))
            box.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(play, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(a.dpi(6), 0, a.dpi(6), a.dpi(4))
            })
            box.addView(heart, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(a.dpi(6), 0, a.dpi(6), a.dpi(4))
            })
            box.addView(check, FrameLayout.LayoutParams(a.dpi(24), a.dpi(24), Gravity.TOP or Gravity.END).apply {
                setMargins(a.dpi(6), a.dpi(6), a.dpi(6), 0)
            })
        }

        fun bind(m: MediaItem) {
            a.thumbs.load(m, img, cellPx)
            play.visibility = if (m.video) View.VISIBLE else View.GONE
            marks(m)
            box.setOnClickListener { if (selecting) toggle(m) else openViewer(m) }
            box.setOnLongClickListener {
                startDrag(bindingAdapterPosition, m)
                true
            }
        }

        /** What changes while selecting, without loading the picture again. */
        fun marks(m: MediaItem) {
            val on = selected.containsKey(m.file.path)
            heart.visibility = if (m.favorite) View.VISIBLE else View.GONE
            shade.visibility = if (on) View.VISIBLE else View.GONE
            check.visibility = if (selecting) View.VISIBLE else View.GONE
            check.text = if (on) "✓" else ""
            check.background = if (on) roundRect(pal.accentFill, a.dp(12f))
            else roundRect(0x33000000, a.dp(12f), Color.WHITE, a.dpi(2))
        }
    }
}
