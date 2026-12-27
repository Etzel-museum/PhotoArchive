package com.davidlevi.photoarchive

import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.BufferedInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Where a photo came from. The WA_* values are used only inside WhatsApp's own folders. */
enum class Src(val key: String, private val he: String, private val en: String) {
    CAMERA("cam", "מצלמה", "Camera"),
    SCREENSHOT("shot", "צילומי מסך", "Screenshots"),
    WHATSAPP("wa", "וואטסאפ", "WhatsApp"),
    OTHER("other", "אחר", "Other"),
    WA_RECEIVED("wa_in", "התקבלו", "Received"),
    WA_SENT("wa_out", "נשלחו", "Sent");

    /** The name on the screen. */
    val label: String get() = tr(he, en)

    companion object {
        fun of(key: String?): Src = values().firstOrNull { it.key == key } ?: OTHER
    }
}

/**
 * [group] is the WhatsApp chat the file came from, when known (tagged from a chat export).
 * [fromGoogle]: it came in a Google Takeout export. [inPlace]: it lives in WhatsApp's folders, not the archive.
 */
class MediaItem(
    val file: File,
    val time: Long,
    val src: Src,
    val video: Boolean,
    val size: Long,
    val group: String? = null,
    val fromGoogle: Boolean = false,
    val inPlace: Boolean = false
) {
    /** year*10000+month*100+day, for day headers. */
    val day: Int = zoned(time).let { it.year * 10000 + it.monthValue * 100 + it.dayOfMonth }
    /** year*100+month, for month headers and the year filter. */
    val ym: Int get() = day / 100
    /** What the photo shows (Kind bits), -1 = not analysed; filled in by the gallery. */
    @Volatile var kinds: Int = -1
    /** In the PC backup (same size as when copied); filled in by the gallery. */
    @Volatile var backedUp: Boolean = false
    @Volatile var favorite: Boolean = false
    /** For an archived copy of WhatsApp files: those files. Filled in by [ArchiveLibrary]. */
    var twins: List<MediaItem> = emptyList()
    /** A WhatsApp file whose archived copy is shown instead of it. Filled in by [ArchiveLibrary]. */
    var copied: Boolean = false
    /** The file and its [twins]: what deleting this item removes. */
    fun allPaths(): List<String> = listOf(file.path) + twins.map { it.file.path }
    val isWhatsApp: Boolean get() = src == Src.WHATSAPP || src == Src.WA_RECEIVED || src == Src.WA_SENT
}

object Media {
    private val IMAGE_EXT = setOf(
        "jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "dng", "bmp", "tif", "tiff", "avif",
        // camera RAW files (kept and backed up even where the phone can't show them)
        "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "srw"
    )
    private val VIDEO_EXT = setOf("mp4", "3gp", "3g2", "mkv", "mov", "webm", "avi", "m4v", "mpg", "mpeg", "mts", "m2ts", "wmv", "flv")

    fun isMedia(f: File): Boolean = f.extension.lowercase().let { it in IMAGE_EXT || it in VIDEO_EXT }
    fun isVideo(f: File): Boolean = f.extension.lowercase() in VIDEO_EXT
    fun isJpeg(f: File): Boolean = f.extension.lowercase().let { it == "jpg" || it == "jpeg" }

    // IMG_20190312_101530.jpg, IMG-20190312-WA0012.jpg, Screenshot_2019-03-12-10-15-30.png, 20190312T101530.000Z …
    private val nameDate = Regex(
        "(?<!\\d)((?:19|20)\\d{2})[-_.]?(\\d{2})[-_.]?(\\d{2})(?:[-_ T.]?(\\d{2})[-_.:]?(\\d{2})[-_.:]?(\\d{2}))?"
    )
    private val waName = Regex("-WA\\d{4}", RegexOption.IGNORE_CASE)
    private val exifFormat = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    fun isWhatsAppName(name: String): Boolean = waName.containsMatchIn(name)

    /** A camera with a wrong clock, or digits that only look like a date: nothing was taken in the future. */
    private fun plausible(t: Long): Boolean = t <= System.currentTimeMillis() + 86_400_000L && zoned(t).year >= 1990

