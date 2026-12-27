package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File

/** Backup to the home PC (automatic) and to a disk plugged into the phone; deleting what is backed up. */
class BackupScreen(a: MainActivity) : Screen(a) {
    private val cfg = BackupConfig(a)
    override val view: View
    private val body: LinearLayout

    init {
        val (v, b) = a.page("גיבוי")
        view = v
        body = b
    }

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

    private fun check(label: String, on: Boolean, changed: (Boolean) -> Unit) = CheckBox(a).apply {
        text = label
        textSize = 16f
        setTextColor(pal.text)
        isChecked = on
        setOnCheckedChangeListener { _, v -> changed(v) }
    }

    private fun build() {
        body.removeAllViews()
        body.addView(text(
            "הגיבוי מעתיק לכל מקום רק מה שעוד לא נמצא בו, ובודק כל קובץ אחרי ההעתקה. " +
                "תמונות וסרטונים אף פעם לא נמחקים ולא נדרסים במחשב או בדיסק. " +
                "מגיבוי הצ'אטים של וואטסאפ נשמרים שם ${WhatsApp.KEEP_COPIES} העותקים האחרונים.",
            pal.text
        ))
        if (a.jobHidden) {
            body.addView(
                a.button("יש פעולה שרצה ברקע. הצגת ההתקדמות", pal, pal.accentFill) { if (!a.busy()) build() },
                buttonLp()
            )
        }
        pcCard()
        diskCard()
        deleteCard()
    }

    // ---- PC ----

    private fun pcCard() {
        val c = card("גיבוי למחשב בבית")
        if (!cfg.pcReady) {
            c.addView(text("עוד לא הוגדר מחשב. צריך במחשב תיקייה משותפת, ופעם אחת להזין כאן את פרטי החיבור."))
            c.addView(a.button("הגדרת חיבור למחשב", pal, pal.accentFill) { a.push(BackupSetupScreen(a)) }, buttonLp())
            return
        }
        c.addView(text("מחשב: ${cfg.host} · תיקייה: ${cfg.share}\nשם הגיבוי: ${cfg.name}"))
        c.addView(text(
            if (cfg.lastPc == 0L) "עוד לא גובה." else "גיבוי אחרון שהושלם: ${fmtDateTime(cfg.lastPc)}",
            if (cfg.lastPc == 0L) pal.warn else pal.text
        ))
        cfg.lastError?.let { c.addView(text("בפעם האחרונה: $it", pal.warn, 14f)) }
        cfg.lastCheck?.let { c.addView(text("בדיקה מלאה אחרונה: $it", pal.text2, 14f)) }
        val count = text("סופר…", pal.text2, 14f)
        c.addView(count)
        if (cfg.auto && cfg.lastAuto > 0) {
            val quiet = System.currentTimeMillis() - cfg.lastAuto > 3 * 86_400_000L
            c.addView(text(
                "הפעולה האוטומטית רצה לאחרונה: ${fmtDateTime(cfg.lastAuto)}" +
                    (if (quiet) ". אם הטלפון היה בטעינה מאז, כנראה הוא עוצר אותה." else ""),
                if (quiet) pal.warn else pal.text2, 14f
            ))
        }
        a.async({
            val key = cfg.pcDest
            val all = Backup.items(a.archive, cfg)
            all.size to if (key.isEmpty()) 0 else Backup.log(a.archive, key).let { log -> all.count { log.remote(it.file, it.size) != null } }
        }) { (n, done) ->
            count.text = if (done >= n) "✓ כל ${fmtCount(n)} הפריטים נמצאים במחשב."
            else "במחשב: ${fmtCount(done)} מתוך ${fmtCount(n)} פריטים. חסרים ${fmtCount(n - done)}."
        }
        c.addView(a.button("גיבוי עכשיו", pal, pal.accentFill) { runPc() }, buttonLp())
        c.addView(a.button("בדיקה שהכול באמת נמצא במחשב", pal) { pickVerify() }, buttonLp())
        c.addView(check("גיבוי אוטומטי (כשהטלפון בטעינה ומחובר למחשב)", cfg.auto) {
            cfg.auto = it
            AutoWork.schedule(a)
        }, buttonLp())
        c.addView(check("לגבות גם תמונות שעוד לא עברו לארכיון (מצלמה, צילומי מסך)", cfg.includeGallery) {
            cfg.includeGallery = it
            build()
        })
        c.addView(check("לגבות גם את התמונות והסרטונים של וואטסאפ", cfg.includeWa) { cfg.includeWa = it; build() })
        c.addView(a.button("שינוי פרטי החיבור", pal) { a.push(BackupSetupScreen(a)) }, buttonLp())
        c.addView(a.label("הגיבוי האוטומטי לא פועל?", 15f, pal.accent, bold = true).apply {
            setPadding(0, a.dpi(12), 0, 0)
            setOnClickListener { autoHelp(a) }
        })
        c.addView(a.label("גיבוי בלי WiFi: נקודה חמה או כבל USB", 15f, pal.accent, bold = true).apply {
            setPadding(0, a.dpi(12), 0, 0)
            setOnClickListener { noWifiHelp(a) }
        })
    }

