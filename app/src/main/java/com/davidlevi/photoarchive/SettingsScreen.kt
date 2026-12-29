package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import java.io.File

val KEEP_CHOICES = intArrayOf(0, 7, 30, 90, 365)

/** "מה-30 הימים האחרונים". */
fun keepLabel(days: Int): String = when (days) {
    7 -> tr("מהשבוע האחרון", "From the last week")
    30 -> tr("מהחודש האחרון", "From the last month")
    90 -> tr("מ-3 החודשים האחרונים", "From the last 3 months")
    365 -> tr("מהשנה האחרונה", "From the last year")
    else -> tr("מ-$days הימים האחרונים", "From the last $days days")
}

/** What moving to the archive leaves in the phone's gallery. */
fun keepText(days: Int): String =
    if (days == 0) tr("הכול עובר לארכיון", "Everything moves to the archive")
    else tr("תמונות ${keepLabel(days)}", "Photos ${keepLabel(days).replaceFirstChar { it.lowercase() }}")

fun pickKeepDays(a: MainActivity, done: () -> Unit) {
    val labels = KEEP_CHOICES.map { if (it == 0) tr("כלום, הכול עובר לארכיון", "Nothing, move everything") else keepText(it) }
    AlertDialog.Builder(a).setTitle(tr("מה נשאר בגלריה", "Keep in the gallery"))
        .setItems(labels.toTypedArray()) { _, i -> a.archive.keepDays = KEEP_CHOICES[i]; done() }
        .show()
}

class SettingsScreen(a: MainActivity) : Screen(a) {
    override val view: View
    private val body: LinearLayout

    init {
        val (v, b) = a.page(tr("הגדרות", "Settings"))
        view = v
        body = b
    }

    override fun onShow() {
        build()
        val f = waitingApk ?: return
        waitingApk = null
        if (Updater.canInstall(a)) install(f)
    }

    private fun build() {
        body.removeAllViews()

        body.addView(a.heading(tr("תצוגה", "Display")))
        body.addView(a.list().apply {
            addRow(a, a.row(tr("שפה", "Language"), if (Lang.en) "English" else "עברית") { pickLanguage() })
            addRow(a, a.row(
                tr("מסך הפתיחה", "Opening screen"),
                if (a.archive.startOnManage) tr("ניהול", "Manage") else tr("תמונות", "Photos")
            ) {
                AlertDialog.Builder(a).setTitle(tr("מסך הפתיחה", "Opening screen"))
                    .setItems(arrayOf(tr("תמונות", "Photos"), tr("ניהול", "Manage"))) { _, i ->
                        a.archive.startOnManage = i == 1
                        build()
                    }.show()
            })
            addRow(a, SwitchRow(
                a, tr("מצב פשוט", "Simple mode"),
                tr("רק מה שצריך ביומיום. ההגדרות לא משתנות.", "Only what you need day to day. No settings are changed."), a.archive.simple
            ) { a.archive.simple = it })
        }, lp(MATCH, WRAP))

        body.addView(a.heading(tr("ארכיון", "Archive")))
        body.addView(a.list().apply {
            addRow(a, a.row(tr("מה נשאר בגלריה", "Keep in the gallery"), keepText(a.archive.keepDays)) { pickKeepDays(a) { build() } })
            addRow(a, a.row(tr("מיקום הארכיון", "Archive location"), a.archive.root.path) { changeLocation() })
        }, lp(MATCH, WRAP))

        body.addView(a.heading(tr("אודות", "About")))
        body.addView(a.list().apply {
            addRow(a, a.row(
                tr("בדיקת עדכונים", "Check for updates"), tr("גרסה ${Updater.installedName(a)}", "Version ${Updater.installedName(a)}")
            ) { checkUpdate() })
            addRow(a, a.row(tr("עזרה", "Help")) { a.push(HelpScreen(a)) })
        }, lp(MATCH, WRAP))
    }

