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

    @Test
    fun percentDecodeKeepsSupplementaryCharacters() {
        assertEquals("\uD83D\uDE00 .md", percentDecode("\uD83D\uDE00%20.md"))
        assertEquals("\uD83D\uDE00", percentDecode("%F0%9F%98%80"))
        assertEquals("x\uD83D\uDE00y%", percentDecode("x\uD83D\uDE00y%"))
    }

    @Test
    fun percentDecodeAcceptsExactlyTwoHexDigits() {
        assertEquals("%+1", percentDecode("%+1"))
        assertEquals("%-1", percentDecode("%-1"))
        assertEquals("% 1", percentDecode("% 1"))
        assertEquals("%1", percentDecode("%1"))
        assertEquals("A", percentDecode("%41"))
        assertEquals("a", percentDecode("%61"))
        assertEquals("\uFFFD", percentDecode("%FF"))
    }

    @Test
    fun emojiInLinkDestinationSurvives() {
        val target = classifyLink("\uD83D\uDE00%20.md", "/docs")
        assertEquals(LinkTarget.Document("/docs/\uD83D\uDE00 .md"), target)
    }

    @Test
    fun controlCharactersAreRejectedAfterDecoding() {
        assertEquals(LinkTarget.Blocked, classifyLink("a%00.md", "/docs"))
        assertEquals(LinkTarget.Blocked, classifyLink("a%0A.md", "/docs"))
        assertEquals(LinkTarget.Blocked, classifyLink("a%1F.md", "/docs"))
        assertEquals(LinkTarget.Blocked, classifyLink("a%7F.md", "/docs"))
        assertNull(resolveLocalImage("a%00.png", "/docs"))
        assertNull(resolveLocalImage("a%1b.png", "/docs"))
        assertEquals("/docs/a b.png", resolveLocalImage("a%20b.png", "/docs"))
    }

    @Test
    fun anchorLinks() {
        assertEquals(LinkTarget.Anchor("my-heading"), classifyLink("#My-Heading", "/docs"))
        assertEquals(LinkTarget.Anchor("a b"), classifyLink("#a%20b", null))
        assertEquals(LinkTarget.Blocked, classifyLink("#", "/docs"))
        assertEquals(LinkTarget.Blocked, classifyLink("#a%00", "/docs"))
    }

    @Test
    fun mailtoAttachmentParametersAreStripped() {
        assertEquals("mailto:a@b", sanitizeExternalUrl("mailto:a@b?attach=/etc/passwd"))
        assertEquals("mailto:a@b?subject=hi", sanitizeExternalUrl("mailto:a@b?subject=hi&Attach=/etc/passwd"))
        assertEquals("mailto:a@b?subject=hi&body=x", sanitizeExternalUrl("mailto:a@b?subject=hi&ATTACHMENT=/x&body=x"))
        assertEquals("mailto:a@b", sanitizeExternalUrl("mailto:a@b?%61ttach=/etc/passwd"))
        assertEquals("MAILTO:a@b?cc=c@d", sanitizeExternalUrl("MAILTO:a@b?cc=c@d"))
        assertNull(sanitizeExternalUrl("file:///x"))
        assertEquals("https://x/?attach=1", sanitizeExternalUrl("https://x/?attach=1"))
        assertEquals(
            LinkTarget.External("mailto:a@b"),
            classifyLink("mailto:a@b?attach=/etc/passwd", "/docs"),
        )
    }

    @Test
    fun documentLinksKeepTheirFragment() {
        assertEquals(LinkTarget.Document("/docs/o.md", "my-section"), classifyLink("o.md#My-Section", "/docs"))
        assertEquals(LinkTarget.Document("/docs/o.md", "a b"), classifyLink("o.md#a%20b", "/docs"))
        assertEquals(LinkTarget.Document("/docs/o.md", null), classifyLink("o.md#", "/docs"))
        assertEquals(LinkTarget.Document("/docs/o.md", null), classifyLink("o.md?x=1", "/docs"))
        assertEquals(LinkTarget.Document("/docs/o.md", "f"), classifyLink("o.md?x=1#f", "/docs"))
        assertEquals(LinkTarget.Document("/docs/o.md", null), classifyLink("o.md#a%00b", "/docs"))
        assertEquals("/docs/o.md#f", linkDescription(LinkTarget.Document("/docs/o.md", "f")))
    }

    @Test
    fun hoverClearOnlyAffectsTheLinkItWasCalledFor() {
        val shown = ArrayList<String?>()
        val status = HoverStatus { shown += it }
        status.set("a")
        status.set("b") // the pointer moved to another link
        status.clear("a") // the first link's handler is torn down late
        assertEquals(listOf<String?>("a", "b"), shown)
        status.clear("b")
        assertEquals(listOf<String?>("a", "b", null), shown)
        status.clear("b") // already clear
        assertEquals(3, shown.size)
    }
}
