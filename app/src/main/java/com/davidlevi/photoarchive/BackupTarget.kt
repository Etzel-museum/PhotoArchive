package com.davidlevi.photoarchive

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** Thrown when copying or comparing a big file is stopped in the middle (by the user or the time limit). */
class Stopped : Exception("נעצר")

/** An unfinished copy in the backup, open for writing and for reading back. */
interface PartFile : Closeable {
    /** Writes the first [n] bytes of [buf] at [at]. */
    fun write(at: Long, buf: ByteArray, n: Int)
    /** Reads up to [n] bytes from [at] into [buf], from [off]; -1 at the end of the file. */
    fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int
    /** Puts everything written so far on the disk itself, so a power cut there can't undo it. */
    fun flush()
    fun size(): Long
    /** The copy is whole: gives it its [time] and its real name. False if that name is taken. */
    fun finish(to: String, time: Long): Boolean
}

/** A finished file in the backup, open for reading back. */
interface ReadBack : Closeable {
    fun size(): Long
    /** Reads up to [n] bytes from [at] into [buf], from [off]; -1 at the end of the file. */
    fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int
}

/** What [BackupTarget.compare] found. [MISSING]: no such file there, or of another size. */
enum class Found { MISSING, DIFFERENT, SAME }

/** How much of each big file already arrived and was checked, so that its copy goes on from there next time. */
interface Partials {
    fun get(path: String): String?
    fun set(path: String, state: String?)
}

/**
 * Where a backup goes: a shared folder on a PC, or a disk plugged into the phone.
 * Paths are relative and use "/". A target only ever creates files: photos are never deleted or
 * replaced there. The only exceptions are the backup's own small files (.owner, .meta/), its
 * unfinished ".part" files, and old copies of WhatsApp's chat backup ([deleteChatFile]).
 */
abstract class BackupTarget : Closeable {
    abstract val label: String

    /** How many files are worth copying at once. All of [put], [same], [size] and [mkdirs] may be called from several threads. */
    open val parallel = 1

    /** Size of the file at [path], or -1 if there is none. */
    abstract fun size(path: String): Long
    abstract fun mkdirs(dir: String)
    /** Free space there in bytes, or -1 if it isn't known. */
    abstract fun free(): Long
    /** Opens the unfinished copy, creating it if needed; [fresh] empties it, otherwise it keeps what it holds. */
    protected abstract fun openPart(path: String, fresh: Boolean): PartFile
    protected abstract fun openRead(path: String): InputStream
    /** Opens a finished file, or null if there is none. Throws if that can't be told. */
    protected abstract fun openBack(path: String): ReadBack?
    /** Renames; with [replace] = false it fails if [to] exists. */
    protected abstract fun rename(from: String, to: String, replace: Boolean): Boolean
    protected abstract fun deletePart(path: String)
    protected abstract fun delete(path: String)
    /** Removes the folder only if it is empty. */
    protected abstract fun removeEmptyDir(path: String)

    /** A small file known to be there ([Backup.checkOwner] sets it), for [alive]. */
    var probe = ""
    @Volatile protected var dead = false
        private set

    /** Whether the target still answers. Once it doesn't, it isn't asked again (each try takes half a minute). */
    @Synchronized
    fun alive(): Boolean {
        if (!dead && probe.isNotEmpty() && runCatching { size(probe) }.getOrDefault(-1L) < 0) dead = true
        return !dead
    }

    private fun isChatPath(path: String) = path.split('/').let { it.size > 3 && it[1] == Backup.CHATS && ".." !in it }

    /** Deletes a file of an old chat-backup copy; refuses any other path, or a file of another size. True if it's gone. */
    fun deleteChatFile(path: String, expected: Long): Boolean {
        if (!isChatPath(path)) return false
        val now = size(path)
        if (now < 0) return true
        if (now != expected) return false
        delete(path)
        return size(path) < 0
    }

    fun removeEmptyChatDir(path: String) {
        if (isChatPath(path)) runCatching { removeEmptyDir(path) }
    }

    /** Two blocks for comparing, for each thread that copies. */
    private val blocks = object : ThreadLocal<Array<ByteArray>>() {
        override fun initialValue(): Array<ByteArray> = arrayOf(ByteArray(BLOCK), ByteArray(BLOCK))
    }
    private val mine: ByteArray get() = blocks.get()!![0]
    private val theirs: ByteArray get() = blocks.get()!![1]