    /** A date written in a file name (or a metadata string), or null. */
    fun dateFromName(name: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        for (m in nameDate.findAll(name)) {
            val g = m.groupValues
            val y = g[1].toInt()
            val mo = g[2].toInt()
            val d = g[3].toInt()
            if (y < 1990 || mo !in 1..12 || d !in 1..31) continue
            var h = g[4].toIntOrNull() ?: 12
            var mi = g[5].toIntOrNull() ?: 0
            var s = g[6].toIntOrNull() ?: 0
            if (h > 23 || mi > 59 || s > 59) { h = 12; mi = 0; s = 0 }
            val t = runCatching {
                LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()
            }.getOrNull() ?: continue
            if (plausible(t)) return t
        }
        return null
    }

    /** EXIF date written by a camera, if the file has one. */
    fun exifTime(f: File): Long? = runCatching {
        val e = ExifInterface(f)
        val s = e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: e.getAttribute(ExifInterface.TAG_DATETIME) ?: return null
        LocalDateTime.parse(s.trim(), exifFormat).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()?.takeIf { plausible(it) }

    private fun videoDate(f: File): Long? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            // "20190312T081530.000Z": in UTC, unlike the times in file names.
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.trim()
                ?.let { dateFromName(it, if (it.endsWith("Z")) ZoneOffset.UTC else ZoneId.systemDefault()) }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** When a photo/video was taken, from EXIF, the file name or video metadata; null if none says. */
    fun knownTime(f: File): Long? {
        val video = isVideo(f)
        return (if (video) null else exifTime(f))
            ?: dateFromName(f.name)
            ?: (if (video) videoDate(f) else null)
    }

    /** [knownTime], else the file's modification time. */
    fun takenTime(f: File): Long = knownTime(f) ?: f.lastModified()

    private val cameraName = Regex("^(IMG|VID|PXL|DSC|DSCN|MVIMG|PANO|BURST|MOV)[_-]?\\d", RegexOption.IGNORE_CASE)

    /** Source of a file from Google Photos, judged by its name only. */
    fun sourceByName(name: String): Src = when {
        isWhatsAppName(name) -> Src.WHATSAPP
        name.contains("screenshot", ignoreCase = true) -> Src.SCREENSHOT
        cameraName.containsMatchIn(name) -> Src.CAMERA
        else -> Src.OTHER
    }

    fun sourceOf(f: File): Src {
        val p = f.path.lowercase()
        return when {
            isWhatsAppName(f.name) || "whatsapp" in p -> Src.WHATSAPP
            "screenshot" in p -> Src.SCREENSHOT
            "/dcim/" in p -> Src.CAMERA
            else -> Src.OTHER
        }
    }
}

/** Moves a file, falling back to copy + delete across volumes (e.g. to an SD card). */
fun moveFile(src: File, dest: File): Boolean {
    if (src.renameTo(dest)) return true
    return try {
        if (!copyVerified(src, dest)) return false
        src.delete()
        true
    } catch (e: Exception) {
        dest.delete()
        false
    }
}

/**
 * Copies and checks, byte for byte, that the whole file arrived. Keeps the modification time.
 * [sync] waits until it is on the disk itself, so it is safe to delete the original right after.
 */
fun copyVerified(src: File, dest: File, sync: Boolean = true): Boolean {
    src.inputStream().use { i ->
        dest.outputStream().use { o ->
            i.copyTo(o, 1 shl 16)
            if (sync) o.fd.sync()
        }
    }
    // Read the copy back and compare every byte: the original may be deleted next.
    if (!sameContent(src, dest)) {
        dest.delete()
        return false
    }
    dest.setLastModified(src.lastModified())
    return true
}

private fun readFull(s: InputStream, buf: ByteArray): Int {
    var n = 0
    while (n < buf.size) {
        val r = s.read(buf, n, buf.size - n)
        if (r < 0) break
        n += r
    }
    return n
}

/** Byte-for-byte comparison. */
fun sameContent(a: File, b: File): Boolean {
    if (a.length() != b.length()) return false
    return try {
        a.inputStream().use { x ->
            b.inputStream().use { y ->
                val bx = ByteArray(1 shl 16)
                val by = ByteArray(1 shl 16)
                var same = true
                while (true) {
                    val n1 = readFull(x, bx)
                    val n2 = readFull(y, by)
                    if (n1 != n2) { same = false; break }
                    if (n1 == 0) break
                    if ((0 until n1).any { bx[it] != by[it] }) { same = false; break }
                }
                same
            }
        }
    } catch (e: Exception) {
        false
    }
}

/** [name], cut before its extension if it is too long to add anything to (a file name can have 255 bytes). */
fun shortName(name: String, max: Int = 230): String {
    if (name.toByteArray().size <= max) return name
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0 && name.length - dot <= 10) name.substring(dot) else ""
    var base = name.removeSuffix(ext)
    while (base.length > 1 && (base + ext).toByteArray().size > max) {
        base = base.dropLast(if (base.last().isLowSurrogate()) 2 else 1)
    }
    return base + ext
}

