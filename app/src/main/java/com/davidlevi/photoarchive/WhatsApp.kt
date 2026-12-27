package com.davidlevi.photoarchive

import android.os.Environment
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One WhatsApp data folder on the phone. [root] holds Media/, Databases/ and Backups/. */
class WaApp(val name: String, val pkg: String, val root: File) {
    /** Folder name used under the archive's WhatsApp-backup/. */
    val folder: String get() = root.name
}

object WhatsApp {
    fun installs(): List<WaApp> {
        val ext = Environment.getExternalStorageDirectory()
        return listOf(
            WaApp(tr("וואטסאפ", "WhatsApp"), "com.whatsapp", File(ext, "Android/media/com.whatsapp/WhatsApp")),
            WaApp(tr("וואטסאפ ביזנס", "WhatsApp Business"), "com.whatsapp.w4b", File(ext, "Android/media/com.whatsapp.w4b/WhatsApp Business")),
            // Before 2021 WhatsApp kept its files here; old phones often still have media left in it.
            WaApp(tr("וואטסאפ (תיקייה ישנה)", "WhatsApp (old folder)"), "com.whatsapp", File(ext, "WhatsApp"))
        ).filter { File(it.root, "Media").isDirectory || File(it.root, "Databases").isDirectory }
    }

    /**
     * A chat backup WhatsApp made on the phone: the newest full one, plus any partial
     * "msgstore-increment-…" files written after it (useless without the full one).
     */
    class ChatBackup(val full: File, val increments: List<File>) {
        val files: List<File> get() = listOf(full) + increments
        val time: Long = files.maxOf { it.lastModified() }
        val size: Long = files.sumOf { it.length() }
        /** Folder name of its copy: when WhatsApp made it. Sorts by time. */
        val stamp: String = zoned(time).format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm", Locale.US))
    }

    private fun isChatFile(name: String) = name.startsWith("msgstore") && ".crypt" in name

    /** True for a full chat backup, false for a partial one or any other file. */
    fun isFullBackup(name: String) = isChatFile(name) && !name.contains("increment", ignoreCase = true)

    /** The newest chat backup on the phone (WhatsApp makes one every night). */
    fun latestBackup(w: WaApp): ChatBackup? {
        val all = File(w.root, "Databases").listFiles()?.filter { it.isFile && isChatFile(it.name) } ?: return null
        val full = all.filter { isFullBackup(it.name) }.maxByOrNull { it.lastModified() } ?: return null
        return ChatBackup(full, all.filter { !isFullBackup(it.name) && it.lastModified() > full.lastModified() })
    }

    /** The finished copies in the archive, one folder each, named by date. */
    private fun copies(w: WaApp, archive: Archive): List<File> =
        File(archive.waBackupDir, w.folder).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()

    /** The newest copy this app saved in the archive. */
    fun lastCopy(w: WaApp, archive: Archive): File? = copies(w, archive).maxByOrNull { it.name }

    /** How many chat-backup copies are kept, on the phone and in each backup. */
    const val KEEP_COPIES = 3

    /**
     * Which copies may go, given each one's name and the size of its full backup. Keeps the newest
     * [KEEP_COPIES], and also any older one more than twice the newest one's size: after WhatsApp is
     * installed again without restoring, its new, nearly empty backups must not push out the real chats.
     */
    fun oldCopies(fullSizes: Map<String, Long>): List<String> {
        val names = fullSizes.keys.sortedDescending()
        val newest = fullSizes[names.firstOrNull() ?: return emptyList()] ?: return emptyList()
        return names.drop(KEEP_COPIES).filter { fullSizes.getValue(it) <= newest * 2 }
    }

