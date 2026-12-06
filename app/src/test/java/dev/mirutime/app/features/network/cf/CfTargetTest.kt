package dev.mirutime.app.features.network.cf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CfTargetTest {

    @Test
    fun `a challenge url wins over the host`() {
        val target = cfTarget("https://ranobes.org/book/1/chapter/2/", "ranobes.org")

        assertEquals("ranobes.org", target?.host)
        assertEquals("https://ranobes.org/book/1/chapter/2/", target?.url)
    }

    @Test
    fun `a missing url falls back to the host root`() {
        val target = cfTarget(null, "ranobes.org")

        assertEquals("ranobes.org", target?.host)
        assertEquals("https://ranobes.org/", target?.url)
    }

    @Test
    fun `nothing to solve fails closed`() {
        assertNull(cfTarget(null, null))
        assertNull(cfTarget(" ", "  "))
    }

    @Test
    fun `a non http or host-confusion target is rejected`() {
        assertNull(cfTarget("javascript:alert(1)", null))
        assertNull(cfTarget("file:///etc/passwd", null))
        // Userinfo is a host-confusion vector; the solver rejects it too.
        assertNull(cfTarget("https://trusted.com@10.0.0.1/", null))
    }

    @Test
    fun `the host is normalized like the cf gate key`() {
        // The gate keys on lowercase/no-www; an unnormalized host would miss
        // the cooldown the manual solve is meant to clear.
        val target = cfTarget("https://WWW.Ranobes.org/book/1", null)

        assertEquals("ranobes.org", target?.host)
        assertEquals("https://WWW.Ranobes.org/book/1", target?.url)
    }

    @Test
    fun `a url without a host is rejected`() {
        assertNull(cfTarget("https:///path", null))
    }
}
