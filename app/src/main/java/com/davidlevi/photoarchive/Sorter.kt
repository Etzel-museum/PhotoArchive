package com.davidlevi.photoarchive

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Sorts by content every photo/video not sorted yet (archive + WhatsApp), a few at once, newest first.
 * People, animals, nature and food come first; reading text, the slow part, only after all of those.
 * Results are kept as it goes, so stopping loses at most the last few.
 */
object Sorter {
    /** [finished]: went over everything. [broken]: the recognition itself doesn't work now. */
    class Result(val finished: Boolean, val broken: Boolean)

    /** [look]: not looked at yet. [read]: only the text is still to be read. */
    class Todo(val look: List<MediaItem>, val read: List<MediaItem>) {
        val size: Int get() = look.size + read.size
    }

    fun todo(archive: Archive): Todo {
        val c = archive.content
        val look = ArrayList<MediaItem>()
        val read = ArrayList<MediaItem>()
        for (m in allMedia(archive)) {
            if (m.copied) continue // its copy in the archive is sorted instead
            if (!c.sorted(m)) look += m else if (c.unread(m)) read += m
        }
        return Todo(look, read)
    }

    /** One run at a time; another one waits until this one stops. */
    @Synchronized
    fun run(ctx: Context, archive: Archive, progress: (what: String, done: Int, total: Int) -> Unit, stopped: () -> Boolean): Result {
        val c = archive.content
        val halt = AtomicBoolean(false)
        val broken = AtomicBoolean(false)
        val power = ctx.getSystemService(PowerManager::class.java)
        val lowRam = ctx.getSystemService(ActivityManager::class.java).isLowRamDevice
        val workers = if (lowRam) 1 else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)

        fun save(m: MediaItem, flags: Int) {
            c.put(m, flags)
            for (t in m.twins) c.put(t, flags)
        }

        /** Goes over [list]; [work] gives the result to keep, or a negative number; [bad] is kept for an image that can't be handled. */
        fun pass(list: List<MediaItem>, what: String, bad: (MediaItem) -> Int, work: (Analyzer, MediaItem) -> Int) {
            if (list.isEmpty() || halt.get()) return
            val guard = CrashGuard(File(ctx.filesDir, "sorting-now.txt"), File(ctx.filesDir, "sorting-suspects.txt"))
            val next = AtomicInteger(0)
            // Images the recognition failed on, since the last one it worked on.
            val failed = ArrayList<MediaItem>()
            var done = 0

            fun one(an: Analyzer, m: MediaItem) {
                val k = if (guard.crashedTwice(m.file.path)) bad(m) else {
                    guard.enter(m.file.path)
                    try { work(an, m) } finally { guard.leave(m.file.path) }
                }
                synchronized(failed) {
                    if (k >= 0) {
                        save(m, k)
                        // It works, so those images are the problem: not tried again forever.
                        for (f in failed) save(f, bad(f))
                        failed.clear()
                    } else if (k == Analyzer.FAILED) {
                        failed += m
                        if (failed.size >= 10) { broken.set(true); halt.set(true) }
                    } // else unreadable (or moved meanwhile): tried again next time
                    done++
                    if (done % 10 == 0 || done == list.size) progress(what, done, list.size)
                    Unit
                }
            }

            progress(what, 0, list.size)
            val threads = List(minOf(workers, list.size)) { i ->
                thread(name = "sort-$i") {
                    try {
                        Analyzer().use { an ->
                            while (!halt.get()) {
                                // A phone that got too hot rests until it cools down.
                                while (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE && !stopped()) Thread.sleep(5_000)
                                if (stopped()) { halt.set(true); break }
                                one(an, list.getOrNull(next.getAndIncrement()) ?: break)
                            }
                        }
                    } catch (e: Throwable) {
                        broken.set(true)
                        halt.set(true)
                    }
                }
            }
            threads.forEach { it.join() }
            guard.end()
        }

        try {
            val t = todo(archive)
            pass(t.look, tr("מיון", "Sorting"), { ContentIndex.SORTED }) { an, m -> an.look(m) }
            val read = t.read + t.look.filter { c.unread(it) }
            pass(read, tr("חיפוש מסמכים", "Looking for documents"), { c.flags(it) and ContentIndex.UNREAD.inv() }) { an, m ->
                when (val r = an.hasText(m)) {
                    0 -> c.flags(m) and ContentIndex.UNREAD.inv()
                    1 -> c.flags(m) and ContentIndex.UNREAD.inv() or Kind.TEXT
                    else -> r
                }
            }
        } finally {
            c.save()
        }
        return Result(!halt.get(), broken.get())
    }

    /**
     * An image that crashes the recognition takes the whole app down, and would do so again every time.
     * The images being worked on are written down; one that was there twice when the app ended is skipped
     * (once may be only the phone closing the app).
     */
    private class CrashGuard(private val now: File, private val suspects: File) {
        private val busy = LinkedHashSet<String>()
        private val before = lines(suspects).toHashSet()
        private val twice = HashSet<String>()

        init {
            val last = lines(now)
            if (last.isNotEmpty()) {
                twice += last.filter { it in before }
                before += last
                keepSuspects()
                now.delete()
            }
        }

        private fun lines(f: File): Set<String> =
            runCatching { if (f.isFile) f.readLines().filter { it.isNotEmpty() }.toSet() else emptySet() }.getOrDefault(emptySet())

        fun crashedTwice(path: String) = path in twice

        @Synchronized
        fun enter(path: String) {
            busy += path
            write()
        }

        @Synchronized
        fun leave(path: String) {
            busy -= path
            // Went well this time.
            if (path !in twice && before.remove(path)) keepSuspects()
            write()
        }

        private fun keepSuspects() {
            runCatching { suspects.writeText(before.joinToString("\n")) }
        }
        private fun write() {
            runCatching { now.writeText(busy.joinToString("\n")) }
        }

        fun end() {
            now.delete()
        }
    }
}

/**
 * Sorts by itself while the phone is charging and its screen is off, a few minutes at a time (Android allows
 * about 10), each run starting the next one until everything is sorted. Gives way to any job of the app.
 */
class SortWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.hasStorageAccess() || !BackupConfig(ctx).autoSort) return Result.success()
        val power = ctx.getSystemService(PowerManager::class.java)
        val inUse = { power.isInteractive || Jobs.current.get() != null }
        if (inUse()) {
            next(ctx, 15, after = true)
            return Result.success()
        }
        val end = System.currentTimeMillis() + BUDGET_MS
        val r = runCatching {
            Sorter.run(ctx, Archive.get(ctx), { _, _, _ -> }, { isStopped || System.currentTimeMillis() > end || inUse() })
        }.getOrNull()
        // Stopped by Android (unplugged, say): it starts this again by itself when it can.
        if (r != null && !r.finished && !r.broken && !isStopped) next(ctx, if (inUse()) 15 else 1, after = true)
        return Result.success()
    }

    companion object {
        private const val NAME = "sort"
        private const val BUDGET_MS = 8 * 60_000L

        /** Asks for a run in [minutes]. [after]: called from the run itself, to go on after it; otherwise one that already waits is enough. */
        fun next(ctx: Context, minutes: Long, after: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<SortWorker>()
                .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                .setInitialDelay(minutes, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniqueWork(NAME, if (after) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
        }
    }
}