    private fun runPc() {
        if (a.busy()) return
        val p = a.Progress("מגבה למחשב…", canHide = true)
        a.job("גיבוי למחשב", {
            p.update("מתחבר למחשב", 0, 0)
            SmbTarget.openSaved(a, cfg).use { t ->
                val owner = Backup.checkOwner(t, cfg.name, cfg)
                if (owner == Backup.Owner.OTHER_PHONE) {
                    error("במחשב כבר יש גיבוי בשם „${cfg.name}“ מטלפון אחר. אפשר לבחור שם אחר ב„שינוי פרטי החיבור“.")
                }
                p.update("בודק מה חסר במחשב", 0, 0)
                val key = Backup.destKey(a.archive, t, cfg.name, owner, "pc")
                cfg.pcDest = key
                val r = Backup.run(a.archive, cfg, t, key, { d, n -> p.update("הועתקו", d, n) }, { p.cancel.get() })
                if (r.left == 0) {
                    Backup.record(cfg, r, disk = false)
                    if (cfg.deleteMode != 0) p.update("מפנה מקום לפי ההגדרה", 0, 0)
                    Backup.autoDelete(a.archive, cfg, t, key, r) { p.cancel.get() }
                } else {
                    cfg.lastError = r.stopReason
                }
                r
            }
        }, p) { r -> done(r, "למחשב") }
    }

    private fun pickVerify() {
        // Real buttons: as a plain list, the two choices looked like an explanation with nothing to press but "cancel".
        val box = a.vbox().apply { setPadding(a.dpi(24), a.dpi(4), a.dpi(24), a.dpi(8)) }
        val dlg = AlertDialog.Builder(a).setTitle("בדיקת הגיבוי במחשב")
            .setView(ScrollView(a).apply { addView(box) })
            .setNegativeButton("ביטול", null).create()
        fun choice(name: String, about: String, fill: Int?, deep: Boolean) {
            box.addView(text(about, pal.text))
            box.addView(a.button(name, pal, fill) { dlg.dismiss(); verifyPc(deep) }, buttonLp().apply { bottomMargin = a.dpi(12) })
        }
        choice(
            "התחלת בדיקה מלאה",
            "קוראת כל קובץ מהמחשב ומשווה אותו לטלפון. לוקחת זמן, אבל יכולה לרוץ ברקע. אם עוצרים אותה, היא ממשיכה בפעם הבאה מאותה נקודה.",
            pal.accentFill, deep = true
        )
        choice("התחלת בדיקה מהירה", "בודקת רק שכל קובץ נמצא במחשב, ובגודל הנכון.", null, deep = false)
        dlg.show()
    }

