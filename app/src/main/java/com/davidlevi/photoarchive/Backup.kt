package com.davidlevi.photoarchive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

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
    val backupLate: Boolean get() = maxOf(lastPc, lastDisk) < System.currentTimeMillis() - 15 * 86_400_000L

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

    /** The log key of the PC folder last connected to ([Backup.destKey]); "" until the first connection. */
    var pcDest: String
        get() = p.getString("pcDest", "") ?: ""
        set(v) { p.edit().putString("pcDest", v).apply() }

    var lastPc: Long
        get() = p.getLong("lastPc", 0)
        set(v) { p.edit().putLong("lastPc", v).apply() }
    var lastDisk: Long
        get() = p.getLong("lastDisk", 0)
        set(v) { p.edit().putLong("lastDisk", v).apply() }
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

    companion object {
        val DELETE_MODES = arrayOf("כבוי", "קבוצות וואטסאפ שבוחרים", "כל התמונות והסרטונים של וואטסאפ", "הכול (גם הארכיון)")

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
        if (++dirty >= 50) save()
    }

    @Synchronized
    fun forget(f: File) { if (map.remove(f.path) != null) dirty++ }

    /** Every entry: phone path, size, path in the backup. */
    @Synchronized
    fun entries(): List<Triple<String, Long, String>> = map.map { (k, v) -> Triple(k, v.first, v.second) }

    @Synchronized
    fun save() {
        dirty = 0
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
        val f = File(archive.root, ".backup-$kind.json")
        logs.getOrPut(f.path) { BackupLog(f) }
    }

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
        if (t.readText(path)?.trim() != id) error("אין אפשרות לכתוב בתיקיית הגיבוי")
        val key = "dest-$id"
        // A folder this phone already backed up to before ids existed keeps its log.
        val old = File(archive.root, ".backup-$legacy.json")
        if (owner == Owner.OK && old.isFile) {
            synchronized(logs) { logs.remove(old.path) }
            old.renameTo(File(archive.root, ".backup-$key.json"))
        }
        return key
    }

    /**
     * Checks that every file the log says is in the backup is really there, with the same size;
     * forgets the ones that aren't (deleted on the PC, say), so the next backup copies them again.
     * Returns how many were missing.
     */
    fun verify(
        archive: Archive, key: String, t: BackupTarget,
        progress: (done: Int, total: Int) -> Unit, cancelled: () -> Boolean
    ): Int {
        val log = log(archive, key)
        val all = log.entries()
        var missing = 0
        for ((i, e) in all.withIndex()) {
            if (cancelled()) break
            if (i % 20 == 0) progress(i, all.size)
            val (path, size, remote) = e
            if (t.size(remote) != size) {
                log.forget(File(path))
                missing++
            }
        }
        progress(all.size, all.size)
        log.save()
        return missing
    }

    class Item(val file: File, val size: Long, val time: Long, val remote: String, val media: MediaItem?)

    /** For a WhatsApp file that was copied into the archive: that copy, if it is still there. */
    fun archiveCopy(archive: Archive, f: File, size: Long): File? =
        WhatsApp.copyLog(archive).remote(f, size)?.let { File(archive.root, it) }?.takeIf { it.isFile }

    /**
     * Where [f] is in the [kind] backup and the size it has there – the file itself, or for a WhatsApp
     * file its archive copy (which is what gets backed up); null if not backed up.
     */
    fun backedUp(archive: Archive, kind: String, f: File, size: Long): Pair<String, Long>? {
        val log = log(archive, kind)
        log.remote(f, size)?.let { return it to size }
        val copy = archiveCopy(archive, f, size) ?: return null
        val cs = copy.length()
        return log.remote(copy, cs)?.let { it to cs }
    }

    /**
     * Everything to back up: the archive, WhatsApp's photos/videos, the chat-backup copies.
     * A WhatsApp file that has its copy in the archive is backed up only once, as that copy;
     * [withCopied] lists it too (for deleting from the phone).
     */
    fun items(archive: Archive, cfg: BackupConfig, withCopied: Boolean = false): List<Item> {
        val out = ArrayList<Item>()
        // First, so a long photo backup never keeps the chats waiting. ".tmp" is a copy that never finished.
        archive.waBackupDir.walkTopDown().onEnter { !it.name.startsWith(".") }.filter { it.isFile }.forEach { f ->
            out += Item(f, f.length(), f.lastModified(), "$CHATS/" + f.path.removePrefix(archive.waBackupDir.path + "/"), null)
        }
        for (m in archive.items(fresh = true)) out += Item(m.file, m.size, m.time, "ארכיון/" + archive.rel(m.file), m)
        if (cfg.includeWa || withCopied) for (w in WhatsApp.installs()) {
            val media = File(w.root, "Media")
            for (m in WhatsApp.mediaItems(w, archive, fresh = true)) {
                val copied = archiveCopy(archive, m.file, m.size) != null
                if (if (copied) withCopied else cfg.includeWa) {
                    out += Item(m.file, m.size, m.time, "וואטסאפ/${w.folder}/" + m.file.path.removePrefix(media.path + "/"), m)
                }
            }
        }
        return out
    }

    enum class Owner { OK, NEW, OTHER_PHONE }

    /** Claims [name]'s folder for this phone, or reports that another phone uses it. */
    fun checkOwner(t: BackupTarget, name: String, cfg: BackupConfig, takeOver: Boolean = false): Owner {
        val path = "$name/.owner"
        val id = t.readText(path)?.trim()
        return when {
            id == cfg.phoneId -> Owner.OK
            id != null && !takeOver -> Owner.OTHER_PHONE
            else -> {
                t.mkdirs(name)
                t.writeText(path, cfg.phoneId)
                if (id == null) Owner.NEW else Owner.OK
            }
        }
    }

    class Result {
        var copied = 0
        var bytes = 0L
        var failed = 0
        /** Files of 4 GB and up that the disk refused (FAT32 disks can't hold them). */
        var tooBig = 0
        /** Why the copying stopped early (connection lost, target full…), or null. */
        var stopReason: String? = null
        var left = 0
        var deleted = 0
        var freed = 0L
        val deletedPaths = ArrayList<String>()
    }

    /**
     * Copies everything not yet in the backup. Each file is read back and compared before it counts
     * as backed up. Stops at [deadline] or when [cancelled]; what was done is kept.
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
        val todo = items(archive, cfg).filter { log.remote(it.file, it.size) == null }
        var errorsInARow = 0
        var bigRefused = false
        for ((i, it) in todo.withIndex()) {
            if (cancelled() || System.currentTimeMillis() > deadline) { r.left = todo.size - i; break }
            if (i % 5 == 0) progress(i, todo.size)
            if (!it.file.exists()) continue
            val big = t is FileTarget && it.size >= FAT32_MAX
            // Once the disk refused one huge file, don't write gigabytes again just to be refused.
            if (big && bigRefused) { r.tooBig++; continue }
            val res = runCatching { copyOne(t, it, "$name/${it.remote}") }
            val ok = res.getOrNull()
            if (ok != null) {
                log.put(it.file, it.size, ok)
                r.copied++
                r.bytes += it.size
                errorsInARow = 0
            } else if (big) {
                bigRefused = true
                r.tooBig++
            } else {
                r.failed++
                // A lost connection (or a full PC) fails every file, each after a long timeout: stop.
                if (res.isFailure && ++errorsInARow >= 3) {
                    r.left = todo.size - i - 1
                    r.stopReason = "ההעתקה נעצרה כי כמה קבצים ברצף נכשלו – אולי החיבור נותק, או שאין מספיק מקום שם (${t.label}). " +
                        "(${res.exceptionOrNull()?.message ?: "שגיאה"})"
                    break
                }
            }
        }
        progress(todo.size, todo.size)
        if (r.left == 0 && r.failed == 0) runCatching { pruneChats(t, name, log) }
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

    /** Puts one file in the backup; returns its path there, or null if it failed. */
    private fun copyOne(t: BackupTarget, it: Item, path: String): String? {
        t.mkdirs(path.substringBeforeLast('/'))
        var p = path
        var n = 1
        while (true) {
            val existing = t.size(p)
            if (existing < 0) return if (t.put(it.file, p, it.time)) p else null
            if (existing == it.size && t.same(it.file, p)) return p // already there (e.g. after reinstalling)
            // A different file with the same name: never replace it, use "name (2).jpg".
            n++
            p = path.substringBeforeLast('.') + " ($n)." + path.substringAfterLast('.')
        }
    }

    /**
     * Deletes from the phone what [cfg] asks for – only files that are in the PC backup with the
     * same size, checked on the PC right now. Never touches anything that wasn't backed up.
     */
    fun autoDelete(archive: Archive, cfg: BackupConfig, t: BackupTarget, key: String, r: Result) {
        val mode = cfg.deleteMode
        if (mode == 0) return
        val cutoff = System.currentTimeMillis() - cfg.deleteDays * 86_400_000L
        val groups = cfg.deleteGroups
        // Found before deleting anything: a WhatsApp file counts as backed up through its archive copy.
        val chosen = items(archive, cfg, withCopied = true).mapNotNull {
            val m = it.media ?: return@mapNotNull null
            if (m.time > cutoff) return@mapNotNull null
            val wanted = when (mode) {
                1 -> m.inPlace && m.group != null && m.group in groups
                2 -> m.inPlace
                else -> true
            }
            if (!wanted) return@mapNotNull null
            backedUp(archive, key, it.file, it.size)?.let { b -> Triple(it, m, b) }
        }
        for ((it, m, b) in chosen) {
            val (remote, size) = b
            if (runCatching { t.size(remote) }.getOrDefault(-1L) != size) continue
            if (it.file.delete()) {
                if (!m.inPlace) archive.forget(it.file)
                r.deleted++
                r.freed += it.size
                r.deletedPaths += it.file.path
            }
        }
        archive.saveIndex()
    }
}
