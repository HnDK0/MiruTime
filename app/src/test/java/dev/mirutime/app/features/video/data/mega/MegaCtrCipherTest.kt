package dev.mirutime.app.features.video.data.mega

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MegaCtrCipherTest {

    // NIST SP 800-38A, F.5.1 CTR-AES128: counter block is nonce(8)||block(8),
    // the exact layout MEGA uses.
    private val nistKey = hex("2b7e151628aed2a6abf7158809cf4f3c")
    private val nistNonce = hex("f0f1f2f3f4f5f6f7")
    private val nistBlock = -0x0706050403020101L // 0xf8f9fafbfcfdfeff
    private val ciphertext = hex(
        "874d6191b620e3261bef6864990db6ce" +
            "9806f66b7970fdff8617187bb9fffdff" +
            "5ae4df3edbd5d35e5b4f09020db03eab" +
            "1e031dda2fbe03d1792170a0f3009cee",
    )
    private val plaintext = hex(
        "6bc1bee22e409f96e93d7e117393172a" +
            "ae2d8a571e03ac9c9eb76fac45af8e51" +
            "30c81c46a35ce411e5fbc1191a0a52ef" +
            "f69f2445df4f9b17ad2b417be66c3710",
    )

    @Test
    fun `matches the AES-CTR reference vector`() {
        val cipher = MegaCtrCipher(nistKey, nistNonce)
        cipher.startAtBlock(nistBlock)
        val buffer = ciphertext.copyOf()
        val written = cipher.process(buffer, 0, buffer.size)
        assertEquals(buffer.size, written)
        assertArrayEquals(plaintext, buffer)
    }

    @Test
    fun `arbitrary byte offset decrypts from the enclosing block`() {
        val key = ByteArray(16) { it.toByte() }
        val nonce = ByteArray(8) { (it + 1).toByte() }
        val source = ByteArray(40_000) { (it * 31 + 7).toByte() }

        val encrypted = source.copyOf()
        MegaCtrCipher(key, nonce).apply {
            startAtBlock(0)
            process(encrypted, 0, encrypted.size)
        }

        for (position in longArrayOf(0, 1, 5, 15, 16, 17, 31, 32, 1_000, 16_000, 39_999)) {
            val blockStart = position / MegaCtrCipher.BLOCK_SIZE * MegaCtrCipher.BLOCK_SIZE
            val within = (position % MegaCtrCipher.BLOCK_SIZE).toInt()
            val length = minOf(64, source.size - position.toInt())
            val from = blockStart.toInt()

            val slice = encrypted.copyOfRange(from, from + within + length)
            val cipher = MegaCtrCipher(key, nonce)
            cipher.startAtBlock(blockStart / MegaCtrCipher.BLOCK_SIZE)
            if (within > 0) assertEquals(within, cipher.process(slice, 0, within))
            assertEquals(length, cipher.process(slice, within, length))

            assertArrayEquals(
                "position $position",
                source.copyOfRange(position.toInt(), position.toInt() + length),
                slice.copyOfRange(within, within + length),
            )
        }
    }

    @Test
    fun `sequential odd-sized reads keep the keystream in sync`() {
        val key = ByteArray(16) { (it * 3).toByte() }
        val nonce = ByteArray(8) { (it + 9).toByte() }
        val source = ByteArray(5_000) { (it * 17 + 3).toByte() }

        val encrypted = source.copyOf()
        MegaCtrCipher(key, nonce).apply {
            startAtBlock(0)
            process(encrypted, 0, encrypted.size)
        }

        val cipher = MegaCtrCipher(key, nonce)
        cipher.startAtBlock(0)
        val sizes = intArrayOf(1, 7, 16, 15, 1, 31, 64, 3, 4096)
        var offset = 0
        var index = 0
        while (offset < encrypted.size) {
            val length = minOf(sizes[index % sizes.size], encrypted.size - offset)
            assertEquals(length, cipher.process(encrypted, offset, length))
            offset += length
            index++
        }
        assertArrayEquals(source, encrypted)
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
}
