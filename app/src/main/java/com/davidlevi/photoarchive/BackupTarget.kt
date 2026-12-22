package com.davidlevi.photoarchive

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * Where a backup goes: a shared folder on a PC, or a disk plugged into the phone.
 * Paths are relative and use "/". A target only ever creates files: photos are never deleted or
 * replaced there. The only exceptions are the backup's own small files (.owner, .meta/), its
 * unfinished ".part" files, and old copies of WhatsApp's chat backup ([deleteChatFile]).
 */
abstract class BackupTarget : Closeable {
    abstract val label: String

    /** Size of the file at [path], or -1 if there is none. */
    abstract fun size(path: String): Long
    abstract fun mkdirs(dir: String)
    protected abstract fun openWrite(path: String): OutputStream
    protected abstract fun openRead(path: String): InputStream
    /** Renames; with [replace] = false it fails if [to] exists. */
    protected abstract fun rename(from: String, to: String, replace: Boolean): Boolean
    protected abstract fun deletePart(path: String)
    protected abstract fun setTime(path: String, time: Long)
    protected abstract fun delete(path: String)
    /** Removes the folder only if it is empty. */
    protected abstract fun removeEmptyDir(path: String)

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

    /**
     * Copies [src] to [path]: written under a temporary name, read back and compared byte for byte,
     * and only then given its real name. Never replaces an existing file.
     */
    fun put(src: File, path: String, time: Long): Boolean {
        val tmp = "$path.part"
        if (size(tmp) >= 0) deletePart(tmp)
        try {
            openWrite(tmp).use { o -> src.inputStream().use { it.copyTo(o, 1 shl 16) } }
            if (!same(src, tmp)) { deletePart(tmp); return false }
            if (!rename(tmp, path, false)) { deletePart(tmp); return false }
        } catch (e: Exception) {
            runCatching { deletePart(tmp) }
            throw e
        }
        runCatching { setTime(path, time) }
        return true
    }

    /** True if the file at [path] holds exactly [src]'s bytes (reads it back over the network). */
    fun same(src: File, path: String): Boolean {
        if (size(path) != src.length()) return false
        var same = true
        src.inputStream().buffered(1 shl 16).use { a ->
            openRead(path).buffered(1 shl 16).use { b ->
                val ba = ByteArray(1 shl 16)
                val bb = ByteArray(1 shl 16)
                while (same) {
                    val n1 = readAll(a, ba)
                    val n2 = readAll(b, bb)
                    if (n1 != n2) same = false
                    else if (n1 == 0) break
                    else if (!ba.copyOf(n1).contentEquals(bb.copyOf(n2))) same = false
                }
            }
        }
        return same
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
        openWrite(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        if (!rename(tmp, path, true)) deletePart(tmp)
    }

    private fun readAll(s: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = s.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }
}

/** A disk (or memory card) seen by the phone as a folder. */
class FileTarget(private val base: File, override val label: String) : BackupTarget() {
    private fun f(p: String) = File(base, p)
    override fun size(path: String): Long = f(path).let { if (it.isFile) it.length() else -1 }
    override fun mkdirs(dir: String) { f(dir).mkdirs() }
    override fun openWrite(path: String): OutputStream = f(path).outputStream()
    override fun openRead(path: String): InputStream = f(path).inputStream()
    override fun rename(from: String, to: String, replace: Boolean): Boolean {
        val t = f(to)
        if (t.exists()) { if (!replace) return false; t.delete() }
        return f(from).renameTo(t)
    }
    override fun deletePart(path: String) { if (path.endsWith(".part")) f(path).delete() }
    override fun setTime(path: String, time: Long) { f(path).setLastModified(time) }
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
    private val made = HashSet<String>()

    private fun p(path: String) = path.replace('/', '\\')

    override fun size(path: String): Long =
        if (!share.fileExists(p(path))) -1 else share.getFileInformation(p(path)).standardInformation.endOfFile

    override fun mkdirs(dir: String) {
        var cur = ""
        for (part in dir.split('/').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            if (cur in made) continue
            if (!share.folderExists(cur)) share.mkdir(cur)
            made += cur
        }
    }

    override fun openWrite(path: String): OutputStream {
        val file = share.openFile(
            p(path), EnumSet.of(AccessMask.GENERIC_WRITE), EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        )
        val out = file.outputStream
        return object : OutputStream() {
            override fun write(b: Int) = out.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun flush() = out.flush()
            override fun close() { try { out.close() } finally { file.close() } }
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

    override fun setTime(path: String, time: Long) {
        val t = FileTime.ofEpochMillis(time)
        share.openFile(
            p(path), EnumSet.of(AccessMask.FILE_WRITE_ATTRIBUTES), null,
            SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null
        ).use { it.setFileInformation(FileBasicInformation(t, t, t, t, 0L)) }
    }

    override fun delete(path: String) { share.rm(p(path)) }
    override fun removeEmptyDir(path: String) { if (share.folderExists(p(path))) share.rmdir(p(path), false) }

    override fun close() {
        runCatching { share.close() }
        runCatching { session.close() }
        runCatching { conn.close() }
        runCatching { client.close() }
    }

    companion object {
        private fun config() = SmbConfig.builder()
            .withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0)
            .withEncryptData(true)
            .withSigningRequired(true)
            .withTimeout(30, TimeUnit.SECONDS)
            .withSoTimeout(60, TimeUnit.SECONDS)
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
                ?: error("צריך להזין שוב את סיסמת המחשב: בגיבוי ← „שינוי פרטי החיבור“.")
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
                if (Lan.localNets(ctx).isEmpty()) "הטלפון לא מחובר לשום רשת עם המחשב (WiFi, נקודה חמה או כבל USB)."
                else "המחשב של הגיבוי לא נמצא ברשת. האם הוא דלוק ומחובר לאותה רשת כמו הטלפון? ברשת חדשה צריך לסמן אותה במחשב כ„רשת פרטית“."
            )
        }

        /** Opens the share; throws with a message meant for the user if it can't. */
        fun open(ctx: Context, host: String, shareName: String, user: String, password: String): SmbTarget {
            val addr = Lan.resolveLocal(ctx, host)
                ?: error("המחשב „$host“ לא נמצא ברשת שהטלפון מחובר אליה (WiFi, נקודה חמה או כבל USB). האפליקציה מתחברת רק למחשב שנמצא איתו באותה רשת.")
            val client = SMBClient(config())
            try {
                val conn = runCatching { client.connect(addr.hostAddress) }.getOrElse {
                    error("אין חיבור למחשב ${addr.hostAddress}. האם הוא דלוק ומחובר לאותה רשת?")
                }
                val (u, domain) = if ('\\' in user) user.substringAfter('\\') to user.substringBefore('\\') else user to null
                val session = runCatching { conn.authenticate(AuthenticationContext(u, password.toCharArray(), domain)) }
                    .getOrElse { conn.close(); error("שם המשתמש או הסיסמה של המחשב לא נכונים.") }
                val share = runCatching { session.connectShare(shareName) as DiskShare }
                    .getOrElse { session.close(); conn.close(); error("לא נמצאה במחשב תיקייה משותפת בשם „$shareName“, או שאין למשתמש הרשאה אליה.") }
                val guid = runCatching { conn.connectionContext.serverGuid?.toString() }.getOrNull() ?: ""
                return SmbTarget(client, conn, session, share, "המחשב (${addr.hostAddress})", addr.hostAddress, guid)
            } catch (e: Exception) {
                client.close()
                throw e
            }
        }
    }
}
