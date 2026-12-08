package dev.mirutime.app.features.video.data.mega

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MegaClientTest {

    private val link = MegaLink.parse(
        "mega://aboiyAqY#bcrr8RFauyFwpVv9iVmWErTHjHDMtXI54B-B5tjbYE0",
    )!!

    // Live attribute blob from the public MEGA API for the same file: AES-CBC
    // over "MEGA" + {"c":...,"n":"..."}.
    private val attributes =
        "arxhpVxrEahrX__iBjIYVBPuMSAmyX0h3ANARBqyTERePi2qUHo266138bwByWbeXsg6pOEyEfgMNAEwiK8O6q9tAmae0AqF0jKA-44smAM"

    @Test
    fun `decodes the file name from attributes`() {
        assertEquals("BSKHKT EP 10 END FHD.mp4", MegaClient.decodeName(attributes, link))
    }

    @Test
    fun `rejects garbage attributes`() {
        assertNull(MegaClient.decodeName("not-base64!!", link))
    }

    @Test
    fun `upgrades storage urls to https`() {
        assertEquals(
            "https://gfs1.userstorage.mega.co.nz/dl/x",
            MegaClient.forceHttps("http://gfs1.userstorage.mega.co.nz/dl/x"),
        )
        assertEquals(
            "https://gfs1.userstorage.mega.co.nz/dl/x",
            MegaClient.forceHttps("https://gfs1.userstorage.mega.co.nz/dl/x"),
        )
    }
}
