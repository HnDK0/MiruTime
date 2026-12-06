package dev.mirutime.core.network.cf

import io.ktor.http.URLBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.encodeUtf8

// Anubis (<https://anubis.techaro.lol>) gates the origin behind an HTTP 200 page
// titled "Making sure you're not a bot!" that embeds the parameters of a
// proof-of-work: SHA-256(randomData + nonce) must start with `difficulty` zero
// hex digits (worker/sha256.mjs in v1.28: floor(d/2) zero bytes, plus one zero
// high-nibble when d is odd). The proof is a plain GET to the pass endpoint;
// the server answers 302 with `techaro.lol-anubis-auth-<rule>` (Ed25519 JWT,
// ~1 week, bound to the client IP and the policy rule) and the real page.
//
// Measured live on tomatomtl.com (Anubis v1.28.2, difficulty 2): 230 SHA-256
// calls, sub-millisecond, cookie accepted by the same HTTP client that fetched
// the challenge — no browser needed, no TLS impersonation. That makes the
// native solver the primary path and the WebView only a fallback for the
// algorithms that ship as WASM (argon2id/hashx/sha256) or a changed API.
internal data class AnubisChallenge(
    val id: String,
    val randomData: String,
    val difficulty: Int,
    val algorithm: String,
    val basePrefix: String,
)

internal data class AnubisProof(val response: String, val nonce: Long)

internal object Anubis {
    // Only unambiguous marker: the JSON payload of the challenge itself.
    const val MARKER: String = "id=\"anubis_challenge\""

    // v1.28 worker/sha256.mjs serves BOTH `fast` and `slow` (main.mjs maps
    // fast and slow to the same worker). The WASM algorithms are not solved
    // natively — returning null keeps the WebView fallback in charge.
    private val SHA256_ALGORITHMS = setOf("fast", "slow")

    // Real deployments use 2-4 (16^d tries). Six is 16M tries ≈ a few seconds;
    // anything above is not a browser challenge but a wall, and the WebView
    // fallback (or the typed error) owns it.
    private const val MAX_DIFFICULTY = 6
    private const val MAX_TRIES = 1L shl 24

    private val PASS_SEGMENTS = listOf(".within.website", "x", "cmd", "anubis", "api", "pass-challenge")

    private val CHALLENGE_RE = Regex(
        // Any attribute order: a proxy/minifier may put id after type.
        """<script\b[^>]*\sid="anubis_challenge"[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val BASE_PREFIX_RE = Regex(
        """<script\b[^>]*\sid="anubis_base_prefix"[^>]*>(.*?)</script>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    private val json = Json { ignoreUnknownKeys = true }

    // null = this body is not a natively solvable Anubis challenge (not one at
    // all, or an algorithm/version this solver does not cover).
    fun parse(body: String): AnubisChallenge? {
        val raw = CHALLENGE_RE.find(body)?.groupValues?.get(1) ?: return null
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val challenge = root["challenge"] as? JsonObject ?: return null
        val rules = root["rules"] as? JsonObject
        val id = challenge["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val randomData = challenge["randomData"]?.jsonPrimitive?.contentOrNull ?: return null
        // rules.difficulty is the one the browser worker uses; challenge
        // echoes it on v1.28 and is the fallback for other builds.
        val difficulty = rules?.get("difficulty")?.jsonPrimitive?.intOrNull
            ?: challenge["difficulty"]?.jsonPrimitive?.intOrNull
            ?: return null
        val algorithm = rules?.get("algorithm")?.jsonPrimitive?.contentOrNull
            ?: challenge["method"]?.jsonPrimitive?.contentOrNull
            ?: "fast"
        if (algorithm !in SHA256_ALGORITHMS) return null
        if (difficulty !in 1..MAX_DIFFICULTY) return null
        val basePrefix = BASE_PREFIX_RE.find(body)?.groupValues?.get(1)
            ?.let { runCatching { json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull() }
            .orEmpty()
        return AnubisChallenge(id, randomData, difficulty, algorithm, basePrefix)
    }

    // First nonce whose digest meets the difficulty, or null when the budget is
    // exhausted (a difficulty above MAX_DIFFICULTY already returned null in
    // parse(), so this only fires on a pathological case).
    fun proof(challenge: AnubisChallenge): AnubisProof? {
        val fullBytes = challenge.difficulty / 2
        val oddNibble = challenge.difficulty % 2 != 0
        var nonce = 0L
        while (nonce < MAX_TRIES) {
            val digest = (challenge.randomData + nonce).encodeUtf8().sha256()
            if (digest.matchesPow(fullBytes, oddNibble)) return AnubisProof(digest.hex(), nonce)
            nonce++
        }
        return null
    }

    // Absolute pass-challenge URL for the challenged page. `redir` is the URL
    // the browser would submit (window.location.href), so the 302 lands on the
    // page the caller actually wanted.
    fun passUrl(
        challengedUrl: String,
        challenge: AnubisChallenge,
        proof: AnubisProof,
        redir: String,
        elapsedMs: Long,
    ): String {
        val builder = URLBuilder(challengedUrl)
        // An absolute path replaces the challenged page's path (root = [""]);
        // basePrefix is the deployment prefix (empty on every host seen so far,
        // but server-supplied and must not be dropped).
        val prefix = challenge.basePrefix.trim('/').split('/').filter { it.isNotEmpty() }
        builder.encodedPathSegments = listOf("") + prefix + PASS_SEGMENTS
        builder.parameters.clear()
        builder.fragment = ""
        builder.parameters.append("id", challenge.id)
        builder.parameters.append("response", proof.response)
        builder.parameters.append("nonce", proof.nonce.toString())
        builder.parameters.append("redir", redir)
        builder.parameters.append("elapsedTime", elapsedMs.toString())
        return builder.buildString()
    }

    private fun okio.ByteString.matchesPow(fullBytes: Int, oddNibble: Boolean): Boolean {
        for (i in 0 until fullBytes) if (this[i] != 0.toByte()) return false
        if (oddNibble && (this[fullBytes].toInt() and 0xF0) != 0) return false
        return true
    }
}
