package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File

/** Backs up to the PC and shows how it went; also for the button of the simple mode. [after]: the screen shows the new state. */
fun backupToPc(a: MainActivity, after: () -> Unit) {
    val cfg = BackupConfig(a)
    if (a.busy()) return
    val p = a.Progress(tr("גיבוי למחשב", "PC backup"), canHide = true)
    a.job(tr("גיבוי למחשב", "PC backup"), {
        p.update(tr("מתחבר למחשב", "Connecting to the PC"), 0, 0)
        SmbTarget.openSaved(a, cfg).use { t ->
            val owner = Backup.checkOwner(t, cfg.name, cfg)
            if (owner == Backup.Owner.OTHER_PHONE) {
                error(tr(
                    "במחשב כבר יש גיבוי בשם „${cfg.name}“ מטלפון אחר. אפשר לבחור שם אחר ב„פרטי החיבור“.",
                    "The PC already has a backup named \"${cfg.name}\" from another phone. Choose another name in \"Connection details\"."
                ))
            }
            p.update(tr("מחפש פריטים חדשים", "Looking for new items"), 0, 0)
            val key = Backup.destKey(a.archive, t, cfg.name, owner, "pc")
            cfg.pcDest = key
            val r = Backup.run(a.archive, cfg, t, key, { d, n -> p.update(tr("גובו", "Backed up"), d, n) }, { p.cancel.get() })
            if (r.left == 0) {
                Backup.record(cfg, r, disk = false)
                if (cfg.deleteMode != 0) p.update(tr("מפנה מקום בטלפון", "Freeing up space on the phone"), 0, 0)
                Backup.autoDelete(a.archive, cfg, t, key, r) { p.cancel.get() }
            } else {
                cfg.lastError = r.stopReason
            }
            r
        }
    }, p) { r -> showBackupResult(a, r, after) }
}

private fun showBackupResult(a: MainActivity, r: Backup.Result, after: () -> Unit) {
    a.rescan(r.deletedPaths)
    val lines = mutableListOf(tr("${nItems(r.copied)} גובו · ${fmtSize(r.bytes)}", "${nItems(r.copied)} backed up · ${fmtSize(r.bytes)}"))
    if (r.failed > 0) lines += "${r.failedText()}. " + tr("ייכללו בגיבוי הבא.", "Included in the next backup.")
    if (r.left > 0) lines += tr("נשארו: ${nItems(r.left)}", "Left: ${nItems(r.left)}")
    r.stopReason?.let { lines += "\n$it" }
    if (r.tooBig > 0) lines += "\n" + tr(
        "${nFiles(r.tooBig)} מעל 4GB לא הועתקו, כי הכונן בפורמט FAT32. אפשר לגבות אותם למחשב, " +
            "או לפרמט את הכונן ל-exFAT (הפרמוט מוחק את כל מה שעל הכונן).",
        "${nFiles(r.tooBig)} over 4GB not copied, because the drive is formatted as FAT32. Back them up to the PC, " +
            "or format the drive as exFAT (formatting erases everything on the drive)."
    )
    if (r.copied == 0 && r.failed == 0 && r.left == 0 && r.tooBig == 0) lines[0] = tr("אין פריטים חדשים. הכול כבר מגובה.", "No new items. Everything is already backed up.")
    if (r.deleted > 0) lines += tr(
        "${nItems(r.deleted)} נמחקו מהטלפון ונשארו בגיבוי · ${fmtSize(r.freed)}",
        "${nItems(r.deleted)} deleted from the phone and kept in the backup · ${fmtSize(r.freed)}"
    )
    val title = when {
        r.left > 0 -> tr("הגיבוי לא הושלם", "The backup isn't complete")
        r.failed + r.tooBig > 0 -> tr("הגיבוי הסתיים, חלק מהקבצים לא הועתקו", "Backup finished, some files weren't copied")
        else -> tr("הגיבוי הסתיים", "Backup complete")
    }
    AlertDialog.Builder(a).setTitle(title).setMessage(lines.joinToString("\n"))
        .setPositiveButton(OK, null).show()
    after()
}

