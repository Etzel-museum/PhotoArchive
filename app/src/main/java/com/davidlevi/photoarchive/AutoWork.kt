package com.davidlevi.photoarchive

import android.content.Context
import android.media.MediaScannerConnection
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The automatic run, a few times a day while the phone is charging (the PC backup whenever the PC can be
 * reached – home WiFi, the phone's hotspot or a USB cable; never through the mobile network):
 * collect new photos into the archive, copy WhatsApp's into it, then back up to the PC, then – only if turned on – delete
 * from the phone what is safely on the PC.
 */
class AutoWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (!ctx.hasStorageAccess()) return Result.success()
        // Something else heavy is running in the app right now: try again later.
        if (!Jobs.current.compareAndSet(null, tr("פעולה אוטומטית", "Automatic run"))) return Result.retry()
        try {
            runCatching { AutoWork.runOnce(ctx) { isStopped } }
        } finally {
            Jobs.current.set(null)
        }
        runCatching { AutoWork.remindIfLate(ctx) }
        // On its own, in many short runs: the first time takes hours.
        if (BackupConfig(ctx).autoSort) runCatching { SortWorker.next(ctx, 1) }
        return Result.success()
    }
}

object AutoWork {
    private const val NAME = "auto"
    /** Android gives background work about 10 minutes; a big first backup continues on the next run. */
    private const val BUDGET_MS = 8 * 60_000L

    /** (Re)schedules the run to match the settings; call after changing them. */
    fun schedule(ctx: Context) {
        val cfg = BackupConfig(ctx)
        val pc = cfg.pcReady && cfg.auto
        val wm = WorkManager.getInstance(ctx)
        // Also runs just for the reminder, when there is a backup that can get late.
        if (!pc && !cfg.autoCollect && cfg.waCopyMode == 0 && !cfg.waChatAuto && !cfg.autoSort && !cfg.backupSet) {
            wm.cancelUniqueWork(NAME)
            return
        }
        val c = Constraints.Builder()
            .setRequiresCharging(true)
            // Not "WiFi only": a hotspot or a USB cable is not WiFi to Android. SmbTarget refuses any PC
            // that isn't on a network the phone is on, so nothing goes over the mobile network.
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .build()
        val req = PeriodicWorkRequestBuilder<AutoWorker>(6, TimeUnit.HOURS).setConstraints(c).build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** A notification when no backup was completed for over two weeks, again every few days until one is. */
    fun remindIfLate(ctx: Context) {
        val cfg = BackupConfig(ctx)
        if (!cfg.backupSet || !cfg.backupLate) return
        val now = System.currentTimeMillis()
        if (cfg.setupAt == 0L) cfg.setupAt = now
        val last = maxOf(cfg.lastPc, cfg.lastDisk)
        // A PC that was only just set up gets the same two weeks.
        if (last == 0L && now - cfg.setupAt < 15 * 86_400_000L) return
        if (now - cfg.lateNotice < 3 * 86_400_000L) return
        val shown = JobService.remind(
            ctx, tr("התמונות לא גובו לאחרונה", "Your photos haven't been backed up lately"),
            (if (last == 0L) tr("עוד לא הושלם גיבוי.", "No backup was completed yet.")
            else tr("הגיבוי האחרון: ${fmtDate(last)}.", "Last backup: ${fmtDate(last)}.")) +
                tr(" לוחצים כאן כדי לגבות.", " Tap to back up.")
        )
        if (shown) cfg.lateNotice = now
    }

    fun runOnce(ctx: Context, stopped: () -> Boolean) {
        val archive = Archive.get(ctx)
        val cfg = BackupConfig(ctx)
        cfg.lastAuto = System.currentTimeMillis()
        val deadline = System.currentTimeMillis() + BUDGET_MS
        val gone = ArrayList<String>()
        archive.ensure()

        if (cfg.autoCollect) runCatching {
            val folders = cfg.collectFolders.map { File(it) }.filter { it.isDirectory }.map { d ->
                val files = d.listFiles()?.filter { it.isFile && Media.isMedia(it) } ?: emptyList()
                Scanner.Folder(d, d.name, files, files.sumOf { it.length() }, true)
            }
            if (folders.isNotEmpty()) {
                val r = Scanner.move(archive, folders, archive.keepDays, { _, _ -> }, {
                    stopped() || System.currentTimeMillis() > deadline
                })
                gone += r.oldPaths
            }
        }

        // WhatsApp's own nightly chat backup, whenever there is a new one.
        if (cfg.waChatAuto) for (w in WhatsApp.installs()) {
            if (stopped() || System.currentTimeMillis() > deadline) break
            runCatching { WhatsApp.autoCopyBackup(w, archive) }
        }

        // Before the PC backup, so the new copies reach the PC in the same run.
        if (cfg.waCopyMode > 0) runCatching {
            val groups = if (cfg.waCopyMode == 1) cfg.waCopyGroups else null
            if (groups == null || groups.isNotEmpty()) for (w in WhatsApp.installs()) {
                if (stopped() || System.currentTimeMillis() > deadline) break
                WhatsApp.copyToArchive(w, archive, groups, { _, _ -> }, {
                    stopped() || System.currentTimeMillis() > deadline
                }, deadline)
            }
        }

        // Only on WiFi, the hotspot or a USB cable: on the mobile network alone there is no PC to reach.
        if (cfg.pcReady && cfg.auto && !stopped() && Lan.localNets(ctx).isNotEmpty()) {
            try {
                SmbTarget.openSaved(ctx, cfg, auto = true).use { t ->
                    val owner = Backup.checkOwner(t, cfg.name, cfg)
                    if (owner == Backup.Owner.OTHER_PHONE) {
                        error(tr("תיקיית הגיבוי „${cfg.name}“ שייכת לטלפון אחר.", "The backup folder \"${cfg.name}\" belongs to another phone."))
                    }
                    val key = Backup.destKey(archive, t, cfg.name, owner, "pc")
                    cfg.pcDest = key
                    val r = Backup.run(archive, cfg, t, key, { _, _ -> }, stopped, deadline)
                    if (r.left == 0) {
                        Backup.record(cfg, r, disk = false)
                        Backup.autoDelete(archive, cfg, t, key, r) { stopped() || System.currentTimeMillis() > deadline }
                        gone += r.deletedPaths
                    } else {
                        cfg.lastError = r.stopReason // null: only the time ran out, and the next run goes on
                    }
                }
            } catch (e: Exception) {
                cfg.lastError = e.message ?: tr("אין חיבור למחשב", "Can't connect to the PC")
            }
        }

        if (gone.isNotEmpty()) MediaScannerConnection.scanFile(ctx, gone.toTypedArray(), null, null)
    }
}
