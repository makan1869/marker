package io.github.marker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkResolverTest {
    @Test
    fun resolvePathNormalizesSegments() {
        assertEquals("/a/b/c.md", resolvePath("/a/b", "c.md"))
        assertEquals("/a/b/c.md", resolvePath("/a/b/", "./c.md"))
        assertEquals("/a/c.md", resolvePath("/a/b", "../c.md"))
        assertEquals("/c.md", resolvePath("/a/b", "../../../c.md"))
        assertEquals("/a/b/c/d.md", resolvePath("/a/b", "c//d.md"))
    }

    @Test
    fun percentDecodeHandlesUtf8AndInvalidSequences() {
        assertEquals("a b", percentDecode("a%20b"))
        assertEquals("café", percentDecode("caf%C3%A9"))
        assertEquals("100%", percentDecode("100%"))
        assertEquals("%zz", percentDecode("%zz"))
    }

    @Test
    fun schemeDetection() {
        assertEquals("https", urlScheme("HTTPS://x"))
        assertEquals("javascript", urlScheme(" javascript:alert(1)"))
        assertNull(urlScheme("relative/path:with-colon"))
        assertNull(urlScheme("./a:b.md"))
    }

    @Test
    fun allowedExternalUrls() {
        assertTrue(isAllowedExternalUrl("https://a"))
        assertTrue(isAllowedExternalUrl("mailto:a@b"))
        assertFalse(isAllowedExternalUrl("file:///x"))
        assertFalse(isAllowedExternalUrl("relative.md"))
    }
}