/** Backup to the home PC (automatic) and to a disk plugged into the phone; deleting what is backed up. */
class BackupScreen(a: MainActivity) : Screen(a) {
    private val cfg = BackupConfig(a)
    override val view: View
    private val body: LinearLayout

    init {
        val (v, b) = a.page(tr("גיבוי", "Backup"))
        view = v
        body = b
    }

    override fun onShow() = build()

    private fun text(s: String, color: Int = pal.text2, size: Float = 15f) =
        a.label(s, size, color).apply { setPadding(0, a.dpi(6), 0, 0) }

    private fun buttonLp() = lp(MATCH, WRAP).apply { topMargin = a.dpi(12) }

    /** A list whose first part is text and a button, with the usual inner margins. */
    private fun top(): LinearLayout = a.vbox().apply { setPadding(a.dpi(16), a.dpi(14), a.dpi(16), a.dpi(16)) }

    private fun head(icon: Int, tint: Tint, title: String, sub: String): View = a.hbox().apply {
        addView(a.tile(icon, tint, 44), lp(a.dpi(44), a.dpi(44)).apply { marginEnd = a.dpi(14) })
        addView(a.vbox().apply {
            addView(a.label(title, 18f, pal.text, bold = true))
            addView(a.label(sub, 14f, pal.text2))
        }, lp(0, WRAP, 1f))
    }

    private fun build() {
        body.removeAllViews()
        a.hiddenJobCard()?.let { body.addView(it, lp(MATCH, WRAP).apply { bottomMargin = a.dpi(12) }) }
        pcCard()
        sources()
        diskCard()
        deleteCard()
        body.addView(a.heading(tr("עזרה", "Help")))
        body.addView(a.list().apply {
            addRow(a, a.row(tr("איך הגיבוי עובד", "How backup works")) { a.push(HelpTopicScreen(a, Topic.PC)) })
            addRow(a, a.row(tr("גיבוי בלי WiFi", "Backing up without WiFi"), tr("בנקודה חמה או בכבל USB", "Through a hotspot or a USB cable")) {
                a.push(HelpTopicScreen(a, Topic.NO_WIFI))
            })
        }, lp(MATCH, WRAP))
    }

    // ---- PC ----

    private fun pcCard() {
        val c = a.list()
        body.addView(c, lp(MATCH, WRAP))
        val t = top()
        c.addRow(a, t)
        if (!cfg.pcReady) {
            t.addView(head(R.drawable.ic_laptop, pal.blue, tr("גיבוי למחשב", "PC backup"), tr("לא מוגדר", "Not set up")))
            t.addView(text(tr(
                "התמונות מועתקות לתיקייה משותפת במחשב בבית, בלי אינטרנט.",
                "Your photos are copied to a shared folder on your PC at home, without the internet."
            )).apply { setPadding(0, a.dpi(12), 0, 0) })
            t.addView(a.button(tr("חיבור למחשב", "Connect to a PC"), pal, pal.accentFill) { a.push(BackupSetupScreen(a)) }, buttonLp())
            return
        }
        t.addView(head(
            R.drawable.ic_laptop, pal.blue, tr("גיבוי למחשב", "PC backup"),
            if (cfg.lastPc == 0L) tr("עוד לא גובה", "Not backed up yet")
            else tr("גיבוי אחרון: ${fmtWhen(cfg.lastPc)}", "Last backup: ${fmtWhen(cfg.lastPc)}")
        ))
        val count = text(tr("בודק…", "Checking…"), pal.text2, 16f).apply { setPadding(0, a.dpi(12), 0, 0) }
        t.addView(count)
        cfg.lastError?.let { t.addView(text(it, pal.warn, 14f)) }
        a.async({
            val key = cfg.pcDest
            val all = Backup.items(a.archive, cfg)
            all.size to if (key.isEmpty()) 0 else Backup.log(a.archive, key).let { log -> all.count { log.remote(it.file, it.size) != null } }
        }) { (n, done) ->
            count.text = if (n == 0) tr("אין פריטים לגיבוי", "Nothing to back up")
            else if (done >= n) tr("✓ הכול מגובה · ${nItems(n)}", "✓ Everything is backed up · ${nItems(n)}")
            else tr("${nItems(n - done)} עוד לא גובו · מגובים ${fmtCount(done)}", "${nItems(n - done)} not backed up yet · ${fmtCount(done)} backed up")
            count.setTextColor(if (done >= n) pal.good.fg else pal.text)
        }
        t.addView(a.button(tr("גיבוי עכשיו", "Back up now"), pal, pal.accentFill) { runPc() }, buttonLp())
        c.addRow(a, a.row(
            tr("בדיקת הגיבוי", "Check the backup"),
            cfg.lastCheck?.let { tr("בדיקה מלאה אחרונה: $it", "Last full check: $it") }
                ?: tr("השוואת הקבצים במחשב לטלפון", "Compare the files on the PC with the phone")
        ) { pickVerify() })
        c.addRow(a, a.row(tr("פרטי החיבור", "Connection details"), "${cfg.name} · ${cfg.host}") { a.push(BackupSetupScreen(a)) })
    }

