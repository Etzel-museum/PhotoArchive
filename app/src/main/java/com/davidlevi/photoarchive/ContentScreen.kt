package com.davidlevi.photoarchive

import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs the content analysis over every photo/video not analysed yet (archive + WhatsApp).
 * Results are saved as it goes, so stopping (or the app closing) loses at most the last few.
 */
class ContentScreen(a: MainActivity) : Screen(a) {
    private val status = a.label(tr("בודק…", "Checking…"), 16f, pal.text)
    private val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE }
    private val btn = a.button(tr("התחלה", "Start"), pal, pal.accentFill) { if (running) stop.set(true) else start() }
    private var todo: List<MediaItem> = emptyList()
    private var running = false
    private val stop = AtomicBoolean(false)
    override val view: View

    init {
        val (v, body) = a.page(tr("מיון לפי תוכן", "Sort by content"))
        view = v
        body.addView(a.card().apply {
            addView(status)
            addView(bar, lp(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        })
        body.addView(btn, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
        body.addView(a.note(tr(
            "התמונות ממוינות לאנשים, בעלי חיים, נוף, אוכל ומסמכים. המיון נעשה בטלפון, והתמונות לא נשלחות לשום מקום.\n\n" +
                "בזמן המיון המסך נשאר דלוק. אפשר לעצור ולהמשיך בפעם אחרת. ייתכנו טעויות בזיהוי, ובסרטונים נבדקת רק התמונה הראשונה.",
            "Photos are sorted into people, animals, nature, food and documents. It is done on the phone, and your photos aren't sent anywhere.\n\n" +
                "The screen stays on while sorting. You can stop and go on another time. Some photos may be sorted wrongly, and only the first frame of a video is checked."
        )))
        btn.visibility = View.GONE
        count()
    }

    private fun count() {
        a.async({
            val c = a.archive.content
            ArchiveLibrary(a).load().filter { c.kinds(it) < 0 }
        }) { list ->
            todo = list
            if (list.isEmpty()) {
                status.text = tr("כל התמונות והסרטונים מוינו", "All photos and videos are sorted")
                return@async
            }
            // Roughly a quarter of a second per photo on a mid-range phone.
            val minutes = (list.size / 240).coerceAtLeast(1)
            status.text = tr("${nItems(list.size)} למיון\nזמן משוער: ${fmtCount(minutes)} דק׳", "${nItems(list.size)} to sort\nAbout ${fmtCount(minutes)} min")
            btn.visibility = View.VISIBLE
        }
    }

    private fun start() {
        running = true
        stop.set(false)
        btn.text = tr("עצירה", "Stop")
        bar.max = todo.size
        bar.progress = 0
        bar.visibility = View.VISIBLE
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val list = todo
        a.async({
            val c = a.archive.content
            var done = 0
            var broken = false
            // Images the recognition failed on, since the last one it worked on.
            val failed = ArrayList<MediaItem>()
            try {
                Analyzer().use { an ->
                    for (m in list) {
                        if (stop.get() || a.isDestroyed) break
                        val k = an.kinds(m)
                        if (k >= 0) {
                            c.put(m, k)
                            // It works, so those images are the problem: "nothing recognised", not tried again forever.
                            for (f in failed) c.put(f, 0)
                            failed.clear()
                        } else if (k == Analyzer.FAILED) {
                            failed += m
                            if (failed.size >= 10) { broken = true; break }
                        } // else unreadable (or moved meanwhile): tried again next time
                        done++
                        if (done % 10 == 0 || done == list.size) {
                            val d = done
                            a.post {
                                bar.progress = d
                                status.text = tr("ממיין: ${fmtCount(d)} מתוך ${fmtCount(list.size)}", "Sorting: ${fmtCount(d)} of ${fmtCount(list.size)}")
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                broken = true
            } finally {
                c.save()
            }
            done to broken
        }) { (done, broken) ->
            running = false
            a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bar.visibility = View.GONE
            btn.text = tr("המשך", "Continue")
            if (broken) {
                status.text = tr(
                    "המיון נעצר אחרי ${fmtCount(done)} מתוך ${fmtCount(list.size)}. סגרו את האפליקציה, פתחו אותה שוב והמשיכו מכאן.",
                    "Sorting stopped after ${fmtCount(done)} of ${fmtCount(list.size)}. Close the app, open it again and continue from here."
                )
                todo = list.drop(done)
            } else if (done >= list.size) {
                a.toast(tr("המיון הסתיים", "Sorting complete"))
                btn.visibility = View.GONE
                status.text = tr("כל התמונות והסרטונים מוינו", "All photos and videos are sorted")
            } else {
                status.text = tr("מוינו ${fmtCount(done)} מתוך ${fmtCount(list.size)}", "Sorted ${fmtCount(done)} of ${fmtCount(list.size)}")
                todo = list.drop(done)
            }
        }
    }

    override fun onBack(): Boolean {
        stop.set(true) // leaving the screen stops the analysis; what was done is kept
        return false
    }
}
