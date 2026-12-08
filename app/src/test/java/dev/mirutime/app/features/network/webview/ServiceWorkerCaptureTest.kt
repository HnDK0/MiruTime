package dev.mirutime.app.features.network.webview

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceWorkerCaptureTest {
    @Test
    fun `routing host is lowercased and www stripped`() {
        assertEquals("anime-phoenix.com", ServiceWorkerCapture.normalizeForTest("WWW.Anime-Phoenix.com"))
        assertEquals("cdn.example.com", ServiceWorkerCapture.normalizeForTest("cdn.example.com"))
        assertEquals("", ServiceWorkerCapture.normalizeForTest(null))
    }
}
