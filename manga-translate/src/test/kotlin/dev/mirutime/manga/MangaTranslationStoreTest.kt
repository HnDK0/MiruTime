package dev.mirutime.manga

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MangaTranslationStoreTest {

    private lateinit var root: File
    private lateinit var store: MangaTranslationStore

    @Before
    fun setUp() {
        root = Files.createTempDirectory("manga-store").toFile()
        store = MangaTranslationStore(root)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun page(translated: String = "Привет") = StoredPage(
        width = 800,
        height = 1200,
        key = "v1-pagehash",
        bubbles = listOf(
            StoredBubble(
                id = "b0",
                left = 10f, top = 20f, right = 110f, bottom = 120f,
                onArt = false,
                source = "テスト",
                maxChars = 12,
                translated = translated,
                erase = listOf(5f, 6f, 7f, 8f),
            ),
        ),
    )

    @Test
    fun `round trip keeps geometry and text`() {
        store.write("https://x/ch1#3", page = page(), imageBytes = byteArrayOf(1, 2, 3))

        val stored = store.load("https://x/ch1#3")
        assertNotNull(stored)
        assertEquals(800, stored!!.width)
        assertEquals("v1-pagehash", stored.key)
        val bubble = stored.bubbles.single()
        assertEquals("b0", bubble.id)
        assertEquals(110f, bubble.right, 0.001f)
        assertEquals("Привет", bubble.translated)
        assertEquals(12, bubble.maxChars)
        assertEquals(listOf(5f, 6f, 7f, 8f), bubble.erase)
    }

    @Test
    fun `ready only when the identity matches`() {
        store.write("https://x/ch1#3", page = page(), imageBytes = byteArrayOf(1))
        assertTrue(store.isReady("https://x/ch1#3", "v1-pagehash"))
        assertFalse(store.isReady("https://x/ch1#3", "v2-otherhash"))
        assertFalse(store.isReady("https://x/ch1#4", "v1-pagehash"))
    }

    @Test
    fun `half-written page is not ready`() {
        store.write("c#0", page = page(), imageBytes = byteArrayOf(1))
        store.pageImage("c#0").delete()
        assertFalse(store.isReady("c#0", "v1-pagehash"))
        assertNotNull(store.load("c#0"))
    }

    @Test
    fun `missing page has no data`() {
        assertNull(store.load("c#9"))
    }

    @Test
    fun `clear chapter removes only that chapter`() {
        store.write("a#0", page = page(), imageBytes = byteArrayOf(1))
        store.write("b#0", page = page(), imageBytes = byteArrayOf(1))

        store.clearPages(listOf("a#0"))

        assertFalse(store.isReady("a#0", "v1-pagehash"))
        assertTrue(store.isReady("b#0", "v1-pagehash"))
        assertTrue(store.sizeBytes() > 0)
    }

    @Test
    fun `key changes with page content and pipeline version`() {
        val a = File(root, "a.bin").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val b = File(root, "b.bin").apply { writeBytes(byteArrayOf(1, 2, 4)) }
        assertEquals(store.keyFor(a, "p1"), store.keyFor(a, "p1"))
        assertTrue(store.keyFor(a, "p1") != store.keyFor(b, "p1"))
        assertTrue(store.keyFor(a, "p1") != store.keyFor(a, "p2"))
    }

    @Test
    fun `the run prefix ignores the source hash`() {
        val run = "manga-15-ja-ru-GOOGLE_PA-f658b685"
        assertTrue(MangaTranslationStore.sameRunPrefix("$run-" + "a".repeat(64), run))
        assertTrue(MangaTranslationStore.sameRunPrefix("$run-" + "b".repeat(64), run))
    }

    @Test
    fun `a different target, book or version is not the same run`() {
        val run = "manga-15-ja-ru-GOOGLE_PA-f658b685"
        assertFalse(MangaTranslationStore.sameRunPrefix("manga-15-ja-en-GOOGLE_PA-f658b685-" + "a".repeat(64), run))
        assertFalse(MangaTranslationStore.sameRunPrefix("manga-14-ja-ru-GOOGLE_PA-f658b685-" + "a".repeat(64), run))
    }

    @Test
    fun `a page is served only when its image exists, matches the run, and is not noText`() {
        val run = "manga-15-ja-ru-GOOGLE_PA-f658b685"
        val key = "$run-" + "a".repeat(64)
        assertTrue(MangaTranslationStore.shouldServeArtifact(true, key, run))
        assertFalse(MangaTranslationStore.shouldServeArtifact(true, key, run, noText = true))
        assertFalse(MangaTranslationStore.shouldServeArtifact(false, key, run))
        assertFalse(MangaTranslationStore.shouldServeArtifact(true, null, run))
        assertFalse(
            MangaTranslationStore.shouldServeArtifact(
                true,
                "manga-15-ja-en-GOOGLE_PA-f658b685-" + "a".repeat(64),
                run,
            ),
        )
    }

    @Test
    fun `noText commits json without image and clears stale webp`() {
        val url = "https://x/ch1#empty"
        store.write(url, page = page(), imageBytes = byteArrayOf(9, 8, 7))
        assertTrue(store.pageImage(url).isFile)

        val removed = store.writeNoText(
            url,
            StoredPage(width = 800, height = 1200, key = "v1-pagehash", bubbles = emptyList(), noText = true),
        )
        assertTrue(removed)
        assertFalse(store.pageImage(url).exists())
        assertTrue(store.isReady(url, "v1-pagehash"))
        assertTrue(store.load(url)!!.noText)

        // Writing noText again does not claim a stale image was removed.
        assertFalse(
            store.writeNoText(
                url,
                StoredPage(width = 800, height = 1200, key = "v1-pagehash", bubbles = emptyList(), noText = true),
            ),
        )
    }

    @Test
    fun `streaming write commits image and json cleanly`() {
        val url = "https://x/ch1#stream"
        store.write(url, page = page()) { out -> out.write(byteArrayOf(4, 5, 6)) }
        assertTrue(store.isReady(url, "v1-pagehash"))
        assertEquals(listOf<Byte>(4, 5, 6), store.pageImage(url).readBytes().toList())
    }

    @Test
    fun `missing or short keys are never the same run`() {
        assertFalse(MangaTranslationStore.sameRunPrefix(null, "manga-15-ja-ru"))
        assertFalse(MangaTranslationStore.sameRunPrefix("x", "manga-15-ja-ru"))
        assertFalse(MangaTranslationStore.sameRunPrefix("manga-15-ja-ru-" + "a".repeat(64), ""))
    }

    @Test
    fun `bubble angle round-trips and defaults to zero for legacy stored json`() {
        val url = "https://x/ch1#tilted"
        val tilted = StoredPage(
            width = 800,
            height = 1200,
            key = "v1-pagehash",
            bubbles = listOf(page().bubbles.single().copy(angle = -18.5f)),
        )
        store.write(url, page = tilted, imageBytes = byteArrayOf(1, 2, 3))
        assertEquals(-18.5f, store.load(url)!!.bubbles.single().angle, 1e-4f)

        val jsonFile = root.walkTopDown().first { it.extension == "json" }
        jsonFile.writeText(
            """{"width":800,"height":1200,"key":"v1-pagehash","bubbles":[{"id":"b0","left":10.0,"top":20.0,"right":110.0,"bottom":120.0,"onArt":false,"source":"テスト","maxChars":12,"translated":"Привет"}]}""",
        )
        assertEquals(0f, store.load(url)!!.bubbles.single().angle, 1e-4f)
    }
}