    /** Asks the PC about every file marked as backed up; what's missing or damaged there is copied again next time. */
    private fun verifyPc(deep: Boolean) {
        if (a.busy()) return
        val p = a.Progress("בודק את הגיבוי במחשב…", canHide = true)
        a.job("בדיקת הגיבוי", {
            p.update("מתחבר למחשב", 0, 0)
            SmbTarget.openSaved(a, cfg).use { t ->
                val owner = Backup.checkOwner(t, cfg.name, cfg)
                if (owner == Backup.Owner.OTHER_PHONE) error("במחשב יש גיבוי בשם „${cfg.name}“ מטלפון אחר.")
                val key = Backup.destKey(a.archive, t, cfg.name, owner, "pc")
                cfg.pcDest = key
                val r = Backup.verify(a.archive, key, t, deep, { d, n -> p.update("נבדקו", d, n) }, { p.cancel.get() })
                // Kept here and not when the window opens: the app's screen may be gone by then.
                if (deep) cfg.lastCheck = "${fmtDateTime(System.currentTimeMillis())}\n${checkText(r, deep)}"
                r
            }
        }, p) { r ->
            val again = r.missing + r.damaged
            AlertDialog.Builder(a).setTitle("בדיקת הגיבוי")
                .setMessage(checkText(r, deep))
                .setPositiveButton(if (again > 0) "גיבוי עכשיו" else "אישור") { _, _ -> if (again > 0) runPc() }
                .show()
            build()
        }
    }

    private fun checkText(r: Backup.Check, deep: Boolean): String {
        val again = r.missing + r.damaged
        val lines = ArrayList<String>()
        if (r.stopped) lines += "הבדיקה נעצרה לפני הסוף." + (if (deep) " בפעם הבאה היא תמשיך מאותה נקודה." else "")
        if (r.missing > 0) lines += "${fmtCount(r.missing)} קבצים לא נמצאו במחשב בגודל הנכון (אולי נמחקו שם)."
        if (r.damaged > 0) lines += "${fmtCount(r.damaged)} קבצים במחשב שונים ממה שבטלפון, או שאי אפשר לקרוא אותם."
        if (again > 0) lines += "הם יועתקו שוב בגיבוי הבא."
        if (r.lost > 0) lines += "${fmtCount(r.lost)} קבצים שגובו בעבר לא נמצאו במחשב, וגם בטלפון הם כבר לא נמצאים."
        if (again == 0 && r.lost == 0 && !r.stopped) lines += "✓ כל מה שמסומן כ„גובה“ נמצא במחשב, בגודל הנכון."
        if (deep) lines += "${fmtCount(r.compared + r.resumed)} קבצים הושוו לטלפון במלואם, וזהים לגמרי" +
            (if (r.resumed > 0) " (מהם ${fmtCount(r.resumed)} לפני שהבדיקה נעצרה בפעם הקודמת)." else ".")
        if (deep && r.sizeOnly > 0) lines += "${fmtCount(r.sizeOnly)} קבצים כבר לא נמצאים בטלפון (או השתנו בו), ולכן נבדק רק שהם במחשב ובגודל הנכון."
        return lines.joinToString("\n")
    }