/** [name] in [dir], or "name(1).ext", "name(2).ext"… if taken. */
fun freeName(dir: File, name: String): File {
    var f = File(dir, name)
    if (!f.exists()) return f
    val base = name.substringBeforeLast('.')
    val ext = name.substringAfterLast('.', "")
    var i = 1
    while (true) {
        f = File(dir, if (ext.isEmpty()) "$base($i)" else "$base($i).$ext")
        if (!f.exists()) return f
        i++
    }
}

/**
 * SHA-256 of a JPEG's picture without its APPn/comment segments (EXIF, XMP…), so the same photo
 * still matches after a date was written into one copy. Null if the file is not a readable JPEG.
 */
fun jpegImageHash(f: File): ByteArray? {
    try {
        BufferedInputStream(f.inputStream(), 1 shl 16).use { s ->
            if (s.read() != 0xFF || s.read() != 0xD8) return null
            val md = MessageDigest.getInstance("SHA-256")
            while (true) {
                if (s.read() != 0xFF) return null
                var m = s.read()
                while (m == 0xFF) m = s.read() // fill bytes
                if (m < 0) return null
                if (m == 0xD9) break // end of image
                if (m == 0x01 || m in 0xD0..0xD7) { // markers without a length
                    md.update(0xFF.toByte()); md.update(m.toByte())
                    continue
                }
                val hi = s.read()
                val lo = s.read()
                if (lo < 0) return null
                val len = (hi shl 8) or lo
                if (len < 2) return null
                val data = ByteArray(len - 2)
                if (readFull(s, data) != data.size) return null
                if (m !in 0xE0..0xEF && m != 0xFE) {
                    md.update(0xFF.toByte()); md.update(m.toByte()); md.update(hi.toByte()); md.update(lo.toByte())
                    md.update(data)
                }
                if (m == 0xDA) { // start of scan: the compressed picture runs to the end of the file
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                    }
                    break
                }
            }
            return md.digest()
        }
    } catch (e: Exception) {
        return null
    }
}

/** Same photo: identical bytes, or (JPEG) the same picture with different EXIF/XMP blocks. */
fun samePicture(a: File, b: File): Boolean {
    if (a.length() == b.length() && sameContent(a, b)) return true
    if (!Media.isJpeg(a) || !Media.isJpeg(b)) return false
    val ha = jpegImageHash(a) ?: return false
    val hb = jpegImageHash(b) ?: return false
    return ha.contentEquals(hb)
}

/**
 * Reads one of the app's small record files (index, favorites, groups…). A file that can't be read
 * or parsed is set aside as ".<name>.bad-<time>" rather than being treated as empty and overwritten
 * by the next save, so what it held can still be recovered.
 */
fun loadRecord(f: File, parse: (String) -> Unit) {
    if (!f.exists()) return
    try {
        parse(f.readText())
    } catch (e: Exception) {
        runCatching { f.renameTo(File(f.parentFile, ".${f.name}.bad-${System.currentTimeMillis()}")) }
    }
}

/**
 * Writes a record file whole or not at all: to a temporary file first, which must be on the disk itself
 * before it is renamed over the old one (or a phone that turns off right then could leave an empty file).
 */
fun writeRecord(f: File, text: String) {
    val tmp = File(f.parentFile, ".${f.name}.tmp")
    try {
        tmp.outputStream().use { o ->
            o.write(text.toByteArray())
            o.fd.sync()
        }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
    if (!tmp.renameTo(f)) tmp.delete() // the old file stays as it was
}
