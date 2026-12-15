package com.davidlevi.photoarchive

import android.app.AlertDialog
import android.view.View
import android.widget.CheckBox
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
            copyCard(w)
        }
        autoCopyCard()
    }

    /** A copy in the archive: WhatsApp keeps its files, so the chats stay whole, and deleting a chat loses nothing. */
    private fun copyCard(w: WaApp) {
        val c = card("עותק בארכיון")
        c.addView(text(
            "התמונות והסרטונים נשארים בוואטסאפ, ועותק שלהם נשמר בארכיון – כך הם לא הולכים לאיבוד " +
                "גם אם מוחקים צ'אט, קבוצה או את וואטסאפ. כל קובץ שמועתק תופס מקום פעמיים בטלפון."
        ))
        val status = text("סופר…", pal.text)
        c.addView(status)
        a.async({ WhatsApp.mediaItems(w, a.archive) to WhatsApp.notCopied(w, a.archive, null, fresh = false) }) { (all, left) ->
            status.text = if (left.isEmpty()) "כל ${fmtCount(all.size)} הקבצים כבר שמורים בארכיון ✓"
            else "שמורים בארכיון: ${fmtCount(all.size - left.size)} מתוך ${fmtCount(all.size)}\n" +
                "עוד לא: ${fmtCount(left.size)} · ${fmtSize(left.sumOf { it.size })}"
        }
        c.addView(a.button("העתקה לארכיון", pal, pal.accentFill) {
            if (a.busy()) return@button
            pickScope("מה להעתיק לארכיון?", {}) { groups -> confirmCopy(w, groups) }
        }, buttonLp())
    }

    /** All of WhatsApp (null) or chosen tagged groups. Without tagged groups it is simply all. */
    private fun pickScope(title: String, onCancel: () -> Unit, onPick: (Set<String>?) -> Unit) {
        val names = a.archive.groups().values.toSortedSet().toList()
        if (names.isEmpty()) { onPick(null); return }
        AlertDialog.Builder(a).setTitle(title)
            .setItems(arrayOf("כל התמונות והסרטונים", "רק קבוצות מסוימות…")) { _, i ->
                if (i == 0) { onPick(null); return@setItems }
                val checked = BooleanArray(names.size)
                AlertDialog.Builder(a).setTitle("אילו קבוצות?")
                    .setMultiChoiceItems(names.toTypedArray(), checked) { _, j, on -> checked[j] = on }
                    .setPositiveButton("אישור") { _, _ ->
                        val chosen = names.filterIndexed { j, _ -> checked[j] }.toSet()
                        if (chosen.isEmpty()) onCancel() else onPick(chosen)
                    }
                    .setNegativeButton("ביטול") { _, _ -> onCancel() }
                    .setOnCancelListener { onCancel() }
                    .show()
            }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun confirmCopy(w: WaApp, groups: Set<String>?) {
        a.async({ WhatsApp.notCopied(w, a.archive, groups) }) { todo ->
            if (todo.isEmpty()) {
                AlertDialog.Builder(a).setMessage("הכול כבר שמור בארכיון ✓").setPositiveButton("אישור", null).show()
                return@async
            }
            val bytes = todo.sumOf { it.size }
            val free = a.archive.root.usableSpace
            var msg = "להעתיק ${fmtCount(todo.size)} תמונות וסרטונים (${fmtSize(bytes)}) לארכיון?\n" +
                "בוואטסאפ שום דבר לא משתנה.\n\nפנוי בטלפון: ${fmtSize(free)}"
            if (bytes + 500L * 1024 * 1024 > free) msg += "\n\n⚠ אין מספיק מקום לכולם. ההעתקה תיעצר כשיישארו 500MB פנויים."
            AlertDialog.Builder(a).setTitle("העתקה לארכיון").setMessage(msg)
                .setPositiveButton("העתקה") { _, _ -> runCopy(w, groups) }
                .setNegativeButton("ביטול", null).show()
        }
    }

    private fun runCopy(w: WaApp, groups: Set<String>?) {
        if (a.busy()) return
        val p = a.Progress("מעתיק לארכיון…")
        a.job("העתקה לארכיון", {
            WhatsApp.copyToArchive(w, a.archive, groups, { d, t -> p.update("הועתקו", d, t) }, { p.cancel.get() })
        }, p) { r ->
            val lines = mutableListOf("הועתקו לארכיון: ${fmtCount(r.copied)} (${fmtSize(r.bytes)})")
            if (r.already > 0) lines += "כבר היו בארכיון: ${fmtCount(r.already)}"
            if (r.failed > 0) lines += "לא הצליחו: ${fmtCount(r.failed)}"
            if (r.noSpace) lines += "\nההעתקה נעצרה כי המקום בטלפון כמעט נגמר."
            else if (r.left > 0) lines += "\nההעתקה נעצרה לפני הסוף. בפעם הבאה היא תמשיך מאותה נקודה."
            AlertDialog.Builder(a).setTitle("סיום").setMessage(lines.joinToString("\n"))
                .setPositiveButton("אישור", null).show()
            build()
        }
    }

    private fun autoCopyCard() {
        val c = card("העתקה אוטומטית לארכיון")
        val info = text("")
        val box = CheckBox(a).apply {
            text = "להעתיק לבד תמונות וסרטונים חדשים מוואטסאפ"
            textSize = 16f
            setTextColor(pal.text)
            isChecked = cfg.waCopyMode > 0
        }
        fun refresh() {
            info.text = when (cfg.waCopyMode) {
                0 -> "כבוי."
                1 -> "פעיל לקבוצות: ${cfg.waCopyGroups.sorted().joinToString(", ")}."
                else -> "פעיל לכל התמונות והסרטונים."
            } + if (cfg.waCopyMode > 0) " פועל כמה פעמים ביום, כשהטלפון בטעינה. " +
                "את ההעתקה הראשונה (הגדולה) עדיף לעשות בכפתור „העתקה לארכיון“." else ""
        }
        box.setOnCheckedChangeListener { _, on ->
            if (!on) {
                cfg.waCopyMode = 0
                AutoWork.schedule(a)
                refresh()
                return@setOnCheckedChangeListener
            }
            pickScope("מה להעתיק אוטומטית?", { box.isChecked = false }) { groups ->
                cfg.waCopyGroups = groups ?: emptySet()
                cfg.waCopyMode = if (groups == null) 2 else 1
                AutoWork.schedule(a)
                refresh()
            }
        }
        c.addView(box)
        c.addView(info)
        refresh()
    }

    private fun backupCard(w: WaApp) {
        val c = card("גיבוי הצ'אטים")
        c.addView(text(
            "וואטסאפ שומרת כל לילה גיבוי של כל הצ'אטים בזיכרון הטלפון. אם מוחקים את וואטסאפ, הגיבוי הזה נמחק איתה – " +
                "לכן כדאי לשמור ממנו עותק בארכיון. נשמרים ${WhatsApp.KEEP_COPIES} העותקים האחרונים, גם בטלפון וגם בגיבוי למחשב."
        ))
        val status = text("בודק…", pal.text)
        c.addView(status)
        c.addView(CheckBox(a).apply {
            text = "לשמור לבד כל גיבוי חדש (כשהטלפון בטעינה)"
            textSize = 16f
            setTextColor(pal.text)
            isChecked = cfg.waChatAuto
            setOnCheckedChangeListener { _, on ->
                cfg.waChatAuto = on
                AutoWork.schedule(a)
            }
        })
        a.async({ WhatsApp.latestBackup(w) to WhatsApp.lastCopy(w, a.archive) }) { (latest, copy) ->
            status.text = (if (latest == null) "לא נמצא גיבוי מלא בטלפון."
            else "הגיבוי האחרון בטלפון: ${fmtDateTime(latest.time)} · ${fmtSize(latest.size)}") +
                "\n" + (if (copy == null) "עדיין לא נשמר עותק בארכיון." else "עותק אחרון בארכיון: ${copyLabel(copy.name)}")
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

    /** "2026-12-15_02-00" -> "15.12.2026 02:00"; copies from older versions are named by date only. */
    private fun copyLabel(name: String): String {
        val m = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:_(\\d{2})-(\\d{2}))?").matchEntire(name) ?: return name
        val (y, mo, d, h, mi) = m.destructured
        return "${d.toInt()}.${mo.toInt()}.$y" + if (h.isEmpty()) "" else " $h:$mi"
    }

    private fun restoreHelp(w: WaApp) {
        AlertDialog.Builder(a).setTitle("שחזור מהעותק")
            .setMessage(
                "1. מתקינים את וואטסאפ, אבל עדיין לא פותחים אותה.\n" +
                    "2. מעתיקים את הקבצים שמתחילים ב-msgstore מהתיקייה\n${a.archive.waBackupDir.path}/${w.folder}/<תאריך>\n" +
                    "אל התיקייה\n${w.root.path}/Databases\n" +
                    "(אם בשם הקובץ יש תאריך ואין בו המילה increment, משנים אותו ל-msgstore.db.crypt עם אותו מספר בסוף.)\n" +
                    "3. פותחים את וואטסאפ ומאמתים את מספר הטלפון. וואטסאפ תציע לשחזר מהגיבוי.\n\n" +
                    "אם הופעל בוואטסאפ גיבוי מוצפן מקצה לקצה, צריך גם את הסיסמה או המפתח שלו."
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
