package com.davidlevi.photoarchive

import android.os.Environment
import android.os.StatFs
import android.view.View
import android.widget.LinearLayout

/**
 * The "manage" tab: how the backup stands on top, then the storage, then everything that can be done, by subject.
 * In the simple mode only the backup and the trash; the rest is one tap away, as the same screen with [full].
 */
class HomeScreen(a: MainActivity, private val full: Boolean = false) : Screen(a) {
    /** Holds the progress of a job that runs in the background. */
    private val running = a.vbox()
    private val status = a.vbox()
    private val storage = a.card()
    private lateinit var trashRow: Row
    override val view: View
    private val body: LinearLayout
    /** What is built now. */
    private var simple = false

    init {
        val (v, b) = a.page(if (full) tr("כל האפשרויות", "All options") else tr("ניהול", "Manage"), back = full)
        view = v
        body = b
        build()
    }

    private fun build() {
        simple = a.archive.simple && !full
        body.removeAllViews()
        trashRow = a.row(tr("אשפה", "Trash"), icon = R.drawable.ic_trash, tint = pal.coral) { a.push(TrashScreen(a)) }
        body.addView(running, lp(MATCH, WRAP))
        body.addView(status, lp(MATCH, WRAP))
        if (simple) {
            body.addView(a.button(tr("גיבוי עכשיו", "Back up now"), pal, pal.accentFill) {
                if (BackupConfig(a).pcReady) backupToPc(a) { onShow() } else a.push(BackupScreen(a))
            }, lp(MATCH, WRAP).apply { topMargin = a.dpi(16); bottomMargin = a.dpi(20) })
            body.addView(a.list().apply {
                addRow(a, trashRow)
                addRow(a, a.row(tr("כל האפשרויות", "All options"), null, R.drawable.ic_settings, pal.gray) { a.push(HomeScreen(a, full = true)) })
            }, lp(MATCH, WRAP))
            return
        }
        body.addView(storage, lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })

        body.addView(a.heading(tr("תמונות וסרטונים", "Photos & videos")))
        body.addView(a.list().apply {
            addRow(a, a.row(
                tr("העברה לארכיון", "Move to archive"), tr("תמונות מהמצלמה ומתיקיות בטלפון", "Photos from the camera and phone folders"),
                R.drawable.ic_move, pal.amber
            ) { a.push(ScanScreen(a)) })
            addRow(a, a.row(
                tr("וואטסאפ", "WhatsApp"), tr("גיבוי צ'אטים, תמונות וסרטונים", "Chat backups, photos and videos"),
                R.drawable.ic_chat, pal.green
            ) { a.push(WhatsAppScreen(a)) })
            addRow(a, a.row(
                tr("ייבוא מ-Google Photos", "Import from Google Photos"), null, R.drawable.ic_cloud, pal.purple
            ) { a.push(TakeoutScreen(a)) })
            addRow(a, a.row(
                tr("מיון לפי תוכן", "Sort by content"), tr("אנשים, בעלי חיים, נוף, אוכל ומסמכים", "People, animals, nature, food and documents"),
                R.drawable.ic_photos, pal.blue
            ) { a.push(ContentScreen(a)) })
        }, lp(MATCH, WRAP))

        body.addView(a.heading(tr("אחסון", "Storage")))
        body.addView(a.list().apply {
            addRow(a, a.row(
                tr("גיבוי", "Backup"), tr("למחשב ולכונן נייד", "To a PC or a portable drive"), R.drawable.ic_laptop, pal.blue
            ) { a.push(BackupScreen(a)) })
            addRow(a, trashRow)
        }, lp(MATCH, WRAP))