    private fun sources() {
        body.addView(a.heading(tr("מה לגבות", "What to back up")))
        val c = a.list()
        body.addView(c, lp(MATCH, WRAP))
        if (cfg.pcReady) {
            val auto = SwitchRow(
                a, tr("גיבוי אוטומטי", "Automatic backup"),
                tr("בזמן טעינה, כשהמחשב זמין", "While charging, when the PC is available"), cfg.auto
            ) {
                cfg.auto = it
                AutoWork.schedule(a)
                build()
            }
            c.addRow(a, auto)
            if (cfg.auto && cfg.lastAuto > 0 && System.currentTimeMillis() - cfg.lastAuto > 3 * 86_400_000L) {
                auto.sub = tr("לא פעל מאז ${fmtDate(cfg.lastAuto)}", "Hasn't run since ${fmtDate(cfg.lastAuto)}")
                auto.subColor = pal.warn
                c.addRow(a, a.row(tr("הגיבוי האוטומטי לא פועל?", "Automatic backup not working?")) {
                    a.push(HelpTopicScreen(a, Topic.AUTO))
                })
            }
        }
        c.addRow(a, SwitchRow(
            a, tr("תמונות מהמצלמה", "Camera photos"),
            tr("כולל צילומי מסך, גם לפני ההעברה לארכיון", "Including screenshots, also before moving to the archive"), cfg.includeGallery
        ) { cfg.includeGallery = it; build() })
        c.addRow(a, SwitchRow(
            a, tr("קבצים מוואטסאפ", "WhatsApp files"),
            tr("תמונות, סרטונים, הודעות קוליות ומסמכים", "Photos, videos, voice messages and documents"), cfg.includeWa
        ) { cfg.includeWa = it; build() })
    }

    private fun runPc() = backupToPc(a) { build() }

    private fun pickVerify() {
        // Real buttons: as a plain list, the two choices looked like an explanation with nothing to press but "cancel".
        val box = a.vbox().apply { setPadding(a.dpi(24), a.dpi(4), a.dpi(24), a.dpi(8)) }
        val dlg = AlertDialog.Builder(a).setTitle(tr("בדיקת הגיבוי", "Check the backup"))
            .setView(ScrollView(a).apply { addView(box) })
            .setNegativeButton(CANCEL, null).create()
        fun choice(name: String, about: String, fill: Int?, deep: Boolean) {
            box.addView(text(about, pal.text))
            box.addView(a.button(name, pal, fill) { dlg.dismiss(); verifyPc(deep) }, buttonLp().apply { bottomMargin = a.dpi(12) })
        }
        choice(
            tr("בדיקה מלאה", "Full check"),
            tr(
                "קוראת כל קובץ מהמחשב ומשווה אותו לטלפון. יכולה להימשך שעה ויותר, ואפשר להמשיך אותה ברקע.",
                "Every file is read from the PC and compared with the phone. It can take an hour or more, and can run in the background."
            ),
            pal.accentFill, deep = true
        )
        choice(
            tr("בדיקה מהירה", "Quick check"),
            tr("בודקת שכל קובץ נמצא במחשב ובגודל הנכון.", "Checks that every file is on the PC and has the right size."), null, deep = false
        )
        dlg.show()
    }

