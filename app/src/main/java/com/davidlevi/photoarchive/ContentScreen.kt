package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.view.View

/** Sorting by content: how much is left, a button to do it now, and whether it is done by itself while charging. */
class ContentScreen(a: MainActivity) : Screen(a) {
    private val cfg = BackupConfig(a)
    /** Holds the progress of a job that runs in the background. */
    private val running = a.vbox()
    private val status = a.label(tr("בודק…", "Checking…"), 16f, pal.text)
    private val btn = a.button(tr("מיון עכשיו", "Sort now"), pal, pal.accentFill) { start() }
    override val view: View

    init {
        val (v, body) = a.page(tr("מיון לפי תוכן", "Sort by content"))
        view = v
        body.addView(running, lp(MATCH, WRAP))
        body.addView(a.card().apply { addView(status) }, lp(MATCH, WRAP))
        body.addView(btn, lp(MATCH, WRAP).apply { topMargin = a.dpi(16); bottomMargin = a.dpi(16) })
        body.addView(a.list().apply {
            addRow(a, SwitchRow(
                a, tr("מיון אוטומטי", "Sort automatically"),
                tr("בזמן טעינה, כשהמסך כבוי", "While charging, when the screen is off"), cfg.autoSort
            ) {
                cfg.autoSort = it
                AutoWork.schedule(a)
                if (it) SortWorker.next(a, 1) else SortWorker.cancel(a)
            })
        }, lp(MATCH, WRAP))
        body.addView(a.note(tr(
            "התמונות ממוינות לאנשים, בעלי חיים, נוף, אוכל ומסמכים. המיון נעשה בטלפון, והתמונות לא נשלחות לשום מקום.\n\n" +
                "המיון הראשון יכול לקחת כמה שעות, ואחר כך ממוינות רק תמונות חדשות. ייתכנו טעויות בזיהוי, ומכל סרטון נבדקת תמונה אחת.",
            "Photos are sorted into people, animals, nature, food and documents. It is done on the phone, and your photos aren't sent anywhere.\n\n" +
                "The first time can take a few hours. After that, only new photos are sorted. Some photos may be sorted wrongly, and one frame of each video is checked."
        )))
        btn.visibility = View.GONE
    }

    override fun onShow() {
        running.removeAllViews()
        a.hiddenJobCard()?.let { running.addView(it, lp(MATCH, WRAP).apply { bottomMargin = a.dpi(12) }) }
        count()
    }

    private fun count() {
        a.async({ Sorter.todo(a.archive) }) { t ->
            btn.visibility = if (t.size == 0) View.GONE else View.VISIBLE
            status.text = when {
                t.size == 0 -> tr("כל התמונות והסרטונים מוינו", "All photos and videos are sorted")
                t.look.isEmpty() -> tr("נשאר לחפש מסמכים ב-${nItems(t.read.size)}", "${nItems(t.read.size)} left to check for documents")
                else -> tr("${nItems(t.look.size)} עוד לא מוינו", "${nItems(t.look.size)} not sorted yet")
            }
        }
    }

    private fun start() {
        if (a.busy()) return
        val p = a.Progress(tr("מיון לפי תוכן", "Sorting by content"), canHide = true)
        val app = a.applicationContext
        val archive = a.archive
        a.job(tr("מיון לפי תוכן", "Sort by content"), {
            Sorter.run(app, archive, { what, d, n -> p.update(what, d, n) }, { p.cancel.get() })
        }, p) { r ->
            if (r.broken) AlertDialog.Builder(a).setTitle(tr("המיון נעצר", "Sorting stopped"))
                .setMessage(tr("סגרו את האפליקציה, פתחו אותה שוב ונסו להמשיך.", "Close the app, open it again and try to continue."))
                .setPositiveButton(OK, null).show()
            else a.toast(if (r.finished) tr("המיון הסתיים", "Sorting complete") else tr("המיון נעצר. מה שכבר מוין נשמר.", "Sorting stopped. What was already sorted is kept."))
            onShow()
        }
    }
}
