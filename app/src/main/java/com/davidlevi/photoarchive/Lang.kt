package com.davidlevi.photoarchive

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.view.View
import java.util.Locale

/** Loads the language before anything else runs, also for the automatic run and the notifications. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.load(this)
    }
}

/**
 * The app's own language, chosen in the settings: Hebrew, or English. Only what is shown on the screen follows it.
 * Names written to the disk (the folders of a backup, for one) never do, or the next backup would start over.
 */
object Lang {
    @Volatile var en = false
        private set

    val locale: Locale get() = if (en) Locale.ENGLISH else Locale("he")
    val direction: Int get() = if (en) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        en = prefs(ctx).getString("lang", "he") == "en"
    }

    fun choose(ctx: Context, english: Boolean) {
        prefs(ctx).edit().putString("lang", if (english) "en" else "he").apply()
        en = english
    }

    /** For an activity's own configuration, so that its dialogs are in the same direction too. */
    fun applyTo(c: Configuration) {
        c.setLocale(locale)
        c.setLayoutDirection(locale)
    }
}

/** The text in the app's language. */
fun tr(he: String, en: String): String = if (Lang.en) en else he

fun nItems(n: Int): String =
    if (n == 1) tr("פריט אחד", "1 item") else tr("${fmtCount(n)} פריטים", "${fmtCount(n)} items")

fun nFiles(n: Int): String =
    if (n == 1) tr("קובץ אחד", "1 file") else tr("${fmtCount(n)} קבצים", "${fmtCount(n)} files")

fun nDays(n: Int): String =
    if (n == 1) tr("יום אחד", "1 day") else tr("$n ימים", "$n days")

// The buttons of nearly every window.
val OK: String get() = tr("אישור", "OK")
val CANCEL: String get() = tr("ביטול", "Cancel")
val CLOSE: String get() = tr("סגירה", "Close")
val NOT_NOW: String get() = tr("לא עכשיו", "Not now")
val NEXT: String get() = tr("המשך", "Next")
