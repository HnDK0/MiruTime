package dev.mirutime.manga

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test

class MangaTranslationQueueTest {

    @Test
    fun `bumpRevisions increments non-blank urls monotonically for reader reload on toggle`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val queue = MangaTranslationQueue(
                translatePage = { _, _, _, _ -> MangaPageOutcome.Cached },
                scope = scope,
                pageFile = { null },
            )
            queue.markReady("https://x/p1")
            queue.markReady("https://x/p2")
            queue.forget(listOf("https://x/p1", "https://x/p2"))
            assertEquals(emptySet<String>(), queue.ready.value)

            queue.bumpRevisions(listOf("https://x/p1", "", "https://x/p2"))
            assertEquals(mapOf("https://x/p1" to 1, "https://x/p2" to 1), queue.revisions.value)

            queue.bumpRevisions(listOf("https://x/p1", "https://x/p3"))
            assertEquals(
                mapOf("https://x/p1" to 2, "https://x/p2" to 1, "https://x/p3" to 1),
                queue.revisions.value,
            )
        } finally {
            scope.cancel()
        }
    }
}