    /** Both names in their own language, so that whoever got to the wrong one finds the way back. */
    private fun pickLanguage() {
        AlertDialog.Builder(a).setTitle("שפה / Language")
            .setSingleChoiceItems(arrayOf("עברית", "English"), if (Lang.en) 1 else 0) { d, i ->
                d.dismiss()
                // All the screens are built again; a job that runs in the background goes on, and is shown on the new ones.
                if ((i == 1) == Lang.en) return@setSingleChoiceItems
                Lang.choose(a, i == 1)
                a.recreate()
            }
            .setNegativeButton(CANCEL, null).show()
    }

    // ---- update ----

    /** Downloaded and waiting for the "install unknown apps" permission. */
    private var waitingApk: File? = null

    private fun checkUpdate() {
        a.waiting(tr("בודק אם יש עדכון…", "Checking for updates…"), { Updater.latest() }) { r ->
            if (r.code <= Updater.installedCode(a)) {
                a.say(tr("הגרסה העדכנית מותקנת", "You have the latest version"))
                return@waiting
            }
            AlertDialog.Builder(a).setTitle(tr("גרסה ${r.name} זמינה", "Version ${r.name} is available"))
                .setMessage((if (r.notes.isEmpty()) "" else "${r.notes}\n\n") + tr("גודל: ${fmtSize(r.size)}", "Size: ${fmtSize(r.size)}"))
                .setPositiveButton(tr("הורדה", "Download")) { _, _ -> download(r) }
                .setNegativeButton(NOT_NOW, null).show()
        }
    }

    private fun download(r: Updater.Release) {
        if (a.busy()) return
        val p = a.Progress(tr("הורדת גרסה ${r.name}", "Downloading version ${r.name}"))
        a.job(tr("הורדת עדכון", "Update download"), {
            Updater.download(a, r, { d, t -> p.update(tr("הורדו (MB)", "Downloaded (MB)"), d, t) }, { p.cancel.get() })
        }, p) { f ->
            if (f == null) return@job
            AlertDialog.Builder(a).setTitle(tr("העדכון מוכן להתקנה", "The update is ready to install"))
                .setMessage(tr(
                    "התמונות וההגדרות נשמרות. האפליקציה תיסגר לזמן ההתקנה.",
                    "Your photos and settings are kept. The app closes during the installation."
                ))
                .setPositiveButton(tr("התקנה", "Install")) { _, _ -> install(f) }
                .setNegativeButton(NOT_NOW, null).show()
        }
    }

    private fun install(f: File) {
        // The installation closes the app, so not in the middle of a backup or a move.
        if (a.busy()) return
        if (Updater.canInstall(a)) { Updater.install(a, f); return }
        AlertDialog.Builder(a).setTitle(tr("אישור התקנה", "Allow installing"))
            .setMessage(tr("במסך הבא מאשרים התקנה מהאפליקציה הזו וחוזרים לכאן. האישור נדרש פעם אחת.",
                "On the next screen, allow installing from this app and come back here. This is needed once."))
            .setPositiveButton(NEXT) { _, _ -> waitingApk = f; Updater.askPermission(a) }
            .setNegativeButton(CANCEL, null).show()
    }

    private fun changeLocation() {
        val vols = Scanner.volumes(a)
        AlertDialog.Builder(a).setTitle(tr("מיקום הארכיון", "Archive location"))
            .setItems(vols.map { it.first }.toTypedArray()) { _, i ->
                val newRoot = File(vols[i].second, Archive.FOLDER)
                if (newRoot.path == a.archive.root.path) return@setItems
                a.async({ a.archive.items(fresh = true).size }) { n ->
                    if (n > 0) {
                        a.say(tr("אפשר לשנות מיקום רק כשהארכיון ריק.", "The location can be changed only while the archive is empty."))
                        return@async
                    }
                    val old = a.archive.root
                    a.archive.root = newRoot
                    a.async({ a.archive.ensure(); newRoot.isDirectory }) { ok ->
                        if (!ok) {
                            a.archive.root = old
                            a.toast(tr("אי אפשר לשמור במיקום הזה", "Can't save in this location"))
                        }
                        build()
                    }
                }
            }.show()
    }
}