    /** Asks the PC about every file marked as backed up; what's missing or damaged there is copied again next time. */
    private fun verifyPc(deep: Boolean) {
        if (a.busy()) return
        val p = a.Progress(tr("בדיקת הגיבוי", "Checking the backup"), canHide = true)
        a.job(tr("בדיקת הגיבוי", "Backup check"), {
            p.update(tr("מתחבר למחשב", "Connecting to the PC"), 0, 0)
            SmbTarget.openSaved(a, cfg).use { t ->
                val owner = Backup.checkOwner(t, cfg.name, cfg)
                if (owner == Backup.Owner.OTHER_PHONE) error(tr(
                    "הגיבוי „${cfg.name}“ במחשב הוא של טלפון אחר.", "The backup \"${cfg.name}\" on the PC belongs to another phone."
                ))
                val key = Backup.destKey(a.archive, t, cfg.name, owner, "pc")
                cfg.pcDest = key
                val r = Backup.verify(a.archive, key, t, deep, { d, n -> p.update(tr("נבדקו", "Checked"), d, n) }, { p.cancel.get() })
                // Kept here and not when the window opens: the app's screen may be gone by then.
                if (deep) cfg.lastCheck = "${fmtDateTime(System.currentTimeMillis())}\n${checkText(r, deep)}"
                r
            }
        }, p) { r ->
            val again = r.missing + r.damaged
            AlertDialog.Builder(a).setTitle(tr("בדיקת הגיבוי", "Backup check"))
                .setMessage(checkText(r, deep))
                .setPositiveButton(if (again > 0) tr("גיבוי עכשיו", "Back up now") else OK) { _, _ -> if (again > 0) runPc() }
                .show()
            build()
        }
    }

    private fun checkText(r: Backup.Check, deep: Boolean): String {
        val again = r.missing + r.damaged
        val lines = ArrayList<String>()
        if (r.stopped) lines += tr("הבדיקה נעצרה לפני הסוף.", "The check was stopped before the end.") +
            (if (deep) tr(" בפעם הבאה היא תמשיך מאותה נקודה.", " Next time it goes on from the same point.") else "")
        if (r.missing > 0) lines += tr(
            "${nFiles(r.missing)} חסרים במחשב, או שהגודל שלהם שם שונה.", "${nFiles(r.missing)} missing on the PC, or of a different size there."
        )
        if (r.damaged > 0) lines += tr(
            "${nFiles(r.damaged)} במחשב שונים מהמקור או לא נקראים.", "${nFiles(r.damaged)} on the PC differ from the original or can't be read."
        )
        if (again > 0) lines += tr("הם יועתקו שוב בגיבוי הבא.", "They will be copied again in the next backup.")
        if (r.lost > 0) lines += tr(
            "${nFiles(r.lost)} שגובו בעבר לא נמצאים יותר במחשב וגם לא בטלפון.",
            "${nFiles(r.lost)} backed up in the past, no longer on the PC or on the phone."
        )
        if (again == 0 && r.lost == 0 && !r.stopped) lines += tr("✓ כל הקבצים שגובו נמצאים במחשב.", "✓ All the backed up files are on the PC.")
        if (deep) lines += tr(
            "${nFiles(r.compared + r.resumed)} הושוו במלואם ונמצאו זהים.",
            "${nFiles(r.compared + r.resumed)} fully compared and identical."
        ) + (if (r.resumed > 0) tr(
            " (${fmtCount(r.resumed)} מהם לפני שהבדיקה נעצרה.)", " (${fmtCount(r.resumed)} of them before the check was stopped.)"
        ) else "")
        if (deep && r.sizeOnly > 0) lines += tr(
            "${nFiles(r.sizeOnly)} שנמחקו מהטלפון או השתנו בו: נבדק רק שהם במחשב ובגודל הנכון.",
            "${nFiles(r.sizeOnly)} deleted from the phone or changed there: checked only for being on the PC with the right size."
        )
        return lines.joinToString("\n")
    }