    private fun done(r: Backup.Result, where: String) {
        a.rescan(r.deletedPaths)
        val lines = mutableListOf("הועתקו $where: ${fmtCount(r.copied)} (${fmtSize(r.bytes)})")
        if (r.failed > 0) lines += "${r.failedText()}. הם ינסו שוב בפעם הבאה."
        if (r.left > 0) lines += "נשארו להעתקה: ${fmtCount(r.left)} – אפשר להמשיך מתי שרוצים."
        r.stopReason?.let { lines += "\n$it" }
        if (r.tooBig > 0) lines += "\n${fmtCount(r.tooBig)} קבצים גדולים מ-4GB לא נכנסו לדיסק. כנראה הוא בפורמט FAT32, " +
            "שלא מקבל קבצים כאלה. אפשר לפרמט אותו במחשב ל-exFAT (זה מוחק את מה שיש עליו), או לגבות אותם למחשב."
        if (r.copied == 0 && r.failed == 0 && r.left == 0 && r.tooBig == 0) lines[0] = "הכול כבר היה בגיבוי ✓"
        if (r.deleted > 0) lines += "נמחקו מהטלפון (שמורים בגיבוי): ${fmtCount(r.deleted)} · ${fmtSize(r.freed)}"
        val title = when {
            r.left > 0 -> "הגיבוי עוד לא הושלם"
            r.failed + r.tooBig > 0 -> "הגיבוי הסתיים, אבל לא הכול הועתק"
            else -> "הגיבוי הסתיים"
        }
        AlertDialog.Builder(a).setTitle(title).setMessage(lines.joinToString("\n"))
            .setPositiveButton("אישור", null).show()
        build()
    }

    // ---- disk ----

    private fun diskCard() {
        val c = card("גיבוי לדיסק נייד")
        c.addView(text("מחברים לטלפון דיסק או כרטיס זיכרון (בכבל USB-C), והגיבוי נשמר בו בתיקייה „${Backup.DISK_FOLDER}“."))
        if (cfg.lastDisk > 0) c.addView(text("גיבוי אחרון לדיסק: ${fmtDateTime(cfg.lastDisk)}", pal.text))
        if (cfg.lastDisk > 0 && cfg.diskFailed > 0) {
            c.addView(text("${fmtCount(cfg.diskFailed)} קבצים לא נכנסו אליו.", pal.warn, 14f))
        }
        val vols = Scanner.volumes(a).drop(1).filter { it.second.path != a.archive.root.parentFile?.path }
        if (vols.isEmpty()) {
            c.addView(text("לא מחובר כרגע דיסק.", pal.text))
            c.addView(a.button("בדיקה שוב", pal) { build() }, buttonLp())
            return
        }
        for ((label, dir) in vols) {
            c.addView(a.button("גיבוי ל$label", pal, pal.accentFill) { withName { runDisk(label, dir) } }, buttonLp())
        }
    }

    /** The disk backup needs a name too (the PC setup asks for it); ask here if it's missing. */
    private fun withName(then: () -> Unit) {
        if (cfg.name.isNotEmpty()) { then(); return }
        val input = EditText(a).apply { hint = "למשל: דוד"; setSingleLine() }
        AlertDialog.Builder(a).setTitle("שם הגיבוי")
            .setMessage("כל בן משפחה מקבל תיקייה משלו בגיבוי. איך לקרוא לתיקייה שלך?")
            .setView(a.vbox().apply { setPadding(a.dpi(24), 0, a.dpi(24), 0); addView(input) })
            .setPositiveButton("המשך") { _, _ ->
                val n = BackupConfig.cleanName(input.text.toString())
                if (n.isEmpty()) return@setPositiveButton
                cfg.name = n
                then()
            }
            .setNegativeButton("ביטול", null).show()
    }

    private fun runDisk(label: String, dir: File) {
        if (a.busy()) return
        val p = a.Progress("מגבה לדיסק…", canHide = true)
        a.job("גיבוי לדיסק", {
            val base = File(dir, Backup.DISK_FOLDER)
            base.mkdirs()
            if (!base.isDirectory) error("אין אפשרות לכתוב לדיסק הזה")
            FileTarget(base, label).use { t ->
                val owner = Backup.checkOwner(t, cfg.name, cfg)
                if (owner == Backup.Owner.OTHER_PHONE) {
                    error("בדיסק כבר יש גיבוי בשם „${cfg.name}“ מטלפון אחר.")
                }
                val key = Backup.destKey(a.archive, t, cfg.name, owner, "disk")
                cfg.diskDest = key
                val r = Backup.run(a.archive, cfg, t, key, { d, n -> p.update("הועתקו", d, n) }, { p.cancel.get() })
                Backup.record(cfg, r, disk = true)
                r
            }
        }, p) { r -> done(r, "לדיסק") }
    }

