package com.davidlevi.photoarchive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

private const val DAY = 86_400_000L

/** Backup settings, kept in the app's private storage (the password only encrypted, see [Secret]). */
class BackupConfig(ctx: Context) {
    private val p = ctx.getSharedPreferences("backup", Context.MODE_PRIVATE)

    /** This phone's backup folder name on the PC/disk, e.g. "דוד". */
    var name: String
        get() = p.getString("name", "") ?: ""
        set(v) { p.edit().putString("name", v).apply() }

    /** Random id written into the backup folder, so two phones can't share one folder by mistake. */
    val phoneId: String
        get() = p.getString("phoneId", null) ?: UUID.randomUUID().toString().also { p.edit().putString("phoneId", it).apply() }

    var host: String
        get() = p.getString("host", "") ?: ""
        set(v) { p.edit().putString("host", v).apply() }
    var share: String
        get() = p.getString("share", "") ?: ""
        set(v) { p.edit().putString("share", v).apply() }
    var user: String
        get() = p.getString("user", "") ?: ""
        set(v) { p.edit().putString("user", v).apply() }
    var password: String?
        get() = p.getString("pass", null)?.let { Secret.decrypt(it) }
        set(v) { p.edit().putString("pass", v?.let { Secret.encrypt(it) }).apply() }

    /** No backup was ever completed, or the last one is over two weeks old. */
    val backupLate: Boolean get() = maxOf(lastPc, lastDisk) < System.currentTimeMillis() - 15 * DAY

    /** Files the last finished backup couldn't copy; 0 if another recent backup (PC or disk) has everything. */
    val notCopied: Int
        get() {
            val full = maxOf(if (pcFailed == 0) lastPc else 0, if (diskFailed == 0) lastDisk else 0)
            if (full >= System.currentTimeMillis() - 15 * DAY) return 0
            return if (lastPc >= lastDisk) pcFailed else diskFailed
        }

    val pcReady: Boolean get() = name.isNotEmpty() && host.isNotEmpty() && share.isNotEmpty() && user.isNotEmpty()

    /** The network the PC was last reached on ("10.0.0.0/24"): the automatic run looks for it only there and on the hotspot / USB. */
    var pcNet: String
        get() = p.getString("pcNet", "") ?: ""
        set(v) { p.edit().putString("pcNet", v).apply() }

    /** The backup PC's own id, to find it when its address changes (hotspot, USB cable). */
    var pcGuid: String
        get() = p.getString("pcGuid", "") ?: ""
        set(v) { p.edit().putString("pcGuid", v).apply() }

    /** Back up to the PC by itself while charging, whenever it can be reached (WiFi, hotspot or USB cable). */
    var auto: Boolean
        get() = p.getBoolean("auto", true)
        set(v) { p.edit().putBoolean("auto", v).apply() }
    /** Also back up WhatsApp's photos and videos (where they are). */
    var includeWa: Boolean
        get() = p.getBoolean("includeWa", true)
        set(v) { p.edit().putBoolean("includeWa", v).apply() }
    /** Also back up the photos still in the phone's normal gallery, before they are collected into the archive. */
    var includeGallery: Boolean
        get() = p.getBoolean("includeGallery", true)
        set(v) { p.edit().putBoolean("includeGallery", v).apply() }

    /** The log key of the PC folder last connected to ([Backup.destKey]); "" until the first connection. */
    var pcDest: String
        get() = p.getString("pcDest", "") ?: ""
        set(v) { p.edit().putString("pcDest", v).apply() }
    /** The same for the disk last backed up to. */
    var diskDest: String
        get() = p.getString("diskDest", "") ?: ""
        set(v) { p.edit().putString("diskDest", v).apply() }

    var lastPc: Long
        get() = p.getLong("lastPc", 0)
        set(v) { p.edit().putLong("lastPc", v).apply() }
    var lastDisk: Long
        get() = p.getLong("lastDisk", 0)
        set(v) { p.edit().putLong("lastDisk", v).apply() }
    /** How many files that last backup could not copy (a file that can't be read, over 4 GB on a FAT32 disk…). */
    var pcFailed: Int
        get() = p.getInt("pcFailed", 0)
        set(v) { p.edit().putInt("pcFailed", v).apply() }
    var diskFailed: Int
        get() = p.getInt("diskFailed", 0)
        set(v) { p.edit().putInt("diskFailed", v).apply() }
    /** When the PC was set up, and when the last "no backup for a while" notification was shown. */
    var setupAt: Long
        get() = p.getLong("setupAt", 0)
        set(v) { p.edit().putLong("setupAt", v).apply() }
    var lateNotice: Long
        get() = p.getLong("lateNotice", 0)
        set(v) { p.edit().putLong("lateNotice", v).apply() }
    /** When the automatic run last ran, to notice a phone that keeps it from running. */
    var lastAuto: Long
        get() = p.getLong("lastAuto", 0)
        set(v) { p.edit().putLong("lastAuto", v).apply() }
    /** A backup outside the phone is in use (a PC was set up, or a disk was backed up to). */
    val backupSet: Boolean get() = pcReady || lastDisk > 0
    /** What the last full check of the PC's files found, with its date; kept in case its window was never seen. */
    var lastCheck: String?
        get() = p.getString("lastCheck", null)
        set(v) { p.edit().putString("lastCheck", v).apply() }