    private fun done(r: Backup.Result) = showBackupResult(a, r) { build() }

    // ---- disk ----

    private fun diskCard() {
        body.addView(a.heading(tr("כונן נייד", "Portable drive")))
        val c = a.list()
        body.addView(c, lp(MATCH, WRAP))
        val t = top()
        c.addRow(a, t)
        t.addView(head(
            R.drawable.ic_disk, pal.purple, tr("גיבוי לכונן נייד", "Portable drive backup"),
            if (cfg.lastDisk == 0L) tr("עוד לא גובה", "Not backed up yet")
            else tr("גיבוי אחרון: ${fmtWhen(cfg.lastDisk)}", "Last backup: ${fmtWhen(cfg.lastDisk)}")
        ))
        if (cfg.lastDisk > 0 && cfg.diskFailed > 0) {
            t.addView(text(tr("${nFiles(cfg.diskFailed)} לא הועתקו אליו", "${nFiles(cfg.diskFailed)} not copied to it"), pal.warn, 14f))
        }
        val vols = Scanner.volumes(a).drop(1).filter { it.second.path != a.archive.root.parentFile?.path }
        if (vols.isEmpty()) {
            t.addView(text(tr("חברו לטלפון כונן USB או כרטיס זיכרון.", "Connect a USB drive or a memory card to the phone.")).apply {
                setPadding(0, a.dpi(12), 0, 0)
            })
            t.addView(a.button(tr("חיפוש כונן", "Look for a drive"), pal) { build() }, buttonLp())
            return
        }
        for ((label, dir) in vols) {
            t.addView(a.button(tr("גיבוי ל$label", "Back up to $label"), pal, pal.accentFill) { withName { runDisk(label, dir) } }, buttonLp())
        }
    }

    /** The disk backup needs a name too (the PC setup asks for it); ask here if it's missing. */
    private fun withName(then: () -> Unit) {
        if (cfg.name.isNotEmpty()) { then(); return }
        val input = EditText(a).apply { hint = tr("למשל: דוד", "For example: David"); setSingleLine() }
        AlertDialog.Builder(a).setTitle(tr("שם הגיבוי", "Backup name"))
            .setMessage(tr("לכל טלפון יש תיקייה משלו בכונן, בשם הזה.", "Each phone has its own folder on the drive, with this name."))
            .setView(a.dialogBody(input))
            .setPositiveButton(NEXT) { _, _ ->
                val n = BackupConfig.cleanName(input.text.toString())
                if (n.isEmpty()) return@setPositiveButton
                cfg.name = n
                then()
            }
            .setNegativeButton(CANCEL, null).show()
    }

    private fun runDisk(label: String, dir: File) {
        if (a.busy()) return
        val p = a.Progress(tr("גיבוי לכונן נייד", "Portable drive backup"), canHide = true)
        a.job(tr("גיבוי לכונן נייד", "Portable drive backup"), {
            val base = File(dir, Backup.DISK_FOLDER)
            base.mkdirs()
            if (!base.isDirectory) error(tr("אי אפשר לכתוב לכונן הזה.", "Can't write to this drive."))
            FileTarget(base, label).use { t ->
                val owner = Backup.checkOwner(t, cfg.name, cfg)
                if (owner == Backup.Owner.OTHER_PHONE) {
                    error(tr(
                        "בכונן כבר יש גיבוי בשם „${cfg.name}“ מטלפון אחר.",
                        "The drive already has a backup named \"${cfg.name}\" from another phone."
                    ))
                }
                val key = Backup.destKey(a.archive, t, cfg.name, owner, "disk")
                cfg.diskDest = key
                val r = Backup.run(a.archive, cfg, t, key, { d, n -> p.update(tr("גובו", "Backed up"), d, n) }, { p.cancel.get() })
                Backup.record(cfg, r, disk = true)
                r
            }
        }, p) { r -> done(r) }
    }