    // ---- freeing space ----

    private fun deleteCard() {
        val c = card("פינוי מקום בטלפון")
        c.addView(text(
            "מה שנמצא בגיבוי במחשב אפשר למחוק מהטלפון. אחרי המחיקה המחשב הוא העותק היחיד – " +
                "לכן כדאי שיהיה גם עותק בדיסק."
        ))
        c.addView(a.button("הצגת מה שכבר גובה (למחיקה ידנית)", pal) {
            a.push(GalleryScreen(a, ArchiveLibrary(a), initialPlace = PLACE_BACKED_UP))
        }, buttonLp())
        val mode = cfg.deleteMode
        val desc = when (mode) {
            0 -> "כבויה"
            1 -> "פעילה: קבוצות וואטסאפ – ${cfg.deleteGroups.joinToString(", ").ifEmpty { "לא נבחרו" }}"
            else -> "פעילה: ${BackupConfig.DELETE_MODES[mode]}"
        } + (if (mode != 0) "\nרק מה שצולם לפני יותר מ-${cfg.deleteDays} יום, ורק אחרי שנבדק שהוא במחשב." else "")
        c.addView(text("מחיקה אוטומטית: $desc", if (mode == 0) pal.text2 else pal.text))
        c.addView(a.button("שינוי המחיקה האוטומטית", pal) { pickDeleteMode() }, buttonLp())
    }

    private fun pickDeleteMode() {
        AlertDialog.Builder(a).setTitle("מה למחוק מהטלפון אחרי הגיבוי?")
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
            AlertDialog.Builder(a).setMessage("עדיין לא תויגו קבוצות. מתייגים במסך וואטסאפ ← „לפי קבוצה“.")
                .setPositiveButton("אישור", null).show()
            return
        }
        val on = BooleanArray(groups.size) { groups[it] in cfg.deleteGroups }
        AlertDialog.Builder(a).setTitle("אילו קבוצות?")
            .setMultiChoiceItems(groups, on) { _, i, v -> on[i] = v }
            .setPositiveButton("המשך") { _, _ ->
                val chosen = groups.filterIndexed { i, _ -> on[i] }.toSet()
                if (chosen.isEmpty()) a.toast("לא נבחרו קבוצות, ולכן לא השתנה כלום") else pickDays(1, chosen)
            }
            .setNegativeButton("ביטול", null).show()
    }

    /** Nothing is saved before the last confirmation; [groups] are those chosen for mode 1. */
    private fun pickDays(mode: Int, groups: Set<String>? = null) {
        val days = intArrayOf(7, 30, 90, 365)
        val labels = days.map { "מה שצולם לפני יותר מ-${if (it == 365) "שנה" else "$it יום"}" }.toTypedArray()
        AlertDialog.Builder(a).setTitle("מאיזה גיל?")
            .setItems(labels) { _, i ->
                AlertDialog.Builder(a).setTitle("להפעיל מחיקה אוטומטית?")
                    .setMessage(
                        "אחרי כל גיבוי למחשב יימחקו מהטלפון: " +
                            (groups?.let { "קבוצות וואטסאפ (${it.joinToString(", ")})" } ?: BackupConfig.DELETE_MODES[mode]) +
                            ", ${labels[i]}.\n\n" +
                            "נמחק רק מה שנקרא באותו רגע מהמחשב ונמצא זהה. מועדפים לא נמחקים. המחיקה סופית – בלי סל מחזור – " +
                            "והעותק היחיד יהיה במחשב (ובדיסק, אם מגבים גם אליו)." +
                            (if (mode != 3) "\nבצ'אטים של וואטסאפ התמונות שנמחקו יופיעו מטושטשות." else "")
                    )
                    .setPositiveButton("הפעלה") { _, _ ->
                        if (groups != null) cfg.deleteGroups = groups
                        cfg.deleteMode = mode
                        cfg.deleteDays = days[i]
                        build()
                    }
                    .setNegativeButton("ביטול", null).show()
            }.show()
    }
}

