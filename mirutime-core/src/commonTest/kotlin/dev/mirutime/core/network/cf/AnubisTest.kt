package dev.mirutime.core.network.cf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Live capture: tomatomtl.com served this on 2026-12-06 (Anubis v1.28.2).
// The nonce/hash pair below was produced by the reference implementation
// (sha256.mjs worker semantics) against the very same randomData, so the test
// fails if the parsing or the PoW check drifts from the protocol.
private const val LIVE_HTML = """
<!doctype html><html lang="en"><head><title>Making sure you&#39;re not a bot!</title>
<script id="anubis_version" type="application/json">"v1.28.2"
</script><script id="anubis_challenge" type="application/json">{"rules":{"algorithm":"fast","difficulty":2},"challenge":{"issuedAt":"2026-12-06T17:48:54.137430091Z","metadata":{"Referer":"","User-Agent":"Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36","X-Real-IP":"179.254.154.84"},"id":"01a24c79-17f9-767b-b110-1c033759ea43","method":"fast","randomData":"f9744315623004b8978febea21ed4c83b2997a3d8185b7922749882e43676bcf028274ac7ad61aedfa679ef54649398c3a8d51bbfa183817c12ca8a3f8808ff7","policyRuleHash":"287be872bab95646","difficulty":2,"spent":false,"extensions":null}}
</script><script id="anubis_base_prefix" type="application/json">""
</script></head><body></body></html>
"""

class AnubisTest {

    @Test
    fun parsesLiveChallenge() {
        val challenge = assertNotNull(Anubis.parse(LIVE_HTML))
        assertEquals("01a24c79-17f9-767b-b110-1c033759ea43", challenge.id)
        assertEquals(2, challenge.difficulty)
        assertEquals("fast", challenge.algorithm)
        assertEquals("", challenge.basePrefix)
        assertTrue(challenge.randomData.startsWith("f9744315"))
    }

    @Test
    fun solvesLiveChallengeWithReferenceNonce() {
        val challenge = assertNotNull(Anubis.parse(LIVE_HTML))
        val proof = assertNotNull(Anubis.proof(challenge))
        assertEquals(134L, proof.nonce)
        assertEquals("002acf4c9caebdfd210f1619f9e1665c4371b3d25701a75fee8556ec1862ee22", proof.response)
    }

    @Test
    fun buildsPassChallengeUrl() {
        val challenge = assertNotNull(Anubis.parse(LIVE_HTML))
        val proof = assertNotNull(Anubis.proof(challenge))
        val url = Anubis.passUrl("https://tomatomtl.com/novel/1", challenge, proof, "https://tomatomtl.com/novel/1", 3)
        assertTrue(url.startsWith("https://tomatomtl.com/.within.website/x/cmd/anubis/api/pass-challenge?"))
        assertTrue(url.contains("id=01a24c79-17f9-767b-b110-1c033759ea43"))
        assertTrue(url.contains("nonce=134"))
        assertTrue(url.contains("response=002acf4c9caebdfd210f1619f9e1665c4371b3d25701a75fee8556ec1862ee22"))
        assertTrue(url.contains("redir=https%3A%2F%2Ftomatomtl.com%2Fnovel%2F1"))
        assertTrue(url.contains("elapsedTime=3"))
    }

    // The WASM algorithms (argon2id/hashx/sha256) are not a nonce search; the
    // WebView fallback must own them instead of looping on a hash budget.
    @Test
    fun rejectsUnsupportedAlgorithm() {
        val html = LIVE_HTML.replace("\"algorithm\":\"fast\"", "\"algorithm\":\"argon2id\"")
        assertNull(Anubis.parse(html))
    }

    @Test
    fun rejectsOrdinaryPage() {
        assertNull(Anubis.parse("<html><body>normal content</body></html>"))
    }

    @Test
    fun parsesChallengeWithAttributesReordered() {
        // A proxy/minifier may move id after type; parsing must not depend on
        // the attribute order.
        val html = LIVE_HTML.replace(
            "<script id=\"anubis_challenge\" type=\"application/json\">",
            "<script type=\"application/json\" id=\"anubis_challenge\">",
        )
        assertNotNull(Anubis.parse(html))
    }
}
