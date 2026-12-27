package com.davidlevi.photoarchive

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ThumbnailUtils
import android.util.Size
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/** What a photo shows; one photo can be several (bit flags). 0 = analysed, nothing recognised. */
object Kind {
    const val PEOPLE = 1
    const val ANIMALS = 2
    const val NATURE = 4
    const val FOOD = 8
    const val TEXT = 16

    /** Filter choices: label and bit (0 = everything, -1 = analysed but none, -2 = not analysed yet). */
    val CHOICES: List<Pair<String, Int>> get() = listOf(
        tr("כל התוכן", "All content") to 0,
        tr("אנשים", "People") to PEOPLE,
        tr("בעלי חיים", "Animals") to ANIMALS,
        tr("נוף וטבע", "Nature") to NATURE,
        tr("אוכל", "Food") to FOOD,
        tr("מסמכים וטקסט", "Documents & text") to TEXT,
        tr("אחר", "Other") to -1,
        tr("עוד לא מוינו", "Not sorted yet") to -2
    )

    fun matches(kinds: Int, choice: Int) = when (choice) {
        0 -> true
        -1 -> kinds == 0
        -2 -> kinds < 0
        else -> kinds >= 0 && kinds and choice != 0
    }
}

/**
 * Results of the content analysis, kept in the archive (.content.json) so they survive reinstalling.
 * Keyed by full path; a result counts only while the file keeps the size it had when analysed.
 */
class ContentIndex(private val file: File) {
    private val map = HashMap<String, LongArray>() // path -> [flags, size]
    private var dirty = 0
    private var savedAt = 0L
    /** False if the archive couldn't be reached when this was read: such an empty index is never saved. */
    private val readable = file.parentFile?.isDirectory == true

    /** Bumped on every save, so screens know to re-read. */
    @Volatile var version = 0
        private set

    init {
        loadRecord(file) { text ->
            val o = JSONObject(text)
            for (k in o.keys()) {
                val e = o.getJSONArray(k)
                map[k] = longArrayOf(e.getLong(0), e.getLong(1))
            }
        }
    }

    /** The item's kinds, or -1 if it was not analysed (or changed since). */
    @Synchronized
    fun kinds(m: MediaItem): Int {
        val e = map[m.file.path] ?: return -1
        return if (e[1] == m.size) e[0].toInt() and (SORTED or UNREAD).inv() else -1
    }

    /** The kinds together with [SORTED] and [UNREAD]; 0 if there is nothing. */
    @Synchronized
    fun flags(m: MediaItem): Int = map[m.file.path]?.takeIf { it[1] == m.size }?.get(0)?.toInt() ?: 0

    /** Looked at by the present way of sorting. Older results are shown until they are replaced. */
    fun sorted(m: MediaItem): Boolean = flags(m) and SORTED != 0

    /** Looked at, but not yet checked for text. */
    fun unread(m: MediaItem): Boolean = flags(m) and UNREAD != 0

    /** [flags]: the kinds with [SORTED], and [UNREAD] if it still has to be checked for text. */
    @Synchronized
    fun put(m: MediaItem, flags: Int) {
        map[m.file.path] = longArrayOf(flags.toLong(), m.size)
        // By time and not by count: with tens of thousands of photos every save rewrites a file of megabytes.
        if (++dirty >= 100 && System.currentTimeMillis() - savedAt > 30_000) save()
    }

    @Synchronized
    fun save() {
        dirty = 0
        savedAt = System.currentTimeMillis()
        version++
        if (readable) runCatching {
            val o = JSONObject()
            for ((k, e) in map) o.put(k, JSONArray().put(e[0]).put(e[1]))
            writeRecord(file, o.toString())
        }
    }

    companion object {
        /** Beside the [Kind] bits. Versions before 0.6.2 looked at small previews and missed people; their results don't have this one. */
        const val SORTED = 64
        const val UNREAD = 32
    }
}

