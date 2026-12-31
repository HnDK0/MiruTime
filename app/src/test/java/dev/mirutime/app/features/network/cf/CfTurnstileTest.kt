package dev.mirutime.app.features.network.cf

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CfTurnstileTest {

    private val now = 1_700_000_000_000L

    private fun stateJson(
        widget: Boolean = true,
        token: Boolean = false,
        x: String = "100",
        y: String = "50",
        dpr: String = "2.625",
        zoom: String = "1",
        link: String = "",
        seen: Boolean = true,
        ts: Long = now,
    ): String =
        """{"widget":$widget,"token":$token,"x":$x,"y":$y,"dpr":$dpr,"zoom":$zoom,""" +
            """"link":"$link","seen":$seen,"ts":$ts}"""

    @Test
    fun validStateParses() {
        val state = CfTurnstile.parseState(
            stateJson(link = "https://example.com/profile/challenge", seen = true),
            now,
        )
        assertNotNull(state)
        assertTrue(state!!.widget)
        assertFalse(state.token)
        assertEquals(100f, state.clickX)
        assertEquals(50f, state.clickY)
        assertEquals(2.625f, state.dpr)
        assertEquals(1f, state.zoom)
        assertTrue(state.seen)
        assertEquals("https://example.com/profile/challenge", state.challengeLink)
    }

    @Test
    fun invalidOrStaleStateIsRejected() {
        assertNull(CfTurnstile.parseState(null, now))
        assertNull(CfTurnstile.parseState("null", now))
        assertNull(CfTurnstile.parseState("not json", now))
        assertNull(CfTurnstile.parseState("""{"widget":"true"}""", now))
        assertNull(CfTurnstile.parseState("""{"widget":true,"token":false,"x":"1","y":2,"ts":$now}""", now))
        assertNull(CfTurnstile.parseState("""{"widget":true,"token":false,"x":1,"y":2}""", now))
        assertNull(CfTurnstile.parseState(stateJson(ts = now - CfTurnstile.STALE_MS - 1), now))
        assertNull(CfTurnstile.parseState(stateJson(ts = now + CfTurnstile.STALE_MS + 1), now))
        assertNotNull(CfTurnstile.parseState(stateJson(ts = now - CfTurnstile.STALE_MS), now))
    }

    // WebView's JSON serialization prints large epoch timestamps in scientific
    // notation (1.798...e+12): the freshness check must accept that form.
    @Test
    fun scientificNotationTimestampIsAccepted() {
        val sciNow = 1_798_706_636_891L
        val raw = """{"widget":true,"token":false,"x":10,"y":20,"dpr":2.625,"zoom":1,""" +
            """"link":"","seen":true,"ts":1.798706636891e+12}"""
        val state = CfTurnstile.parseState(raw, sciNow)
        assertNotNull(state)
        assertEquals(10f, state!!.clickX)
        assertNull(CfTurnstile.parseState(raw, sciNow + CfTurnstile.STALE_MS + 1))
    }

    @Test
    fun cssPixelsConvertWithScaleDprAndZoom() {
        val state = CfTurnstile.parseState(stateJson(x = "100", y = "50", dpr = "2.625"), now)!!
        assertEquals(CfTapPoint(262.5f, 131.25f), CfTurnstile.toViewPoint(state, 1000, 2000, 2.625f))
        // web.scale unavailable -> dpr fallback.
        assertEquals(CfTapPoint(262.5f, 131.25f), CfTurnstile.toViewPoint(state, 1000, 2000, 0f))
        // visualViewport zoom multiplies the scale.
        val zoomed = state.copy(zoom = 2f)
        assertEquals(CfTapPoint(525f, 262.5f), CfTurnstile.toViewPoint(zoomed, 2000, 2000, 2.625f))
        // zoom is clamped to a sane ceiling.
        val extreme = state.copy(zoom = 99f)
        assertEquals(CfTapPoint(1050f, 525f), CfTurnstile.toViewPoint(extreme, 5000, 5000, 2.625f))
    }

    @Test
    fun tapPointOutsideViewIsRejected() {
        val state = CfTurnstile.parseState(stateJson(x = "1000", y = "1000"), now)!!
        // An offscreen/oversized coordinate must not clamp to an edge control.
        assertNull(CfTurnstile.toViewPoint(state, 100, 50, 1f))
        assertNull(CfTurnstile.toViewPoint(state.copy(clickX = -1f, clickY = 24f), 100, 50, 1f))
        assertNull(CfTurnstile.toViewPoint(state.copy(widget = false), 100, 50, 1f))
        assertNull(CfTurnstile.toViewPoint(state, 0, 50, 1f))
        assertNull(CfTurnstile.toViewPoint(state.copy(clickX = Float.NaN), 100, 50, 1f))
        // No scale and no dpr: cannot map CSS px to view px.
        assertNull(CfTurnstile.toViewPoint(state.copy(dpr = 0f), 100, 50, 0f))
        // A point within the view is still accepted (max pixel is view-1).
        assertEquals(CfTapPoint(99f, 49f), CfTurnstile.toViewPoint(state.copy(clickX = 99f, clickY = 49f), 100, 50, 1f))
    }

    @Test
    fun touchSequenceIsDownMoveUpWithTouchscreenSourceAndJitter() {
        val events = CfTurnstile.touchEvents(CfTapPoint(100f, 50f), 0.5f, 0.25f)
        assertEquals(3, events.size)
        assertEquals(MotionEvent.ACTION_DOWN, events[0].action)
        assertEquals(MotionEvent.ACTION_MOVE, events[1].action)
        assertEquals(MotionEvent.ACTION_UP, events[2].action)
        assertTrue(events.all { it.source == InputDevice.SOURCE_TOUCHSCREEN })
        assertEquals(100f, events[0].x)
        assertEquals(50f, events[0].y)
        assertEquals(100.5f, events[1].x)
        assertEquals(50.25f, events[1].y)
        assertEquals(events[1].x, events[2].x)
        assertEquals(events[1].y, events[2].y)
    }

    @Test
    fun tapDispatchesThroughClickDispatcher() {
        val batches = mutableListOf<List<CfTouchEvent>>()
        val turnstile = CfTurnstile(
            dispatcher = CfClickDispatcher { batches += it },
            clock = { now },
            jitter = { 0.5f },
        )
        val state = CfTurnstile.parseState(stateJson(x = "10", y = "20"), now)!!
        assertTrue(turnstile.tap(state, viewWidth = 500, viewHeight = 1000, webScale = 2f))
        assertEquals(1, batches.size)
        val events = batches.single()
        assertEquals(3, events.size)
        assertEquals(MotionEvent.ACTION_DOWN, events[0].action)
        assertEquals(20f, events[0].x)
        assertEquals(40f, events[0].y)
        assertEquals(20.5f, events[1].x)
        assertEquals(40.5f, events[1].y)
        assertEquals(MotionEvent.ACTION_UP, events[2].action)

        // No widget / bad viewport / stale state: no dispatch.
        assertFalse(turnstile.tap(state.copy(widget = false), 500, 1000, 2f))
        assertFalse(turnstile.tap(state, 0, 1000, 2f))
        assertNull(CfTurnstile.parseState(stateJson(ts = now - 60_000), now))
        assertEquals(1, batches.size)
    }

    @Test
    fun challengeLinkIsFollowedOnlyForSiteTurnstileAndOnce() {
        val current = "https://wtr-lab.com/en/novel/1/chapter-33"
        val link = "/en/profile/challenge?return_url=x"
        assertEquals(
            "https://wtr-lab.com/en/profile/challenge?return_url=x",
            CfTurnstile.followableChallengeLink(true, false, link, current),
        )
        assertNull(CfTurnstile.followableChallengeLink(false, false, link, current))
        assertNull(CfTurnstile.followableChallengeLink(true, true, link, current))
        // Real CF/DDoS-Guard/Anubis pages (siteTurnstile=false) never auto-follow.
        assertNull(
            CfTurnstile.followableChallengeLink(
                false,
                false,
                "https://example.com/verify?challenge=1",
                "https://example.com/page",
            ),
        )
        // Cross-host is rejected even for siteTurnstile.
        assertNull(
            CfTurnstile.followableChallengeLink(
                true,
                false,
                "https://evil.example/profile/challenge",
                current,
            ),
        )
    }

    @Test
    fun safeChallengeLinkStaysOnSameHostAndTransportPolicy() {
        assertEquals(
            "https://wtr-lab.com/en/profile/challenge?return_url=x",
            CfTurnstile.safeChallengeLink(
                "/en/profile/challenge?return_url=x",
                "https://wtr-lab.com/en/novel/1/chapter-33",
            ),
        )
        assertNull(
            CfTurnstile.safeChallengeLink(
                "https://evil.example/profile/challenge",
                "https://wtr-lab.com/en/novel/1/chapter-33",
            ),
        )
        assertNull(
            CfTurnstile.safeChallengeLink(
                "javascript:alert(1)",
                "https://wtr-lab.com/en/novel/1/chapter-33",
            ),
        )
        assertNull(
            CfTurnstile.safeChallengeLink(
                "https://user:pass@wtr-lab.com/profile/challenge",
                "https://wtr-lab.com/en/novel/1/chapter-33",
            ),
        )
        assertNull(CfTurnstile.safeChallengeLink(null, "https://wtr-lab.com/"))
        assertNull(CfTurnstile.safeChallengeLink("/challenge", null))
    }
}
