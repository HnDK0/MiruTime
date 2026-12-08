package dev.mirutime.app.features.video.data.mega

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MegaLinkTest {

    // Public sample file key supplied with the WitAnime episode link.
    private val key = "bcrr8RFauyFwpVv9iVmWErTHjHDMtXI54B-B5tjbYE0"
    private val handle = "aboiyAqY"

    // Expected CTR material, derived independently (8×u32, k_i^k_{i+4}).
    private val cipherKey = hex("d90d6781ddefc91890bada1b5182f65f")
    private val nonce = hex("b4c78c70ccb57239")
    private val metaMac = hex("e01f81e6d8db604d")

    @Test
    fun `parses host scheme`() {
        val link = MegaLink.parse("mega://$handle#$key")
        assertNotNull(link)
        assertLink(link!!)
    }

    @Test
    fun `parses file url`() {
        assertLink(MegaLink.parse("https://mega.nz/file/$handle#$key")!!)
    }

    @Test
    fun `parses embed url`() {
        assertLink(MegaLink.parse("https://mega.nz/embed/$handle#$key")!!)
    }

    @Test
    fun `parses legacy url`() {
        assertLink(MegaLink.parse("https://mega.nz/#!$handle!$key")!!)
    }

    @Test
    fun `rejects malformed input`() {
        assertNull(MegaLink.parse("mega://short#$key"))
        assertNull(MegaLink.parse("mega://$handle#not-a-key"))
        assertNull(MegaLink.parse("https://example.com/file/$handle#$key"))
        assertNull(MegaLink.parse("mega://$handle"))
    }

    private fun assertLink(link: MegaLink) {
        assertEquals(handle, link.handle)
        assertArrayEquals(cipherKey, link.cipherKey)
        assertArrayEquals(nonce, link.nonce)
        assertArrayEquals(metaMac, link.metaMac)
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
}
