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
    private val cfg = BackupConfig(a)

    init {
        val (v, b) = a.page(tr("וואטסאפ", "WhatsApp"))
        view = v
        body = b
    }

    // Rebuilt on every return, e.g. after making a fresh backup inside WhatsApp.
    override fun onShow() = build()

    /** A heading and a list under it. */
    private fun part(title: String): LinearLayout {
        body.addView(a.heading(title))
        val c = a.list()
        body.addView(c, lp(MATCH, WRAP))
        return c
    }

    /** The first part of a list: text and a button, with inner margins. */
    private fun top(c: LinearLayout): LinearLayout = a.vbox().apply {
        setPadding(a.dpi(16), a.dpi(10), a.dpi(16), a.dpi(14))
        c.addRow(a, this)
    }

    private fun text(s: String, color: Int = pal.text2, size: Float = 15f) =
        a.label(s, size, color).apply { setPadding(0, a.dpi(6), 0, 0) }

    private fun buttonLp() = lp(MATCH, WRAP).apply { topMargin = a.dpi(10) }

    private fun build() {
        body.removeAllViews()
        val apps = WhatsApp.installs()
        if (apps.isEmpty()) {
            body.addView(text(tr("אין בטלפון קבצים של וואטסאפ", "No WhatsApp files on the phone"), pal.text2, 17f))
            return
        }
        for (w in apps) {
            if (apps.size > 1) body.addView(a.label(w.name, 20f, pal.text, bold = true).apply {
                setPadding(0, a.dpi(16), 0, 0)
            })
            backupCard(w)
            mediaCard(w)
            copyCard(w, last = w === apps.last())
        }
        body.addView(a.heading(tr("עזרה", "Help")))
        body.addView(a.list().apply {
            addRow(a, a.row(tr("עזרה בנושא וואטסאפ", "WhatsApp help")) { a.push(HelpTopicScreen(a, Topic.WHATSAPP)) })
        }, lp(MATCH, WRAP))
    }

    /** A copy in the archive: WhatsApp keeps its files, so the chats stay whole, and deleting a chat loses nothing. */
    private fun copyCard(w: WaApp, last: Boolean) {
        val c = part(tr("העתקה לארכיון", "Copy to archive"))
        val t = top(c)
        val status = text(tr("בודק…", "Checking…"), pal.text)
        t.addView(status)
        a.async({ WhatsApp.mediaItems(w, a.archive) to WhatsApp.notCopied(w, a.archive, null, fresh = false) }) { (all, left) ->
            status.text = if (left.isEmpty()) tr("✓ הכול הועתק לארכיון · ${nItems(all.size)}", "✓ Everything is copied to the archive · ${nItems(all.size)}")
            else tr("${nItems(left.size)} עוד לא הועתקו", "${nItems(left.size)} not copied yet") + " · ${fmtSize(left.sumOf { it.size })}"
        }
        t.addView(a.button(tr("העתקה לארכיון", "Copy to archive"), pal, pal.accentFill) {
            if (a.busy()) return@button
            pickScope(tr("מה להעתיק?", "What to copy?"), {}) { groups -> confirmCopy(w, groups) }
        }, buttonLp())
        t.addView(text(tr(
            "העותק נשאר בארכיון גם אם הצ'אט נמחק, ותופס מקום נוסף בטלפון.",
            "The copy stays in the archive even if the chat is deleted, and takes up extra space on the phone."
        ), pal.muted, 13f))
        // One switch for all of WhatsApp, also with two WhatsApps on the phone.
        if (last) autoCopyRow(c)
    }

    /** All of WhatsApp (null) or chosen tagged groups. Without tagged groups it is simply all. */
    private fun pickScope(title: String, onCancel: () -> Unit, onPick: (Set<String>?) -> Unit) {
        val names = a.archive.groups().values.toSortedSet().toList()
        if (names.isEmpty()) { onPick(null); return }
        AlertDialog.Builder(a).setTitle(title)
            .setItems(arrayOf(tr("כל התמונות והסרטונים", "All photos and videos"), tr("קבוצות נבחרות", "Chosen groups"))) { _, i ->
                if (i == 0) { onPick(null); return@setItems }
                val checked = BooleanArray(names.size)
                AlertDialog.Builder(a).setTitle(tr("בחירת קבוצות", "Choose groups"))
                    .setMultiChoiceItems(names.toTypedArray(), checked) { _, j, on -> checked[j] = on }
                    .setPositiveButton(OK) { _, _ ->
                        val chosen = names.filterIndexed { j, _ -> checked[j] }.toSet()
                        if (chosen.isEmpty()) onCancel() else onPick(chosen)
                    }
                    .setNegativeButton(CANCEL) { _, _ -> onCancel() }
                    .setOnCancelListener { onCancel() }
                    .show()
            }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun confirmCopy(w: WaApp, groups: Set<String>?) {
        a.waiting(tr("בודק…", "Checking…"), { WhatsApp.notCopied(w, a.archive, groups) }) { todo ->
            if (todo.isEmpty()) {
                AlertDialog.Builder(a).setMessage(tr("הכול כבר הועתק לארכיון", "Everything is already copied to the archive")).setPositiveButton(OK, null).show()
                return@waiting
            }
            val bytes = todo.sumOf { it.size }
            val free = a.archive.root.usableSpace
            var msg = tr("${nItems(todo.size)} · ${fmtSize(bytes)}\nפנוי בטלפון: ${fmtSize(free)}",
                "${nItems(todo.size)} · ${fmtSize(bytes)}\nFree on the phone: ${fmtSize(free)}")
            if (bytes + 500L * 1024 * 1024 > free) msg += tr(
                "\n\nאין מספיק מקום לכל הפריטים. ההעתקה תיעצר כשיישארו 500MB פנויים.",
                "\n\nNot enough space for everything. Copying stops when 500MB are left."
            )
            AlertDialog.Builder(a).setTitle(tr("להעתיק לארכיון?", "Copy to the archive?")).setMessage(msg)
                .setPositiveButton(tr("העתקה", "Copy")) { _, _ -> runCopy(w, groups) }
                .setNegativeButton(CANCEL, null).show()
        }
    }

    private fun runCopy(w: WaApp, groups: Set<String>?) {
        if (a.busy()) return
        val p = a.Progress(tr("העתקה לארכיון", "Copying to the archive"))
        a.job(tr("העתקה לארכיון", "Copy to archive"), {
            WhatsApp.copyToArchive(w, a.archive, groups, { d, t -> p.update(tr("הועתקו", "Copied"), d, t) }, { p.cancel.get() })
        }, p) { r ->
            val lines = mutableListOf(tr("${nItems(r.copied)} הועתקו · ${fmtSize(r.bytes)}", "${nItems(r.copied)} copied · ${fmtSize(r.bytes)}"))
            if (r.already > 0) lines += tr("${nItems(r.already)} כבר היו בארכיון", "${nItems(r.already)} already in the archive")
            if (r.failed > 0) lines += tr("${nItems(r.failed)} לא הועתקו בגלל שגיאה", "${nItems(r.failed)} not copied because of an error")
            if (r.noSpace) lines += tr("\nההעתקה נעצרה כי אין מספיק מקום בטלפון.", "\nCopying stopped: not enough space on the phone.")
            else if (r.left > 0) lines += tr("\nההעתקה נעצרה לפני הסוף. בפעם הבאה היא תמשיך מאותה נקודה.", "\nStopped before the end. Next time it goes on from the same point.")
            AlertDialog.Builder(a).setTitle(tr("ההעתקה הסתיימה", "Copy complete")).setMessage(lines.joinToString("\n"))
                .setPositiveButton(OK, null).show()
            build()
        }
    }

    private fun autoCopyRow(c: LinearLayout) {
        lateinit var row: SwitchRow
        fun refresh() {
            row.on = cfg.waCopyMode > 0
            row.sub = when (cfg.waCopyMode) {
                0 -> tr("תמונות וסרטונים חדשים, בזמן טעינה", "New photos and videos, while charging")
                1 -> tr("קבוצות: ", "Groups: ") + cfg.waCopyGroups.sorted().joinToString(", ")
                else -> tr("כל התמונות והסרטונים, בזמן טעינה", "All photos and videos, while charging")
            }
        }
        row = SwitchRow(a, tr("העתקה אוטומטית", "Copy automatically"), null, cfg.waCopyMode > 0) { on ->
            if (!on) {
                cfg.waCopyMode = 0
                AutoWork.schedule(a)
                refresh()
            } else pickScope(tr("מה להעתיק אוטומטית?", "What to copy automatically?"), { refresh() }) { groups ->
                cfg.waCopyGroups = groups ?: emptySet()
                cfg.waCopyMode = if (groups == null) 2 else 1
                AutoWork.schedule(a)
                refresh()
            }
        }
        c.addRow(a, row)
        refresh()
    }

    private fun backupCard(w: WaApp) {
        val c = part(tr("גיבוי צ'אטים", "Chat backup"))
        val t = top(c)
        val status = text(tr("בודק…", "Checking…"), pal.text)
        t.addView(status)
        c.addRow(a, SwitchRow(
            a, tr("שמירה אוטומטית", "Save automatically"),
            tr("כל גיבוי חדש של וואטסאפ, בזמן טעינה", "Every new WhatsApp backup, while charging"), cfg.waChatAuto
        ) {
            cfg.waChatAuto = it
            AutoWork.schedule(a)
        })
        c.addRow(a, a.row(tr("שחזור מעותק", "Restore from a copy")) { restoreHelp(w) })
        c.addRow(a, a.row(tr("הקטנת הגיבוי לחשבון גוגל", "Smaller backup in your Google account")) { driveHelp(w) })
        a.async({ WhatsApp.latestBackup(w) to WhatsApp.lastCopy(w, a.archive) }) { (latest, copy) ->
            status.text = (if (copy == null) tr("אין עותק בארכיון", "No copy in the archive")
            else tr("עותק אחרון: ${copyLabel(copy.name)}", "Last copy: ${copyLabel(copy.name)}")) +
                "\n" + (if (latest == null) tr("אין בטלפון גיבוי מלא של וואטסאפ", "No full WhatsApp backup on the phone")
                else tr("הגיבוי של וואטסאפ: ${fmtWhen(latest.time)} · ${fmtSize(latest.size)}", "WhatsApp's backup: ${fmtWhen(latest.time)} · ${fmtSize(latest.size)}"))
            if (latest == null) return@async
            t.addView(a.button(tr("שמירת עותק בארכיון", "Save a copy in the archive"), pal, pal.accentFill) {
                if (a.busy()) return@button
                val p = a.Progress(tr("שמירת גיבוי הצ'אטים", "Saving the chat backup"), canStop = false)
                p.update(tr("מעתיק ובודק", "Copying and checking") + " · ${fmtSize(latest.size)}", 0, 0)
                a.job(tr("שמירת גיבוי הצ'אטים", "Chat backup copy"), { WhatsApp.copyBackup(w, a.archive) }, p) {
                    a.toast(tr("העותק נשמר", "The copy was saved"))
                    build()
                }
            }, buttonLp())
        }
    }

    /** "2026-12-15_02-00" -> "15.12.2026 02:00"; copies from older versions are named by date only. */
    private fun copyLabel(name: String): String {
        val m = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:_(\\d{2})-(\\d{2}))?").matchEntire(name) ?: return name
        val (y, mo, d, h, mi) = m.destructured
        return "${d.toInt()}.${mo.toInt()}.$y" + if (h.isEmpty()) "" else ", $h:$mi"
    }

    private fun restoreHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle(tr("שחזור מעותק", "Restore from a copy"))
            .setMessage(
                tr("1. מתקינים את וואטסאפ ועוד לא פותחים אותה.\n" +
                    "2. מעתיקים את הקבצים שמתחילים ב-msgstore מהתיקייה\n${a.archive.waBackupDir.path}/${w.folder}/<תאריך>\n" +
                    "אל התיקייה\n${w.root.path}/Databases\n" +
                    "3. אם בשם הקובץ יש תאריך ואין בו המילה increment, משנים אותו ל-msgstore.db.crypt עם אותו מספר בסוף.\n" +
                    "4. פותחים את וואטסאפ, מאמתים את מספר הטלפון ומאשרים את השחזור.\n\n" +
                    "אם הגיבוי בוואטסאפ מוצפן מקצה לקצה, צריך גם את הסיסמה או המפתח שלו.",
                    "1. Install WhatsApp and don't open it yet.\n" +
                        "2. Copy the files that start with msgstore from the folder\n${a.archive.waBackupDir.path}/${w.folder}/<date>\n" +
                        "to the folder\n${w.root.path}/Databases\n" +
                        "3. If a file name has a date and doesn't have the word increment, rename it to msgstore.db.crypt with the same number at the end.\n" +
                        "4. Open WhatsApp, verify your phone number and accept the restore.\n\n" +
                        "If WhatsApp's backup is end-to-end encrypted, you also need its password or key.")
            )
            .setPositiveButton(CLOSE, null).show()
    }

    private fun mediaCard(w: WaApp) {
        val c = part(tr("תמונות וסרטונים", "Photos & videos"))
        val browse = a.row(tr("הצגה ומחיקה", "View and delete"), tr("סופר…", "Counting…")) { a.push(GalleryScreen(a, WaLibrary(a, w))) }
        c.addRow(a, browse)
        c.addRow(a, a.row(tr("לפי קבוצה", "By group")) { byGroup(w) })
        c.addRow(a, a.row(tr("קבצים שכבר בארכיון", "Files already in the archive"), tr("פינוי מקום בלי לאבד תמונות", "Free up space without losing photos")) { findCopies(w) })
        a.async({ WhatsApp.mediaItems(w, a.archive) }) { items ->
            val photos = items.filter { !it.video }
            val videos = items.filter { it.video }
            browse.sub = tr("${fmtCount(photos.size)} תמונות · ", "${fmtCount(photos.size)} photos · ") + fmtSize(photos.sumOf { it.size }) + "\n" +
                tr("${fmtCount(videos.size)} סרטונים · ", "${fmtCount(videos.size)} videos · ") + fmtSize(videos.sumOf { it.size })
        }
    }

    /** WhatsApp files that also sit in the archive (e.g. from Google Photos): the WhatsApp copy can go. */
    private fun findCopies(w: WaApp) {
        a.waiting(tr("משווה לארכיון…", "Comparing with the archive…"), { WhatsApp.archivedCopies(w, a.archive) }) { copies ->
            if (copies.isEmpty()) {
                AlertDialog.Builder(a).setMessage(tr("אין בוואטסאפ קבצים שכבר נמצאים בארכיון", "No WhatsApp files are already in the archive"))
                    .setPositiveButton(OK, null).show()
                return@waiting
            }
            val bytes = copies.sumOf { it.size }
            AlertDialog.Builder(a).setTitle(tr("קבצים שכבר בארכיון", "Files already in the archive"))
                .setMessage(
                    tr("${nFiles(copies.size)} של וואטסאפ (${fmtSize(bytes)}) נמצאים גם בארכיון. אם מוחקים אותם מוואטסאפ, " +
                        "הם נשארים בארכיון ומופיעים מטושטשים בצ'אט.",
                        "${nFiles(copies.size)} of WhatsApp (${fmtSize(bytes)}) also in the archive. If you delete them from WhatsApp, " +
                            "they stay in the archive and look blurred in the chat.")
                )
                .setPositiveButton(tr("הצגה", "View")) { _, _ ->
                    a.push(GalleryScreen(a, ListLibrary(tr("קבצים שכבר בארכיון", "Files already in the archive"), copies, listOf(Src.WA_RECEIVED, Src.WA_SENT))))
                }
                .setNegativeButton(CLOSE, null).show()
        }
    }

    /** Tagged chats with their counts; picking one opens its photos for browsing and deleting. */
    private fun byGroup(w: WaApp) {
        a.async({ a.archive.groups().values.groupingBy { it }.eachCount() }) { counts ->
            if (counts.isEmpty()) { tagHelp(w); return@async }
            val names = counts.entries.sortedByDescending { it.value }.map { it.key }
            val labels = names.map { "$it (${fmtCount(counts[it] ?: 0)})" } + tr("תיוג קבוצה נוספת", "Tag another group")
            AlertDialog.Builder(a).setTitle(tr("לפי קבוצה", "By group"))
                .setItems(labels.toTypedArray()) { _, i ->
                    if (i == names.size) tagHelp(w)
                    else a.push(GalleryScreen(a, WaLibrary(a, w), initialGroup = names[i]))
                }.show()
        }
    }

    /** The app can't see chats; exporting a chat to it once tells it which files belong to that chat. */
    private fun tagHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle(tr("תיוג קבוצה", "Tag a group"))
            .setMessage(
                tr("בוואטסאפ, בתוך הקבוצה:\n⋮ ← עוד ← ייצוא צ'אט ← „כולל מדיה“ ← „תיוג קבוצה בארכיון“\n\n" +
                    "עושים את זה פעם אחת לכל קבוצה. הקבצים לא מועתקים.",
                    "In WhatsApp, inside the group:\n⋮ → More → Export chat → \"Include media\" → \"תיוג קבוצה בארכיון\"\n\n" +
                        "Do this once for each group. The files aren't copied.")
            )
            .setPositiveButton(tr("פתיחת וואטסאפ", "Open WhatsApp")) { _, _ -> a.openApp(w.pkg) }
            .setNegativeButton(CLOSE, null).show()
    }

    private fun driveHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle(tr("הגיבוי לחשבון גוגל", "Google account backup"))
            .setMessage(
                tr("בוואטסאפ: ⋮ ← הגדרות ← צ'אטים ← גיבוי צ'אטים, ומכבים את „כולל סרטונים“.\n\n" +
                    "הצ'אטים ימשיכו להישמר בגוגל. הגיבוי הבא יחליף את הקודם ויפנה את המקום.",
                    "In WhatsApp: ⋮ → Settings → Chats → Chat backup, and turn off \"Include videos\".\n\n" +
                        "Your chats are still saved to Google. The next backup replaces the previous one and frees the space.")
            )
            .setPositiveButton(tr("פתיחת וואטסאפ", "Open WhatsApp")) { _, _ -> a.openApp(w.pkg) }
            .setNegativeButton(CLOSE, null).show()
    }
}