    var lastError: String?
        get() = p.getString("lastError", null)
        set(v) { p.edit().putString("lastError", v).apply() }

    /** Move new photos from these folders into the archive by itself. */
    var autoCollect: Boolean
        get() = p.getBoolean("autoCollect", false)
        set(v) { p.edit().putBoolean("autoCollect", v).apply() }
    var collectFolders: Set<String>
        get() = p.getStringSet("collectFolders", emptySet()) ?: emptySet()
        set(v) { p.edit().putStringSet("collectFolders", v).apply() }

    /** Sort new photos by content by itself, while charging. */
    var autoSort: Boolean
        get() = p.getBoolean("autoSort", true)
        set(v) { p.edit().putBoolean("autoSort", v).apply() }
    /** Copy WhatsApp's photos/videos into the archive by itself: 0 off, 1 chosen groups, 2 all. */
    var waCopyMode: Int
        get() = p.getInt("waCopyMode", 0)
        set(v) { p.edit().putInt("waCopyMode", v).apply() }
    var waCopyGroups: Set<String>
        get() = p.getStringSet("waCopyGroups", emptySet()) ?: emptySet()
        set(v) { p.edit().putStringSet("waCopyGroups", v).apply() }

    /** Save WhatsApp's nightly chat backup in the archive by itself. */
    var waChatAuto: Boolean
        get() = p.getBoolean("waChatAuto", true)
        set(v) { p.edit().putBoolean("waChatAuto", v).apply() }

    /** Delete from the phone what is safely on the PC: 0 off, 1 chosen WhatsApp groups, 2 all of WhatsApp, 3 everything. */
    var deleteMode: Int
        get() = p.getInt("deleteMode", 0)
        set(v) { p.edit().putInt("deleteMode", v).apply() }
    var deleteGroups: Set<String>
        get() = p.getStringSet("deleteGroups", emptySet()) ?: emptySet()
        set(v) { p.edit().putStringSet("deleteGroups", v).apply() }
    /** Only items taken more than this many days ago. */
    var deleteDays: Int
        get() = p.getInt("deleteDays", 30)
        set(v) { p.edit().putInt("deleteDays", v).apply() }

    /** Where the copy of each big file into the backup folder [dest] stopped (see [Partials]). */
    fun partials(dest: String): Partials = object : Partials {
        private fun key(path: String) = "part|$dest|$path"
        override fun get(path: String): String? = p.getString(key(path), null)
        override fun set(path: String, state: String?) {
            if (state == null && !p.contains(key(path))) return
            p.edit().putString(key(path), state).apply() // null removes it
        }
    }

    companion object {
        /** Shown texts, by [deleteMode]. */
        val DELETE_MODES: Array<String> get() = arrayOf(
            tr("כבוי", "Off"),
            tr("קבוצות נבחרות בוואטסאפ", "Chosen WhatsApp groups"),
            tr("כל המדיה מוואטסאפ", "All WhatsApp media"),
            tr("הכול, כולל הארכיון, חוץ ממועדפים", "Everything, including the archive, except favorites")
        )

        /** Folder names can't hold \ / : * ? " < > |. */
        fun cleanName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "").trim().trimEnd('.')
    }
}

/**
 * Which phone files are safely in a backup: phone path -> [size, path in the backup].
 * One per backup folder (.backup-dest-<id>.json, see [Backup.destKey]), kept in the archive so it
 * survives reinstalling the app.
 */
class BackupLog(private val file: File) {
    private val map = HashMap<String, Pair<Long, String>>()
    private var dirty = 0
    private var savedAt = System.nanoTime()
    /** False if the archive couldn't be reached when this was read: such an empty log is never saved. */
    private val readable = file.parentFile?.isDirectory == true

    init {
        loadRecord(file) { text ->
            val o = JSONObject(text)
            for (k in o.keys()) {
                val e = o.getJSONArray(k)
                map[k] = e.getLong(0) to e.getString(1)
            }
        }
    }

