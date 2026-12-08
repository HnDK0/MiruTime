package dev.mirutime.core.host

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebviewScriptsTest {

    @Test
    fun `selector is embedded as a JSON literal, never raw`() {
        val selector = """a[href="x"]"); alert(1); //"""
        val script = WebviewScripts.click(selector)
        // The literal keeps the quote escaped, so the injected statement stays
        // inside the string.
        assertTrue(script.contains("""a[href=\"x\"]\"); alert(1); //"""))
        assertFalse(script.contains("""querySelector("a[href="x"]")"""))
        assertTrue(WebviewScripts.selectorPresent("video").contains("\"video\""))
    }

    @Test
    fun `click arms hover bindings before the press`() {
        // AnimePhoenix's vault binds data-px-hover-bound; a bare click is
        // ignored, so the pointer/mouse hover sequence must precede it.
        val script = WebviewScripts.click("a.server-link")
        val over = script.indexOf("pointerover")
        val move = script.indexOf("pointermove")
        val down = script.indexOf("pointerdown")
        assertTrue(over in 0 until move, "pointerover before pointermove")
        assertTrue(move in 0 until down, "move before down")
        assertTrue(script.contains("mouseover"))
        assertTrue(script.contains("mouseenter"))
    }

    @Test
    fun `probe disables service workers and wraps fetch`() {
        // A service worker handles fetches before shouldInterceptRequest, so
        // capture would see nothing; the probe must unregister and stub it.
        assertTrue(WebviewScripts.PROBE.contains("serviceWorker"))
        assertTrue(WebviewScripts.PROBE.contains("unregister"))
        assertTrue(WebviewScripts.PROBE.contains("window.fetch"))
        assertTrue(WebviewScripts.PROBE.contains("__miruProbe"))
    }
}
