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
    private val status = a.label("סופר תמונות…", 16f, pal.text)
    private val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE }
    private val btn = a.button("התחלה", pal, pal.accentFill) { if (running) stop.set(true) else start() }
    private var todo: List<MediaItem> = emptyList()
    private var running = false
    private val stop = AtomicBoolean(false)
    override val view: View

    init {
        val (v, body) = a.page("מיון לפי תוכן")
        view = v
        body.addView(a.card().apply {
            addView(status)
            addView(bar, lp(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        })
        body.addView(a.label(
            "האפליקציה מזהה בכל תמונה אנשים, חיות, נוף, אוכל ומסמכים, כדי שאפשר יהיה לסנן לפיהם ב„התמונות שלי“ " +
                "(הכפתור „כל התוכן“). הזיהוי נעשה בטלפון עצמו – התמונות לא נשלחות לשום מקום.\n\n" +
                "בפעם הראשונה זה לוקח זמן, ועדיף להשאיר את הטלפון בטעינה עם המסך פתוח. " +
                "אפשר לעצור באמצע ולהמשיך אחר כך מאותה נקודה. בפעמים הבאות מנותחות רק תמונות חדשות.\n\n" +
                "הזיהוי לא מושלם: חלק מהתמונות ימוינו לא נכון. בסרטונים נבדקת רק התמונה הראשונה.",
            14f, pal.muted
        ), lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        body.addView(btn, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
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
                status.text = "כל התמונות והסרטונים כבר מוינו."
                return@async
            }
            // Roughly a quarter of a second per photo on a mid-range phone.
            val minutes = (list.size / 240).coerceAtLeast(1)
            status.text = "${fmtCount(list.size)} תמונות וסרטונים עוד לא מוינו.\nזמן משוער: כ-${fmtCount(minutes)} דקות."
            btn.visibility = View.VISIBLE
        }
    }

    private fun start() {
        running = true
        stop.set(false)
        btn.text = "עצירה"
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
                                status.text = "ממיין… ${fmtCount(d)} מתוך ${fmtCount(list.size)}"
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
            btn.text = "המשך"
            if (broken) {
                status.text = "הזיהוי הפסיק לעבוד אחרי ${fmtCount(done)} מתוך ${fmtCount(list.size)}. מה שמוין נשמר. " +
                    "כדאי לסגור את האפליקציה, לפתוח אותה שוב ולהמשיך."
                todo = list.drop(done)
            } else if (done >= list.size) {
                a.toast("המיון הסתיים")
                btn.visibility = View.GONE
                status.text = "כל התמונות והסרטונים מוינו. אפשר לסנן לפיהם ב„התמונות שלי“."
            } else {
                status.text = "נעצר אחרי ${fmtCount(done)} מתוך ${fmtCount(list.size)}. אפשר להמשיך מתי שרוצים."
                todo = list.drop(done)
            }
        }
    }

    override fun onBack(): Boolean {
        stop.set(true) // leaving the screen stops the analysis; what was done is kept
        return false
    }
}