    /** The path in the backup if [f] (with this size) was backed up, else null. */
    @Synchronized
    fun remote(f: File, size: Long): String? = map[f.path]?.takeIf { it.first == size }?.second

    @Synchronized
    fun put(f: File, size: Long, remote: String) {
        map[f.path] = size to remote
        dirty++
        saveIfDue()
    }

    /**
     * Not after every few files: with tens of thousands of them the record is megabytes long. If the app is
     * closed before it was saved, the next run finds those files in the backup and only compares them.
     */
    private fun saveIfDue() {
        if (dirty >= 50 && System.nanoTime() - savedAt > 30_000_000_000L) save()
    }

    @Synchronized
    fun forget(f: File) { if (map.remove(f.path) != null) dirty++ }

    /** The phone file [from] is now [to]: what was backed up stays marked, and isn't copied again. */
    @Synchronized
    fun move(from: File, to: File, size: Long) {
        val e = map.remove(from.path) ?: return
        if (e.first == size) map[to.path] = e
        dirty++
        saveIfDue()
    }

    /** Every entry: phone path, size, path in the backup. */
    @Synchronized
    fun entries(): List<Triple<String, Long, String>> = map.map { (k, v) -> Triple(k, v.first, v.second) }

    /** [save], if something changed since the last one. */
    @Synchronized
    fun flush() { if (dirty > 0) save() }

    @Synchronized
    fun save() {
        if (!readable) return
        dirty = 0
        savedAt = System.nanoTime()
        runCatching {
            val o = JSONObject()
            for ((k, v) in map) o.put(k, JSONArray().put(v.first).put(v.second))
            writeRecord(file, o.toString())
        }
    }
}

object Backup {
    /** Top folder for disk backups; on the PC the shared folder itself plays this part. */
    const val DISK_FOLDER = "גיבוי משפחתי"

    /** Folder of the chat-backup copies inside a backup: the only place where old files are deleted. */
    const val CHATS = "גיבוי צ'אטים"

    /** The largest file a FAT32 disk can hold is one byte under 4 GB. */
    private const val FAT32_MAX = 4L shl 30

    private val logs = HashMap<String, BackupLog>()

    fun log(archive: Archive, kind: String): BackupLog = synchronized(logs) {
        val root = archive.root
        val f = File(root, ".backup-$kind.json")
        // While the archive can't be reached (a memory card that is out), an empty log must not be remembered.
        logs[f.path] ?: if (root.isDirectory) BackupLog(f).also { logs[f.path] = it } else BackupLog(f)
    }

    /** The logs of every PC folder and disk this phone was backed up to. */
    fun destLogs(archive: Archive): List<BackupLog> =
        (archive.root.list() ?: emptyArray<String>()).filter { it.startsWith(".backup-dest-") && it.endsWith(".json") }
            .map { log(archive, it.removePrefix(".backup-").removeSuffix(".json")) }

    /**
     * Which backup folder this is, as the key of its log. The id lives in the folder itself
     * (<name>/.meta/.dest-id): a different PC, share or disk is a new folder whose log starts empty,
     * while a backup folder copied whole to another PC brings its id along and nothing is copied again.
     * [owner] is what [checkOwner] said; [legacy] is the log name used before ids ("pc"/"disk").
     */
    fun destKey(archive: Archive, t: BackupTarget, name: String, owner: Owner, legacy: String): String {
        val path = "$name/.meta/.dest-id"
        t.readText(path)?.trim()?.takeIf { it.isNotEmpty() }?.let { return "dest-$it" }
        val id = UUID.randomUUID().toString()
        t.mkdirs("$name/.meta")
        t.writeText(path, id)
        if (t.readText(path)?.trim() != id) error(tr("אי אפשר לכתוב בתיקיית הגיבוי.", "Can't write to the backup folder."))
        val key = "dest-$id"
        // A folder this phone already backed up to before ids existed keeps its log.
        val old = File(archive.root, ".backup-$legacy.json")
        if (owner == Owner.OK && old.isFile) {
            synchronized(logs) { logs.remove(old.path) }
            old.renameTo(File(archive.root, ".backup-$key.json"))
        }
        return key
    }

    /** What [verify] found. [damaged]: there, but not the same as the phone's file, or can't be read. */
    class Check {
        var missing = 0
        /** Not in the backup, and not on the phone any more either. */
        var lost = 0
        var damaged = 0
        /** Compared byte for byte (the phone still has them), and the same. */
        var compared = 0
        /** Compared before this check was stopped the last time, and not again now. */
        var resumed = 0
        /** The phone doesn't have them any more (or has changed them): only found to be there, with the right size. */
        var sizeOnly = 0
        /** Ended before it went over everything. */
        var stopped = false
    }