/** Recognises what photos show, entirely on the phone (Google ML Kit, models bundled in the app). For one thread at a time. */
class Analyzer : Closeable {
    /** Recognisers with the same settings share one queue; with threads of their own, several can really work at once. */
    private val threads = Executors.newCachedThreadPool()
    private val faces = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .setExecutor(threads)
            .build()
    )
    private val labeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder().setConfidenceThreshold(0.7f).setExecutor(threads).build()
    )
    private val text = TextRecognition.getClient(TextRecognizerOptions.Builder().setExecutor(threads).build())

    /**
     * What one photo/video shows (a video by one frame), as [ContentIndex] flags; -1 if the file can't be
     * read, [FAILED] if the recognition itself failed on it.
     */
    fun look(m: MediaItem): Int = withPicture(m) { recognise(it) }

    /** 1 if the photo is a page of text, 0 if not; -1 and [FAILED] as in [look]. */
    fun hasText(m: MediaItem): Int = withPicture(m) { img ->
        val t = Tasks.await(text.process(img))
        val lines = t.textBlocks.sumOf { it.lines.size }
        val chars = t.text.count { !it.isWhitespace() }
        if (lines >= 5 && chars >= 60) 1 else 0
    }

    private fun withPicture(m: MediaItem, work: (InputImage) -> Int): Int = try {
        val bmp = picture(m)
        if (bmp == null) -1 else try { work(InputImage.fromBitmap(bmp, 0)) } finally { bmp.recycle() }
    } catch (e: Throwable) { FAILED } // also out of memory

    /** A small upright picture. */
    private fun picture(m: MediaItem): Bitmap? {
        val s = Size(SIZE, SIZE)
        if (m.video) return runCatching { ThumbnailUtils.createVideoThumbnail(m.file, s, null) }.getOrNull()
        // Not createImageThumbnail first: it takes the preview stored in the file, often too small to find a face in.
        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(m.file)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val big = maxOf(w, h)
                if (big > SIZE) d.setTargetSize((w * SIZE / big).coerceAtLeast(1), (h * SIZE / big).coerceAtLeast(1))
            }
        }.getOrNull() ?: runCatching { ThumbnailUtils.createImageThumbnail(m.file, s, null) }.getOrNull()
    }

    private fun recognise(img: InputImage): Int {
        // Both at once; and both have to end, also if one fails, before the picture is let go.
        val face = faces.process(img)
        val labels = labeler.process(img)
        Tasks.await(Tasks.whenAll(face, labels))
        var k = 0
        if (face.result.isNotEmpty()) k = k or Kind.PEOPLE
        for (l in labels.result) {
            val n = l.text.lowercase()
            when (n) {
                in PEOPLE_LABELS -> k = k or Kind.PEOPLE
                in ANIMAL_LABELS -> k = k or Kind.ANIMALS
                in NATURE_LABELS -> k = k or Kind.NATURE
                in FOOD_LABELS -> k = k or Kind.FOOD
            }
        }
        // Text reading is the slow step and comes later; photos of people or animals are not documents.
        if (k and (Kind.PEOPLE or Kind.ANIMALS) == 0) k = k or ContentIndex.UNREAD
        return k or ContentIndex.SORTED
    }

    override fun close() {
        faces.close()
        labeler.close()
        text.close()
    }

    companion object {
        const val FAILED = -2
        private const val SIZE = 640
        private val PEOPLE_LABELS = setOf("selfie", "baby", "bride", "groom", "crowd", "team", "smile", "beard", "moustache", "cheering")
        private val ANIMAL_LABELS = setOf(
            "dog", "cat", "bird", "pet", "horse", "fish", "insect", "butterfly", "duck", "cattle", "sheep",
            "goat", "rabbit", "turtle", "reptile", "lizard", "monkey", "bear", "zoo", "aquarium", "animal"
        )
        private val NATURE_LABELS = setOf(
            "sky", "mountain", "beach", "lake", "sunset", "snow", "cloud", "sea", "river", "waterfall", "forest",
            "flower", "plant", "tree", "garden", "desert", "field", "rainbow", "sand", "waves", "park", "cliff",
            "canyon", "rock", "moon", "lighthouse", "surfing", "leaf", "grass"
        )
        private val FOOD_LABELS = setOf(
            "food", "cake", "cookie", "pizza", "bread", "fruit", "vegetable", "dessert", "pasta", "bento", "sushi",
            "sandwich", "hot dog", "hamburger", "cuisine", "juice", "wine", "coffee", "meal", "salad", "cheese",
            "ice cream", "soup", "candy", "chocolate", "egg", "meat", "dish", "breakfast", "lunch", "dinner"
        )
    }
}
