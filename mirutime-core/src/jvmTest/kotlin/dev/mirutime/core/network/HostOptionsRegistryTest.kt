package dev.mirutime.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HostOptionsRegistryTest {

    @Test
    fun `setAuth never steals a host from another owner`() {
        val registry = HostOptionsRegistry()

        registry.setAuth("c.test", "first", "Basic first")
        registry.setAuth("c.test", "second", "Basic second")
        assertEquals("Basic first", registry.auth("c.test"))

        // The owner itself still rotates its own header.
        registry.setAuth("c.test", "first", "Basic rotated")
        assertEquals("Basic rotated", registry.auth("c.test"))

        // Another owner cannot clear it either.
        registry.clear("c.test", "second")
        assertEquals("Basic rotated", registry.auth("c.test"))

        registry.clear("c.test", "first")
        assertNull(registry.auth("c.test"))

        // A freed host accepts the next owner.
        registry.setAuth("c.test", "second", "Basic second")
        assertEquals("Basic second", registry.auth("c.test"))
    }

    @Test
    fun `setReferer never steals a host from another owner`() {
        val registry = HostOptionsRegistry()

        registry.setReferer("c.test", "plugin", "https://site.example/")
        registry.setReferer("c.test", "opds:catalog", "https://c.test/")
        assertEquals("https://site.example/", registry.referer("c.test"))

        // The owner itself still rotates its own value.
        registry.setReferer("c.test", "plugin", "https://site.example/chapter/2")
        assertEquals("https://site.example/chapter/2", registry.referer("c.test"))

        registry.clear("c.test", "opds:catalog")
        assertEquals("https://site.example/chapter/2", registry.referer("c.test"))
    }

    @Test
    fun `setImageOrigin never steals a host from another owner`() {
        val registry = HostOptionsRegistry()

        registry.setImageOrigin("cdn.test", "plugin", "https://site.example")
        registry.setImageOrigin("cdn.test", "other", "https://other.example")
        assertEquals("https://site.example", registry.imageOrigin("cdn.test"))

        registry.clear("cdn.test", "other")
        assertEquals("https://site.example", registry.imageOrigin("cdn.test"))

        registry.clear("cdn.test", "plugin")
        assertNull(registry.imageOrigin("cdn.test"))
    }

    @Test
    fun `setImageOrigin normalizes trailing slash and drops a path or non-http scheme`() {
        val registry = HostOptionsRegistry()

        registry.setImageOrigin("slash.test", "plugin", "https://site.example/")
        assertEquals("https://site.example", registry.imageOrigin("slash.test"))

        registry.setImageOrigin("path.test", "plugin", "https://site.example/path")
        assertNull(registry.imageOrigin("path.test"))

        registry.setImageOrigin("ftp.test", "plugin", "ftp://site.example")
        assertNull(registry.imageOrigin("ftp.test"))
    }

    @Test
    fun `clearOwner removes every host this owner registered`() {
        val registry = HostOptionsRegistry()

        registry.setReferer("base.test", "plugin", "https://site.example/")
        registry.setImageOrigin("cdn.test", "plugin", "https://site.example")
        registry.setReferer("other.test", "other", "https://other.example/")

        registry.clearOwner("plugin")

        assertNull(registry.referer("base.test"))
        assertNull(registry.imageOrigin("cdn.test"))
        assertEquals("https://other.example/", registry.referer("other.test"))
    }
}
