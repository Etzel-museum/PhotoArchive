package com.davidlevi.photoarchive

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * The archive folder: YYYY/MM/<file>, hidden from the gallery and Google Photos by a .nomedia file.
 * .index.json remembers each file's taken date, source and whether it came from Google Photos;
 * .favorites.json lists the favorites; .trash holds deleted files for 30 days.
 */
class Archive private constructor(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    /** Folder lists for fast opening; shared with WhatsApp's folders. Kept in the app's own storage. */
    val dirCache = DirCache(File(ctx.filesDir, "dir-cache.json"))
    /** The same for WhatsApp's files that aren't photos/videos. */
    val waFilesCache = DirCache(File(ctx.filesDir, "wa-files-cache.json")) { WhatsApp.isOtherFile(it) }

    private var contentIndex: ContentIndex? = null
    private var contentFor: String? = null

    /** What each photo shows (people, animals…), from the content analysis. */
    val content: ContentIndex
        @Synchronized get() {
            if (contentFor != root.path) {
                contentIndex = ContentIndex(File(root, ".content.json"))
                contentFor = reachable()
            }
            return contentIndex!!
        }

    var root: File
        get() = File(prefs.getString("root", null) ?: defaultRoot().path)
        set(v) { prefs.edit().putString("root", v.path).apply() }

    /** Photos taken in the last [keepDays] days stay in the normal gallery when scanning. */
    var keepDays: Int
        get() = prefs.getInt("keepDays", 30)
        set(v) { prefs.edit().putInt("keepDays", v).apply() }

    /** Columns in the gallery, changed by pinching. */
    var columns: Int
        get() = prefs.getInt("columns", 4)
        set(v) { prefs.edit().putInt("columns", v).apply() }

    /** Show only what is needed day to day. Hides things and changes no setting. */
    var simple: Boolean
        get() = prefs.getBoolean("simple", false)
        set(v) { prefs.edit().putBoolean("simple", v).apply() }
    /** Open the app on "manage" instead of the photos. */
    var startOnManage: Boolean
        get() = prefs.getBoolean("startOnManage", false)
        set(v) { prefs.edit().putBoolean("startOnManage", v).apply() }

    fun defaultRoot() = File(Environment.getExternalStorageDirectory(), FOLDER)

    val trashDir get() = File(root, ".trash")
    val waBackupDir get() = File(root, "WhatsApp-backup")
    private val indexFile get() = File(root, ".index.json")
    private val trashIndexFile get() = File(trashDir, "index.json")

    /** What the index knows about one archived file. [google]: it (or an identical copy) came in a Takeout export. */
    class Entry(val time: Long, val src: Src, val google: Boolean = false)

    /** Archive-relative path -> entry. */
    private val index = HashMap<String, Entry>()
    private var indexFor: String? = null

    @Synchronized
    fun ensure() {
        root.mkdirs()
        if (reachable() == null) {
            index.clear()
            indexFor = null
            return
        }
        val nm = File(root, ".nomedia")
        if (!nm.exists()) runCatching { nm.createNewFile() }
        if (indexFor != root.path) loadIndex()
    }

    /**
     * The archive's path, or null while it can't be reached (it is on a memory card that is out). Its records
     * must not be taken for empty then, or the next save would replace the real ones once the card is back.
     */
    private fun reachable(): String? = root.path.takeIf { root.isDirectory }

    private fun loadIndex() {
        index.clear()
        indexFor = root.path
        loadRecord(indexFile) { text ->
            val o = JSONObject(text)
            for (k in o.keys()) {
                val e = o.getJSONArray(k)
                index[k] = Entry(e.getLong(0), Src.of(e.getString(1)), e.optInt(2) == 1)
            }
        }
    }

    @Synchronized
    fun saveIndex() {
        if (indexFor != root.path) return
        val o = JSONObject()
        for ((k, v) in index) o.put(k, JSONArray().put(v.time).put(v.src.key).apply { if (v.google) put(1) })
        writeRecord(indexFile, o.toString())
    }

    /** Path inside the archive ("2019/03/IMG_1.jpg"). */
    fun rel(f: File) = f.path.removePrefix(root.path + "/")

    /** The folder a photo taken at [time] belongs in. */
    fun dirFor(time: Long): File =
        zoned(time).let { File(root, String.format(Locale.US, "%04d/%02d", it.year, it.monthValue)) }

    /**
     * Every photo/video in the archive, newest first. Folders that did not change since the last
     * look come from [dirCache]; [fresh] reads every folder from the disk.
     */
    fun items(fresh: Boolean = false): List<MediaItem> {
        ensure()
        val groups = groups()
        val years = root.listFiles()?.filter { it.isDirectory && yearDir.matches(it.name) } ?: emptyList()
        val out = ArrayList<MediaItem>()
        for (i in dirCache.list(years, fresh)) {
            val f = i.file
            val e = synchronized(this) { index[rel(f)] }
            out += MediaItem(
                f,
                e?.time ?: Media.dateFromName(f.name) ?: i.mtime,
                e?.src ?: Media.sourceOf(f),
                Media.isVideo(f),
                i.size,
                groups[f.name],
                fromGoogle = e?.google == true
            )
        }
        out.sortByDescending { it.time }
        return out
    }

    /**
     * Every archived file, for spotting files that are already archived.
     * Always read from the disk: it decides what counts as a duplicate.
     */
    fun dupIndex(): DupIndex = DupIndex().apply { for (m in items(fresh = true)) put(m.file, m.size) }

    /**
     * Archived files by size (exact copies) and by name (the same JPEG whose date block differs,
     * e.g. a Google Photos copy of a WhatsApp photo). [find] always compares the contents.
     */
    class DupIndex {
        private val bySize = HashMap<Long, MutableList<File>>()
        private val byName = HashMap<String, MutableList<File>>()

        fun put(f: File, size: Long = f.length()) {
            bySize.getOrPut(size) { mutableListOf() } += f
            if (Media.isJpeg(f)) byName.getOrPut(key(f.name)) { mutableListOf() } += f
        }

        /** An archived file with the same photo as [f], or null. */
        fun find(f: File): File? {
            val len = f.length()
            bySize[len]?.firstOrNull { sameContent(it, f) }?.let { return it }
            if (!Media.isJpeg(f)) return null
            return byName[key(f.name)]?.firstOrNull { it.length() != len && samePicture(it, f) }
        }

        private fun key(name: String) = name.replace(COPY_NO, "").lowercase()
    }

    enum class Added { MOVED, DUPLICATE, FAILED }

    /**
     * Moves [f] into YYYY/MM of [time]. If the same photo is already archived,
     * [f] is just deleted (DUPLICATE). With [google], the archived file is marked as having come
     * from Google Photos, also when it was a duplicate. The caller saves the index when done.
     */
    fun add(
        f: File,
        time: Long,
        src: Src,
        dups: DupIndex,
        google: Boolean = false,
        onMoved: (File) -> Unit = {}
    ): Added {
        val len = f.length()
        dups.find(f)?.let { old ->
            if (!f.delete()) return Added.FAILED
            if (google) markGoogle(old)
            return Added.DUPLICATE
        }
        val dir = dirFor(time)
        dir.mkdirs()
        val dest = freeName(dir, f.name)
        if (!moveFile(f, dest)) return Added.FAILED
        // The file's own date shows the taken date to other apps (e.g. on the PC); its contents are never changed.
        dest.setLastModified(time)
        synchronized(this) { index[rel(dest)] = Entry(time, src, google) }
        dups.put(dest, len)
        onMoved(dest)
        return Added.MOVED
    }

    /**
     * Copies [f] into YYYY/MM of [time] and leaves [f] where it is (WhatsApp's chats need their files).
     * Returns the archived file and whether it was copied now (false: the same photo was already archived),
     * or null if the copy failed. The caller saves the index when done.
     */
    fun copyIn(f: File, time: Long, src: Src, dups: DupIndex): Pair<File, Boolean>? {
        dups.find(f)?.let { return it to false }
        val len = f.length()
        val dir = dirFor(time)
        dir.mkdirs()
        val dest = freeName(dir, f.name)
        // The original stays, so there is no need to wait for the disk after every file.
        val ok = try { copyVerified(f, dest, sync = false) } catch (e: Exception) { false }
        if (!ok) { dest.delete(); return null }
        dest.setLastModified(time)
        synchronized(this) { index[rel(dest)] = Entry(time, src) }
        dups.put(dest, len)
        return dest to true
    }

    @Synchronized
    private fun markGoogle(f: File) {
        if (!f.path.startsWith(root.path + "/")) return
        val k = rel(f)
        val e = index[k]
        index[k] = Entry(e?.time ?: Media.dateFromName(f.name) ?: f.lastModified(), e?.src ?: Media.sourceOf(f), true)
    }

    /**
     * Marks archived files whose name appears in [names] (names seen in Takeout exports) as from Google Photos.
     * For files imported before the mark existed. Returns how many were newly marked.
     */
    @Synchronized
    fun markGoogleByName(names: Set<String>): Int {
        var n = 0
        for (m in items()) {
            if (m.fromGoogle) continue
            val name = m.file.name
            if (name in names || name.replace(COPY_NO, "") in names) {
                markGoogle(m.file)
                n++
            }
        }
        if (n > 0) saveIndex()
        return n
    }

    /** Set once the one-time [markGoogleByName] pass has run. */
    var googleBackfilled: Boolean
        get() = prefs.getBoolean("googleBackfilled", false)
        set(v) { prefs.edit().putBoolean("googleBackfilled", v).apply() }

    /** Corrects the taken date of an archived file, moving it to the right YYYY/MM. Returns its new path. */
    @Synchronized
    fun setTime(relPath: String, time: Long): File? {
        val f = File(root, relPath)
        if (!f.exists()) return null
        val old = index[relPath]
        val dir = dirFor(time)
        var dest = f
        if (f.parentFile?.path != dir.path) {
            dir.mkdirs()
            dest = freeName(dir, f.name)
            if (!f.renameTo(dest)) dest = f
        }
        dest.setLastModified(time)
        if (dest != f && loadedFavs().remove(relPath)) {
            favs.add(rel(dest))
            saveFavs()
        }
        index.remove(relPath)
        index[rel(dest)] = Entry(time, old?.src ?: Media.sourceOf(f), old?.google == true)
        return dest
    }

    /** Drops a deleted archive file from the index (the caller saves it). */
    @Synchronized
    fun forget(f: File) {
        index.remove(rel(f))
    }

    // ---- WhatsApp groups, tagged from chat exports ----

    private val groupsFile get() = File(root, ".wa-groups.json")
    private val groupMap = HashMap<String, String>()
    private var groupsFor: String? = null

    /** WhatsApp file name -> chat name. */
    @Synchronized
    fun groups(): Map<String, String> {
        if (groupsFor != root.path) {
            groupMap.clear()
            groupsFor = reachable()
            loadRecord(groupsFile) { text ->
                val o = JSONObject(text)
                for (k in o.keys()) groupMap[k] = o.getString(k)
            }
        }
        return HashMap(groupMap)
    }

    @Synchronized
    fun tagGroup(names: Collection<String>, group: String) {
        ensure()
        groups()
        for (n in names) groupMap[n] = group
        val o = JSONObject()
        for ((k, v) in groupMap) o.put(k, v)
        writeRecord(groupsFile, o.toString())
    }

    // ---- favorites ----

    private val favoritesFile get() = File(root, ".favorites.json")
    /** [rel] of each favorite (a full path for files in WhatsApp's folders). */
    private val favs = HashSet<String>()
    private var favsFor: String? = null

    @Synchronized
    private fun loadedFavs(): HashSet<String> {
        if (favsFor != root.path) {
            favs.clear()
            favsFor = reachable()
            loadRecord(favoritesFile) { text ->
                val o = JSONArray(text)
                for (i in 0 until o.length()) favs.add(o.getString(i))
            }
        }
        return favs
    }

    private fun saveFavs() {
        writeRecord(favoritesFile, JSONArray(favs).toString())
    }

    @Synchronized
    fun favorites(): Set<String> = HashSet(loadedFavs())

    /** A favorite itself, or a copy of a WhatsApp file that was one. */
    fun isFavorite(m: MediaItem, favorites: Set<String>): Boolean =
        rel(m.file) in favorites || m.twins.any { rel(it.file) in favorites }

    @Synchronized
    fun setFavorite(items: List<MediaItem>, on: Boolean) {
        ensure()
        val f = loadedFavs()
        for (m in items) {
            if (on) f.add(rel(m.file))
            else {
                f.remove(rel(m.file))
                for (t in m.twins) f.remove(rel(t.file))
            }
        }
        saveFavs()
    }

    // ---- trash ----

    private fun readTrash(): JSONObject {
        var o = JSONObject()
        loadRecord(trashIndexFile) { o = JSONObject(it) }
        return o
    }

    private fun writeTrash(o: JSONObject) {
        trashDir.mkdirs()
        writeRecord(trashIndexFile, o.toString())
    }

    private fun trashFiles(): List<File> =
        trashDir.listFiles()?.filter { it.isFile && it.name != trashIndexFile.name && !it.name.startsWith(".") } ?: emptyList()

    /**
     * Moves the files to the trash (archive files and WhatsApp files alike), with their twins in
     * WhatsApp's folders. Returns how many of [items] moved.
     */
    @Synchronized
    fun trash(items: List<MediaItem>): Int {
        ensure()
        trashDir.mkdirs()
        val t = readTrash()
        val now = System.currentTimeMillis()
        val f = loadedFavs()
        var favChanged = false
        fun move(m: MediaItem): Boolean {
            if (!m.file.exists()) return false
            val dest = freeName(trashDir, "${now}_${shortName(m.file.name)}")
            if (!moveFile(m.file, dest)) return false
            val fav = f.remove(rel(m.file))
            if (fav) favChanged = true
            t.put(
                dest.name,
                JSONObject().put("p", m.file.path).put("t", m.time).put("s", m.src.key).put("g", m.fromGoogle).put("f", fav)
            )
            index.remove(rel(m.file))
            return true
        }
        var n = 0
        for (m in items) {
            if (!move(m)) continue
            n++
            for (w in m.twins) move(w)
        }
        writeTrash(t)
        if (favChanged) saveFavs()
        saveIndex()
        return n
    }

    class TrashInfo(val count: Int, val bytes: Long)

    @Synchronized
    fun trashInfo(): TrashInfo {
        val files = trashFiles()
        return TrashInfo(files.size, files.sumOf { it.length() })
    }

    /** One file in the trash: [name] is its name there, [item] shows it with its original date and source. */
    class Trashed(val name: String, val deletedAt: Long, val item: MediaItem)

    /** When a trashed file was deleted, and its original name ("<time>_<name>"). */
    private fun stampOf(f: File): Long = f.name.substringBefore('_').toLongOrNull() ?: 0L
    private fun origName(f: File): String = f.name.substringAfter('_')

    /** What is in the trash, last deleted first. */
    @Synchronized
    fun trashed(): List<Trashed> {
        val t = readTrash()
        return trashFiles().map { f ->
            val e = t.optJSONObject(f.name)
            val time = e?.optLong("t")?.takeIf { it != 0L } ?: Media.dateFromName(origName(f)) ?: f.lastModified()
            val src = if (e != null) Src.of(e.optString("s")) else Media.sourceOf(File(origName(f)))
            Trashed(f.name, stampOf(f), MediaItem(f, time, src, Media.isVideo(f), f.length(), fromGoogle = e?.optBoolean("g") == true))
        }.sortedByDescending { it.deletedAt }
    }

    /**
     * Puts the trashed files [names] back where they were. One whose record was lost goes into the
     * archive by its date. Returns the restored paths.
     */
    @Synchronized
    fun restore(names: Set<String>): List<String> {
        ensure()
        val t = readTrash()
        val out = ArrayList<String>()
        var favChanged = false
        for (x in trashed()) {
            if (x.name !in names) continue
            val f = x.item.file
            val orig = t.optJSONObject(x.name)?.optString("p")?.takeIf { it.isNotEmpty() }?.let { File(it) }
                ?: File(dirFor(x.item.time), origName(f))
            val dir = orig.parentFile ?: continue
            dir.mkdirs()
            val dest = freeName(dir, orig.name)
            if (!moveFile(f, dest)) continue
            if (t.optJSONObject(x.name)?.optBoolean("f") == true) {
                loadedFavs().add(rel(dest))
                favChanged = true
            }
            t.remove(x.name)
            out += dest.path
            if (dest.path.startsWith(root.path + "/")) index[rel(dest)] = Entry(x.item.time, x.item.src, x.item.fromGoogle)
        }
        writeTrash(t)
        if (favChanged) saveFavs()
        saveIndex()
        return out
    }

    /** Permanently deletes the trashed files [names]. Returns how many. */
    @Synchronized
    fun deleteTrashed(names: Set<String>): Int {
        val t = readTrash()
        var n = 0
        for (f in trashFiles()) if (f.name in names && f.delete()) { t.remove(f.name); n++ }
        writeTrash(t)
        return n
    }

    /** Permanently deletes trashed files that were trashed before [before] (default: all). */
    @Synchronized
    fun emptyTrash(before: Long = Long.MAX_VALUE) {
        val files = trashFiles()
        if (files.isEmpty()) return
        val t = readTrash()
        for (f in files) if (stampOf(f) < before && f.delete()) t.remove(f.name)
        writeTrash(t)
    }

    fun purgeTrash() = emptyTrash(System.currentTimeMillis() - TRASH_DAYS * 86_400_000L)

    companion object {
        @Volatile private var shared: Archive? = null

        /**
         * The one Archive of the app: the screens, the share target and the automatic run all use it,
         * so none of them saves an old copy of the index over what another one just added.
         */
        fun get(ctx: Context): Archive = shared ?: synchronized(this) {
            shared ?: Archive(ctx.applicationContext).also { shared = it }
        }

        const val FOLDER = "PhotoArchive"
        const val TRASH_DAYS = 30
        private val yearDir = Regex("\\d{4}")
        /** "(1)" that freeName adds before the extension. */
        private val COPY_NO = Regex("\\(\\d+\\)(?=\\.[^.]+$)")
    }
}