    /**
     * The files a full check already compared and found the same, so that one that was stopped, or lost its
     * connection, goes on from there. Forgotten when a check gets to its end, or after a few days.
     */
    private class Passed(private val file: File) {
        private val seen = HashSet<String>()
        private var out: BufferedWriter? = null
        private var unsaved = 0

        init {
            val lines = runCatching { if (file.isFile) file.readLines() else emptyList() }.getOrDefault(emptyList())
            val started = lines.firstOrNull()?.toLongOrNull() ?: 0L
            val goOn = System.currentTimeMillis() - started in 0L..3 * DAY
            if (goOn) for (i in 1 until lines.size) seen.add(lines[i])
            // Can't be written: the check itself is just as good, it only can't go on later.
            out = runCatching {
                FileOutputStream(file, goOn).bufferedWriter().also { if (!goOn) it.write("${System.currentTimeMillis()}\n") else it.write("\n") }
            }.getOrNull()
        }

        private fun line(e: Triple<String, Long, String>) = "${e.second}\t${e.third}\t${e.first}"

        fun has(e: Triple<String, Long, String>): Boolean = line(e) in seen

        @Synchronized
        fun add(e: Triple<String, Long, String>) {
            val s = line(e)
            if ('\n' in s || '\r' in s) return
            runCatching {
                out?.write(s + "\n")
                if (++unsaved >= 200) {
                    unsaved = 0
                    out?.flush()
                }
            }
        }

        fun close(finished: Boolean) {
            runCatching { out?.close() }
            if (finished) file.delete()
        }
    }

    /**
     * Checks that every file the log says is in the backup is really there, with the same size – and with
     * [deep], for files the phone still has, that every byte is the same. Forgets the ones that aren't
     * (deleted on the PC, say), so the next backup copies them again. A few files at once if the target can;
     * a deep check that was stopped goes on from where it was.
     */
    fun verify(
        archive: Archive, key: String, t: BackupTarget, deep: Boolean,
        progress: (done: Int, total: Int) -> Unit, cancelled: () -> Boolean
    ): Check {
        val log = log(archive, key)
        val all = log.entries()
        val r = Check()
        val passed = if (deep) Passed(File(archive.root, ".verify-$key.txt")) else null
        val todo = if (passed == null) all else all.filter { !passed.has(it) }
        r.resumed = all.size - todo.size
        val halt = AtomicBoolean(false)
        var done = r.resumed

        /** Checks one file and counts it in [r]. */
        fun check(e: Triple<String, Long, String>) {
            val (path, size, remote) = e
            val f = File(path)
            var whole = deep && f.length() == size
            fun compare(src: File?): Found = try {
                t.compare(src, remote, size) { cancelled() || halt.get() }
            } catch (x: Stopped) {
                throw x
            } catch (x: Exception) {
                if (!t.alive()) error(
                    tr("החיבור ל${t.label} נותק באמצע הבדיקה.", "The connection to ${t.label} was lost during the check.") +
                        (if (deep) tr(" בפעם הבאה הבדיקה תמשיך מאותה נקודה.", " Next time it goes on from the same point.") else "")
                )
                Found.DIFFERENT // it is there, but can't be read
            }
            var found = compare(if (whole) f else null)
            if (found == Found.DIFFERENT && whole && f.length() != size) {
                // Deleted or moved on the phone while it was being compared: nothing is wrong with the backup.
                whole = false
                found = compare(null)
            }
            if (found == Found.SAME) {
                if (whole) passed?.add(e)
            } else {
                log.forget(f)
            }
            synchronized(r) {
                when {
                    found == Found.MISSING -> if (f.exists()) r.missing++ else r.lost++
                    found == Found.DIFFERENT -> r.damaged++
                    whole -> r.compared++
                    else -> r.sizeOnly++
                }
                done++
                if (done % 10 == 0) progress(done, all.size)
                return
            }
        }

        fun checkAll(list: List<Triple<String, Long, String>>, workers: Int) {
            val next = AtomicInteger(0)
            together(workers) {
                try {
                    while (!halt.get()) {
                        if (cancelled()) { halt.set(true); break }
                        check(list.getOrNull(next.getAndIncrement()) ?: break)
                    }
                } catch (e: Stopped) {
                    halt.set(true)
                } catch (e: Throwable) {
                    halt.set(true) // the other threads stop too
                    throw e
                }
            }
        }

        try {
            progress(done, all.size)
            checkAll(todo.filter { it.second <= BIG }, t.parallel)
            checkAll(todo.filter { it.second > BIG }, 1)
            r.stopped = done < all.size
            if (!r.stopped) progress(all.size, all.size)
        } finally {
            passed?.close(finished = done >= all.size)
            log.save()
        }
        return r
    }