    // ---- freeing space ----

    private fun deleteCard() {
        body.addView(a.heading(tr("פינוי מקום בטלפון", "Free up phone space")))
        val mode = cfg.deleteMode
        val state = when (mode) {
            0 -> tr("כבויה", "Off")
            1 -> tr("קבוצות וואטסאפ: ", "WhatsApp groups: ") + cfg.deleteGroups.joinToString(", ").ifEmpty { tr("לא נבחרו", "none chosen") }
            else -> BackupConfig.DELETE_MODES[mode]
        } + (if (mode != 0) tr("\nפריטים מלפני יותר מ-${nDays(cfg.deleteDays)}", "\nItems older than ${nDays(cfg.deleteDays)}") else "")
        body.addView(a.list().apply {
            addRow(a, a.row(tr("פריטים שגובו למחשב", "Items backed up to the PC"), tr("הצגה ומחיקה מהטלפון", "View and delete from the phone")) {
                a.push(GalleryScreen(a, ArchiveLibrary(a), initialPlace = PLACE_BACKED_UP))
            })
            addRow(a, a.row(tr("מחיקה אוטומטית מהטלפון", "Delete from the phone automatically"), state) { pickDeleteMode() }.apply {
                if (mode != 0) subColor = pal.warn
            })
        }, lp(MATCH, WRAP))
        body.addView(a.note(tr(
            "אחרי מחיקה מהטלפון, העותק היחיד נמצא בגיבוי.", "After deleting from the phone, the only copy is in the backup."
        )))
    }

    private fun pickDeleteMode() {
        AlertDialog.Builder(a).setTitle(tr("מחיקה אוטומטית אחרי גיבוי", "Delete automatically after backup"))
            .setItems(BackupConfig.DELETE_MODES) { _, i ->
                when (i) {
                    0 -> { cfg.deleteMode = 0; build() }
                    1 -> pickGroups()
                    else -> pickDays(i)
                }
            }.show()
    }

    private fun pickGroups() {
        val groups = a.archive.groups().values.toSortedSet().toTypedArray()
        if (groups.isEmpty()) {
            a.say(tr("עוד לא תויגו קבוצות. מתייגים בוואטסאפ ← „לפי קבוצה“.", "No groups are tagged yet. Tag them in WhatsApp → \"By group\"."))
            return
        }
        val on = BooleanArray(groups.size) { groups[it] in cfg.deleteGroups }
        AlertDialog.Builder(a).setTitle(tr("בחירת קבוצות", "Choose groups"))
            .setMultiChoiceItems(groups, on) { _, i, v -> on[i] = v }
            .setPositiveButton(NEXT) { _, _ ->
                val chosen = groups.filterIndexed { i, _ -> on[i] }.toSet()
                if (chosen.isEmpty()) a.toast(tr("לא נבחרו קבוצות", "No groups chosen")) else pickDays(1, chosen)
            }
            .setNegativeButton(CANCEL, null).show()
    }

