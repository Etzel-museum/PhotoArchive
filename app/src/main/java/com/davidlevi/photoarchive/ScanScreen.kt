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
    private val status = a.label("מחפש תמונות וסרטונים בטלפון…", 16f, pal.text2)
    private val list = a.vbox()
    private val keepText = a.label("", 16f, pal.text)
    private val goBtn = a.button("", pal, pal.accentFill) { confirmMove() }
    private val cfg = BackupConfig(a)
    private val autoBox = CheckBox(a).apply {
        text = "לאסוף אוטומטית את התיקיות המסומנות"
        textSize = 16f
        setTextColor(pal.text)
    }
    private val autoInfo = a.label("", 14f, pal.muted)
    override val view: View

    init {
        val (v, body) = a.page("איסוף תמונות מהטלפון")
        view = v
        body.addView(status)
        body.addView(a.card().apply { addView(list) }, lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        body.addView(a.card().apply {
            addView(a.label("מה להשאיר בגלריה הרגילה", 14f, pal.muted))
            addView(keepText)
            addView(a.label("שינוי", 15f, pal.accent, bold = true).apply { setPadding(0, a.dpi(6), 0, 0) })
            setOnClickListener { pickKeepDays(a) { updateKeep() } }
        }, lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        body.addView(a.card().apply {
            addView(autoBox)
            addView(autoInfo)
        }, lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        autoBox.isChecked = cfg.autoCollect
        autoBox.setOnCheckedChangeListener { _, on -> setAuto(on) }
        body.addView(a.label(
            "התמונות שיועברו ייעלמו מהגלריה הרגילה של הטלפון ויופיעו ב„התמונות שלי“. " +
                "הן לא יגובו יותר ל-Google Photos (מה שכבר גובה נשאר בענן). " +
                "זיכרון הטלפון אינו גיבוי – כדאי לשמור עותק גם בדיסק חיצוני או במחשב.",
            14f, pal.muted
        ), lp(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        body.addView(goBtn, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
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
        autoInfo.text = if (!cfg.autoCollect) "כבוי. כשהוא פעיל, תמונות חדשות מהתיקיות המסומנות עוברות לארכיון לבד, כשהטלפון בטעינה."
        else if (cfg.collectFolders.isEmpty()) "פעיל, אבל לא סומנו תיקיות."
        else "פעיל: ${fmtCount(cfg.collectFolders.size)} תיקיות. מה שצולם ${keepLabel(a.archive.keepDays)} נשאר בגלריה."
    }

    private fun updateKeep() {
        keepText.text = if (a.archive.keepDays == 0) "שום דבר – להעביר הכול"
        else "את מה שצולם ${keepLabel(a.archive.keepDays)}"
    }

    private fun scan() {
        status.text = "מחפש תמונות וסרטונים בטלפון…"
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
            status.text = if (found.isEmpty()) "לא נמצאו בטלפון תמונות להעברה."
            else "סמנו את התיקיות שרוצים להעביר לארכיון:"
            list.removeAllViews()
            for ((i, f) in all.withIndex()) {
                if (i > 0) list.addView(View(a).apply { setBackgroundColor(pal.line) }, lp(MATCH, a.dpi(1)))
                list.addView(row(f))
            }
            updateGo()
        }
    }

    private fun row(f: Scanner.Folder): View = a.hbox().apply {
        setPadding(0, a.dpi(8), 0, a.dpi(8))
        val cb = CheckBox(a).apply {
            isChecked = f.checked
            setOnCheckedChangeListener { _, on -> f.checked = on; updateGo() }
        }
        addView(cb)
        addView(a.vbox().apply {
            addView(a.label(f.label, 16f, pal.text, bold = true))
            addView(a.label(
                if (f.files.isEmpty()) "ריקה כרגע" else "${fmtCount(f.files.size)} פריטים · ${fmtSize(f.bytes)}", 14f, pal.muted
            ))
        }, lp(0, WRAP, 1f))
        setOnClickListener { cb.toggle() }
    }

    private fun updateGo() {
        saveAutoFolders()
        updateAutoInfo()
        val chosen = folders.filter { it.checked }
        val n = chosen.sumOf { it.files.size }
        goBtn.text = if (n == 0) "סמנו תיקיות להעברה"
        else "העברה לארכיון: ${fmtCount(n)} פריטים · ${fmtSize(chosen.sumOf { it.bytes })}"
        goBtn.isEnabled = n > 0
        goBtn.alpha = if (n > 0) 1f else 0.45f
    }

    private fun confirmMove() {
        val chosen = folders.filter { it.checked && it.files.isNotEmpty() }
        if (chosen.isEmpty()) return
        val keep = if (a.archive.keepDays == 0) "" else "\n\nמה שצולם ${keepLabel(a.archive.keepDays)} יישאר בגלריה."
        AlertDialog.Builder(a)
            .setTitle("העברה לארכיון")
            .setMessage("להעביר את התמונות והסרטונים מ-${chosen.size} תיקיות לארכיון?$keep")
            .setPositiveButton("העברה") { _, _ -> runMove(chosen) }
            .setNegativeButton("ביטול", null)
            .show()
    }

    private fun runMove(chosen: List<Scanner.Folder>) {
        if (a.busy()) return
        val p = a.Progress("מעביר לארכיון…")
        a.job("העברה לארכיון", {
            Scanner.move(a.archive, chosen, a.archive.keepDays, { done, all -> p.update("הועברו", done, all) }, { p.cancel.get() })
        }, p) { r ->
            a.rescan(r.oldPaths)
            val lines = mutableListOf("הועברו לארכיון: ${fmtCount(r.moved)} (${fmtSize(r.bytes)})")
            if (r.dup > 0) lines += "כבר היו בארכיון ולכן הוסרו מהגלריה: ${fmtCount(r.dup)}"
            if (r.kept > 0) lines += "נשארו בגלריה כי הם חדשים: ${fmtCount(r.kept)}"
            if (r.failed > 0) lines += "לא הצליחו לעבור: ${fmtCount(r.failed)} (אולי אין מספיק מקום)"
            if (p.cancel.get()) lines += "\nההעברה נעצרה לפני הסוף."
            AlertDialog.Builder(a).setTitle("סיום").setMessage(lines.joinToString("\n"))
                .setPositiveButton("אישור", null).show()
            scan()
        }
    }
}