    /** One file to back up. Its date and place in the backup are worked out only when it is really copied. */
    class Item(
        val file: File,
        val size: Long,
        val media: MediaItem?,
        /** Copied before everything else. */
        val first: Boolean = false,
        place: () -> Pair<Long, String>
    ) {
        private val p by lazy(place)
        val time: Long get() = p.first
        /** Its path in the backup, under this phone's folder. */
        val remote: String get() = p.second
    }

    /** For a WhatsApp file that was copied into the archive: that copy, if it is still there. */
    fun archiveCopy(archive: Archive, f: File, size: Long): File? =
        WhatsApp.copyLog(archive).remote(f, size)?.let { File(archive.root, it) }?.takeIf { it.isFile }

    /** A file's place in a backup, and the phone's file it is a copy of. */
    class InBackup(val remote: String, val local: File)

    /**
     * Where [f] is in the [kind] backup – the file itself, or for a WhatsApp file its archive copy
     * (which is what gets backed up); null if not backed up.
     */
    fun backedUp(archive: Archive, kind: String, f: File, size: Long): InBackup? {
        val log = log(archive, kind)
        log.remote(f, size)?.let { return InBackup(it, f) }
        val copy = archiveCopy(archive, f, size) ?: return null
        return log.remote(copy, copy.length())?.let { InBackup(it, copy) }
    }

    /**
     * Everything to back up: the chat-backup copies, photos still in the phone's gallery, the archive,
     * WhatsApp's photos/videos, voice messages and documents. A gallery photo goes where its archived copy will be, so collecting it
     * later copies nothing again. A WhatsApp file that has its copy in the archive is backed up only once, as that copy;
     * [withCopied] lists it too (for deleting from the phone). [fresh] = false is faster, for showing a number only.
     */
    fun items(archive: Archive, cfg: BackupConfig, withCopied: Boolean = false, fresh: Boolean = true): List<Item> {
        val out = ArrayList<Item>()
        archive.ensure()
        // A memory card that is out would look like an archive with nothing left to back up.
        if (!archive.root.isDirectory) error(tr(
            "אין גישה לתיקיית הארכיון. אם היא בכרטיס זיכרון, בדקו שהוא בטלפון.",
            "Can't reach the archive folder. If it is on a memory card, check that the card is in the phone."
        ))
        // First, so a long photo backup never keeps the chats waiting. ".tmp" is a copy that never finished.
        archive.waBackupDir.walkTopDown().onEnter { !it.name.startsWith(".") }.filter { it.isFile }.forEach { f ->
            out += Item(f, f.length(), null, first = true) {
                f.lastModified() to "$CHATS/" + f.path.removePrefix(archive.waBackupDir.path + "/")
            }
        }
        if (cfg.includeGallery) for (f in Scanner.galleryFiles(cfg.collectFolders)) {
            out += Item(f, f.length(), null) {
                val t = Media.takenTime(f)
                t to "ארכיון/" + archive.rel(File(archive.dirFor(t), f.name))
            }
        }
        for (m in archive.items(fresh)) out += Item(m.file, m.size, m) { m.time to "ארכיון/" + archive.rel(m.file) }
        if (cfg.includeWa || withCopied) for (w in WhatsApp.installs()) {
            val media = File(w.root, "Media")
            for (m in WhatsApp.mediaItems(w, archive, fresh = fresh)) {
                val copied = archiveCopy(archive, m.file, m.size) != null
                if (if (copied) withCopied else cfg.includeWa) {
                    out += Item(m.file, m.size, m) { m.time to "וואטסאפ/${w.folder}/" + m.file.path.removePrefix(media.path + "/") }
                }
            }
            // Without a MediaItem, so [autoDelete] never touches them.
            if (cfg.includeWa) for (i in WhatsApp.otherFiles(w, archive, fresh)) {
                out += Item(i.file, i.size, null) { i.mtime to "וואטסאפ/${w.folder}/" + i.file.path.removePrefix(media.path + "/") }
            }
        }
        return out
    }

    /** The logs of the PC folder and the disk in use now. */
    private fun currentLogs(archive: Archive, cfg: BackupConfig): List<BackupLog> =
        listOf(cfg.pcDest, cfg.diskDest).filter { it.isNotEmpty() }.map { log(archive, it) }

