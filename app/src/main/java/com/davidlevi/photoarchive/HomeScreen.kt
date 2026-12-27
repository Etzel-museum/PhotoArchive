package com.davidlevi.photoarchive

import android.os.Environment
import android.os.StatFs
import android.view.View
import android.widget.LinearLayout

/**
 * The "manage" tab: big buttons for the everyday actions, a summary with the backup state on top,
 * and the occasional ones (moving from Google, settings) as smaller buttons at the bottom.
 */
class HomeScreen(a: MainActivity) : Screen(a) {
    private val summary = a.label("", 16f, pal.text2)
    private val backupLine = a.label("", 16f, pal.text)
    /** Holds the progress of a job that runs in the background. */
    private val running = a.vbox()
    override val view: View

    init {
        val (v, body) = a.page("ניהול", back = false)
        view = v
        body.addView(running, lp(MATCH, WRAP))
        body.addView(a.card().apply {
            addView(summary)
            addView(backupLine.apply { setPadding(0, a.dpi(6), 0, 0) })
            setOnClickListener { a.push(BackupScreen(a)) }
        }, lp(MATCH, WRAP).apply { bottomMargin = a.dpi(8) })
        body.addView(big("איסוף תמונות מהטלפון", "העברת התמונות מהגלריה לארכיון") { a.push(ScanScreen(a)) })
        body.addView(big("וואטסאפ", "גיבוי הצ'אטים וניקוי תמונות וסרטונים") { a.push(WhatsAppScreen(a)) })
        body.addView(big("גיבוי", "למחשב בבית ולדיסק נייד") { a.push(BackupScreen(a)) })
        body.addView(a.hbox().apply {
            addView(a.button("העברה מ-Google Photos", pal) { a.push(TakeoutScreen(a)) }, lp(0, WRAP, 1f))
            addView(View(a), lp(a.dpi(10), 1))
            addView(a.button("הגדרות", pal) { a.push(SettingsScreen(a)) }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
    }

    private fun big(title: String, sub: String, onClick: () -> Unit): View =
        a.card().apply {
            setPadding(a.dpi(18), a.dpi(18), a.dpi(18), a.dpi(18))
            addView(a.label(title, 21f, pal.text, bold = true))
            addView(a.label(sub, 14f, pal.muted))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dpi(10) }
            ripple(a.dp(16f))
            setOnClickListener { onClick() }
        }

    override fun onShow() {
        summary.text = "טוען…"
        running.removeAllViews()
        a.hiddenJobCard()?.let { running.addView(it, lp(MATCH, WRAP).apply { bottomMargin = a.dpi(8) }) }
        showBackup()
        a.async({
            val items = a.archive.items()
            val root = a.archive.root
            val free = StatFs((if (root.exists()) root else Environment.getExternalStorageDirectory()).path).availableBytes
            Triple(items.size, items.sumOf { it.size }, free)
        }) { (n, bytes, free) ->
            summary.text = (if (n == 0) "הארכיון עדיין ריק" else "בארכיון: ${fmtCount(n)} תמונות וסרטונים · ${fmtSize(bytes)}") +
                "\nמקום פנוי: ${fmtSize(free)}"
        }
    }

    /**
     * The reminder: red when there was never a backup, the last one is over two weeks old, or it couldn't
     * copy everything. Also says how many photos are still in no backup.
     */
    private fun showBackup() {
        val cfg = BackupConfig(a)
        val last = maxOf(cfg.lastPc, cfg.lastDisk)
        val days = if (last == 0L) -1 else ((System.currentTimeMillis() - last) / 86_400_000L).toInt()
        backupLine.text = when {
            last == 0L && !cfg.pcReady -> "⚠ עוד אין גיבוי מחוץ לטלפון – לחצו כאן להגדרה"
            last == 0L -> "⚠ עוד לא הושלם גיבוי"
            cfg.notCopied > 0 -> "⚠ בגיבוי האחרון (${fmtDate(last)}) ${fmtCount(cfg.notCopied)} קבצים לא הועתקו"
            days == 0 -> "✓ גיבוי אחרון: היום"
            days == 1 -> "✓ גיבוי אחרון: אתמול"
            days <= 14 -> "✓ גיבוי אחרון: לפני $days ימים"
            else -> "⚠ הגיבוי האחרון היה לפני $days ימים"
        }
        backupLine.setTextColor(if (cfg.backupLate || cfg.notCopied > 0) pal.warn else pal.text)
        if (!cfg.backupSet) return
        val said = backupLine.text
        a.async({ runCatching { Backup.waiting(a.archive, cfg) }.getOrDefault(0) }) { n ->
            // Only if nothing newer was written there meanwhile.
            if (n > 0 && backupLine.text == said) backupLine.text = "$said\nעוד לא בגיבוי: ${fmtCount(n)} קבצים"
        }
    }
}