/** What the automatic backup needs, and the battery setting that often stops it. */
fun autoHelp(a: MainActivity) {
    AlertDialog.Builder(a).setTitle("גיבוי אוטומטי")
        .setMessage(
            "הגיבוי האוטומטי רץ כמה פעמים ביום, רק כשהטלפון בטעינה, והמחשב דלוק (לא במצב שינה) ומחובר לאותה רשת. " +
                "סרטון גדול מאוד יכול להתפרס על כמה פעמים; כל פעם ממשיכה מהמקום שבו הקודמת נעצרה.\n\n" +
                "אם הוא לא רץ בכלל, כנראה הטלפון עוצר את האפליקציה כדי לחסוך בסוללה. בהגדרות האפליקציה נכנסים ל„סוללה“ " +
                "ובוחרים „ללא הגבלה“. בטלפון סמסונג כדאי גם: הגדרות ← סוללה ← מגבלות שימוש ברקע, ולהוסיף את האפליקציה " +
                "לרשימת האפליקציות שלא נכנסות למצב שינה אף פעם. (השמות משתנים קצת בין הדגמים.)"
        )
        .setPositiveButton("הגדרות האפליקציה") { _, _ ->
            runCatching {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
            }
        }
        .setNegativeButton("סגירה", null).show()
}

/** How to back up through the phone's hotspot or a USB cable, and why it costs nothing from the data plan. */
fun noWifiHelp(a: MainActivity) {
    AlertDialog.Builder(a).setTitle("גיבוי בלי WiFi")
        .setMessage(
            "אפשר לחבר את המחשב ישירות לטלפון, בלי ה-WiFi של הבית:\n\n" +
                "• נקודה חמה: מדליקים בטלפון „נקודה חמה“ ומחברים אליה את המחשב.\n" +
                "• כבל USB: מחברים את הטלפון למחשב, ובהגדרות הטלפון מדליקים „שיתוף אינטרנט ב-USB“ (USB tethering).\n\n" +
                "בפעם הראשונה ברשת כזו, במחשב: הגדרות ← רשת ואינטרנט ← החיבור ← לבחור „רשת פרטית“. " +
                "ברשת „ציבורית“ Windows חוסם שיתוף קבצים.\n\n" +
                "הגיבוי עצמו לא עובר באינטרנט ולא נספר בחבילת הגלישה. אבל המחשב עלול לגלוש דרך הטלפון " +
                "(עדכונים, OneDrive), ולכן כדאי לכבות בטלפון „נתונים ניידים“ בזמן הגיבוי.\n\n" +
                "כתובת המחשב משתנה בכל חיבור כזה; האפליקציה מוצאת אותו לבד, אחרי שהתחברה אליו פעם אחת מגרסה 0.5.2."
        )
        .setPositiveButton("הבנתי", null).show()
}