    /**
     * Copies [src] to [path] under a temporary name, and only then gives it its real name. Works in steps
     * of [STEP] bytes: each is written, put on the disk itself, read back and compared byte for byte.
     * A copy that was stopped or cut off in the middle goes on after the last checked step ([partials]).
     * Never replaces an existing file. Throws [Stopped] when [stop] says so between steps.
     */
    fun put(src: File, path: String, time: Long, partials: Partials, stop: () -> Boolean): Boolean {
        val tmp = "$path.part"
        val len = src.length()
        val modified = src.lastModified()
        val id = "$len:$modified:"
        var at = partials.get(path)?.takeIf { it.startsWith(id) }?.substring(id.length)?.toLongOrNull() ?: 0L
        if (at < 0 || at > len || (at > 0 && size(tmp) < at)) at = 0L
        try {
            var same = true
            openPart(tmp, fresh = at == 0L).use { p ->
                RandomAccessFile(src, "r").use { s ->
                    while (same && at < len) {
                        if (stop()) throw Stopped()
                        val n = minOf(STEP, len - at)
                        same = step(s, p, at, n)
                        at += n
                        if (same && at < len) partials.set(path, id + at)
                    }
                }
                // The whole file and nothing after it, and it didn't change while it was copied.
                same = same && p.size() == len && src.length() == len && src.lastModified() == modified &&
                    p.finish(path, time)
            }
            if (!same) {
                partials.set(path, null)
                deletePart(tmp)
                return false
            }
        } catch (e: Stopped) {
            throw e
        } catch (e: Exception) {
            // What arrived is kept for next time, unless there is nothing to keep or no room for the rest.
            val keep = this !is FileTarget && partials.get(path) != null
            if (alive() && (!keep || free() in 0 until STEP)) {
                partials.set(path, null)
                runCatching { deletePart(tmp) }
            }
            throw e
        }
        partials.set(path, null)
        return true
    }

    /** Writes [n] bytes of [s] from [at], and checks that exactly they arrived. */
    private fun step(s: RandomAccessFile, p: PartFile, at: Long, n: Long): Boolean {
        s.seek(at)
        var done = 0L
        while (done < n) {
            val k = minOf(BLOCK.toLong(), n - done).toInt()
            if (fill(k) { off, c -> s.read(mine, off, c) } != k) return false // the file got shorter meanwhile
            p.write(at + done, mine, k)
            done += k
        }
        p.flush()
        s.seek(at)
        done = 0L
        while (done < n) {
            val k = minOf(BLOCK.toLong(), n - done).toInt()
            if (fill(k) { off, c -> s.read(mine, off, c) } != k) return false
            if (fill(k) { off, c -> p.read(at + done + off, theirs, off, c) } != k) return false
            if (!equal(k)) return false
            done += k
        }
        return true
    }

    /** Calls [read] (offset, how many) until [n] bytes came or the end was reached; returns how many came. */
    private inline fun fill(n: Int, read: (Int, Int) -> Int): Int {
        var got = 0
        while (got < n) {
            val r = read(got, n - got)
            if (r <= 0) break
            got += r
        }
        return got
    }

    /** Whether the first [n] bytes of the two blocks are the same. */
    private fun equal(n: Int): Boolean {
        if (n == BLOCK) return mine.contentEquals(theirs)
        for (i in 0 until n) if (mine[i] != theirs[i]) return false
        return true
    }

    /** True if the file at [path] holds exactly [src]'s bytes (reads it back over the network). */
    fun same(src: File, path: String, stop: () -> Boolean = { false }): Boolean =
        compare(src, path, src.length(), stop) == Found.SAME

    /**
     * Whether the file at [path] is there with [len] bytes and – unless [src] is null – holds exactly [src]'s
     * bytes, all of them read back. Throws [Stopped] when [stop] says so.
     */
    fun compare(src: File?, path: String, len: Long, stop: () -> Boolean): Found {
        val back = openBack(path) ?: return Found.MISSING
        val same: Boolean? = back.use { b ->
            if (b.size() != len) null
            else if (src == null) true
            else src.inputStream().use { a -> sameBytes(a, b, len, stop) }
        }
        return when (same) {
            null -> Found.MISSING
            true -> Found.SAME
            false -> Found.DIFFERENT
        }
    }