    /** How many files are in no backup yet, neither on the PC nor on the disk. For showing only. */
    fun waiting(archive: Archive, cfg: BackupConfig): Int {
        val logs = currentLogs(archive, cfg)
        return items(archive, cfg, fresh = false).count { i -> logs.none { it.remote(i.file, i.size) != null } }
    }

    /** The same, only for what was imported from Google Photos (read from the disk: deleting from Google depends on it). */
    fun waitingFromGoogle(archive: Archive, cfg: BackupConfig): Int {
        val logs = currentLogs(archive, cfg)
        return archive.items(fresh = true).count { m -> m.fromGoogle && logs.none { it.remote(m.file, m.size) != null } }
    }

    enum class Owner { OK, NEW, OTHER_PHONE }

    /** Claims [name]'s folder for this phone, or reports that another phone uses it. */
    fun checkOwner(t: BackupTarget, name: String, cfg: BackupConfig, takeOver: Boolean = false): Owner {
        val path = "$name/.owner"
        val id = t.readText(path)?.trim()
        val owner = when {
            id == cfg.phoneId -> Owner.OK
            id != null && !takeOver -> Owner.OTHER_PHONE
            else -> {
                t.mkdirs(name)
                t.writeText(path, cfg.phoneId)
                if (id == null) Owner.NEW else Owner.OK
            }
        }
        t.probe = path
        return owner
    }

    class Result {
        var copied = 0
        var bytes = 0L
        var failed = 0
        /** The first few of them, to tell which. */
        val failedNames = ArrayList<String>()
        /** Files of 4 GB and up that the disk refused (FAT32 disks can't hold them). */
        var tooBig = 0
        /** Why the copying stopped early (connection lost, target full…), or null. */
        var stopReason: String? = null
        var left = 0
        var deleted = 0
        var freed = 0L
        val deletedPaths = ArrayList<String>()

        /** "3 קבצים לא הועתקו (a.jpg, b.mp4…)" */
        fun failedText(): String {
            val names = failedNames.joinToString(", ") + if (failed > failedNames.size) "…" else ""
            return if (failed == 1) tr("קובץ אחד לא הועתק ($names)", "1 file wasn't copied ($names)")
            else tr("${fmtCount(failed)} קבצים לא הועתקו ($names)", "${fmtCount(failed)} files weren't copied ($names)")
        }
    }

    /** Remembers a run that went over everything. Files that couldn't be copied are counted, not hidden. */
    fun record(cfg: BackupConfig, r: Result, disk: Boolean) {
        if (r.left > 0) return
        val now = System.currentTimeMillis()
        if (disk) {
            cfg.lastDisk = now
            cfg.diskFailed = r.failed + r.tooBig
        } else {
            cfg.lastPc = now
            cfg.pcFailed = r.failed
            cfg.lastError = if (r.failed > 0) r.failedText() else null
        }
    }

    /** Files bigger than this wait until the others are copied. */
    private const val BIG = 200L shl 20

    /** The places in the backup being written right now: two photos may want the same name. */
    private class Claims {
        private val lock = ReentrantLock()
        private val released = lock.newCondition()
        private val busy = HashSet<String>()

        /** Windows sees "A.jpg" and "a.JPG" as one file. */
        private fun key(path: String) = path.lowercase(Locale.ROOT)

        /** Waits until nobody else writes [path]. */
        fun take(path: String) {
            lock.withLock {
                while (!busy.add(key(path))) released.await()
                Unit
            }
        }

        fun release(path: String) {
            lock.withLock {
                busy.remove(key(path))
                released.signalAll()
            }
        }
    }

    /** Runs [work] on [n] threads at once and waits for all of them. */
    private fun together(n: Int, work: () -> Unit) {
        if (n <= 1) { work(); return }
        val failure = AtomicReference<Throwable?>(null)
        val threads = List(n) { i ->
            thread(name = "backup-$i") {
                try { work() } catch (e: Throwable) { failure.compareAndSet(null, e) }
            }
        }
        threads.forEach { it.join() }
        failure.get()?.let { throw it }
    }

