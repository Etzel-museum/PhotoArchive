package com.davidlevi.photoarchive

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Remembers each folder's media files (or the ones [keep] chooses) and reuses the list while the folder's modification time is
 * unchanged (adding, removing or renaming a file changes it). Only for showing and counting:
 * anything that deletes files or reports "all there" must read the disk with fresh = true.
 */
class DirCache(private val file: File, private val keep: (File) -> Boolean = { Media.isMedia(it) }) {
    class Info(val file: File, val size: Long, val mtime: Long)

    private class Dir(val mtime: Long, val files: List<Info>, val subdirs: List<String>)

    private val dirs = HashMap<String, Dir>()
    private var loaded = false
    private var changed = false

    /** The files under [roots], recursively (hidden folders skipped). [fresh] re-reads every folder. */
    @Synchronized
    fun list(roots: List<File>, fresh: Boolean = false): List<Info> {
        load()
        val out = ArrayList<Info>()
        for (r in roots) walk(r, fresh, out)
        if (changed) save()
        return out
    }

    /** Drops a folder's list, e.g. after a file in it was rewritten in place (that leaves the folder's time alone). */
    @Synchronized
    fun forget(dir: File) {
        load()
        if (dirs.remove(dir.path) != null) changed = true
    }

    private fun walk(dir: File, fresh: Boolean, out: MutableList<Info>) {
        val m = dir.lastModified()
        if (m == 0L) {
            if (dirs.remove(dir.path) != null) changed = true
            return
        }
        var d = dirs[dir.path]
        if (fresh || d == null || d.mtime != m) {
            val kids = dir.listFiles()
            if (kids == null) { // couldn't be read this time: not the same as empty, so nothing is remembered
                if (dirs.remove(dir.path) != null) changed = true
                return
            }
            // A folder changed in the last few seconds may change again within the same timestamp
            // (some file systems count in 1–2 s steps), so its list is not trusted next time.
            val stamp = if (System.currentTimeMillis() - m < 5_000) -1L else m
            d = Dir(
                stamp,
                kids.filter { it.isFile && keep(it) }.map { Info(it, it.length(), it.lastModified()) },
                kids.filter { it.isDirectory && !it.name.startsWith(".") }.map { it.name }
            )
            dirs[dir.path] = d
            changed = true
        }
        out += d.files
        for (s in d.subdirs) walk(File(dir, s), fresh, out)
    }

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val o = JSONObject(file.readText())
            for (path in o.keys()) {
                val e = o.getJSONObject(path)
                val dir = File(path)
                val fa = e.getJSONArray("f")
                val files = ArrayList<Info>(fa.length())
                for (i in 0 until fa.length()) {
                    val x = fa.getJSONArray(i)
                    files += Info(File(dir, x.getString(0)), x.getLong(1), x.getLong(2))
                }
                val sa = e.getJSONArray("d")
                dirs[path] = Dir(e.getLong("m"), files, List(sa.length()) { sa.getString(it) })
            }
        }
    }

    private fun save() {
        changed = false
        runCatching {
            val o = JSONObject()
            for ((path, d) in dirs) {
                val fa = JSONArray()
                for (f in d.files) fa.put(JSONArray().put(f.file.name).put(f.size).put(f.mtime))
                o.put(path, JSONObject().put("m", d.mtime).put("f", fa).put("d", JSONArray(d.subdirs)))
            }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(file)
        }
    }
}