    private fun sameBytes(a: InputStream, b: ReadBack, len: Long, stop: () -> Boolean): Boolean {
        var at = 0L
        while (at < len) {
            if (stop()) throw Stopped()
            val k = minOf(BLOCK.toLong(), len - at).toInt()
            if (fill(k) { off, c -> a.read(mine, off, c) } != k) return false
            if (fill(k) { off, c -> b.read(at + off, theirs, off, c) } != k) return false
            if (!equal(k)) return false
            at += k
        }
        return a.read() == -1 // the phone's file ends there too
    }

    /**
     * The file's text, or null if there is no such file. A file that is there but can't be read throws:
     * callers decide from "missing" to write a new one, which must never happen to an existing file.
     */
    fun readText(path: String): String? =
        if (size(path) < 0) null else openRead(path).use { it.readBytes().toString(Charsets.UTF_8) }

    /** For the backup's own small files only (.owner, .meta/…): replaces what was there. */
    fun writeText(path: String, text: String) {
        val tmp = "$path.part"
        val b = text.toByteArray(Charsets.UTF_8)
        openPart(tmp, fresh = true).use { p ->
            p.write(0, b, b.size)
            p.flush()
        }
        if (!rename(tmp, path, true)) deletePart(tmp)
    }

    private companion object {
        const val BLOCK = 1 shl 20
        const val STEP = 32L shl 20
    }
}

/** A disk (or memory card) seen by the phone as a folder. */
class FileTarget(private val base: File, override val label: String) : BackupTarget() {
    private fun f(p: String) = File(base, p)
    override fun size(path: String): Long = f(path).let { if (it.isFile) it.length() else -1 }
    override fun mkdirs(dir: String) { f(dir).mkdirs() }
    override fun free(): Long = base.usableSpace
    override fun openPart(path: String, fresh: Boolean): PartFile {
        val r = RandomAccessFile(f(path), "rw")
        if (fresh) r.setLength(0)
        return object : PartFile {
            override fun write(at: Long, buf: ByteArray, n: Int) {
                r.seek(at)
                r.write(buf, 0, n)
            }
            override fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int {
                r.seek(at)
                return r.read(buf, off, n)
            }
            override fun flush() = r.fd.sync()
            override fun size(): Long = r.length()
            override fun finish(to: String, time: Long): Boolean {
                r.close()
                if (!rename(path, to, false)) return false
                f(to).setLastModified(time)
                return true
            }
            override fun close() = r.close()
        }
    }
    override fun openRead(path: String): InputStream = f(path).inputStream()
    override fun openBack(path: String): ReadBack? {
        if (!f(path).isFile) return null
        val r = RandomAccessFile(f(path), "r")
        return object : ReadBack {
            override fun size(): Long = r.length()
            override fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int {
                r.seek(at)
                return r.read(buf, off, n)
            }
            override fun close() = r.close()
        }
    }
    override fun rename(from: String, to: String, replace: Boolean): Boolean {
        val t = f(to)
        if (t.exists()) { if (!replace) return false; t.delete() }
        return f(from).renameTo(t)
    }
    override fun deletePart(path: String) { if (path.endsWith(".part")) f(path).delete() }
    override fun delete(path: String) { f(path).delete() }
    override fun removeEmptyDir(path: String) { f(path).delete() } // fails on a folder that isn't empty
    override fun close() {}
}

/**
 * A shared folder on a Windows PC, over SMB 3 with encryption and signing required
 * (older, unencrypted protocol versions are refused). Connects only to [address], a local-network address.
 */
