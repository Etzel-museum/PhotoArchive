package com.davidlevi.photoarchive

import android.graphics.Bitmap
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
    private val map = HashMap<String, LongArray>() // path -> [kinds, size]
    private var dirty = 0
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
        return if (e[1] == m.size) e[0].toInt() else -1
    }

    @Synchronized
    fun put(m: MediaItem, kinds: Int) {
        map[m.file.path] = longArrayOf(kinds.toLong(), m.size)
        if (++dirty >= 100) save()
    }

    @Synchronized
    fun save() {
        dirty = 0
        version++
        if (readable) runCatching {
            val o = JSONObject()
            for ((k, e) in map) o.put(k, JSONArray().put(e[0]).put(e[1]))
            writeRecord(file, o.toString())
        }
    }
}

/** Recognises what photos show, entirely on the phone (Google ML Kit, models bundled in the app). */
class Analyzer : Closeable {
    private val faces = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build()
    )
    private val labeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder().setConfidenceThreshold(0.7f).build()
    )
    private val text = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Kinds for one photo/video (a video by its opening frame); 0 if nothing was recognised, -1 if the file
     * can't be read, [FAILED] if the recognition itself failed on it.
     */
    fun kinds(m: MediaItem): Int = try { look(m) } catch (e: Throwable) { FAILED } // also out of memory

    private fun look(m: MediaItem): Int {
        val bmp: Bitmap = runCatching {
            val s = Size(SIZE, SIZE)
            if (m.video) ThumbnailUtils.createVideoThumbnail(m.file, s, null)
            else ThumbnailUtils.createImageThumbnail(m.file, s, null) // already turned upright from EXIF
        }.getOrNull() ?: return -1
        try {
            val img = InputImage.fromBitmap(bmp, 0)
            var k = 0
            if (Tasks.await(faces.process(img)).isNotEmpty()) k = k or Kind.PEOPLE
            for (l in Tasks.await(labeler.process(img))) {
                val n = l.text.lowercase()
                when (n) {
                    in PEOPLE_LABELS -> k = k or Kind.PEOPLE
                    in ANIMAL_LABELS -> k = k or Kind.ANIMALS
                    in NATURE_LABELS -> k = k or Kind.NATURE
                    in FOOD_LABELS -> k = k or Kind.FOOD
                }
            }
            // Text reading is the slow step; photos of people or animals are not documents.
            if (k and (Kind.PEOPLE or Kind.ANIMALS) == 0) {
                val t = Tasks.await(text.process(img))
                val lines = t.textBlocks.sumOf { it.lines.size }
                val chars = t.text.count { !it.isWhitespace() }
                if (lines >= 5 && chars >= 60) k = k or Kind.TEXT
            }
            return k
        } finally {
            bmp.recycle()
        }
    }

    override fun close() {
        faces.close()
        labeler.close()
        text.close()
    }

    companion object {
        const val FAILED = -2
        private const val SIZE = 640
        private val PEOPLE_LABELS = setOf("selfie", "baby", "bride", "groom")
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
