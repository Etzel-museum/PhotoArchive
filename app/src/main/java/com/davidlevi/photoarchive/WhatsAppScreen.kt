package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout

/**
 * Per WhatsApp folder: copy the nightly chat backup into the archive, and browse/delete media in place.
 * Plus how to keep the Google Drive backup small (chats only, no videos).
 */
class WhatsAppScreen(a: MainActivity) : Screen(a) {
    override val view: View
    private val body: LinearLayout

    init {
        val (v, b) = a.page("וואטסאפ")
        view = v
        body = b
    }

    // Rebuilt on every return, e.g. after making a fresh backup inside WhatsApp.
    override fun onShow() = build()

    private fun card(title: String): LinearLayout {
        val c = a.card()
        c.addView(a.label(title, 18f, pal.text, bold = true))
        body.addView(c, lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        return c
    }

    private fun text(s: String, color: Int = pal.text2, size: Float = 15f) =
        a.label(s, size, color).apply { setPadding(0, a.dpi(6), 0, 0) }

    private fun buttonLp() = lp(MATCH, WRAP).apply { topMargin = a.dpi(10) }

    private fun build() {
        body.removeAllViews()
        val apps = WhatsApp.installs()
        if (apps.isEmpty()) {
            body.addView(text("לא נמצאו בטלפון קבצים של וואטסאפ.", pal.text, 17f))
            return
        }
        for (w in apps) {
            if (apps.size > 1) body.addView(a.label(w.name, 20f, pal.text, bold = true).apply {
                setPadding(0, a.dpi(16), 0, 0)
            })
            backupCard(w)
            mediaCard(w)
        }
    }

    private fun backupCard(w: WaApp) {
        val c = card("גיבוי הצ'אטים")
        c.addView(text(
            "וואטסאפ שומרת כל לילה גיבוי של כל הצ'אטים בזיכרון הטלפון. אם מוחקים את וואטסאפ, הגיבוי הזה נמחק איתה – " +
                "לכן כדאי לשמור ממנו עותק בארכיון."
        ))
        val status = text("בודק…", pal.text)
        c.addView(status)
        a.async({ WhatsApp.latestBackup(w) to WhatsApp.lastCopy(w, a.archive) }) { (latest, copy) ->
            status.text = (if (latest == null) "לא נמצא גיבוי בטלפון."
            else "הגיבוי האחרון בטלפון: ${fmtDateTime(latest.lastModified())} · ${fmtSize(latest.length())}") +
                "\n" + (if (copy == null) "עדיין לא נשמר עותק בארכיון." else "עותק אחרון בארכיון: ${copy.name}")
            if (latest == null) return@async
            c.addView(a.button("שמירת עותק בארכיון", pal, pal.accentFill) {
                if (a.busy()) return@button
                status.text = "מעתיק…"
                a.job("העתקת גיבוי וואטסאפ", { WhatsApp.copyBackup(w, a.archive) }) {
                    a.toast("העותק נשמר")
                    build()
                }
            }, buttonLp())
            c.addView(a.label("איך משחזרים?", 15f, pal.accent, bold = true).apply {
                setPadding(0, a.dpi(12), 0, 0)
                setOnClickListener { restoreHelp(w) }
            })
            c.addView(a.label("איך להקטין את הגיבוי לחשבון גוגל?", 15f, pal.accent, bold = true).apply {
                setPadding(0, a.dpi(10), 0, 0)
                setOnClickListener { driveHelp(w) }
            })
        }
    }

    private fun restoreHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle("שחזור מהעותק")
            .setMessage(
                "1. מתקינים את וואטסאפ, אבל עדיין לא פותחים אותה.\n" +
                    "2. מעתיקים את הקובץ שמתחיל ב-msgstore מהתיקייה\n${a.archive.waBackupDir.path}/${w.folder}/<תאריך>\n" +
                    "אל התיקייה\n${w.root.path}/Databases\n" +
                    "(אם שם הקובץ כולל תאריך, משנים אותו ל-msgstore.db.crypt עם אותו מספר בסוף.)\n" +
                    "3. פותחים את וואטסאפ ומאמתים את מספר הטלפון. וואטסאפ תציע לשחזר מהגיבוי."
            )
            .setPositiveButton("הבנתי", null).show()
    }

