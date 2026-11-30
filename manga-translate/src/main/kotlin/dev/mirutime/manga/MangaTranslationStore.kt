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

    /** Writes the bubble list first, then the page: a crash leaves at worst an unpaired JSON. */
    fun write(pageUrl: String, page: StoredPage, imageBytes: ByteArray) {
        val dir = dirFor(pageUrl).apply { mkdirs() }
        val data = dir.resolve("page.json")
        val image = dir.resolve("page.webp")
        val tmpData = dir.resolve("page.json.tmp")
        val tmpImage = dir.resolve("page.webp.tmp")
        tmpData.writeText(json.encodeToString(StoredPage.serializer(), page))
        tmpImage.writeBytes(imageBytes)
        if (!tmpData.renameTo(data)) error("cannot commit $data")
        if (!tmpImage.renameTo(image)) error("cannot commit $image")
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
}