    /**
     * Copies the newest chat backup (plus Backups/: contacts, settings, stickers) to
     * archive/WhatsApp-backup/<folder>/<date and time of the backup>, then drops old copies.
     * Written under a temporary name first, so a folder with a date is always whole.
     */
    fun copyBackup(w: WaApp, archive: Archive): File {
        val b = latestBackup(w) ?: error(tr("לא נמצא בטלפון גיבוי מלא של וואטסאפ.", "No full WhatsApp backup was found on the phone."))
        archive.ensure()
        val base = File(archive.waBackupDir, w.folder)
        val dest = File(base, b.stamp)
        if (dest.isDirectory) return dest // this very backup is already saved
        val tmp = File(base, ".tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            for (f in b.files) {
                val len = f.length()
                val time = f.lastModified()
                if (!copyVerified(f, File(tmp, f.name))) error(tr("ההעתקה נכשלה. ייתכן שאין מספיק מקום.", "Copying failed. There may not be enough space."))
                if (f.length() != len || f.lastModified() != time) error(tr("וואטסאפ מעדכנת את הגיבוי עכשיו. נסו שוב בעוד כמה דקות.", "WhatsApp is updating the backup right now. Try again in a few minutes."))
            }
            File(w.root, "Backups").listFiles()?.filter { it.isFile }?.forEach {
                val d = File(tmp, "Backups")
                d.mkdirs()
                runCatching { copyVerified(it, File(d, it.name)) }
            }
            if (!tmp.renameTo(dest)) error(tr("ההעתקה נכשלה.", "Copying failed."))
        } finally {
            tmp.deleteRecursively()
        }
        val sizes = HashMap<String, Long>()
        for (c in copies(w, archive)) {
            val full = c.listFiles()?.filter { isFullBackup(it.name) }?.maxOfOrNull { it.length() } ?: continue
            sizes[c.name] = full
        }
        for (n in oldCopies(sizes)) if (n != dest.name) File(base, n).deleteRecursively()
        return dest
    }

    /** For the automatic run: saves the newest chat backup if it isn't saved yet, is finished, and fits. */
    fun autoCopyBackup(w: WaApp, archive: Archive) {
        val b = latestBackup(w) ?: return
        if (b.stamp <= (lastCopy(w, archive)?.name ?: "")) return
        // Maybe still being written; the next run takes it.
        if (System.currentTimeMillis() - b.time < 10 * 60_000L) return
        if (archive.root.usableSpace < b.size + RESERVE) return
        copyBackup(w, archive)
    }

    private fun mediaDirs(w: WaApp): List<File> =
        File(w.root, "Media").listFiles()?.filter {
            // "Documents" also holds photos/videos sent as a document (full quality); only those are listed.
            it.isDirectory && (it.name.endsWith("Images") || it.name.endsWith("Video") || it.name.endsWith("Video Notes") ||
                it.name.endsWith("Animated Gifs") || it.name.endsWith("Documents"))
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

    /** The folders of voice messages and audio, where every file counts, whatever its type. */
    private fun isSound(f: File) = " Voice Notes/" in f.path || " Audio/" in f.path
    /** A voice message, audio file or document: what [mediaItems] doesn't list. */
    fun isOtherFile(f: File): Boolean = !f.name.startsWith(".") && (isSound(f) || !Media.isMedia(f))
    /** WhatsApp's voice messages, audio and documents where they are. Only for the backup: they aren't shown, copied to the archive or deleted. */
    fun otherFiles(w: WaApp, archive: Archive, fresh: Boolean): List<DirCache.Info> {
        val dirs = File(w.root, "Media").listFiles()?.filter {
            it.isDirectory && (it.name.endsWith("Voice Notes") || it.name.endsWith("Audio") || it.name.endsWith("Documents"))
        } ?: emptyList()
        return archive.waFilesCache.list(dirs, fresh).filter { it.size > 0 }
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
    override val title = w.name
    override val sources = listOf(Src.WA_RECEIVED, Src.WA_SENT)
    override fun load(fresh: Boolean) = WhatsApp.mediaItems(w, a.archive, fresh = fresh)
}