    /** Nothing is saved before the last confirmation; [groups] are those chosen for mode 1. */
    private fun pickDays(mode: Int, groups: Set<String>? = null) {
        val days = intArrayOf(7, 30, 90, 365)
        val labels = days.map {
            if (it == 365) tr("מלפני יותר משנה", "Older than a year") else tr("מלפני יותר מ-$it ימים", "Older than $it days")
        }.toTypedArray()
        AlertDialog.Builder(a).setTitle(tr("אילו פריטים למחוק", "Which items to delete"))
            .setItems(labels) { _, i ->
                val what = groups?.let { tr("קבוצות וואטסאפ (${it.joinToString(", ")})", "WhatsApp groups (${it.joinToString(", ")})") }
                    ?: BackupConfig.DELETE_MODES[mode]
                AlertDialog.Builder(a).setTitle(tr("להפעיל מחיקה אוטומטית?", "Turn on automatic deletion?"))
                    .setMessage(
                        tr("אחרי כל גיבוי למחשב יימחקו מהטלפון:\n$what, ${labels[i]}.\n\n",
                            "After every PC backup, these are deleted from the phone:\n$what, ${labels[i].lowercase()}.\n\n") +
                            tr("• הפריטים נמחקים לתמיד ולא עוברים לאשפה.\n• העותק היחיד יהיה בגיבוי.\n" +
                                "• לפני המחיקה כל קובץ נקרא מהמחשב ומושווה למקור.\n• מועדפים לא נמחקים.",
                                "• Items are deleted forever, not moved to the trash.\n• The only copy will be in the backup.\n" +
                                    "• Before deleting, each file is read from the PC and compared with the original.\n• Favorites aren't deleted.") +
                            (if (mode != 3) tr("\n• בצ'אטים בוואטסאפ התמונות שנמחקו יופיעו מטושטשות.",
                                "\n• In WhatsApp chats, deleted photos will look blurred.") else "")
                    )
                    .setPositiveButton(tr("הפעלה", "Turn on")) { _, _ ->
                        if (groups != null) cfg.deleteGroups = groups
                        cfg.deleteMode = mode
                        cfg.deleteDays = days[i]
                        build()
                    }
                    .setNegativeButton(CANCEL, null).show()
            }.show()
    }
}

/** Connection details for the PC's shared folder, checked before they are saved. */
class BackupSetupScreen(a: MainActivity) : Screen(a) {
    private val cfg = BackupConfig(a)
    override val view: View
    private val name = field(tr("למשל: דוד", "For example: David"), cfg.name)
    private val host = field(tr("למשל: 192.168.1.20", "For example: 192.168.1.20"), cfg.host)
    private val share = field(tr("שם התיקייה המשותפת", "Name of the shared folder"), cfg.share.ifEmpty { Backup.DISK_FOLDER })
    private val user = field(tr("שם המשתמש במחשב", "User name on the PC"), cfg.user)
    private val pass = field(
        if (cfg.password != null) tr("הסיסמה שמורה", "The password is saved") else tr("סיסמת המשתמש במחשב", "This user's password on the PC"), ""
    ).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    init {
        val (v, body) = a.page(tr("חיבור למחשב", "Connect to a PC"))
        view = v
        val c = a.card()
        body.addView(c, lp(MATCH, WRAP))
        fun field(title: String, f: EditText, note: String? = null) {
            c.addView(a.label(title, 14f, pal.accent, bold = true).apply { setPadding(0, a.dpi(12), 0, 0) })
            c.addView(f, lp(MATCH, WRAP))
            if (note != null) c.addView(a.label(note, 13f, pal.muted))
        }
        field(tr("שם הגיבוי", "Backup name"), name, tr(
            "לכל טלפון יש תיקייה משלו במחשב, בשם הזה.", "Each phone has its own folder on the PC, with this name."
        ))
        field(tr("כתובת המחשב", "PC address"), host)
        c.addView(a.link(tr("חיפוש מחשבים ברשת", "Find PCs on the network")) { findPcs() })
        field(tr("תיקייה משותפת", "Shared folder"), share)
        field(tr("שם משתמש", "User name"), user)
        field(tr("סיסמה", "Password"), pass, tr("נשמרת בטלפון בצורה מוצפנת.", "Kept encrypted on the phone."))
        c.addView(a.button(tr("התחברות", "Connect"), pal, pal.accentFill) { test(false) }, lp(MATCH, WRAP).apply {
            topMargin = a.dpi(20)
        })
        body.addView(a.list().apply {
            addRow(a, a.row(tr("איך מכינים את המחשב", "How to prepare the PC"), icon = R.drawable.ic_help, tint = pal.gray) {
                a.push(HelpTopicScreen(a, Topic.PC))
            })
        }, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
    }

    private fun field(hint: String, value: String) = EditText(a).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        setTextColor(pal.text)
        setHintTextColor(pal.muted)
    }