        body.addView(a.heading(tr("כללי", "General")))
        body.addView(a.list().apply {
            addRow(a, a.row(tr("הגדרות", "Settings"), null, R.drawable.ic_settings, pal.gray) { a.push(SettingsScreen(a)) })
            addRow(a, a.row(tr("עזרה", "Help"), null, R.drawable.ic_help, pal.gray) { a.push(HelpScreen(a)) })
        }, lp(MATCH, WRAP))
    }

    private class Space(val items: Int, val bytes: Long, val free: Long, val total: Long, val trash: Archive.TrashInfo)

    override fun onShow() {
        if (simple != (a.archive.simple && !full)) build()
        running.removeAllViews()
        a.hiddenJobCard()?.let { running.addView(it, lp(MATCH, WRAP).apply { bottomMargin = a.dpi(12) }) }
        showBackup()
        a.async({
            val items = a.archive.items()
            val root = a.archive.root
            val fs = StatFs((if (root.exists()) root else Environment.getExternalStorageDirectory()).path)
            Space(items.size, items.sumOf { it.size }, fs.availableBytes, fs.totalBytes, a.archive.trashInfo())
        }) { s ->
            storage.removeAllViews()
            storage.addView(a.label(
                if (s.items == 0) tr("הארכיון ריק", "The archive is empty")
                else tr("בארכיון: ${nItems(s.items)}", "In the archive: ${nItems(s.items)}"),
                16f, pal.text, bold = true
            ))
            storage.addView(
                a.shareBar(listOf(s.bytes to pal.accentFill, s.total - s.free - s.bytes to pal.muted), s.total),
                lp(MATCH, a.dpi(8)).apply { topMargin = a.dpi(10); bottomMargin = a.dpi(8) }
            )
            storage.addView(a.label(
                tr("ארכיון ${fmtSize(s.bytes)} · פנוי ${fmtSize(s.free)} מתוך ${fmtSize(s.total)}",
                    "Archive ${fmtSize(s.bytes)} · ${fmtSize(s.free)} free of ${fmtSize(s.total)}"),
                14f, pal.text2
            ))
            trashRow.sub = if (s.trash.count == 0) tr("ריקה", "Empty") else "${nItems(s.trash.count)} · ${fmtSize(s.trash.bytes)}"
        }
    }

    private fun setStatus(t: Tint, icon: Int, title: String, sub: String?) {
        status.removeAllViews()
        // In the simple mode there is a button for it, and no more to choose.
        status.addView(a.statusCard(t, icon, title, sub, if (simple) null else ({ a.push(BackupScreen(a)) })), lp(MATCH, WRAP))
    }

    /** Grows with every showing, so a count that was started for an earlier one is dropped. */
    private var ticket = 0

    /**
     * Red when there was never a backup, the last one is over two weeks old, or it couldn't copy everything.
     * "Everything is backed up" only after every file was looked up in the backup's records.
     */
    private fun showBackup() {
        val cfg = BackupConfig(a)
        val last = maxOf(cfg.lastPc, cfg.lastDisk)
        val t = ++ticket
        val lastText = tr("גיבוי אחרון: ${fmtWhen(last)}", "Last backup: ${fmtWhen(last)}") +
            if (simple && cfg.backupLate) tr("\nחברו את הטלפון לטעינה ליד המחשב, ולחצו על „גיבוי עכשיו“.", "\nCharge the phone near the PC and tap \"Back up now\".") else ""
        val warn = R.drawable.ic_warning
        when {
            last == 0L && !cfg.pcReady ->
                setStatus(pal.bad, warn, tr("התמונות לא מגובות", "Your photos aren't backed up"), tr("הגדרת גיבוי", "Set up backup"))
            last == 0L -> setStatus(pal.bad, warn, tr("הגיבוי עוד לא הושלם", "The backup isn't complete yet"), null)
            cfg.notCopied > 0 -> setStatus(
                pal.bad, warn, tr("${nFiles(cfg.notCopied)} לא גובו", "${nFiles(cfg.notCopied)} not backed up"), lastText
            )
            cfg.backupLate -> setStatus(pal.bad, warn, tr("לא היה גיבוי יותר משבועיים", "No backup for over two weeks"), lastText)
            else -> setStatus(pal.blue, R.drawable.ic_laptop, tr("גיבוי", "Backup"), lastText)
        }
        if (last == 0L || cfg.notCopied > 0) return
        val late = cfg.backupLate
        a.async({ runCatching { Backup.waiting(a.archive, cfg) }.getOrDefault(-1) }) { n ->
            if (t != ticket || n < 0) return@async
            val more = tr("${nItems(n)} עוד לא גובו", "${nItems(n)} not backed up yet")
            when {
                late -> if (n > 0) setStatus(
                    pal.bad, warn, tr("לא היה גיבוי יותר משבועיים", "No backup for over two weeks"), "$lastText\n$more"
                )
                n > 0 -> setStatus(pal.blue, R.drawable.ic_laptop, more, lastText)
                else -> setStatus(pal.good, R.drawable.ic_check, tr("הכול מגובה", "Everything is backed up"), lastText)
            }
        }
    }
}
