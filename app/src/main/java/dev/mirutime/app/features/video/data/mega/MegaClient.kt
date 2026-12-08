package dev.mirutime.app.features.video.data.mega

import dev.mirutime.core.log.MiruLog
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A resolved MEGA public file: storage URL, size and (when present) name. */
data class MegaFile(
    val url: String,
    val size: Long,
    val name: String?,
)

/**
 * Resolves a [MegaLink] to a storage URL through the public MEGA API
 * (`POST /cs` with `{"a":"g"}`) and decrypts the file attributes (`at`).
 *
 * Blocking on purpose: [MegaDataSource.open] runs on media3's loading thread,
 * and resolving once per handle is cached for the session. A storage URL can
 * expire (HTTP 403/410); [resolve] with [refresh] re-asks the API.
 */
class MegaClient(
    private val http: OkHttpClient,
    private val userAgent: String,
) {

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json".toMediaType()
    private val cache = ConcurrentHashMap<String, MegaFile>()

    private val sequence = java.util.concurrent.atomic.AtomicInteger()

    fun resolve(link: MegaLink, refresh: Boolean = false): MegaFile {
        if (!refresh) cache[link.handle]?.let { return it }
        cache.remove(link.handle)
        val file = request(link)
        cache[link.handle] = file
        MiruLog.event(
            "video",
            "mega-resolved",
            "file" to MiruLog.idHash(link.handle),
            "size" to file.size,
            "ext" to (file.name?.substringAfterLast('.', "")?.ifEmpty { "-" }),
        )
        return file
    }

    private fun request(link: MegaLink): MegaFile {
        val body = """[{"a":"g","g":1,"p":"${link.handle}"}]"""
            .toRequestBody(jsonMedia)
        val request = Request.Builder()
            .url("https://g.api.mega.co.nz/cs?id=${sequence.incrementAndGet()}")
            .header("User-Agent", userAgent)
            .post(body)
            .build()
        val text = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("MEGA API HTTP ${response.code}")
            response.body.string()
        }
        val item = json.parseToJsonElement(text).jsonArray.firstOrNull()?.jsonObject
            ?: throw IOException("MEGA API returned an empty result")
        item["e"]?.jsonPrimitive?.longOrNull?.let { code ->
            if (code < 0) throw IOException("MEGA API error $code")
        }
        val url = item["g"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.startsWith("http") }
            ?: throw IOException("MEGA API returned no storage URL")
        val size = item["s"]?.jsonPrimitive?.longOrNull ?: -1L
        val name = item["at"]?.jsonPrimitive?.contentOrNull?.let { decodeName(it, link) }
        return MegaFile(url = forceHttps(url), size = size, name = name)
    }

    companion object {
        // Storage servers answer over plain http; https works too and the app
        // must not rely on cleartext.
        internal fun forceHttps(url: String): String =
            if (url.startsWith("http://")) "https://" + url.substring("http://".length) else url

        /**
         * `at` is base64url of AES-CBC(file key, IV = 0) over
         * `"MEGA" + JSON`. Returns the file name or null when it cannot parse.
         */
        internal fun decodeName(attributes: String, link: MegaLink): String? {
            val plaintext = try {
                val raw = decodeBase64Url(attributes)
                val cipher = Cipher.getInstance("AES/CBC/NoPadding").apply {
                    init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(link.cipherKey, "AES"),
                        IvParameterSpec(ByteArray(16)),
                    )
                }
                cipher.doFinal(raw)
            } catch (_: Exception) {
                return null
            }
            val text = plaintext.toString(Charsets.UTF_8).trimEnd('\u0000')
            if (!text.startsWith(ATTRIBUTES_PREFIX)) return null
            return runCatching {
                Json.parseToJsonElement(text.removePrefix(ATTRIBUTES_PREFIX))
                    .jsonObject["n"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
        }

        private fun decodeBase64Url(text: String): ByteArray {
            val padded = text + "=".repeat((4 - text.length % 4) % 4)
            return Base64.getUrlDecoder().decode(padded)
        }

        private const val ATTRIBUTES_PREFIX = "MEGA"
    }
}
