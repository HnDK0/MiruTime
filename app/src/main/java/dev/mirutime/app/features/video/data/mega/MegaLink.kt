package dev.mirutime.app.features.video.data.mega

import java.util.Base64

/**
 * A MEGA public-file link split into the parts playback needs.
 *
 * The plugin hands the host `mega://<handle>#<key>`; a raw `mega.nz` URL is
 * accepted too so a stream captured by another path still resolves. The 32-byte
 * file key is decoded once here into the AES-128-CTR material
 * (`key = k0^k4 … k3^k7`, `nonce = k4‖k5`), per the MEGA SDK file-encryption
 * scheme.
 */
class MegaLink private constructor(
    val handle: String,
    /** 16-byte AES-128 key (`k0^k4 … k3^k7`). */
    val cipherKey: ByteArray,
    /** 8-byte CTR nonce (`k4‖k5`). */
    val nonce: ByteArray,
    /** 8-byte metadata MAC (`k6‖k7`); not checked for playback. */
    val metaMac: ByteArray,
) {
    companion object {
        const val Scheme = "mega://"

        private val HandlePattern = Regex("^[A-Za-z0-9_-]{8}$")
        private val PathPattern =
            Regex("""mega(?:\.co)?\.nz/(?:file|embed)/([A-Za-z0-9_-]{8})#([A-Za-z0-9_-]{43})""")
        private val LegacyPattern =
            Regex("""mega(?:\.co)?\.nz/#!([A-Za-z0-9_-]{8})!([A-Za-z0-9_-]{43})""")

        /** `mega://handle#key` first, then `/file/`, `/embed/`, legacy `#!H!K`. */
        fun parse(raw: String): MegaLink? {
            val url = raw.trim()
            val handle: String
            val keyText: String
            if (url.startsWith(Scheme, ignoreCase = true)) {
                val rest = url.substring(Scheme.length)
                val hash = rest.indexOf('#')
                if (hash <= 0 || hash == rest.lastIndex) return null
                handle = rest.substring(0, hash)
                keyText = rest.substring(hash + 1)
            } else {
                val match = PathPattern.find(url) ?: LegacyPattern.find(url) ?: return null
                handle = match.groupValues[1]
                keyText = match.groupValues[2]
            }
            if (!HandlePattern.matches(handle)) return null
            val key = decodeBase64Url(keyText) ?: return null
            if (key.size != 32) return null
            return fromKey(handle, key)
        }

        /** Split `key` (8×u32 big-endian) into CTR material. */
        internal fun fromKey(handle: String, key: ByteArray): MegaLink {
            require(key.size == 32) { "MEGA file key must be 32 bytes" }
            val words = IntArray(8) { index -> readU32(key, index * 4) }
            val cipher = ByteArray(16)
            for (i in 0 until 4) {
                writeU32(cipher, i * 4, words[i] xor words[i + 4])
            }
            val nonce = ByteArray(8)
            writeU32(nonce, 0, words[4])
            writeU32(nonce, 4, words[5])
            val metaMac = ByteArray(8)
            writeU32(metaMac, 0, words[6])
            writeU32(metaMac, 4, words[7])
            return MegaLink(handle, cipher, nonce, metaMac)
        }

        private fun decodeBase64Url(text: String): ByteArray? {
            val padded = text + "=".repeat((4 - text.length % 4) % 4)
            return try {
                Base64.getUrlDecoder().decode(padded)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun readU32(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)

        private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }
    }
}
