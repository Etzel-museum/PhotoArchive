package com.davidlevi.photoarchive

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View

/** The subjects of the help page, in the order they are listed. */
enum class Topic { START, GALLERY, MOVE, WHATSAPP, GOOGLE, PC, AUTO, NO_WIFI, DISK, SPACE, PRIVACY }

/** One question with its answer. */
private class Help(val title: String, val text: String)

private class HelpPage(val title: String, val icon: Int, val tint: Tint, val parts: List<Help>)

/** The list of help subjects. */
class HelpScreen(a: MainActivity) : Screen(a) {
    override val view: View

    init {
        val (v, body) = a.page(tr("עזרה", "Help"))
        view = v
        body.addView(a.list().apply {
            for (t in Topic.values()) {
                val p = helpPage(t, pal)
                addRow(a, a.row(p.title, null, p.icon, p.tint) { a.push(HelpTopicScreen(a, t)) })
            }
        }, lp(MATCH, WRAP))
    }
}

/** One subject: its questions, each in a card of its own. */
class HelpTopicScreen(a: MainActivity, topic: Topic) : Screen(a) {
    override val view: View

    init {
        val p = helpPage(topic, pal)
        val (v, body) = a.page(p.title)
        view = v
        for ((i, h) in p.parts.withIndex()) {
            body.addView(a.card().apply {
                addView(a.label(h.title, 17f, pal.text, bold = true))
                addView(a.label(h.text, 16f, pal.text2).apply {
                    setPadding(0, a.dpi(6), 0, 0)
                    setLineSpacing(0f, 1.15f)
                    setTextIsSelectable(true)
                })
            }, lp(MATCH, WRAP).apply { if (i > 0) topMargin = a.dpi(12) })
        }
        if (topic == Topic.AUTO) body.addView(a.button(tr("הגדרות האפליקציה בטלפון", "App settings on the phone"), pal, pal.accentFill) {
            runCatching {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
            }
        }, lp(MATCH, WRAP).apply { topMargin = a.dpi(16) })
    }
}

private fun h(heTitle: String, enTitle: String, he: String, en: String) = Help(tr(heTitle, enTitle), tr(he, en))

