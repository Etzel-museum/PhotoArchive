package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Step-by-step move from Google Photos: request a Takeout export, download the parts,
 * import them here, check that every part arrived, and only then delete from Google.
 */
class TakeoutScreen(a: MainActivity) : Screen(a) {
    override val view: View
    private val body: LinearLayout
    /** Bumped by every build(), so answers from an older build's background work are dropped. */
    private var gen = 0
    /** Steps 1–3 fold away once an import was done; this opens them again. */
    private var showSteps = false

    init {
        val (v, b) = a.page(tr("ייבוא מ-Google Photos", "Import from Google Photos"))
        view = v
        body = b
    }

    // Rebuilt on every return, e.g. after downloading a part in the browser.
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

    private fun openUrl(url: String) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            a.toast(tr("אין דפדפן בטלפון", "There is no browser on the phone"))
        }
    }

    private fun build() {
        body.removeAllViews()
        gen++
        if (!showSteps && a.getSharedPreferences("prefs", 0).getBoolean("takeoutUsed", false)) {
            body.addView(a.list().apply {
                addRow(a, a.row(
                    tr("ייצוא חדש מגוגל", "A new export from Google"), tr("שלבים 1–3: בקשה והורדה", "Steps 1–3: request and download"),
                    R.drawable.ic_cloud, pal.purple
                ) { showSteps = true; build() })
            }, lp(MATCH, WRAP))
        } else {
            body.addView(a.note(tr("הייבוא לא מוחק כלום מגוגל.", "Importing deletes nothing from Google.")))
            steps()
        }

        importCard()
        progressCard()
    }

    private fun steps() {
        card(tr("1. בקשת ייצוא", "1. Request an export")).apply {
            addView(text(
                tr("בדף של גוגל לוחצים „השלב הבא“ ובוחרים:\n" +
                    "• שליחת קישור להורדה באימייל\n" +
                    "• ייצוא פעם אחת\n" +
                    "• קובץ ‎.zip בגודל 2GB\n" +
                    "ואז „יצירת ייצוא“.",
                    "On Google's page, tap \"Next step\" and choose:\n" +
                        "• Send download link via email\n" +
                        "• Export once\n" +
                        "• .zip files of 2GB\n" +
                        "Then tap \"Create export\".")
            ))
            addView(text(
                tr("לא לבחור „הוספה ל-Drive“: הייצוא ייכנס לחשבון ויתפוס בו מקום.",
                    "Don't choose \"Add to Drive\": the export would take up space in your account."),
                pal.warn, 14f
            ))
            addView(a.button(tr("פתיחת Google Takeout", "Open Google Takeout"), pal, pal.accentFill) {
                openUrl("https://takeout.google.com/settings/takeout/custom/photos")
            }, buttonLp())
        }

        card(tr("2. המתנה למייל מגוגל", "2. Wait for Google's email")).apply {
            addView(text(tr("זה יכול לקחת מכמה שעות עד כמה ימים.", "It can take from a few hours to a few days.")))
        }

        card(tr("3. הורדת הקבצים", "3. Download the files")).apply {
            addView(text(
                tr("במייל לוחצים „הורדת הקבצים“ ומורידים את כל החלקים לטלפון. הקישורים בתוקף לכשבוע.\n\n" +
                    "אם אין מספיק מקום, מורידים ומייבאים חלק אחד בכל פעם.",
                    "In the email, tap \"Download your files\" and download all the parts to the phone. The links work for about a week.\n\n" +
                        "If there isn't enough space, download and import one part at a time.")
            ))
        }

    }

    private fun importCard() {
        val c = card(tr("4. ייבוא לארכיון", "4. Import to the archive"))
        val status = text(tr("מחפש קבצים בהורדות…", "Looking for files in Downloads…"), pal.text)
        c.addView(status)
        val g = gen
        a.async({ Takeout.findParts() }) { parts ->
            if (g != gen) return@async
            if (parts.isEmpty()) {
                status.text = tr("אין בהורדות קובצי takeout-….zip", "No takeout-….zip files in Downloads")
                c.addView(a.button(tr("חיפוש חוזר", "Look again"), pal) { build() }, buttonLp())
                return@async
            }
            status.text = parts.joinToString("\n") {
                tr("חלק ${it.number}", "Part ${it.number}") + " · ${Takeout.exportDate(it.exportId)} · ${fmtSize(it.file.length())}"
            }
            c.addView(a.button(tr("ייבוא", "Import") + " · ${fmtSize(parts.sumOf { it.file.length() })}", pal, pal.accentFill) {
                confirmImport(parts)
            }, buttonLp())
        }
    }

    private fun confirmImport(parts: List<Takeout.Part>) {
        AlertDialog.Builder(a)
            .setTitle(tr("לייבא לארכיון?", "Import to the archive?"))
            .setMessage(
                tr("קובצי ה-zip יימחקו מההורדות אחרי שיובאו במלואם. מומלץ לחבר את הטלפון למטען.",
                    "The zip files are deleted from Downloads once they are fully imported. Keep the phone charging.")
            )
            .setPositiveButton(tr("ייבוא", "Import")) { _, _ -> runImport(parts) }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    private fun runImport(parts: List<Takeout.Part>) {
        if (a.busy()) return
        val p = a.Progress(tr("ייבוא מ-Google Photos", "Importing from Google Photos"))
        val cancel = p.cancel
        a.job(tr("ייבוא מ-Google Photos", "Google Photos import"), {
            Takeout.import(a.archive, parts, { what, done, total -> p.update(what, done, total) }, { cancel.get() })
        }, p) { r ->
            if (r.done.isNotEmpty()) a.getSharedPreferences("prefs", 0).edit().putBoolean("takeoutUsed", true).apply()
            a.rescan(r.done.map { it.file.path })
            val lines = mutableListOf(tr("${nItems(r.items)} יובאו · ${fmtSize(r.bytes)}", "${nItems(r.items)} imported · ${fmtSize(r.bytes)}"))
            if (r.dups > 0) lines += tr("${nItems(r.dups)} כפולים לא יובאו", "${nItems(r.dups)} skipped as duplicates")
            if (r.dated > 0) lines += tr("תאריכים שתוקנו: ${fmtCount(r.dated)}", "Dates corrected: ${fmtCount(r.dated)}")
            if (r.failed > 0) lines += tr("${nItems(r.failed)} לא יובאו בגלל שגיאה", "${nItems(r.failed)} not imported because of an error")
            if (r.skipped > 0) lines += tr("${nFiles(r.skipped)} לא זוהו כתמונה או סרטון ולא יובאו", "${nFiles(r.skipped)} not recognized as photos or videos, not imported")
            if (r.done.isNotEmpty()) lines += tr("חלקים שיובאו ונמחקו מההורדות: ", "Parts imported and deleted from Downloads: ") + r.done.joinToString(", ") { it.number.toString() }
            if (r.problems.isNotEmpty()) lines += "\n" + r.problems.joinToString("\n")
            if (cancel.get()) lines += tr("\nהייבוא נעצר. מה שכבר יובא לא ייובא שוב.", "\nThe import was stopped. What was already imported won't be imported again.")
            AlertDialog.Builder(a).setTitle(tr("הייבוא הסתיים", "Import complete")).setMessage(lines.joinToString("\n"))
                .setPositiveButton(OK, null).show()
            build()
        }
    }

    /** Per export: which parts are in, which are missing, and – when all are in – how to delete from Google. */
    private fun progressCard() {
        val g = gen
        a.async({
            val all = Takeout.stateOf(a.archive).exports.toList().sortedByDescending { it.first }
            // Deleting from Google is only offered once everything that came from there is also outside the phone.
            all to if (all.any { it.second.complete }) Backup.waitingFromGoogle(a.archive, BackupConfig(a)) else 0
        }) { (exports, waiting) ->
            if (g != gen) return@async
            if (exports.isNotEmpty()) a.getSharedPreferences("prefs", 0).edit().putBoolean("takeoutUsed", true).apply()
            for ((id, e) in exports) {
                val c = card(tr("5. בדיקת הייבוא", "5. Check the import") + " · ${Takeout.exportDate(id)}")
                c.addView(text(
                    tr("${nItems(e.items)} יובאו", "${nItems(e.items)} imported") + " · ${fmtSize(e.bytes)}" +
                        (if (e.dups > 0) tr(" · ${fmtCount(e.dups)} כפולים", " · ${fmtCount(e.dups)} duplicates") else "") +
                        tr("\nחלקים: ", "\nParts: ") + (if (e.parts.isEmpty()) "0" else e.parts.joinToString(", ")),
                    pal.text
                ))
                val check = when {
                    e.total == 0 -> tr("כמה קבצים יש במייל מגוגל? לפי המספר בודקים שלא חסר חלק.", "How many files are in Google's email? The number shows whether a part is missing.")
                    e.complete -> tr("✓ כל ${e.total} החלקים יובאו", "✓ All ${e.total} parts were imported")
                    else -> tr("חסרים חלקים: ${e.missing.joinToString(", ")}. מורידים אותם מהמייל ומייבאים.", "Missing parts: ${e.missing.joinToString(", ")}. Download them from the email and import them.")
                }
                c.addView(text(check, pal.text))
                c.addView(a.button(if (e.total == 0) tr("הזנת מספר הקבצים", "Enter the number of files") else tr("שינוי מספר הקבצים", "Change the number of files"), pal) {
                    askTotal(id, e)
                }, buttonLp())
                if (e.unknown.isNotEmpty()) unknownNote(c, id, e)
                else if (e.complete) deleteCard(waiting)
            }
        }
    }

    /** Files of the export that aren't in the archive: nothing may be deleted from Google before they are kept elsewhere. */
    private fun unknownNote(c: LinearLayout, id: String, e: Takeout.Export) {
        c.addView(text(
            tr("${nFiles(e.unknown.values.sum())} לא זוהו כתמונה או סרטון ולא יובאו (חלקים: ${e.unknown.keys.joinToString(", ")}). " +
                "קובצי ה-zip נשארו בהורדות. לפני שמוחקים מגוגל, צריך להעתיק אותם למחשב או לכונן.",
                "${nFiles(e.unknown.values.sum())} not recognized as photos or videos, not imported (parts: ${e.unknown.keys.joinToString(", ")}). " +
                    "The zip files are still in Downloads. Copy them to a PC or a drive before deleting from Google."),
            pal.warn
        ))
        c.addView(a.button(tr("הקבצים כבר שמורים", "The files are already saved"), pal) {
            AlertDialog.Builder(a).setTitle(tr("הקבצים שמורים?", "Are the files saved?"))
                .setMessage(tr(
                    "ממשיכים רק אם קובצי ה-zip של חלקים ${e.unknown.keys.joinToString(", ")} כבר נמצאים במחשב או בכונן.",
                    "Continue only if the zip files of parts ${e.unknown.keys.joinToString(", ")} are already on a PC or a drive."
                ))
                .setPositiveButton(tr("הם שמורים", "They are saved")) { _, _ ->
                    a.async({
                        val st = Takeout.stateOf(a.archive)
                        st.export(id).unknown.clear()
                        st.save()
                    }) { build() }
                }
                .setNegativeButton(CANCEL, null).show()
        }, buttonLp())
    }

    private fun askTotal(id: String, e: Takeout.Export) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            if (e.total > 0) setText(e.total.toString())
        }
        AlertDialog.Builder(a)
            .setTitle(tr("מספר הקבצים במייל", "Number of files in the email"))
            .setMessage(tr("המספר הכולל מופיע במייל, למשל „1 מתוך 9“.", "The total appears in the email, for example \"1 of 9\"."))
            .setView(a.dialogBody(input))
            .setPositiveButton(tr("שמירה", "Save")) { _, _ ->
                val n = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                a.async({
                    val st = Takeout.stateOf(a.archive)
                    st.export(id).total = n
                    st.save()
                }) { build() }
            }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    /** The "show it anyway" of [deleteCard] was tapped. */
    private var deleteAnyway = false

    /** [waiting]: how many photos that came from Google are in no backup yet. */
    private fun deleteCard(waiting: Int) {
        val c = card(tr("6. מחיקה מ-Google Photos", "6. Delete from Google Photos"))
        if (waiting > 0) {
            c.addView(text(
                tr("${nItems(waiting)} שיובאו מגוגל עוד לא גובו למחשב או לכונן. אם מוחקים עכשיו, הם יישארו רק בטלפון.",
                    "${nItems(waiting)} imported from Google aren't backed up to a PC or a drive yet. If you delete now, they will be only on the phone."),
                pal.warn
            ))
            c.addView(a.button(tr("גיבוי", "Backup"), pal, pal.accentFill) { a.push(BackupScreen(a)) }, buttonLp())
            if (!deleteAnyway) {
                c.addView(a.label(tr("איך מוחקים", "How to delete"), 15f, pal.accent, bold = true).apply {
                    setPadding(0, a.dpi(12), 0, 0)
                    setOnClickListener { deleteAnyway = true; build() }
                })
                return
            }
        }
        c.addView(text(
            (if (waiting > 0) "" else tr("✓ כל מה שיובא מגוגל מגובה\n\n", "✓ Everything imported from Google is backed up\n\n")) +
                tr("לפני המחיקה:\n" +
                    "• מריצים בדיקה מלאה: גיבוי ← בדיקת הגיבוי.\n" +
                    "• תמונות שנוספו אחרי הייצוא לא נכללות בו. מוודאים שגם הן בארכיון ומגובות.\n" +
                    "• מכבים את הגיבוי באפליקציית Google Photos, בכל המכשירים.",
                    "Before deleting:\n" +
                        "• Run a full check: Backup → Check the backup.\n" +
                        "• Photos added after the export aren't in it. Make sure they are in the archive and backed up too.\n" +
                        "• Turn off backup in the Google Photos app, on all your devices."),
            pal.text
        ))
        c.addView(text(
            tr("מוחקים במחשב, באתר photos.google.com, ולא באפליקציה:\n" +
                "1. מחפשים שנה, למשל 2018.\n" +
                "2. מסמנים את התמונה הראשונה, גוללים לסוף, ולוחצים על האחרונה כשמקש Shift לחוץ.\n" +
                "3. מוחקים, וממשיכים לשנה הבאה.\n\n" +
                "התמונות נשארות באשפה של גוגל עד 30 יום, ועד אז אפשר לשחזר אותן. המקום בחשבון מתפנה כשהן נמחקות מהאשפה.",
                "Delete on a PC, on the photos.google.com website, not in the app:\n" +
                    "1. Search for a year, for example 2018.\n" +
                    "2. Select the first photo, scroll to the end, and click the last one while holding Shift.\n" +
                    "3. Delete, and go on to the next year.\n\n" +
                    "Photos stay in Google's trash for up to 30 days and can be restored until then. The space is freed when they are deleted from the trash.")
        ))
        c.addView(a.button(tr("פתיחת Google Photos", "Open Google Photos"), pal) { openUrl("https://photos.google.com") }, buttonLp())
    }
}
