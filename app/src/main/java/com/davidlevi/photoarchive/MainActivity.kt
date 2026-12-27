package com.davidlevi.photoarchive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** "Access all files" on Android 11+, the old storage permission on Android 10. */
fun Context.hasStorageAccess(): Boolean =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/**
 * The heavy job running now (moving to the archive, importing, copying a backup), or null.
 * Only one runs at a time, so two of them never move or copy the same files at once.
 */
object Jobs {
    val current = java.util.concurrent.atomic.AtomicReference<String?>(null)
}

/** A full-screen page; MainActivity keeps them on a back stack. */
abstract class Screen(val a: MainActivity) {
    val pal: Palette get() = a.pal
    abstract val view: View
    /** Called each time the screen comes to the front, also when returning from another app. */
    open fun onShow() {}
    /** Called when the screen is covered, closed, or the app goes to the background. */
    open fun onHide() {}
    /** The tab of this screen was tapped while it is already open. */
    open fun onReselect() {}
    /** True if the back press was handled inside the screen (e.g. it ended a selection). */
    open fun onBack(): Boolean = false
}

class MainActivity : Activity() {
    lateinit var pal: Palette
    lateinit var archive: Archive
    lateinit var thumbs: Thumbs

    private lateinit var frame: FrameLayout
    private val stack = ArrayList<Screen>()
    private val ui = Handler(Looper.getMainLooper())
    private var firstResume = true

    /**
     * Keeps the whole activity (windows included) in the light or dark mode it was opened in; [refreshTheme]
     * moves it to the phone's current one at a quiet moment. Left to Android, the switch at sunset would close
     * a running job's window and its summary.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(Configuration().apply {
            fontScale = 0f // "not set": keep the phone's
            uiMode = base.resources.configuration.uiMode
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshTheme()
    }

    /** The phone's own light/dark mode, now and when this activity was opened. */
    private fun phoneNight() = applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    private var openedNight = 0

    /** Only on the main screen, with no dialog open (it would take the focus) and no job running. */
    private fun refreshTheme() {
        if (phoneNight() == openedNight) return
        if (stack.size == 1 && hasWindowFocus() && Jobs.current.get() == null) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedNight = phoneNight()
        pal = Palette.of(this)
        archive = Archive.get(this)
        thumbs = Thumbs()
        window.statusBarColor = pal.bg
        window.navigationBarColor = pal.bg
        if (!pal.dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        frame = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(pal.bg)
        }
        setContentView(frame)
        if (hasAccess()) start() else push(PermissionScreen(this))
    }

    /** The app is on the screen (between onResume and onPause). */
    @Volatile var visible = false
        private set

    override fun onResume() {
        super.onResume()
        visible = true
        if (firstResume) { firstResume = false; return }
        val top = stack.lastOrNull() ?: return
        if (top is PermissionScreen) { if (hasAccess()) start() } else top.onShow()
    }

    override fun onPause() {
        super.onPause()
        visible = false
        stack.lastOrNull()?.onHide()
    }

    fun hasAccess(): Boolean = hasStorageAccess()

    fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), ASK_STORAGE
            )
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Only the storage permission: start() opens the main screen, which must not happen during a job.
        if (requestCode == ASK_STORAGE && hasAccess()) start()
    }

    private fun start() {
        stack.clear()
        async({
            archive.ensure()
            archive.purgeTrash()
            // Not while a job runs (the app was closed and opened again meanwhile): it may be downloading the update.
            if (Jobs.current.get() == null) Updater.cleanup(this)
            Takeout.backfillGoogleMarks(archive)
        }) {}
        AutoWork.schedule(this)
        push(RootScreen(this))
    }

    fun push(s: Screen) {
        stack.lastOrNull()?.onHide()
        stack += s
        display(s)
    }

    fun pop() {
        if (stack.size <= 1) {
            // While a job runs the app only steps aside, so that its progress and summary are there on return.
            if (Jobs.current.get() == null || !moveTaskToBack(true)) finish()
            return
        }
        stack.removeAt(stack.size - 1).onHide()
        display(stack[stack.size - 1])
        refreshTheme()
    }

    private fun display(s: Screen) {
        frame.removeAllViews()
        (s.view.parent as? FrameLayout)?.removeView(s.view)
        frame.addView(s.view, FrameLayout.LayoutParams(MATCH, MATCH))
        s.onShow()
    }

    fun back() {
        val top = stack.lastOrNull()
        if (top == null || !top.onBack()) pop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    /** Runs [work] on a background thread and hands its result to [done] on the main thread. */
    fun <T> async(work: () -> T, done: (T) -> Unit) {
        Thread {
            val r = runCatching(work)
            ui.post {
                if (isDestroyed) return@post
                r.onSuccess(done).onFailure { toast("שגיאה: ${it.message}") }
            }
        }.start()
    }

    /** Like [async], with a "please wait" window from the tap until it ends, so the tap never looks ignored. */
    fun <T> waiting(message: String, work: () -> T, done: (T) -> Unit) {
        val wait = AlertDialog.Builder(this).setMessage(message).setCancelable(false).show()
        async({ runCatching(work) }) { r ->
            wait.dismiss()
            r.onSuccess(done).onFailure { toast("שגיאה: ${it.message}") }
        }
    }

    /** True (after telling the user) if another heavy job is running; check before showing its dialog. */
    fun busy(): Boolean {
        val j = Jobs.current.get() ?: return false
        hiddenProgress?.let { it.reopen(); return true }
        toast("כבר מתבצעת פעולה: $j. אפשר לנסות שוב כשהיא תסתיים.")
        return true
    }

    /**
     * Like [async] for a heavy job; refused (returns false) while another one runs.
     * [progress] is closed when it ends, also if it fails.
     */
    fun <T> job(name: String, work: () -> T, progress: Progress? = null, done: (T) -> Unit): Boolean {
        if (!Jobs.current.compareAndSet(null, name)) { progress?.close(); return !busy() }
        // A long job keeps running when the app is left or the screen goes off, with a notification.
        if (progress != null) {
            askNotifications()
            progress.background = true
            JobService.start(applicationContext, name, if (progress.canStop) progress.cancel else null)
        }
        Thread {
            val r = runCatching(work)
            // Before another job may start, or this would end that one's notification.
            if (progress != null) JobService.stop(
                applicationContext, visible, r.exceptionOrNull()?.let { it.message ?: "שגיאה" }, hasSummary = !isDestroyed
            )
            Jobs.current.set(null)
            ui.post {
                progress?.close()
                if (isDestroyed) return@post
                r.onSuccess(done).onFailure {
                    // A window, not a passing message: whoever left the app meanwhile should still see it.
                    if (progress == null) toast("שגיאה: ${it.message}")
                    else AlertDialog.Builder(this).setTitle("$name – לא הושלם").setMessage(it.message ?: "שגיאה")
                        .setPositiveButton("אישור", null).show()
                }
            }
        }.start()
        return true
    }

    /** The window of a running job that was sent to the background; trying to start another job shows it again. */
    private var hiddenProgress: Progress? = null

    /**
     * A card with the live progress of the job that was sent to the background, or null if there is none.
     * A tap opens its window. There is one card at a time, and it goes away by itself when the job ends.
     */
    fun hiddenJobCard(): View? = hiddenProgress?.card()

    /**
     * A "working…" window with a bar and a stop button, the same for every long job. Keeps the screen on while open.
     * With [canHide] it can be closed while the job goes on, and the app used meanwhile (the notification shows the progress).
     */
    inner class Progress(private val title: String, val canStop: Boolean = true, canHide: Boolean = false) {
        val cancel = AtomicBoolean(false)
        /** Also shown in the notification ([JobService]). */
        @Volatile var background = false
        private val text = label("מתחיל…", 15f, pal.text)
        private val bar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal)
        /** The same two in [card], while it is shown. */
        private var card: View? = null
        private var cardText: TextView? = null
        private var cardBar: ProgressBar? = null
        private val dlg = AlertDialog.Builder(this@MainActivity)
            .setTitle(title)
            .setView(vbox().apply {
                setPadding(dpi(24), dpi(8), dpi(24), 0)
                addView(text)
                addView(bar, lp(MATCH, WRAP))
            })
            .setCancelable(false)
            .apply {
                if (canStop) setNegativeButton("עצירה") { _, _ -> cancel.set(true); toast("עוצר…") }
                if (canHide) setPositiveButton("המשך ברקע") { _, _ -> hide() }
            }
            .show()

        init {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        private fun hide() {
            hiddenProgress = this
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            toast("ממשיך ברקע. אפשר לצאת מהאפליקציה ולכבות את המסך.")
            stack.lastOrNull()?.onShow()
        }

        fun card(): View {
            dropCard()
            val t = label(text.text.toString(), 15f, pal.text)
            val b = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal)
            copyBar(b)
            val c = this@MainActivity.card().apply {
                addView(label(title, 17f, pal.text, bold = true))
                addView(t.apply { setPadding(0, dpi(6), 0, 0) })
                addView(b, lp(MATCH, WRAP))
                addView(label("לחיצה כאן: עצירה או פתיחת החלון", 14f, pal.accent))
                setOnClickListener { if (hiddenProgress === this@Progress) reopen() }
            }
            card = c
            cardText = t
            cardBar = b
            return c
        }

        private fun copyBar(to: ProgressBar) {
            to.isIndeterminate = bar.isIndeterminate
            to.max = bar.max
            to.progress = bar.progress
        }

        private fun dropCard() {
            card?.let { (it.parent as? ViewGroup)?.removeView(it) }
            card = null
            cardText = null
            cardBar = null
        }

        /** Shows the window again after [hide]. */
        fun reopen() {
            dropCard()
            hiddenProgress = null
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dlg.show()
        }

        /** From any thread. [total] 0 = length unknown. */
        fun update(what: String, done: Int, total: Int) {
            if (background) JobService.update(applicationContext, what, done, total)
            show(what, done, total)
        }

        private fun show(what: String, done: Int, total: Int) = post {
            bar.isIndeterminate = total == 0
            if (total > 0) { bar.max = total; bar.progress = done }
            text.text = if (total > 0) "$what: ${fmtCount(done)} מתוך ${fmtCount(total)}" else "$what…"
            cardText?.text = text.text
            cardBar?.let { copyBar(it) }
        }

        fun close() {
            if (hiddenProgress === this) hiddenProgress = null
            dropCard()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            runCatching { if (dlg.isShowing) dlg.dismiss() }
        }
    }

    /** Android 13+: the notification of a long job needs this permission; asked once, the job runs either way. */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val p = getSharedPreferences("prefs", MODE_PRIVATE)
        if (p.getBoolean("askedNotifications", false)) return
        p.edit().putBoolean("askedNotifications", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTIFICATIONS)
    }

    private companion object {
        const val ASK_STORAGE = 1
        const val ASK_NOTIFICATIONS = 41
    }

    fun post(r: () -> Unit) {
        ui.post { r() }
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    /** Tells the system gallery that these paths changed (moved away, deleted or restored). */
    fun rescan(paths: List<String>) {
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(this, paths.toTypedArray(), null, null)
    }

    fun uriOf(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val list = items.take(100)
        val uris = ArrayList(list.map { uriOf(it.file) })
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        i.type = when {
            list.all { it.video } -> "video/*"
            list.none { it.video } -> "image/*"
            else -> "*/*"
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "שיתוף"))
        if (items.size > list.size) toast("אפשר לשתף עד 100 פריטים בבת אחת")
    }

    fun openVideo(f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(f), "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(i) } catch (e: ActivityNotFoundException) { toast("אין בטלפון אפליקציה לניגון סרטונים") }
    }

    fun openApp(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) toast("האפליקציה לא מותקנת") else startActivity(i)
    }

    /** Title row with a back arrow (pointing right, since the app is right-to-left). */
    fun topBar(title: String, back: Boolean = true): LinearLayout = hbox().apply {
        setPaddingRelative(dpi(16), dpi(12), dpi(8), dpi(12))
        if (back) addView(label("→", 26f, pal.accent, bold = true).apply {
            setPaddingRelative(dpi(4), dpi(2), dpi(16), dpi(2))
            setOnClickListener { back() }
        })
        addView(label(title, 21f, pal.text, bold = true), lp(0, WRAP, 1f))
    }

    /** A rounded card container. */
    fun card(): LinearLayout = vbox().apply {
        background = roundRect(pal.card, dp(16f))
        setPadding(dpi(16), dpi(14), dpi(16), dpi(14))
    }

    /** Top bar + a scrolling column; returns the page and the column to fill. */
    fun page(title: String, back: Boolean = true): Pair<View, LinearLayout> {
        val body = vbox().apply { setPadding(dpi(16), dpi(4), dpi(16), dpi(24)) }
        val v = vbox().apply {
            addView(topBar(title, back))
            addView(ScrollView(this@MainActivity).apply { addView(body) }, lp(MATCH, 0, 1f))
        }
        return v to body
    }
}

/** Shown until the user grants "access all files". */
class PermissionScreen(a: MainActivity) : Screen(a) {
    override val view: View

    init {
        val (v, body) = a.page("ארכיון תמונות", back = false)
        view = v
        body.addView(a.label(
            "כדי לסדר את התמונות והסרטונים, האפליקציה צריכה גישה לקבצים בטלפון.\n\n" +
                "שום תמונה לא נשלחת לאינטרנט. האפליקציה מתחברת רק למחשב שלכם, אם תגדירו גיבוי אליו, " +
                "ולאתר ההורדות שלה, רק כשלוחצים על „בדיקת עדכון“.\n\n" +
                "במסך שייפתח, הדליקו את „גישה לכל הקבצים“ (או „אפשר ניהול של כל הקבצים“) וחזרו לכאן.",
            18f, pal.text
        ))
        body.addView(a.button("מתן הרשאה", pal, pal.accentFill) { a.requestAccess() }, lp(MATCH, WRAP).apply {
            topMargin = a.dpi(24)
        })
    }
}
