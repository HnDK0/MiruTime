package dev.mirutime.app.features.video.data.mega

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-128-CTR keystream over MEGA's counter layout:
 * `counter = nonce(8) || blockIndex(8, big-endian, 16-byte blocks)`.
 *
 * Because CTR is position-addressable, seeking only needs the 16-byte block
 * index. [startAtBlock] aligns the keystream to a block; a byte offset inside
 * the block is drained by feeding (and discarding) that many ciphertext bytes.
 */
internal class MegaCtrCipher(key: ByteArray, private val nonce: ByteArray) {

    private val secretKey = SecretKeySpec(key, "AES")
    private var cipher: Cipher? = null

    fun startAtBlock(blockIndex: Long) {
        val iv = ByteArray(16)
        System.arraycopy(nonce, 0, iv, 0, nonce.size)
        for (i in 0 until 8) {
            iv[8 + i] = (blockIndex ushr (56 - 8 * i)).toByte()
        }
        cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, secretKey, IvParameterSpec(iv))
        }
    }

    fun startAtPosition(byteOffset: Long) {
        startAtBlock(byteOffset / BLOCK_SIZE)
    }

    /**
     * Decrypts `length` bytes in place and returns how many were written. The
     * stream mode emits one output byte per input byte, so a mismatch means the
     * counter state is corrupt and the caller must fail loudly.
     */
    fun process(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = checkNotNull(cipher) { "MegaCtrCipher not started" }
        return active.update(buffer, offset, length, buffer, offset)
    }

    companion object {
        const val BLOCK_SIZE = 16L
    }
}