class SmbTarget private constructor(
    private val client: SMBClient,
    private val conn: Connection,
    private val session: Session,
    private val share: DiskShare,
    override val label: String,
    /** The address it was reached at, and the PC's own id (sent before logging in). */
    val address: String,
    val serverGuid: String
) : BackupTarget() {
    /**
     * Most of the time a small file takes is waiting for the PC's answers, so a few go at once over the one
     * connection. More than this gains little, and is hard on a weak phone or WiFi.
     */
    override val parallel = 4

    private val made = HashSet<String>()

    private fun p(path: String) = path.replace('/', '\\')

    override fun size(path: String): Long =
        if (!share.fileExists(p(path))) -1 else share.getFileInformation(p(path)).standardInformation.endOfFile

    @Synchronized
    override fun mkdirs(dir: String) {
        var cur = ""
        for (part in dir.split('/').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            if (cur in made) continue
            if (!share.folderExists(cur)) share.mkdir(cur)
            made += cur
        }
    }

    override fun free(): Long = runCatching { share.shareInformation.callerFreeSpace }.getOrDefault(-1L)

    override fun openPart(path: String, fresh: Boolean): PartFile {
        val file = share.openFile(
            // DELETE is what Windows asks for renaming.
            p(path), EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE, AccessMask.DELETE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL,
            if (fresh) SMB2CreateDisposition.FILE_OVERWRITE_IF else SMB2CreateDisposition.FILE_OPEN_IF,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        )
        return object : PartFile {
            override fun write(at: Long, buf: ByteArray, n: Int) {
                if (file.write(buf, at, 0, n) != n.toLong()) throw IOException(tr("הכתיבה למחשב נקטעה", "Writing to the PC was interrupted"))
            }
            override fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int = file.read(buf, at, off, n)
            override fun flush() = file.flush()
            override fun size(): Long = file.getFileInformation(FileStandardInformation::class.java).endOfFile
            override fun finish(to: String, time: Long): Boolean {
                val t = FileTime.ofEpochMillis(time)
                try {
                    file.setFileInformation(FileBasicInformation(t, t, t, t, 0L))
                } catch (e: SMBApiException) {
                    // Only the date shown on the PC; the copy itself is fine.
                }
                return try {
                    file.rename(p(to), false) // refused by Windows if there is such a file
                    true
                } catch (e: SMBApiException) {
                    false
                }
            }
            override fun close() = file.close()
        }
    }

    override fun openBack(path: String): ReadBack? {
        val file = try {
            share.openFile(
                p(path), EnumSet.of(AccessMask.GENERIC_READ), null,
                SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
            )
        } catch (e: SMBApiException) {
            if (e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND) return null
            throw e
        }
        return object : ReadBack {
            override fun size(): Long = file.getFileInformation(FileStandardInformation::class.java).endOfFile
            override fun read(at: Long, buf: ByteArray, off: Int, n: Int): Int = file.read(buf, at, off, n)
            override fun close() = file.close()
        }
    }

    override fun openRead(path: String): InputStream {
        val file = share.openFile(
            p(path), EnumSet.of(AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        )
        val inp = file.inputStream
        return object : InputStream() {
            override fun read(): Int = inp.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inp.read(b, off, len)
            override fun close() { try { inp.close() } finally { file.close() } }
        }
    }

    override fun rename(from: String, to: String, replace: Boolean): Boolean = runCatching {
        if (!replace && share.fileExists(p(to))) return false
        share.openFile(
            p(from), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null
        ).use { it.rename(p(to), replace) }
        true
    }.getOrDefault(false)

    override fun deletePart(path: String) {
        if (path.endsWith(".part")) runCatching { share.rm(p(path)) }
    }

    override fun delete(path: String) { share.rm(p(path)) }
    override fun removeEmptyDir(path: String) { if (share.folderExists(p(path))) share.rmdir(p(path), false) }

    override fun close() {
        if (dead) {
            // Nobody answers: just hang up, instead of waiting for each goodbye.
            runCatching { conn.close(true) }
        } else {
            runCatching { share.close() }
            runCatching { session.close() }
            runCatching { conn.close() }
        }
        runCatching { client.close() }
    }

    companion object {
        private fun config() = SmbConfig.builder()
            .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0)
            .withEncryptData(true)
            .withSigningRequired(true)
            .withTimeout(30, TimeUnit.SECONDS)
            // How long the line may be silent. Not short: with many photos, listing what to copy takes a while.
            .withSoTimeout(10, TimeUnit.MINUTES)
            .build()

        /**
         * The PC's own id, which every Windows PC sends before any login. Used to recognise the backup PC
         * at a new address without sending the password to any other computer on the network.
         */
        private fun guidAt(ip: String): String? {
            val client = SMBClient(config())
            return try {
                client.connect(ip).use { it.connectionContext.serverGuid?.toString() }
            } catch (e: Exception) {
                null
            } finally {
                client.close()
            }
        }

        /**
         * Opens the saved PC's share. On a hotspot or a USB cable the PC gets a new address almost every
         * time, so if it isn't at the saved one, the networks the phone is on are searched for the same PC
         * (by its id) and the new address is saved. The password is only ever sent to that PC.
         * The [auto]matic run searches only the phone's hotspot / USB cable and the network the PC was
         * last found on, never other networks (at work, in a café…).
         */
        fun openSaved(ctx: Context, cfg: BackupConfig, auto: Boolean = false): SmbTarget {
            val pw = cfg.password
                ?: error(tr(
                    "צריך להזין שוב את סיסמת המחשב: גיבוי ← „פרטי החיבור“.",
                    "Enter the PC password again: Backup → \"Connection details\"."
                ))
            val guid = cfg.pcGuid
            fun found(t: SmbTarget): SmbTarget {
                Lan.netOf(ctx, t.address)?.let { cfg.pcNet = it }
                return t
            }
            if (guid.isEmpty()) {
                // Set up before 0.5.2: learn the PC's id on the first connection.
                val t = open(ctx, cfg.host, cfg.share, cfg.user, pw)
                if (t.serverGuid.isNotEmpty()) cfg.pcGuid = t.serverGuid
                return found(t)
            }
            // Still at the saved address: connect there (a wrong password or share is reported as is).
            val saved = Lan.resolveLocal(ctx, cfg.host)?.hostAddress
            if (saved != null && guidAt(saved) == guid) return found(open(ctx, saved, cfg.share, cfg.user, pw))
            val only: ((java.net.InterfaceAddress) -> Boolean)? = if (!auto) null else {
                val hosted = Lan.hostedNets(ctx).map { Lan.netName(it) }.toSet()
                val last = cfg.pcNet
                ({ n: java.net.InterfaceAddress -> Lan.netName(n).let { it in hosted || it == last } })
            }
            for ((ip, _) in Lan.findPcs(ctx, only)) {
                if (ip == saved || guidAt(ip) != guid) continue
                val t = open(ctx, ip, cfg.share, cfg.user, pw)
                cfg.host = ip
                return found(t)
            }
            error(
                if (Lan.localNets(ctx).isEmpty()) tr(
                    "הטלפון לא מחובר למחשב (WiFi, נקודה חמה או כבל USB).",
                    "The phone isn't connected to the PC (WiFi, hotspot or USB cable)."
                )
                else tr(
                    "המחשב לא נמצא. בדקו שהוא דלוק ומחובר לאותה רשת כמו הטלפון. ברשת חדשה צריך לבחור במחשב „רשת פרטית“.",
                    "The PC wasn't found. Check that it is on and connected to the same network as the phone. On a new network, choose \"Private network\" on the PC."
                )
            )
        }

        /** Opens the share; throws with a message meant for the user if it can't. */
        fun open(ctx: Context, host: String, shareName: String, user: String, password: String): SmbTarget {
            val addr = Lan.resolveLocal(ctx, host)
                ?: error(tr(
                    "המחשב „$host“ לא נמצא ברשת של הטלפון. האפליקציה מתחברת רק למחשב שנמצא באותה רשת (WiFi, נקודה חמה או כבל USB).",
                    "The PC \"$host\" isn't on the phone's network. The app connects only to a PC on the same network (WiFi, hotspot or USB cable)."
                ))
            val client = SMBClient(config())
            try {
                val conn = runCatching { client.connect(addr.hostAddress) }.getOrElse {
                    error(tr(
                        "אין חיבור למחשב ${addr.hostAddress}. בדקו שהוא דלוק ומחובר לאותה רשת.",
                        "Can't connect to the PC ${addr.hostAddress}. Check that it is on and connected to the same network."
                    ))
                }
                val (u, domain) = if ('\\' in user) user.substringAfter('\\') to user.substringBefore('\\') else user to null
                val session = runCatching { conn.authenticate(AuthenticationContext(u, password.toCharArray(), domain)) }
                    .getOrElse { conn.close(); error(tr("שם המשתמש או הסיסמה של המחשב שגויים.", "Wrong PC user name or password.")) }
                val share = runCatching { session.connectShare(shareName) as DiskShare }
                    .getOrElse { session.close(); conn.close(); error(tr(
                        "לא נמצאה במחשב תיקייה משותפת בשם „$shareName“, או שאין למשתמש הרשאה אליה.",
                        "The PC has no shared folder named \"$shareName\", or this user has no access to it."
                    )) }
                val guid = runCatching { conn.connectionContext.serverGuid?.toString() }.getOrNull() ?: ""
                return SmbTarget(client, conn, session, share, tr("מחשב (${addr.hostAddress})", "the PC (${addr.hostAddress})"), addr.hostAddress, guid)
            } catch (e: Exception) {
                client.close()
                throw e
            }
        }
    }
}