    private fun mediaCard(w: WaApp) {
        val c = card("תמונות וסרטונים מוואטסאפ")
        val status = text("סופר…", pal.text)
        c.addView(status)
        a.async({ WhatsApp.mediaItems(w, a.archive) }) { items ->
            val photos = items.filter { !it.video }
            val videos = items.filter { it.video }
            status.text = "תמונות: ${fmtCount(photos.size)} · ${fmtSize(photos.sumOf { it.size })}\n" +
                "סרטונים: ${fmtCount(videos.size)} · ${fmtSize(videos.sumOf { it.size })}"
        }
        c.addView(a.button("עיון ומחיקה", pal, pal.accentFill) { a.push(GalleryScreen(a, WaLibrary(a, w))) }, buttonLp())
        c.addView(a.button("לפי קבוצה", pal) { byGroup(w) }, buttonLp())
        c.addView(a.button("כפולים שכבר שמורים בארכיון", pal) { findCopies(w) }, buttonLp())
    }

    /** WhatsApp files that also sit in the archive (e.g. from Google Photos): the WhatsApp copy can go. */
    private fun findCopies(w: WaApp) {
        val wait = AlertDialog.Builder(a).setMessage("משווה את קובצי וואטסאפ לארכיון…").setCancelable(false).show()
        a.async({ runCatching { WhatsApp.archivedCopies(w, a.archive) } }) { r ->
            wait.dismiss()
            val copies = r.getOrElse { a.toast("שגיאה: ${it.message}"); return@async }
            if (copies.isEmpty()) {
                AlertDialog.Builder(a).setMessage("אין בתיקיית וואטסאפ קבצים שכבר שמורים בארכיון.")
                    .setPositiveButton("אישור", null).show()
                return@async
            }
            val bytes = copies.sumOf { it.size }
            AlertDialog.Builder(a).setTitle("כפולים")
                .setMessage(
                    "ל-${fmtCount(copies.size)} קבצים בתיקיית וואטסאפ (${fmtSize(bytes)}) התמונה שלהם כבר שמורה בארכיון.\n\n" +
                        "מחיקה שלהם מתיקיית וואטסאפ תפנה ${fmtSize(bytes)}, והם יישארו שמורים בארכיון. " +
                        "בצ'אט עצמו הם יופיעו מטושטשים."
                )
                .setPositiveButton("הצגה ומחיקה") { _, _ ->
                    a.push(GalleryScreen(a, ListLibrary("כפולים – בתיקיית וואטסאפ", copies, listOf(Src.WA_RECEIVED, Src.WA_SENT))))
                }
                .setNegativeButton("סגירה", null).show()
        }
    }

    /** Tagged chats with their counts; picking one opens its photos for browsing and deleting. */
    private fun byGroup(w: WaApp) {
        a.async({ a.archive.groups().values.groupingBy { it }.eachCount() }) { counts ->
            if (counts.isEmpty()) { tagHelp(w); return@async }
            val names = counts.entries.sortedByDescending { it.value }.map { it.key }
            val labels = names.map { "$it (${fmtCount(counts[it] ?: 0)})" } + "תיוג קבוצה נוספת…"
            AlertDialog.Builder(a).setTitle("לפי קבוצה")
                .setItems(labels.toTypedArray()) { _, i ->
                    if (i == names.size) tagHelp(w)
                    else a.push(GalleryScreen(a, WaLibrary(a, w), initialGroup = names[i]))
                }.show()
        }
    }

    /** The app can't see chats; exporting a chat to it once tells it which files belong to that chat. */
    private fun tagHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle("תיוג קבוצה")
            .setMessage(
                "כדי לדעת אילו תמונות שייכות לקבוצה, מייצאים אותה מוואטסאפ לכאן – פעם אחת לכל קבוצה. " +
                    "שום דבר לא מועתק; האפליקציה רק קוראת את שמות הקבצים.\n\n" +
                    "בוואטסאפ, בתוך הקבוצה: ⋮ ← עוד ← ייצוא צ'אט ← „כולל מדיה“ ← בוחרים „תיוג קבוצה בארכיון“."
            )
            .setPositiveButton("פתיחת וואטסאפ") { _, _ -> a.openApp(w.pkg) }
            .setNegativeButton("סגירה", null).show()
    }

    private fun driveHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle("הגיבוי לחשבון גוגל")
            .setMessage(
                "ההמלצה: להשאיר את הגיבוי לגוגל רק לצ'אטים, בלי סרטונים. כך הוא תופס מעט מקום, " +
                    "ואם הטלפון אובד – ההודעות לא הולכות לאיבוד.\n\n" +
                    "בוואטסאפ: ⋮ ← הגדרות ← צ'אטים ← גיבוי צ'אטים ← לכבות את „כולל סרטונים“. " +
                    "הגיבוי הבא יחליף את הקודם בחשבון גוגל ויפנה את המקום."
            )
            .setPositiveButton("פתיחת וואטסאפ") { _, _ -> a.openApp(w.pkg) }
            .setNegativeButton("סגירה", null).show()
    }
}