    /**
     * Copies everything not yet in the backup, a few files at once if the target can ([BackupTarget.parallel]).
     * Each file is read back and compared before it counts as backed up. Stops at [deadline] or when
     * [cancelled], also in the middle of a big file (which goes on from there next time); what was done is kept.
     */
    fun run(
        archive: Archive,
        cfg: BackupConfig,
        t: BackupTarget,
        kind: String,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        deadline: Long = Long.MAX_VALUE
    ): Result {
        val r = Result()
        val name = cfg.name
        val log = log(archive, kind)
        val partials = cfg.partials(kind)
        val stop = { cancelled() || System.currentTimeMillis() > deadline }
        val todo = items(archive, cfg).filter { log.remote(it.file, it.size) == null }
        val claims = Claims()
        /** Nothing more is copied: stopped, the connection is lost or the target is full. */
        val halt = AtomicBoolean(false)
        var done = 0
        var bigRefused = false // only for a disk, which gets one file at a time

        /** Copies [it] and counts it in [r]. False if it wasn't dealt with and the whole run has to end; [room] is the free space to insist on. */
        fun handle(it: Item, room: Long): Boolean {
            if (!it.file.exists()) return true
            val big = t is FileTarget && it.size >= FAT32_MAX
            // Once the disk refused one huge file, don't write gigabytes again just to be refused.
            if (big && bigRefused) { r.tooBig++; return true }
            val res = runCatching { copyOne(t, it, safePath("$name/${it.remote}"), partials, claims) { stop() || halt.get() } }
            val ok = res.getOrNull()
            val e = res.exceptionOrNull()
            if (e is Stopped) return false
            if (ok != null) {
                log.put(it.file, it.size, ok)
                synchronized(r) {
                    r.copied++
                    r.bytes += it.size
                }
                return true
            }
            if (e != null) {
                // One bad file must not stop the others; a lost connection or a full target must.
                val reason = if (!t.alive()) {
                    tr(
                        "החיבור ל${t.label} נותק. הגיבוי ימשיך בפעם הבאה מאותה נקודה.",
                        "The connection to ${t.label} was lost. The backup goes on from the same point next time."
                    )
                } else {
                    val free = t.free()
                    if (free in 0 until minOf(it.size, FAT32_MAX) + room) {
                        tr(
                            "הגיבוי נעצר כי אין מספיק מקום פנוי ב${t.label} (נשארו ${fmtSize(free)}).",
                            "The backup stopped: not enough free space on ${t.label} (${fmtSize(free)} left)."
                        )
                    } else null
                }
                if (reason != null) {
                    synchronized(r) {
                        r.stopReason = r.stopReason ?: reason
                        return false
                    }
                }
            }
            if (big) {
                bigRefused = true
                r.tooBig++
                return true
            }
            synchronized(r) {
                r.failed++
                if (r.failedNames.size < 4) r.failedNames.add(it.file.name)
                return true
            }
        }

        fun copyAll(list: List<Item>, workers: Int) {
            val next = AtomicInteger(0)
            // The others may be holding, or have just given up, that much of the free space.
            val room = SPARE + (workers - 1) * BIG
            together(workers) {
                while (!halt.get()) {
                    if (stop()) { halt.set(true); break }
                    val item = list.getOrNull(next.getAndIncrement()) ?: break
                    if (!handle(item, room)) { halt.set(true); break }
                    synchronized(r) {
                        done++
                        if (done % 5 == 0) progress(done, todo.size) else Unit
                    }
                }
            }
        }

        progress(0, todo.size)
        copyAll(todo.filter { it.first }, 1)
        copyAll(todo.filter { !it.first && it.size <= BIG }, t.parallel)
        // Big videos last, so that one of them never keeps many photos waiting. One at a time: they hardly wait for answers.
        copyAll(todo.filter { !it.first && it.size > BIG }, 1)
        r.left = todo.size - done
        progress(todo.size, todo.size)
        log.save()
        if (r.stopReason != null && !t.alive()) return r
        if (r.left == 0) runCatching { pruneChats(t, name, log) }
        log.save()
        // The archive's own records (dates, groups, content), so a restore has them too.
        for (meta in listOf(".index.json", ".wa-groups.json", ".favorites.json", ".content.json", ".takeout.json", ".backup-wa.json")) {
            val f = File(archive.root, meta)
            if (f.isFile) runCatching { t.mkdirs("$name/.meta"); t.writeText("$name/.meta/$meta", f.readText()) }
        }
        return r
    }

