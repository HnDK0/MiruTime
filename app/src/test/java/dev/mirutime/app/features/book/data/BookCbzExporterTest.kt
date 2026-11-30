package dev.mirutime.app.features.book.data

import dev.mirutime.app.features.book.domain.BookChapter
import dev.mirutime.core.local.CbzFileReader
import dev.mirutime.core.log.MiruFileLogger
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookCbzExporterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 7)

    private class FakeTarget : CbzExportTarget {
        var folder: String? = null
        var metadata: ByteArray? = null
        var coverName: String? = null
        var coverMime: String? = null
        var coverBytes: ByteArray? = null
        val chapters = linkedMapOf<String, ByteArray>()

        override suspend fun beginFolder(suggestedName: String): String {
            folder = suggestedName
            return suggestedName
        }

        override suspend fun writeMetadata(folderName: String, xml: ByteArray) {
            metadata = xml
        }

        override suspend fun writeCover(
            folderName: String,
            fileName: String,
            mimeType: String,
            bytes: ByteArray,
        ) {
            coverName = fileName
            coverMime = mimeType
            coverBytes = bytes
        }

        override suspend fun writeChapter(folderName: String, fileName: String, file: File) {
            chapters[fileName] = file.readBytes()
        }
    }

    private fun page(name: String): String {
        val file = temp.newFile(name)
        file.writeBytes(jpeg)
        return file.absolutePath
    }

    private fun chapter(index: Int, title: String, downloaded: Boolean = true) = BookChapter(
        index = index,
        title = title,
        isRead = false,
        downloaded = downloaded,
        translated = false,
        downloading = false,
    )

    private fun exporter(
        chapters: List<BookChapter>,
        pages: Map<Int, List<String>>,
        local: Boolean = false,
        cover: (suspend (String) -> ByteArray?)? = null,
    ) = BookCbzExporter(
        isLocalBook = { local },
        bookInfo = { CbzBookInfo(title = "Моё перерождение", author = "Ann", genres = listOf("Action")) },
        chapters = { chapters },
        pagePaths = { _, index -> pages[index].orEmpty() },
        tempDir = temp.root,
        cover = cover ?: { null },
    )

    @Test
    fun `downloaded chapters become one cbz each with metadata inside and out`() = runTest {
        val target = FakeTarget()
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1"), chapter(2, "Глава 2")),
            pages = mapOf(
                1 to listOf(page("1-1.jpg"), page("1-2.jpg")),
                2 to listOf(page("2-1.jpg")),
            ),
        ).export("book", target) { done, total -> progress += done to total }

        assertEquals(CbzExportResult.Success(2, 0), result)
        // The notification needs a real total, so it comes from the exportable
        // set, not from the raw chapter list.
        assertEquals(listOf(1 to 2, 2 to 2), progress)
        assertEquals("Моё перерождение", target.folder)
        assertEquals(
            listOf("001 - Глава 1.cbz", "002 - Глава 2.cbz"),
            target.chapters.keys.toList(),
        )
        val first = CbzFileReader(
            temp.newFile("read-1.cbz").apply {
                writeBytes(target.chapters.getValue("001 - Глава 1.cbz"))
            },
        )
        first.use {
            assertEquals("Глава 1", it.title)
            assertEquals(2, it.imageNames.size)
        }
        val metadata = requireNotNull(target.metadata).decodeToString()
        assertTrue(metadata.contains("<Series>Моё перерождение</Series>"))
        assertTrue(metadata.contains("<Genre>Action</Genre>"))
    }

    @Test
    fun `translated pages replace originals when included`() = runTest {
        val original = temp.newFile("1-1.jpg").apply { writeBytes(jpeg) }
        val second = temp.newFile("1-2.jpg").apply { writeBytes(jpeg) }
        val webp = byteArrayOf('W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte())
        val lettered = temp.newFile("lettered.webp").apply { writeBytes(webp) }
        val translatedUrl = original.toURI().toString()

        fun build() = BookCbzExporter(
            isLocalBook = { false },
            bookInfo = { CbzBookInfo(title = "T") },
            chapters = { listOf(chapter(1, "Глава 1")) },
            pagePaths = { _, _ -> listOf(original.absolutePath, second.absolutePath) },
            tempDir = temp.root,
            letteredPage = { url -> if (url == translatedUrl) lettered else null },
        )

        val withTranslation = FakeTarget()
        val result = build().export("book", withTranslation, includeTranslation = true)
        assertEquals(CbzExportResult.Success(1, 0), result)
        val translated = zipEntries(withTranslation.chapters.getValue("001 - Глава 1.cbz"))
        assertTrue(translated.any { it.key.endsWith("001.webp") && it.value.contentEquals(webp) })
        assertTrue(translated.any { it.key.endsWith("002.jpg") && it.value.contentEquals(jpeg) })

        val without = FakeTarget()
        build().export("book", without, includeTranslation = false)
        val originals = zipEntries(without.chapters.getValue("001 - Глава 1.cbz"))
        assertTrue(originals.any { it.key.endsWith("001.jpg") && it.value.contentEquals(jpeg) })
        assertFalse(originals.any { it.key.endsWith(".webp") })
    }

    private fun zipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return entries
    }

    @Test
    fun `a cached jpeg cover is written at the book root`() = runTest {
        val target = FakeTarget()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1")),
            pages = mapOf(1 to listOf(page("1-1.jpg"))),
            cover = { jpeg },
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 0), result)
        assertEquals("cover.jpg", target.coverName)
        assertEquals("image/jpeg", target.coverMime)
        assertArrayEquals(jpeg, target.coverBytes)
        assertEquals(listOf("001 - Глава 1.cbz"), target.chapters.keys.toList())
    }

    @Test
    fun `without a cover loader no cover file is written`() = runTest {
        val target = FakeTarget()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1")),
            pages = mapOf(1 to listOf(page("1.jpg"))),
            cover = { null },
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 0), result)
        assertNull(target.coverName)
        assertNull(target.coverBytes)
    }

    @Test
    fun `invalid cover bytes are skipped`() = runTest {
        val target = FakeTarget()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1")),
            pages = mapOf(1 to listOf(page("1.jpg"))),
            cover = { byteArrayOf(1, 2, 3) },
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 0), result)
        assertNull(target.coverName)
    }

    @Test
    fun `a refused cover does not fail the export`() = runTest {
        val target = object : CbzExportTarget {
            val chapters = linkedMapOf<String, ByteArray>()

            override suspend fun beginFolder(suggestedName: String) = suggestedName
            override suspend fun writeMetadata(folderName: String, xml: ByteArray) = Unit
            override suspend fun writeCover(
                folderName: String,
                fileName: String,
                mimeType: String,
                bytes: ByteArray,
            ) {
                error("SAF refused the cover")
            }
            override suspend fun writeChapter(folderName: String, fileName: String, file: File) {
                chapters[fileName] = file.readBytes()
            }
        }

        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1")),
            pages = mapOf(1 to listOf(page("1.jpg"))),
            cover = { jpeg },
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 0), result)
        assertEquals(listOf("001 - Глава 1.cbz"), target.chapters.keys.toList())
    }

    @Test
    fun `chapters without local pages are skipped`() = runTest {
        val target = FakeTarget()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1", downloaded = false), chapter(2, "Глава 2")),
            pages = mapOf(2 to listOf(page("2-1.jpg"))),
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 1), result)
        assertEquals(listOf("002 - Глава 2.cbz"), target.chapters.keys.toList())
    }

    @Test
    fun `a chapter with a missing page is skipped whole`() = runTest {
        val target = FakeTarget()
        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1"), chapter(2, "Глава 2")),
            pages = mapOf(
                1 to listOf(page("ok.jpg"), "/missing/page.jpg"),
                2 to listOf(page("2.jpg")),
            ),
        ).export("book", target)

        assertEquals(CbzExportResult.Success(1, 1), result)
        assertEquals(listOf("002 - Глава 2.cbz"), target.chapters.keys.toList())
    }

    @Test
    fun `a write failure is reported as Failure, not NoChapters`() = runTest {
        val target = object : CbzExportTarget {
            override suspend fun beginFolder(suggestedName: String) = suggestedName
            override suspend fun writeMetadata(folderName: String, xml: ByteArray) = Unit
            override suspend fun writeChapter(folderName: String, fileName: String, file: File) {
                error("SAF refused the document")
            }
        }

        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1")),
            pages = mapOf(1 to listOf(page("1.jpg"))),
        ).export("book", target)

        assertTrue(result is CbzExportResult.Failure)
    }

    @Test
    fun `a skipped chapter is logged with its index and error type`() = runTest {
        val logDir = temp.newFolder("logs")
        MiruFileLogger.install(logDir)
        val target = object : CbzExportTarget {
            override suspend fun beginFolder(suggestedName: String) = suggestedName
            override suspend fun writeMetadata(folderName: String, xml: ByteArray) = Unit
            override suspend fun writeChapter(folderName: String, fileName: String, file: File) {
                if (fileName.startsWith("001")) error("SAF refused the document")
            }
        }

        val result = exporter(
            chapters = listOf(chapter(1, "Глава 1"), chapter(2, "Глава 2")),
            pages = mapOf(1 to listOf(page("1.jpg")), 2 to listOf(page("2.jpg"))),
        ).export("book", target)
        MiruFileLogger.flush()

        assertEquals(CbzExportResult.Success(1, 1), result)
        val log = MiruFileLogger.logFile(logDir).readText()
        assertTrue("skip reason must name the chapter: $log", log.contains("chapter=1"))
        assertTrue("skip reason must carry the cause: $log", log.contains("SAF refused the document"))
    }

    @Test
    fun `cbz export is enabled only for downloaded remote manga`() {
        assertTrue(cbzExportEnabled(isManga = true, isLocal = false, exportableCount = 1))
        assertFalse(cbzExportEnabled(isManga = true, isLocal = true, exportableCount = 1))
        assertFalse(cbzExportEnabled(isManga = false, isLocal = false, exportableCount = 1))
        assertFalse(cbzExportEnabled(isManga = true, isLocal = false, exportableCount = 0))
    }

    @Test
    fun `local books and empty sources export nothing`() = runTest {
        assertEquals(
            CbzExportResult.NoChapters,
            exporter(emptyList(), emptyMap(), local = true).export("book", FakeTarget()),
        )
        assertEquals(
            CbzExportResult.NoChapters,
            exporter(listOf(chapter(1, "Глава 1")), emptyMap()).export("book", FakeTarget()),
        )
    }
}
