package com.davidlevi.photoarchive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Updates from the app's own GitHub release. Goes online only when the user taps the button.
 * version.json (written by the build) says what the newest version is and which file fits each processor.
 */
object Updater {
    private const val BASE = "https://github.com/Etzel-museum/PhotoArchive/releases/download/latest/"

    class Release(val code: Long, val name: String, val notes: String, val file: String, val size: Long, val sha256: String)

    fun installedCode(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    fun installedName(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""

    private fun dir(ctx: Context) = File(ctx.cacheDir, "update")
    private fun apk(ctx: Context, r: Release) = File(dir(ctx), "PhotoArchive-${r.code}.apk")

    private fun open(name: String): HttpURLConnection {
        val c = URL(BASE + name).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.useCaches = false
        c.setRequestProperty("User-Agent", "PhotoArchive")
        if (c.responseCode != 200) {
            c.disconnect()
            throw IOException("HTTP")
        }
        return c
    }

    /** The newest release, with the file that fits this phone. */
    fun latest(): Release {
        val text = try {
            val c = open("version.json")
            try { c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } } finally { c.disconnect() }
        } catch (e: IOException) {
            error(tr("אין חיבור לאינטרנט. נסו שוב מאוחר יותר.", "No internet connection. Try again later."))
        }
        val o = JSONObject(text)
        val files = o.getJSONObject("files")
        val abi = Build.SUPPORTED_ABIS.firstOrNull { files.has(it) } ?: "universal"
        val f = files.getJSONObject(abi)
        return Release(
            o.getLong("versionCode"), o.getString("versionName"), o.optString("notes").trim(),
            f.getString("name"), f.getLong("size"), f.getString("sha256")
        )
    }

    /** Downloads [r] and checks that it arrived whole; a file already downloaded is reused. Null if stopped. */
    fun download(ctx: Context, r: Release, progress: (doneMb: Int, totalMb: Int) -> Unit, cancelled: () -> Boolean): File? {
        val dest = apk(ctx, r)
        if (dest.length() == r.size && sha256(dest) == r.sha256) return dest
        dir(ctx).deleteRecursively()
        dir(ctx).mkdirs()
        // The installer needs room for its own copy as well.
        if (ctx.cacheDir.usableSpace < r.size * 3) error(tr("אין בטלפון מספיק מקום לעדכון.", "Not enough space on the phone for the update."))
        val part = File(dir(ctx), "update.part")
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L
        try {
            val c = open(r.file)
            try {
                c.inputStream.use { i ->
                    part.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        var shown = -1
                        while (true) {
                            if (cancelled()) return null
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            val mb = (done shr 20).toInt()
                            if (mb != shown) { shown = mb; progress(mb, (r.size shr 20).toInt()) }
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
        } catch (e: IOException) {
            error(tr("ההורדה נקטעה. בדקו את החיבור לאינטרנט ונסו שוב.", "The download was interrupted. Check your internet connection and try again."))
        }
        if (done != r.size || hex(md.digest()) != r.sha256 || !part.renameTo(dest)) {
            part.delete()
            error(tr("ההורדה לא הושלמה. נסו שוב בעוד כמה דקות.", "The download is incomplete. Try again in a few minutes."))
        }
        return dest
    }

    /** Deletes a downloaded update that is already installed (or older). */
    fun cleanup(ctx: Context) {
        val mine = installedCode(ctx)
        dir(ctx).listFiles()?.forEach {
            val code = it.name.removePrefix("PhotoArchive-").removeSuffix(".apk").toLongOrNull() ?: 0L
            if (code <= mine) it.delete()
        }
    }

    fun canInstall(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** The system screen where "install unknown apps" is allowed for this app. */
    fun askPermission(a: MainActivity) =
        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))

    /** Opens Android's installer, which asks the user and accepts only a file signed with the same key. */
    fun install(a: MainActivity, f: File) =
        a.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(a.uriOf(f), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
