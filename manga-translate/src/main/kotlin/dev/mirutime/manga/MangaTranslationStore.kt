package dev.mirutime.manga

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** One bubble as stored next to a translated page. Geometry is in source-page pixels. */
@Serializable
data class StoredBubble(
    val id: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val onArt: Boolean,
    val source: String,
    val maxChars: Int,
    val translated: String,
    /** left, top, right, bottom of the erased area; null for pages stored before it was kept. */
    val erase: List<Float>? = null,
)

@Serializable
data class StoredPage(
    val width: Int,
    val height: Int,
    /** Identity of the source pixels + the stages that produced this page. */
    val key: String,
    val bubbles: List<StoredBubble>,
)

/**
 * Page artifacts for manga translation: a lettered WebP plus the bubble list that produced it.
 * The bubble list is what makes "translate this page again" cheap — OCR is skipped.
 *
 * Layout: `root/<sha256(pageUrl)>/page.webp` and `page.json`, written atomically.
 * Artifacts are regenerable, so they live outside the evictable source-page cache and are cleared
 * explicitly (per chapter or wholesale).
 */
class MangaTranslationStore(private val root: File) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun pageImage(pageUrl: String): File = dirFor(pageUrl).resolve("page.webp")

    fun pageData(pageUrl: String): File = dirFor(pageUrl).resolve("page.json")

    fun isReady(pageUrl: String, key: String): Boolean {
        val image = pageImage(pageUrl)
        if (!image.isFile || image.length() == 0L) return false
        return load(pageUrl)?.key == key
    }

    fun load(pageUrl: String): StoredPage? {
        val file = pageData(pageUrl)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<StoredPage>(file.readText()) }.getOrNull()
    }

    /**
     * Image first, JSON last: the JSON is the commit record. A crash after the image rename
     * leaves the old JSON; [isReady] then rejects it (key/length), so the page is regenerated
     * instead of pairing the new image with the old bubble list.
     */
    fun write(pageUrl: String, page: StoredPage, imageBytes: ByteArray) {
        val dir = dirFor(pageUrl).apply { mkdirs() }
        val data = dir.resolve("page.json")
        val image = dir.resolve("page.webp")
        val tmpData = dir.resolve("page.json.tmp")
        val tmpImage = dir.resolve("page.webp.tmp")
        try {
            tmpImage.writeBytes(imageBytes)
            if (!tmpImage.renameTo(image)) error("cannot commit $image")
            tmpData.writeText(json.encodeToString(StoredPage.serializer(), page))
            if (!tmpData.renameTo(data)) error("cannot commit $data")
        } finally {
            // renameTo consumed the temp files on success; delete only leftovers on failure.
            tmpImage.delete()
            tmpData.delete()
        }
    }

    /** Drops artifacts of the given pages; used by "clear translations" and chapter cleanup. */
    fun clearPages(pageUrls: Collection<String>) {
        pageUrls.forEach { dirFor(it).deleteRecursively() }
    }

    fun clearAll() {
        root.deleteRecursively()
    }

    fun sizeBytes(): Long = if (root.exists()) root.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L

    private fun dirFor(pageUrl: String): File = root.resolve(sha256Hex(pageUrl.toByteArray()).take(24))

    /** Cache identity: source pixels plus the stage versions that produced the artifacts. */
    fun keyFor(pageFile: File, pipelineVersion: String): String =
        "$pipelineVersion-${sha256Hex(pageFile)}"

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        /** sha256 hex (64 chars) plus the joining dash that ends every cache key. */
        const val HASH_SUFFIX_LENGTH = 65

        /**
         * True when [stored] was committed by the same run (pipeline version, languages, provider,
         * book) as [prefix], whatever the source hash. That prefix is what the reader needs to
         * decide that this page may be shown; the exact key is still checked when translating.
         */
        fun sameRunPrefix(stored: String?, prefix: String): Boolean =
            stored != null && prefix.isNotEmpty() &&
                stored.length > HASH_SUFFIX_LENGTH &&
                stored.dropLast(HASH_SUFFIX_LENGTH) == prefix

        /**
         * The whole display decision of a lettered page: an image on disk committed by the run
         * the reader is in. The source hash is deliberately not part of it (a re-downloaded page
         * must keep its lettering); the strict key still gates translation.
         */
        fun shouldServeArtifact(imageExists: Boolean, storedKey: String?, runPrefix: String): Boolean =
            imageExists && sameRunPrefix(storedKey, runPrefix)
    }
}
