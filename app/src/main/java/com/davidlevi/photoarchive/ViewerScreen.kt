package com.davidlevi.photoarchive

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaPlayer
import android.media.ThumbnailUtils
import android.net.Uri
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * One photo/video full screen: swipe between them, pinch or double-tap to zoom, tap to hide the bars.
 * Videos play here; one the phone can't play here opens in another app.
 * Without [onDeleted] it only shows (the trash): no favorite or delete button.
 */
@SuppressLint("ClickableViewAccessibility", "NotifyDataSetChanged")
class ViewerScreen(
    a: MainActivity,
    private val items: MutableList<MediaItem>,
    private var pos: Int,
    private val onDeleted: ((MediaItem) -> Unit)?
) : Screen(a) {
    private val maxPx = a.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) }
    private val pages = Pages()
    private val info = a.label("", 14f, Color.WHITE)
    private val favBtn = a.iconButton(R.drawable.ic_heart_off, "", Color.WHITE) { toggleFavorite() }

    private val pager = ViewPager2(a).apply {
        // Like the grid: in Hebrew the next (older) one is on the left.
        layoutDirection = Lang.direction
        adapter = pages
        offscreenPageLimit = 1
    }

    // ---- video controls ----
    private val video = VideoView(a)
    private val videoBox = FrameLayout(a).apply {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
        addView(video, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
    }
    private val pauseBtn = a.label("❚❚", 18f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        setOnClickListener {
            if (video.isPlaying) video.pause() else video.start()
            tick()
        }
    }
    private val clock = a.label("", 13f, Color.WHITE)
    private val seek = SeekBar(a)
    private val videoBar = a.hbox().apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR // time runs left to right, as in every player
        visibility = View.GONE
        setPadding(0, 0, a.dpi(8), 0)
        addView(pauseBtn, lp(a.dpi(52), a.dpi(44)))
        addView(seek, lp(0, WRAP, 1f))
        addView(clock)
    }
    private val ticker = Runnable { tick() }
    /** The player inside [video] while one is open, for exact seeking. */
    private var player: MediaPlayer? = null
    /** A seek is running; [nextSeek] (-1 = none) is where to go when it ends. */
    private var seeking = false
    private var nextSeek = -1
    private var dragging = false
    private var resume = false

    private val topBar = a.hbox().apply {
        setBackgroundColor(0x66000000)
        setPaddingRelative(a.dpi(4), a.dpi(8), a.dpi(16), a.dpi(8))
        addView(a.backArrow(Color.WHITE), lp(a.dpi(48), a.dpi(48)).apply { marginEnd = a.dpi(4) })
        addView(info, lp(0, WRAP, 1f))
    }
    private val bottomBar = a.vbox().apply {
        setBackgroundColor(0x66000000)
        setPadding(a.dpi(8), a.dpi(8), a.dpi(8), a.dpi(8))
        addView(videoBar, lp(MATCH, WRAP))
        addView(a.hbox().apply {
            addView(a.iconButton(R.drawable.ic_share, tr("שיתוף", "Share"), Color.WHITE) { items.getOrNull(pos)?.let { a.share(listOf(it)) } }, lp(0, WRAP, 1f))
            if (onDeleted != null) {
                addView(favBtn, lp(0, WRAP, 1f))
                addView(a.iconButton(R.drawable.ic_trash, tr("מחיקה", "Delete"), Color.WHITE) { confirmDelete() }, lp(0, WRAP, 1f))
            }
        }, lp(MATCH, WRAP))
    }

    override val view: View = FrameLayout(a).apply {
        setBackgroundColor(Color.BLACK)
        addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(videoBox, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(topBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))
        addView(bottomBar, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
    }

    init {
        pos = pos.coerceIn(0, max(0, items.size - 1))
        pager.setCurrentItem(pos, false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                pos = position
                stopVideo()
                val rv = pager.getChildAt(0) as? RecyclerView
                if (rv != null) for (i in 0 until rv.childCount) {
                    val h = rv.getChildViewHolder(rv.getChildAt(i)) as? Page ?: continue
                    if (h.bindingAdapterPosition != position) h.image.reset()
                }
                showInfo()
            }
        })
        // Over a playing video: a tap shows or hides the bars, a swipe goes to the next or previous one.
        val g = GestureDetector(a, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                toggleBars()
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityX) < abs(velocityY) || abs(velocityX) < 600) return false
                val to = pos + if ((velocityX > 0) != Lang.en) 1 else -1
                if (to in items.indices) {
                    stopVideo()
                    pager.setCurrentItem(to, true)
                }
                return true
            }
        })
        videoBox.setOnTouchListener { _, e ->
            g.onTouchEvent(e)
            true
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    seekTo(progress)
                    showClock(progress)
                }
            }
            // Paused while the finger is on the bar, so the picture shows the chosen moment.
            override fun onStartTrackingTouch(s: SeekBar?) {
                dragging = true
                resume = video.isPlaying
                video.pause()
            }
            override fun onStopTrackingTouch(s: SeekBar?) {
                dragging = false
                if (resume) video.start()
                tick()
            }
        })
        showInfo()
    }

    private fun toggleBars() {
        val v = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        topBar.visibility = v
        bottomBar.visibility = v
    }

    private fun showInfo() {
        val m = items.getOrNull(pos) ?: return
        val from = (if (m.group != null) "${m.src.label} · ${m.group}" else m.src.label) +
            (if (m.inPlace) tr(" · בוואטסאפ", " · In WhatsApp") else "") + (if (m.fromGoogle) tr(" · מ-Google Photos", " · From Google Photos") else "")
        info.text = "${fmtDate(m.time)} · ${fmtSize(m.size)} · $from\n" + tr("${fmtCount(pos + 1)} מתוך ${fmtCount(items.size)}", "${fmtCount(pos + 1)} of ${fmtCount(items.size)}")
        favBtn.setIcon(if (m.favorite) R.drawable.ic_heart else R.drawable.ic_heart_off, tr("מועדפים", "Favorite"))
    }

    private fun toggleFavorite() {
        val m = items.getOrNull(pos) ?: return
        val on = !m.favorite
        m.favorite = on
        showInfo()
        a.async({ a.archive.setFavorite(listOf(m), on) }) {}
    }

    // ---- video ----

    private fun playVideo(m: MediaItem) {
        videoBox.visibility = View.VISIBLE
        videoBar.visibility = View.VISIBLE
        seek.progress = 0
        clock.text = ""
        video.setOnPreparedListener { mp ->
            player = mp
            mp.setOnSeekCompleteListener { seekDone() }
            seek.max = max(1, video.duration)
            video.start()
            tick()
        }
        video.setOnCompletionListener { stopVideo() }
        video.setOnErrorListener { _, _, _ ->
            stopVideo()
            a.openVideo(m.file)
            true
        }
        video.setVideoURI(Uri.fromFile(m.file))
    }

    private fun stopVideo() {
        if (videoBox.visibility != View.VISIBLE) return
        videoBar.removeCallbacks(ticker)
        player = null
        seeking = false
        nextSeek = -1
        dragging = false
        video.stopPlayback()
        videoBox.visibility = View.GONE
        videoBar.visibility = View.GONE
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
    }

    /**
     * Goes to that exact moment. The plain VideoView.seekTo stops at the nearest key frame, which can be
     * seconds away. One seek at a time: while dragging, only the newest place waits for its turn.
     */
    private fun seekTo(ms: Int) {
        val p = player ?: return
        if (seeking) {
            nextSeek = ms
            return
        }
        seeking = true
        runCatching { p.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) }.onFailure { seeking = false }
    }

    private fun seekDone() {
        seeking = false
        val to = nextSeek
        nextSeek = -1
        if (to >= 0) seekTo(to) else tick()
    }

    private fun tick() {
        videoBar.removeCallbacks(ticker)
        if (videoBox.visibility != View.VISIBLE) return
        pauseBtn.text = if (video.isPlaying) "❚❚" else "▶"
        val at = video.currentPosition
        if (!dragging && !seeking) {
            seek.progress = at
            showClock(at)
        }
        if (video.isPlaying) videoBar.postDelayed(ticker, 300)
    }

    private fun mmss(ms: Int) = String.format(Locale.US, "%d:%02d", ms / 60000, ms / 1000 % 60)

    private fun showClock(ms: Int) {
        clock.text = "${mmss(ms)} / ${mmss(seek.max)}"
    }

    override fun onHide() = stopVideo()

    override fun onBack(): Boolean {
        if (videoBox.visibility != View.VISIBLE) return false
        stopVideo()
        return true
    }

    // ---- pictures ----

    /** [limit]: the longest side in pixels; the result is between that and twice that. */
    private fun decode(m: MediaItem, limit: Int): Bitmap =
        if (m.video) ThumbnailUtils.createVideoThumbnail(m.file, Size(maxPx / 2, maxPx / 2), null)
        else ImageDecoder.decodeBitmap(ImageDecoder.createSource(m.file)) { d, i, _ ->
            val s = max(i.size.width, i.size.height) / limit
            if (s > 1) d.setTargetSampleSize(s)
        }

    private inner class Pages : RecyclerView.Adapter<Page>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Page(FrameLayout(a))
        override fun onBindViewHolder(holder: Page, position: Int) = holder.bind(items[position])
        override fun onViewRecycled(holder: Page) = holder.clear()
    }

    private inner class Page(box: FrameLayout) : RecyclerView.ViewHolder(box) {
        private var item: MediaItem? = null
        private var sharp = false
        val image = ZoomImage(a, { toggleBars() }, { sharpen() })
        private val play = a.label("▶", 38f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            background = roundRect(0x88000000.toInt(), a.dp(44f))
            setOnClickListener { item?.let { playVideo(it) } }
        }

        init {
            box.layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
            box.addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(play, FrameLayout.LayoutParams(a.dpi(88), a.dpi(88), Gravity.CENTER))
        }

        fun bind(m: MediaItem) {
            item = m
            sharp = false
            play.visibility = if (m.video) View.VISIBLE else View.GONE
            show(a.thumbs.peek(m)) // at once, until the real picture is read
            image.reset()
            a.async({ runCatching { decode(m, maxPx) }.getOrNull() }) { b ->
                if (item === m && !sharp && b != null) show(b)
            }
        }

        fun clear() {
            item = null
            image.setImageDrawable(null)
        }

        private fun show(b: Bitmap?) {
            image.setImageBitmap(b)
            image.place()
        }

        /** Zooming in: read the photo again with more detail (within what the screen can draw). */
        private fun sharpen() {
            val m = item ?: return
            if (sharp || m.video) return
            sharp = true
            a.async({ runCatching { decode(m, 2500) }.getOrNull() }) { b ->
                if (item === m && b != null) show(b)
            }
        }
    }

    private fun confirmDelete() {
        val m = items.getOrNull(pos) ?: return
        val twin = if (m.twins.isEmpty()) "" else
            tr("\n\nגם העותק בוואטסאפ יימחק, והפריט יופיע מטושטש בצ'אט.", "\n\nThe copy in WhatsApp is deleted too, and the item will look blurred in the chat.")
        AlertDialog.Builder(a)
            .setTitle(tr("להעביר לאשפה?", "Move to the trash?"))
            .setMessage(tr("יימחק לתמיד אחרי ${Archive.TRASH_DAYS} יום. עד אז אפשר לשחזר מהאשפה.",
                "Deleted forever after ${Archive.TRASH_DAYS} days. Until then you can restore from the trash.") + twin)
            .setPositiveButton(tr("העברה לאשפה", "Move to trash")) { _, _ ->
                a.async({ a.archive.trash(listOf(m)) }) { n -> if (n == 0) a.toast(tr("המחיקה נכשלה", "Couldn't delete")) else removed(m) }
            }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    private fun removed(m: MediaItem) {
        a.rescan(m.allPaths())
        stopVideo()
        items.remove(m)
        onDeleted?.invoke(m)
        if (items.isEmpty()) {
            a.pop()
            return
        }
        pos = pos.coerceIn(0, items.size - 1)
        pages.notifyDataSetChanged()
        pager.setCurrentItem(pos, false)
        showInfo()
    }
}