    /**
     * Deletes old chat-backup copies from the backup, by the same rule as on the phone. Only files this
     * phone wrote there (they are in [log]) and no longer has, and only once the copies that stay are
     * checked to really be there.
     */
    private fun pruneChats(t: BackupTarget, name: String, log: BackupLog) {
        val prefix = "$name/$CHATS/"
        // "<WhatsApp folder>/<date>" -> its files
        val copies = log.entries().filter { it.third.startsWith(prefix) }
            .groupBy { it.third.removePrefix(prefix).split('/').take(2).joinToString("/") }
        for ((folder, dates) in copies.keys.groupBy { it.substringBefore('/') }) {
            val sizes = HashMap<String, Long>()
            for (d in dates) {
                val full = copies.getValue(d).filter { WhatsApp.isFullBackup(it.third.substringAfterLast('/')) }
                // A copy whose full backup is missing there doesn't count as one of those kept.
                if (full.isEmpty() || full.any { t.size(it.third) != it.second }) continue
                sizes[d.substringAfter('/')] = full.maxOf { it.second }
            }
            for (old in WhatsApp.oldCopies(sizes)) {
                val files = copies.getValue("$folder/$old")
                if (files.any { File(it.first).exists() }) continue
                for ((phone, size, remote) in files) if (t.deleteChatFile(remote, size)) log.forget(File(phone))
                t.removeEmptyChatDir("$prefix$folder/$old/Backups")
                t.removeEmptyChatDir("$prefix$folder/$old")
            }
        }
    }

    /** Free space always left in the backup's disk. */
    private const val SPARE = 50L shl 20

    private val BAD_CHARS = Regex("[\\\\:*?\"<>|\\u0000-\\u001F]")
    private val BAD_NAMES = Regex("CON|PRN|AUX|NUL|COM\\d|LPT\\d", RegexOption.IGNORE_CASE)

    /** [path] with names Windows and portable disks accept: on the phone a file (a WhatsApp document, say) can have any name. */
    private fun safePath(path: String): String = path.split('/').joinToString("/") { part ->
        var n = shortName(part.replace(BAD_CHARS, "_"))
        if (n.endsWith('.') || n.endsWith(' ')) n = n.dropLast(1) + "_"
        if (BAD_NAMES.matches(n.substringBefore('.'))) "_$n" else n
    }

    /** "a/b.jpg" -> "a/b (2).jpg". */
    private fun numbered(path: String, n: Int): String {
        val dot = path.lastIndexOf('.')
        return if (dot > path.lastIndexOf('/') + 1) path.substring(0, dot) + " ($n)" + path.substring(dot) else "$path ($n)"
    }

    /** Puts one file in the backup; returns its path there, or null if it failed. */
    private fun copyOne(t: BackupTarget, it: Item, path: String, partials: Partials, claims: Claims, stop: () -> Boolean): String? {
        t.mkdirs(path.substringBeforeLast('/'))
        var p = path
        var n = 1
        while (true) {
            claims.take(p)
            try {
                val existing = t.size(p)
                if (existing < 0) return if (t.put(it.file, p, it.time, partials, stop)) p else null
                if (existing == it.size && t.same(it.file, p, stop)) return p // already there (e.g. after reinstalling)
            } finally {
                claims.release(p)
            }
            // A different file with the same name: never replace it, use "name (2).jpg".
            n++
            p = numbered(path, n)
        }
    }

    /**
     * Deletes from the phone what [cfg] asks for – only files that are in the PC backup, read from the
     * PC right now and the same to the last byte. Never touches favorites, photos still in the gallery, or
     * anything that wasn't backed up. Goes on next time if [stop] ends it.
     */
    fun autoDelete(archive: Archive, cfg: BackupConfig, t: BackupTarget, key: String, r: Result, stop: () -> Boolean) {
        val mode = cfg.deleteMode
        if (mode == 0) return
        val cutoff = System.currentTimeMillis() - cfg.deleteDays * 86_400_000L
        val groups = cfg.deleteGroups
        val favs = archive.favorites()
        // Found before deleting anything: a WhatsApp file counts as backed up through its archive copy.
        val chosen = items(archive, cfg, withCopied = true).mapNotNull {
            val m = it.media ?: return@mapNotNull null
            if (m.time > cutoff || archive.rel(it.file) in favs) return@mapNotNull null
            val wanted = when (mode) {
                1 -> m.inPlace && m.group != null && m.group in groups
                2 -> m.inPlace
                else -> true
            }
            if (!wanted) return@mapNotNull null
            backedUp(archive, key, it.file, it.size)?.let { b -> Triple(it, m, b) }
        }
        // A WhatsApp file and its archive copy share one file in the backup, compared once.
        val same = HashMap<String, Boolean>()
        for ((it, m, b) in chosen) {
            if (stop()) break
            val ok = same.getOrPut(b.remote) { runCatching { t.same(b.local, b.remote, stop) }.getOrDefault(false) }
            if (!ok) {
                if (stop() || !t.alive()) break
                log(archive, key).forget(b.local) // missing or damaged there: the next backup copies it again
                continue
            }
            if (it.file.delete()) {
                if (!m.inPlace) archive.forget(it.file)
                r.deleted++
                r.freed += it.size
                r.deletedPaths += it.file.path
            }
        }
        archive.saveIndex()
        log(archive, key).save()
    }
}