    private fun findPcs() {
        val wait = AlertDialog.Builder(a).setMessage(tr("מחפש מחשבים…", "Looking for PCs…")).setCancelable(false).show()
        a.async({ Lan.findPcs(a) }) { pcs ->
            wait.dismiss()
            if (pcs.isEmpty()) {
                AlertDialog.Builder(a).setTitle(tr("לא נמצאו מחשבים", "No PCs found")).setMessage(tr(
                    "בדקו שהמחשב דלוק, מחובר לאותה רשת כמו הטלפון, ושהרשת מוגדרת בו כ„רשת פרטית“.",
                    "Check that the PC is on, connected to the same network as the phone, and that the network is set as \"Private\" on it."
                )).setPositiveButton(OK, null).setNeutralButton(tr("עזרה", "Help")) { _, _ -> a.push(HelpTopicScreen(a, Topic.PC)) }.show()
                return@async
            }
            AlertDialog.Builder(a).setTitle(tr("בחירת מחשב", "Choose a PC"))
                .setItems(pcs.map { (ip, n) -> if (n != null) "$n ($ip)" else ip }.toTypedArray()) { _, i ->
                    host.setText(pcs[i].first)
                }.show()
        }
    }

    private fun test(takeOver: Boolean) {
        val n = BackupConfig.cleanName(name.text.toString())
        val h = host.text.toString().trim()
        val s = share.text.toString().trim().trim('\\', '/')
        val u = user.text.toString().trim()
        val pw = pass.text.toString().ifEmpty { cfg.password ?: "" }
        if (n.isEmpty() || h.isEmpty() || s.isEmpty() || u.isEmpty() || pw.isEmpty()) {
            a.toast(tr("צריך למלא את כל השדות", "Fill in all the fields"))
            return
        }
        val wait = AlertDialog.Builder(a).setMessage(tr("מתחבר למחשב…", "Connecting to the PC…")).setCancelable(false).show()
        a.async({
            runCatching {
                SmbTarget.open(a, h, s, u, pw).use { t ->
                    val o = Backup.checkOwner(t, n, cfg, takeOver)
                    Triple(o, if (o == Backup.Owner.OTHER_PHONE) "" else Backup.destKey(a.archive, t, n, o, "pc"), t.serverGuid to t.address)
                }
            }
        }) { r ->
            wait.dismiss()
            val (owner, key, pc) = r.getOrElse { a.toast(it.message ?: tr("החיבור נכשל", "Couldn't connect")); return@async }
            if (owner == Backup.Owner.OTHER_PHONE) {
                AlertDialog.Builder(a).setTitle(tr("השם כבר קיים", "This name is taken"))
                    .setMessage(tr(
                        "במחשב יש גיבוי בשם „$n“ מטלפון אחר. אם זה הטלפון הקודם שלך, אפשר להמשיך את אותו גיבוי.",
                        "The PC has a backup named \"$n\" from another phone. If that was your previous phone, you can go on with the same backup."
                    ))
                    .setPositiveButton(tr("המשך הגיבוי הקיים", "Continue that backup")) { _, _ -> test(true) }
                    .setNegativeButton(tr("שם אחר", "Another name"), null).show()
                return@async
            }
            cfg.name = n
            cfg.host = h
            cfg.share = s
            cfg.user = u
            cfg.password = pw
            cfg.pcGuid = pc.first
            cfg.pcNet = Lan.netOf(a, pc.second) ?: ""
            if (key != cfg.pcDest) {
                cfg.lastPc = 0
                cfg.pcFailed = 0
                cfg.lastError = null
                cfg.setupAt = System.currentTimeMillis()
            }
            cfg.pcDest = key
            AutoWork.schedule(a)
            a.toast(tr("מחובר למחשב", "Connected to the PC"))
            a.back()
        }
    }
}
