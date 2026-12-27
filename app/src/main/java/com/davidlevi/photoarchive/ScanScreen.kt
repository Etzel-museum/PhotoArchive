package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.view.View
import android.widget.CheckBox
import java.io.File

/** Lists the phone's photo folders; the checked ones are moved into the archive. */
class ScanScreen(a: MainActivity) : Screen(a) {
    private var folders: List<Scanner.Folder> = emptyList()
    /** The phone was searched, so [folders] is real and may be saved. */
    private var scanned = false
    /** Automatic collecting was turned on before that: start from the usual folders. */
    private var useDefaults = false
    private val status = a.label("", 15f, pal.text2).apply { setPaddingRelative(a.dpi(4), a.dpi(4), a.dpi(4), a.dpi(10)) }
    private val list = a.list()
    private val keepRow = a.row(tr("מה נשאר בגלריה", "Keep in the gallery")) { pickKeepDays(a) { updateKeep() } }
    private val goBtn = a.button("", pal, pal.accentFill) { confirmMove() }
    private val cfg = BackupConfig(a)
    private val autoRow = SwitchRow(a, tr("העברה אוטומטית", "Move automatically"), null, cfg.autoCollect) { setAuto(it) }
    override val view: View

    init {
        val (v, body) = a.page(tr("העברה לארכיון", "Move to archive"))
        view = v
        body.addView(status)
        body.addView(list, lp(MATCH, WRAP))
        body.addView(goBtn, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
        body.addView(a.note(tr(
            "התמונות שעוברות יופיעו רק באפליקציה הזו, ולא יגובו ל-Google Photos.",
            "Photos you move appear only in this app, and aren't backed up to Google Photos."
        )))
        body.addView(a.heading(tr("אפשרויות", "Options")))
        body.addView(a.list().apply {
            addRow(a, keepRow)
            addRow(a, autoRow)
            addRow(a, a.row(tr("מידע נוסף", "More info")) { a.push(HelpTopicScreen(a, Topic.MOVE)) })
        }, lp(MATCH, WRAP))
        updateKeep()
        scan()
    }

    private fun setAuto(on: Boolean) {
        cfg.autoCollect = on
        useDefaults = on && !scanned
        saveAutoFolders()
        AutoWork.schedule(a)
        updateAutoInfo()
    }

    /** Chosen folders that can't be reached now (on a memory card that is out) aren't in the list, and stay chosen. */
    private fun saveAutoFolders() {
        if (!cfg.autoCollect || !scanned) return
        val listed = folders.mapTo(HashSet()) { it.dir.path }
        val away = cfg.collectFolders.filter { it !in listed }
        cfg.collectFolders = (away + folders.filter { it.checked }.map { it.dir.path }).toSet()
    }

    private fun updateAutoInfo() {
        val n = cfg.collectFolders.size
        autoRow.sub = if (!cfg.autoCollect || n > 0 && !scanned) tr("מהתיקיות המסומנות, בזמן טעינה", "From the checked folders, while charging")
        else if (n == 0) tr("לא סומנו תיקיות", "No folders are checked")
        else tr(
            (if (n == 1) "מתיקייה אחת" else "מ-${fmtCount(n)} תיקיות") + ", בזמן טעינה",
            "From " + (if (n == 1) "1 folder" else "${fmtCount(n)} folders") + ", while charging"
        )
    }

    private fun updateKeep() {
        keepRow.sub = keepText(a.archive.keepDays)
    }

    private fun scan() {
        status.text = tr("מחפש תמונות וסרטונים…", "Looking for photos and videos…")
        list.removeAllViews()
        updateGo()
        a.async({ Scanner.findFolders(a, a.archive.root) }) { found ->
            // With automatic collecting on, the marks show (and edit) its folders – also those empty right now,
            // e.g. right after everything in them was collected.
            var all = found
            if (cfg.autoCollect && !useDefaults) {
                val chosen = cfg.collectFolders
                for (f in found) f.checked = f.dir.path in chosen
                val listed = found.mapTo(HashSet()) { it.dir.path }
                all = found + chosen.filter { it !in listed }.map { File(it) }.filter { it.isDirectory }.map { Scanner.emptyFolder(it) }
            }
            useDefaults = false
            folders = all
            scanned = true
            status.text = if (found.isEmpty()) tr("אין בטלפון תמונות להעברה", "No photos to move on the phone")
            else tr("בחירת תיקיות", "Choose folders")
            list.removeAllViews()
            for (f in all) list.addRow(a, row(f))
            updateGo()
        }
    }

    private fun row(f: Scanner.Folder): View {
        val cb = CheckBox(a).apply {
            isChecked = f.checked
            setOnCheckedChangeListener { _, on -> f.checked = on; updateGo() }
        }
        return Row(
            a, f.label, if (f.files.isEmpty()) tr("ריקה", "Empty") else "${nItems(f.files.size)} · ${fmtSize(f.bytes)}", end = cb
        ).apply {
            ripple(0f)
            setOnClickListener { cb.toggle() }
        }
    }

    private fun updateGo() {
        saveAutoFolders()
        updateAutoInfo()
        val chosen = folders.filter { it.checked }
        val n = chosen.sumOf { it.files.size }
        goBtn.text = if (n == 0) tr("העברה לארכיון", "Move to archive")
        else tr("העברה של ${nItems(n)}", "Move ${nItems(n)}") + " · ${fmtSize(chosen.sumOf { it.bytes })}"
        goBtn.isEnabled = n > 0
        goBtn.alpha = if (n > 0) 1f else 0.45f
    }

    private fun confirmMove() {
        val chosen = folders.filter { it.checked && it.files.isNotEmpty() }
        if (chosen.isEmpty()) return
        val days = a.archive.keepDays
        val keep = if (days == 0) "" else
            tr(" תמונות ${keepLabel(days)} יישארו בגלריה.", " ${keepText(days)} stay in the gallery.")
        val from = tr(
            if (chosen.size == 1) "מתיקייה אחת" else "מ-${chosen.size} תיקיות", if (chosen.size == 1) "1 folder" else "${chosen.size} folders"
        )
        AlertDialog.Builder(a)
            .setTitle(tr("להעביר לארכיון?", "Move to the archive?"))
            .setMessage(tr("התמונות והסרטונים $from יעברו לארכיון.", "Photos and videos from $from will be moved.") + keep)
            .setPositiveButton(tr("העברה", "Move")) { _, _ -> runMove(chosen) }
            .setNegativeButton(CANCEL, null)
            .show()
    }

    private fun runMove(chosen: List<Scanner.Folder>) {
        if (a.busy()) return
        val p = a.Progress(tr("העברה לארכיון", "Moving to the archive"))
        a.job(tr("העברה לארכיון", "Move to archive"), {
            Scanner.move(a.archive, chosen, a.archive.keepDays, { done, all -> p.update(tr("הועברו", "Moved"), done, all) }, { p.cancel.get() })
        }, p) { r ->
            a.rescan(r.oldPaths)
            val lines = mutableListOf(tr("${nItems(r.moved)} הועברו לארכיון · ${fmtSize(r.bytes)}", "${nItems(r.moved)} moved to the archive · ${fmtSize(r.bytes)}"))
            if (r.dup > 0) lines += tr("${nItems(r.dup)} כבר היו בארכיון והוסרו מהגלריה", "${nItems(r.dup)} already in the archive, removed from the gallery")
            if (r.kept > 0) lines += tr("${nItems(r.kept)} חדשים נשארו בגלריה", "${nItems(r.kept)} recent, kept in the gallery")
            if (r.failed > 0) lines += tr("${nItems(r.failed)} לא הועברו. ייתכן שאין מספיק מקום.", "${nItems(r.failed)} not moved. There may not be enough space.")
            if (p.cancel.get()) lines += tr("\nההעברה נעצרה לפני הסוף.", "\nStopped before the end.")
            AlertDialog.Builder(a).setTitle(tr("ההעברה הסתיימה", "Move complete")).setMessage(lines.joinToString("\n"))
                .setPositiveButton(OK, null).show()
            scan()
        }
    }
}
