package com.davidlevi.photoarchive

import android.os.Environment
import java.io.File
import java.time.LocalDate

/** One WhatsApp data folder on the phone. [root] holds Media/, Databases/ and Backups/. */
class WaApp(val name: String, val pkg: String, val root: File) {
    /** Folder name used under the archive's WhatsApp-backup/. */
    val folder: String get() = root.name
}

object WhatsApp {
    fun installs(): List<WaApp> {
        val ext = Environment.getExternalStorageDirectory()
        return listOf(
            WaApp("וואטסאפ", "com.whatsapp", File(ext, "Android/media/com.whatsapp/WhatsApp")),
            WaApp("וואטסאפ ביזנס", "com.whatsapp.w4b", File(ext, "Android/media/com.whatsapp.w4b/WhatsApp Business")),
            // Before 2021 WhatsApp kept its files here; old phones often still have media left in it.
            WaApp("וואטסאפ (תיקייה ישנה)", "com.whatsapp", File(ext, "WhatsApp"))
        ).filter { File(it.root, "Media").isDirectory || File(it.root, "Databases").isDirectory }
    }

    /** The newest chat backup WhatsApp made on the phone (it makes one every night). */
    fun latestBackup(w: WaApp): File? =
        File(w.root, "Databases").listFiles()
            ?.filter { it.isFile && it.name.startsWith("msgstore") && ".crypt" in it.name }
            ?.maxByOrNull { it.lastModified() }

    /** The newest copy this app saved in the archive (a folder named by date). */
    fun lastCopy(w: WaApp, archive: Archive): File? =
        File(archive.waBackupDir, w.folder).listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }

    /**
     * Copies the newest chat backup (plus Backups/: contacts, settings, stickers) to
     * archive/WhatsApp-backup/<folder>/<date>. Keeps the 3 newest copies.
     */
    fun copyBackup(w: WaApp, archive: Archive): File {
        val latest = latestBackup(w) ?: error("לא נמצא גיבוי של וואטסאפ בטלפון")
        archive.ensure()
        val base = File(archive.waBackupDir, w.folder)
        val dest = File(base, LocalDate.now().toString())
        dest.mkdirs()
        if (!copyVerified(latest, File(dest, latest.name))) error("ההעתקה נכשלה – אולי אין מספיק מקום")
        File(w.root, "Backups").listFiles()?.filter { it.isFile }?.forEach {
            val d = File(dest, "Backups")
            d.mkdirs()
            copyVerified(it, File(d, it.name))
        }
        base.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }?.drop(3)
            ?.forEach { it.deleteRecursively() }
        return dest
    }

    private fun mediaDirs(w: WaApp): List<File> =
        File(w.root, "Media").listFiles()?.filter {
            it.isDirectory && (it.name.endsWith("Images") || it.name.endsWith("Video") || it.name.endsWith("Animated Gifs"))
        } ?: emptyList()

    /**
     * WhatsApp's photos/videos where they are (they are never moved – that would break the chats).
     * [groups] tags them with their chat; [asSrc] overrides the received/sent source.
     */
    fun mediaItems(
        w: WaApp, archive: Archive, asSrc: Src? = null, fresh: Boolean = false
    ): List<MediaItem> {
        val groups = archive.groups()
        val out = ArrayList<MediaItem>()
        for (i in archive.dirCache.list(mediaDirs(w), fresh)) {
            val f = i.file
            out += MediaItem(
                f,
                Media.dateFromName(f.name) ?: i.mtime,
                asSrc ?: if (f.parentFile?.name == "Sent") Src.WA_SENT else Src.WA_RECEIVED,
                Media.isVideo(f),
                i.size,
                groups[f.name],
                inPlace = true
            )
        }
        out.sortByDescending { it.time }
        return out
    }

    /** Space always left free on the phone when copying into the archive. */
    private const val RESERVE = 500L * 1024 * 1024

    /** Which WhatsApp files already have their copy in the archive: WhatsApp path -> [size, archive path]. */
    fun copyLog(archive: Archive) = Backup.log(archive, "wa")

    /** WhatsApp files (of [groups], or all if null) that don't have a copy in the archive yet. */
    fun notCopied(w: WaApp, archive: Archive, groups: Set<String>?, fresh: Boolean = true): List<MediaItem> {
        val log = copyLog(archive)
        return mediaItems(w, archive, fresh = fresh).filter {
            (groups == null || it.group in groups) && log.remote(it.file, it.size) == null
        }
    }

    class CopyResult {
        var copied = 0
        var bytes = 0L
        var already = 0
        var failed = 0
        var left = 0
        var noSpace = false
    }

    /**
     * Copies WhatsApp's photos/videos (of [groups], or all) into the archive; WhatsApp keeps its own.
     * Each copy is read back and compared. Files whose photo is already archived just get recorded.
     * Stops at [deadline], when [cancelled], or before the phone's free space drops under 500 MB.
     */
    fun copyToArchive(
        w: WaApp,
        archive: Archive,
        groups: Set<String>?,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        deadline: Long = Long.MAX_VALUE
    ): CopyResult {
        val r = CopyResult()
        val todo = notCopied(w, archive, groups)
        if (todo.isEmpty()) return r
        archive.ensure()
        val log = copyLog(archive)
        val dups = archive.dupIndex()
        for ((i, m) in todo.withIndex()) {
            if (cancelled() || System.currentTimeMillis() > deadline) { r.left = todo.size - i; break }
            if (archive.root.usableSpace < m.size + RESERVE) { r.noSpace = true; r.left = todo.size - i; break }
            if (i % 5 == 0) progress(i, todo.size)
            if (!m.file.exists()) continue
            val got = archive.copyIn(m.file, m.time, m.src, dups)
            if (got == null) { r.failed++; continue }
            log.put(m.file, m.size, archive.rel(got.first))
            if (got.second) { r.copied++; r.bytes += m.size } else r.already++
        }
        progress(todo.size, todo.size)
        log.save()
        archive.saveIndex()
        return r
    }

    /**
     * WhatsApp files that have an copy of the same photo in the archive (e.g. imported from Google Photos).
     * Read from the disk, not the folder cache: what it finds is offered for deletion.
     */
    fun archivedCopies(w: WaApp, archive: Archive): List<MediaItem> {
        val dups = archive.dupIndex()
        return mediaItems(w, archive, fresh = true).filter { dups.find(it.file) != null }
    }
}

/** A fixed list of items as a gallery library; files deleted meanwhile drop out on reload. */
class ListLibrary(
    override val title: String,
    private val list: List<MediaItem>,
    override val sources: List<Src>
) : Library {
    override fun load(fresh: Boolean) = list.filter { it.file.exists() }
}

/** WhatsApp's media as a gallery library. */
class WaLibrary(private val a: MainActivity, private val w: WaApp) : Library {
    override val title = "${w.name} – תמונות וסרטונים"
    override val sources = listOf(Src.WA_RECEIVED, Src.WA_SENT)
    override fun load(fresh: Boolean) = WhatsApp.mediaItems(w, a.archive, fresh = fresh)
}