private fun helpPage(t: Topic, pal: Palette): HelpPage = when (t) {
    Topic.START -> HelpPage(tr("תחילת העבודה", "Getting started"), R.drawable.ic_photos, pal.blue, listOf(
        h("מה זה הארכיון", "What the archive is",
            "תיקייה בזיכרון הטלפון שבה נשמרות התמונות והסרטונים שהעברת מהגלריה. הם מופיעים רק באפליקציה הזו, ולא עולים ל-Google Photos.",
            "A folder on the phone that holds the photos and videos you moved out of the gallery. They appear only in this app and aren't uploaded to Google Photos."),
        h("מה עושים קודם", "What to do first",
            "1. ניהול ← גיבוי: מחברים את האפליקציה למחשב.\n2. ניהול ← העברה לארכיון: בוחרים תיקיות ומעבירים.\n3. גיבוי ← גיבוי עכשיו.\n4. בודקים שבראש מסך „ניהול“ כתוב „הכול מגובה“.",
            "1. Manage → Backup: connect the app to your PC.\n2. Manage → Move to archive: choose folders and move them.\n3. Backup → Back up now.\n4. Check that the top of \"Manage\" says \"Everything is backed up\"."),
        h("מצב פשוט", "Simple mode",
            "למי שלא רוצה להתעסק עם אפשרויות. מגדירים הכול פעם אחת, ואז: הגדרות ← מצב פשוט. במסך „ניהול“ נשארים מצב הגיבוי, „גיבוי עכשיו“ והאשפה, וכל השאר נמצא ב„כל האפשרויות“. מה שהוגדר לפעול לבד ממשיך לפעול.",
            "For anyone who doesn't want to deal with options. Set everything up once, then: Settings → Simple mode. \"Manage\" keeps only the backup status, \"Back up now\" and the trash, and everything else is under \"All options\". Whatever was set to run on its own keeps running."),
        h("הארכיון הוא לא גיבוי", "The archive isn't a backup",
            "הארכיון נמצא בטלפון. אם הטלפון אובד או מתקלקל, נשאר רק מה שגובה למחשב או לכונן נייד.",
            "The archive is on the phone. If the phone is lost or breaks, only what was backed up to a PC or a portable drive remains.")
    ))
    Topic.GALLERY -> HelpPage(tr("תמונות ומועדפים", "Photos & favorites"), R.drawable.ic_heart, pal.coral, listOf(
        h("בחירת כמה פריטים", "Selecting several items",
            "לחיצה ארוכה על תמונה מתחילה בחירה. גרירה בלי להרים את האצבע בוחרת ברצף. העיגול ליד חודש או יום בוחר את כולו.",
            "Touch and hold a photo to start selecting. Drag without lifting your finger to select a range. The circle next to a month or a day selects all of it."),
        h("גודל התמונות", "Photo size",
            "צביטה בשתי אצבעות משנה את מספר התמונות בשורה.",
            "Pinch with two fingers to change how many photos fit in a row."),
        h("מעבר מהיר לתאריך", "Jumping to a date",
            "תוך כדי גלילה מופיעה ידית בצד המסך. גוררים אותה עד לחודש הרצוי.",
            "While scrolling, a handle appears at the side of the screen. Drag it to the month you want."),
        h("סינון", "Filtering",
            "אפשר לסנן לפי שנה, תוכן (אנשים, בעלי חיים, נוף ועוד), מיקום, סוג, מקור וקבוצת וואטסאפ.",
            "Filter by year, content (people, animals, nature and more), location, type, source and WhatsApp group."),
        h("מיון לפי תוכן", "Sorting by content",
            "התמונות ממוינות בטלפון עצמו, לבד, כשהוא בטעינה והמסך כבוי. המיון הראשון יכול לקחת כמה שעות. כדי למיין מיד: ניהול ← מיון לפי תוכן. אפשר להמשיך ברקע.",
            "Photos are sorted on the phone itself, on their own, while it is charging with the screen off. The first time can take a few hours. To sort right away: Manage → Sort by content. It can go on in the background."),
        h("מועדפים", "Favorites",
            "לוחצים על הלב בתמונה פתוחה, או על הלב אחרי שבוחרים כמה תמונות. מועדפים לא נכללים במחיקה האוטומטית.",
            "Tap the heart on an open photo, or after selecting several. Favorites are never deleted automatically."),
        h("סריקה", "Scan",
            "הכפתור „סריקה“ קורא מחדש את כל הקבצים. משתמשים בו אם תמונה חסרה ברשימה.",
            "\"Scan\" reads all the files again. Use it if a photo is missing from the list.")
    ))
    Topic.MOVE -> HelpPage(tr("העברה לארכיון", "Moving to the archive"), R.drawable.ic_move, pal.amber, listOf(
        h("מה קורה בהעברה", "What moving does",
            "התמונות עוברות מהתיקיות שבחרת לארכיון, ולא תופסות מקום כפול. הן לא יופיעו יותר בגלריה של הטלפון ולא יגובו ל-Google Photos. מה שכבר הועלה לגוגל נשאר שם.",
            "Photos move from the folders you chose to the archive, without taking twice the space. They no longer appear in the phone's gallery and aren't backed up to Google Photos. What was already uploaded to Google stays there."),
        h("תמונות חדשות", "Recent photos",
            "אפשר להשאיר בגלריה תמונות מהתקופה האחרונה, למשל מהחודש האחרון. משנים את זה במסך ההעברה או בהגדרות.",
            "You can keep recent photos in the gallery, for example from the last month. Change it on the move screen or in the settings."),
        h("העברה אוטומטית", "Moving automatically",
            "כשהיא פעילה, תמונות מהתיקיות המסומנות עוברות לארכיון לבד כשהטלפון בטעינה.",
            "When it is on, photos in the checked folders move to the archive on their own while the phone is charging."),
        h("תמונות כפולות", "Duplicates",
            "תמונה שכבר נמצאת בארכיון לא נשמרת פעמיים, והעותק שבגלריה נמחק.",
            "A photo that is already in the archive isn't kept twice, and the copy in the gallery is deleted.")
    ))
    Topic.WHATSAPP -> HelpPage(tr("וואטסאפ", "WhatsApp"), R.drawable.ic_chat, pal.green, listOf(
        h("גיבוי הצ'אטים", "Chat backup",
            "וואטסאפ שומרת כל לילה גיבוי של הצ'אטים בטלפון. אם מסירים את וואטסאפ, הגיבוי הזה עלול להימחק. האפליקציה שומרת ממנו עותק בארכיון, ומשם הוא מגובה למחשב. נשמרים ${WhatsApp.KEEP_COPIES} העותקים האחרונים.",
            "Every night WhatsApp saves a backup of your chats on the phone. If WhatsApp is removed, that backup may be deleted. The app keeps a copy in the archive, and from there it is backed up to the PC. The last ${WhatsApp.KEEP_COPIES} copies are kept."),
        h("מה מגובה מוואטסאפ", "What is backed up from WhatsApp",
            "הצ'אטים, התמונות, הסרטונים, ההודעות הקוליות, קובצי השמע והמסמכים מגובים למחשב או לכונן. סטיקרים לא מגובים. הודעות קוליות ומסמכים מגובים ישר מוואטסאפ, בלי עותק בארכיון.",
            "Chats, photos, videos, voice messages, audio files and documents are backed up to the PC or the drive. Stickers aren't. Voice messages and documents are backed up straight from WhatsApp, without a copy in the archive."),
        h("העתקת תמונות לארכיון", "Copying photos to the archive",
            "התמונות נשארות בוואטסאפ, ועותק נשמר בארכיון גם אם מוחקים את הצ'אט. כל קובץ שהועתק תופס מקום פעמיים בטלפון.",
            "Photos stay in WhatsApp, and a copy is kept in the archive even if you delete the chat. Each copied file takes up space twice on the phone."),
        h("מחיקת מדיה", "Deleting media",
            "כשמוחקים תמונה של וואטסאפ מהטלפון, ההודעה נשארת בצ'אט והתמונה מופיעה בו מטושטשת.",
            "When you delete a WhatsApp photo from the phone, the message stays in the chat and the photo looks blurred."),
        h("תיוג לפי קבוצה", "Tagging by group",
            "כדי לסנן תמונות לפי קבוצה, מייצאים אותה לאפליקציה פעם אחת. בוואטסאפ, בתוך הקבוצה: ⋮ ← עוד ← ייצוא צ'אט ← „כולל מדיה“ ← „תיוג קבוצה בארכיון“. האפליקציה קוראת רק את שמות הקבצים.",
            "To filter photos by group, export the group to the app once. In WhatsApp, inside the group: ⋮ → More → Export chat → \"Include media\" → \"תיוג קבוצה בארכיון\". The app reads only the file names."),
        h("הקטנת הגיבוי לחשבון גוגל", "A smaller backup in your Google account",
            "בוואטסאפ: ⋮ ← הגדרות ← צ'אטים ← גיבוי צ'אטים, ומכבים את „כולל סרטונים“. הצ'אטים ימשיכו להישמר בגוגל, והגיבוי הבא יחליף את הקודם.",
            "In WhatsApp: ⋮ → Settings → Chats → Chat backup, and turn off \"Include videos\". Your chats are still saved to Google, and the next backup replaces the previous one."),
        h("שחזור צ'אטים", "Restoring chats",
            "ההוראות, עם שמות התיקיות בטלפון, נמצאות בניהול ← וואטסאפ ← „שחזור מעותק“.",
            "The steps, with the folder names on your phone, are in Manage → WhatsApp → \"Restore from a copy\".")
    ))
    Topic.GOOGLE -> HelpPage(tr("ייבוא מ-Google Photos", "Import from Google Photos"), R.drawable.ic_cloud, pal.purple, listOf(
        h("איך זה עובד", "How it works",
            "מבקשים מגוגל ייצוא, מורידים את הקבצים לטלפון, והאפליקציה מייבאת אותם לארכיון עם תאריכי הצילום. השלבים מופיעים במסך הייבוא.",
            "You ask Google for an export, download the files to the phone, and the app imports them into the archive with the dates they were taken. The steps are on the import screen."),
        h("לפני שמוחקים מגוגל", "Before deleting from Google",
            "1. מוודאים שכל חלקי הייצוא יובאו.\n2. מגבים למחשב ומריצים בדיקה מלאה: גיבוי ← בדיקת הגיבוי.\n3. מייבאים או מעבירים לארכיון גם תמונות שנוספו אחרי הייצוא.\n4. מכבים את הגיבוי באפליקציית Google Photos, בכל המכשירים.",
            "1. Make sure all the parts of the export were imported.\n2. Back up to the PC and run a full check: Backup → Check the backup.\n3. Also import, or move to the archive, photos added after the export.\n4. Turn off backup in the Google Photos app, on all your devices."),
        h("איפה מוחקים", "Where to delete",
            "מוחקים באתר photos.google.com. מחיקה באפליקציית Google Photos יכולה למחוק גם תמונות שנמצאות בגלריה של הטלפון.",
            "Delete on the photos.google.com website. Deleting in the Google Photos app can also delete photos that are in the phone's gallery."),
        h("האשפה של גוגל", "Google's trash",
            "תמונות שנמחקו נשארות באשפה של גוגל עד 30 יום, ואפשר לשחזר אותן משם.",
            "Deleted photos stay in Google's trash for up to 30 days and can be restored from there.")
    ))
    Topic.PC -> HelpPage(tr("גיבוי למחשב", "PC backup"), R.drawable.ic_laptop, pal.blue, listOf(
        h("הכנת המחשב", "Preparing the PC",
            "עושים את זה פעם אחת, במחשב Windows:\n1. יוצרים תיקייה, למשל „${Backup.DISK_FOLDER}“.\n2. לחיצה ימנית על התיקייה ← מאפיינים ← שיתוף ← „שיתוף…“, בוחרים משתמש ונותנים לו הרשאת קריאה/כתיבה. למשתמש צריכה להיות סיסמה.\n3. הגדרות ← רשת ואינטרנט ← החיבור הפעיל ← „רשת פרטית“.",
            "Do this once, on a Windows PC:\n1. Create a folder, for example \"${Backup.DISK_FOLDER}\".\n2. Right-click the folder → Properties → Sharing → \"Share…\", choose a user and give it Read/Write permission. The user must have a password.\n3. Settings → Network & internet → the active connection → \"Private network\"."),
        h("חיבור מהטלפון", "Connecting from the phone",
            "גיבוי ← חיבור למחשב. ממלאים שם לגיבוי, מחפשים את המחשב ברשת, וממלאים את שם התיקייה, המשתמש והסיסמה. אם אפשר, משתמשים במשתמש נפרד לגיבוי.",
            "Backup → Connect to a PC. Enter a name for the backup, find the PC on the network, and enter the folder name, the user and the password. If you can, use a separate user for the backup."),
        h("מה מועתק", "What is copied",
            "בכל גיבוי מועתקים רק פריטים חדשים. כל קובץ נקרא מהמחשב אחרי ההעתקה ומושווה למקור.",
            "Each backup copies only new items. After copying, every file is read back from the PC and compared with the original."),
        h("מה נמחק מהמחשב", "What is deleted from the PC",
            "תמונות, סרטונים וקבצים מוואטסאפ לא נמחקים מהמחשב, גם אם מחקת אותם מהטלפון. מגיבויי הצ'אטים נשמרים ${WhatsApp.KEEP_COPIES} האחרונים.",
            "Photos, videos and WhatsApp files aren't deleted from the PC, even if you deleted them from the phone. Of the chat backups, the last ${WhatsApp.KEEP_COPIES} are kept."),
        h("בדיקת הגיבוי", "Checking the backup",
            "בדיקה מהירה בודקת שכל הקבצים נמצאים במחשב. בדיקה מלאה קוראת כל קובץ ומשווה אותו לטלפון. בדיקה מלאה שנעצרה ממשיכה מאותה נקודה עד 3 ימים.",
            "A quick check makes sure all the files are on the PC. A full check reads every file and compares it with the phone. A full check that was stopped can go on from the same point for up to 3 days."),
        h("כמה טלפונים", "Several phones",
            "כל טלפון מגבה לתיקייה בשם אחר, באותה תיקייה משותפת.",
            "Each phone backs up to a folder with a different name, in the same shared folder.")
    ))
    Topic.AUTO -> HelpPage(tr("גיבוי אוטומטי", "Automatic backup"), R.drawable.ic_check, pal.good, listOf(
        h("מתי הוא פועל", "When it runs",
            "כמה פעמים ביום, כשהטלפון בטעינה והמחשב דלוק ומחובר לאותה רשת. גיבוי גדול יכול להתחלק לכמה פעמים.",
            "A few times a day, while the phone is charging and the PC is on and connected to the same network. A big backup may be split over several runs."),
        h("אם הוא לא פועל", "If it doesn't run",
            "כנראה הטלפון עוצר את האפליקציה כדי לחסוך בסוללה. בהגדרות האפליקציה נכנסים ל„סוללה“ ובוחרים „ללא הגבלה“.\n\nבסמסונג גם: הגדרות ← סוללה ← מגבלות שימוש ברקע, ומוסיפים את האפליקציה לרשימה שלא נכנסת למצב שינה. השמות משתנים מעט בין דגמים.",
            "The phone is probably stopping the app to save battery. In the app's settings, open \"Battery\" and choose \"Unrestricted\".\n\nOn Samsung also: Settings → Battery → Background usage limits, and add the app to the apps that never sleep. The names vary a little between models.")
    ))
    Topic.NO_WIFI -> HelpPage(tr("גיבוי בלי WiFi", "Backing up without WiFi"), R.drawable.ic_laptop, pal.blue, listOf(
        h("כבל USB", "USB cable",
            "מחברים את הטלפון למחשב, ובהגדרות הטלפון מפעילים „שיתוף אינטרנט ב-USB“ (USB tethering).",
            "Connect the phone to the PC, and turn on \"USB tethering\" in the phone's settings."),
        h("נקודה חמה", "Hotspot",
            "מפעילים בטלפון „נקודה חמה“ ומחברים אליה את המחשב.",
            "Turn on the phone's hotspot and connect the PC to it."),
        h("בחיבור הראשון", "The first time",
            "במחשב: הגדרות ← רשת ואינטרנט ← החיבור החדש ← „רשת פרטית“. ברשת ציבורית Windows חוסם את הגיבוי.",
            "On the PC: Settings → Network & internet → the new connection → \"Private network\". On a public network, Windows blocks the backup."),
        h("חבילת הגלישה", "Mobile data",
            "הגיבוי לא משתמש בחבילת הגלישה. המחשב עצמו עלול לגלוש דרך הטלפון, ולכן כדאי לכבות נתונים ניידים בזמן הגיבוי.",
            "The backup doesn't use your mobile data. The PC itself may go online through the phone, so turn off mobile data during the backup.")
    ))
    Topic.DISK -> HelpPage(tr("כונן נייד", "Portable drive"), R.drawable.ic_disk, pal.purple, listOf(
        h("איך מגבים", "How to back up",
            "מחברים כונן לטלפון (בחיבור USB-C או במתאם), נכנסים לגיבוי ולוחצים על שם הכונן. הקבצים נשמרים בתיקייה „${Backup.DISK_FOLDER}“.",
            "Connect a drive to the phone (USB-C or an adapter), open Backup and tap the drive's name. The files are kept in the folder \"${Backup.DISK_FOLDER}\"."),
        h("סרטונים מעל 4GB", "Videos over 4GB",
            "כונן בפורמט FAT32 לא מקבל קבצים מעל 4GB. לפני השימוש הראשון אפשר לפרמט אותו במחשב ל-exFAT. הפרמוט מוחק את כל מה שעל הכונן.",
            "A drive formatted as FAT32 can't hold files over 4GB. Before the first use you can format it as exFAT on a PC. Formatting erases everything on the drive.")
    ))
    Topic.SPACE -> HelpPage(tr("אשפה ופינוי מקום", "Trash & free space"), R.drawable.ic_trash, pal.coral, listOf(
        h("האשפה", "The trash",
            "פריטים שמחקת נשארים באשפה ${Archive.TRASH_DAYS} יום, ואז נמחקים לתמיד. עד אז אפשר לשחזר אותם: ניהול ← אשפה. המקום מתפנה רק כשהם נמחקים לתמיד.",
            "Items you delete stay in the trash for ${Archive.TRASH_DAYS} days, and are then deleted forever. Until then you can restore them: Manage → Trash. The space is freed only when they are deleted forever."),
        h("מחיקה של מה שכבר גובה", "Deleting what is backed up",
            "גיבוי ← „פריטים שגובו למחשב“ מציג את מה שאפשר למחוק מהטלפון. אחרי המחיקה העותק היחיד נמצא בגיבוי.",
            "Backup → \"Items backed up to the PC\" shows what you can delete from the phone. After deleting, the only copy is in the backup."),
        h("מחיקה אוטומטית", "Automatic deletion",
            "כבויה, אלא אם מפעילים אותה במסך הגיבוי. כשהיא פעילה, פריטים שגובו נמחקים מהטלפון לתמיד, בלי לעבור באשפה. לפני כל מחיקה הקובץ נקרא מהמחשב ומושווה למקור.",
            "Off, unless you turn it on on the backup screen. When it is on, backed up items are deleted from the phone forever, without going through the trash. Before each deletion the file is read from the PC and compared with the original.")
    ))
    Topic.PRIVACY -> HelpPage(tr("פרטיות", "Privacy"), R.drawable.ic_lock, pal.gray, listOf(
        h("לאן התמונות נשלחות", "Where your photos go",
            "רק למחשב או לכונן שבחרת. הן לא נשלחות לאינטרנט, וגם המיון לפי תוכן נעשה בטלפון.",
            "Only to the PC or the drive you chose. They aren't sent to the internet, and sorting by content is done on the phone too."),
        h("מתי האפליקציה מתחברת לאינטרנט", "When the app goes online",
            "רק בלחיצה על „בדיקת עדכונים“ בהגדרות.",
            "Only when you tap \"Check for updates\" in the settings."),
        h("הסיסמה של המחשב", "The PC password",
            "נשמרת בטלפון בצורה מוצפנת, ונשלחת רק למחשב שלך.",
            "Kept encrypted on the phone, and sent only to your PC.")
    ))
}