/** Connection details for the PC's shared folder, checked before they are saved. */
class BackupSetupScreen(a: MainActivity) : Screen(a) {
    private val cfg = BackupConfig(a)
    override val view: View
    private val name = field("למשל: דוד", cfg.name)
    private val host = field("למשל: 192.168.1.20", cfg.host)
    private val share = field("שם התיקייה המשותפת", cfg.share.ifEmpty { Backup.DISK_FOLDER })
    private val user = field("שם המשתמש במחשב", cfg.user)
    private val pass = field(if (cfg.password != null) "שמורה (להשאיר ריק כדי לא לשנות)" else "הסיסמה של המשתמש", "").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    init {
        val (v, body) = a.page("חיבור למחשב")
        view = v
        fun row(title: String, f: EditText, note: String? = null) {
            body.addView(a.label(title, 15f, pal.text, bold = true).apply { setPadding(0, a.dpi(14), 0, 0) })
            body.addView(f, lp(MATCH, WRAP))
            if (note != null) body.addView(a.label(note, 13f, pal.muted))
        }
        body.addView(a.label(
            "הסיסמה נשמרת בטלפון מוצפנת. האפליקציה מתחברת רק למחשב שנמצא באותה רשת כמו הטלפון (WiFi, נקודה חמה או כבל USB), בחיבור מוצפן.",
            14f, pal.text2
        ))
        row("שם הגיבוי שלך", name, "כל בן משפחה מקבל במחשב תיקייה משלו בשם הזה.")
        row("כתובת המחשב", host)
        body.addView(a.label("חיפוש מחשבים ברשת", 15f, pal.accent, bold = true).apply {
            setPadding(0, a.dpi(8), 0, 0)
            setOnClickListener { findPcs() }
        })
        row("התיקייה המשותפת", share)
        row("משתמש", user, "מומלץ משתמש נפרד לגיבוי, עם סיסמה משלו – לא הסיסמה הרגילה שלך למחשב.")
        row("סיסמה", pass)
        body.addView(a.button("חיבור ובדיקה", pal, pal.accentFill) { test(false) }, lp(MATCH, WRAP).apply {
            topMargin = a.dpi(20)
        })
    }

    private fun field(hint: String, value: String) = EditText(a).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        setTextColor(pal.text)
        setHintTextColor(pal.muted)
    }

    private fun findPcs() {
        val wait = AlertDialog.Builder(a).setMessage("מחפש מחשבים ברשתות שהטלפון מחובר אליהן…").setCancelable(false).show()
        a.async({ Lan.findPcs(a) }) { pcs ->
            wait.dismiss()
            if (pcs.isEmpty()) {
                AlertDialog.Builder(a).setMessage(
                    "לא נמצאו מחשבים עם תיקייה משותפת. האם המחשב דלוק, ומחובר לאותה רשת כמו הטלפון " +
                        "(ה-WiFi של הבית, הנקודה החמה של הטלפון או כבל USB)? אם כן, ייתכן שברשת הזו Windows חוסם שיתוף קבצים."
                ).setPositiveButton("אישור", null).setNeutralButton("נקודה חמה או כבל") { _, _ -> noWifiHelp(a) }.show()
                return@async
            }
            AlertDialog.Builder(a).setTitle("מחשבים שנמצאו")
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
            a.toast("צריך למלא את כל השדות")
            return
        }
        val wait = AlertDialog.Builder(a).setMessage("מתחבר למחשב…").setCancelable(false).show()
        a.async({
            runCatching {
                SmbTarget.open(a, h, s, u, pw).use { t ->
                    val o = Backup.checkOwner(t, n, cfg, takeOver)
                    Triple(o, if (o == Backup.Owner.OTHER_PHONE) "" else Backup.destKey(a.archive, t, n, o, "pc"), t.serverGuid to t.address)
                }
            }
        }) { r ->
            wait.dismiss()
            val (owner, key, pc) = r.getOrElse { a.toast(it.message ?: "החיבור נכשל"); return@async }
            if (owner == Backup.Owner.OTHER_PHONE) {
                AlertDialog.Builder(a).setTitle("השם כבר תפוס")
                    .setMessage("במחשב כבר יש גיבוי בשם „$n“ מטלפון אחר. זה אתה, בטלפון חדש?")
                    .setPositiveButton("כן, להמשיך את אותו גיבוי") { _, _ -> test(true) }
                    .setNegativeButton("לא, אבחר שם אחר", null).show()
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
            a.toast("החיבור למחשב הצליח")
            a.back()
        }
    }
}
