package io.github.marker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarkdownParserTest {
    private fun parse(
        md: String,
        baseDir: String? = "/docs",
    ) = parseMarkdown(md, baseDir).blocks

    private inline fun <reified T> single(
        md: String,
        baseDir: String? = "/docs",
    ): T {
        val blocks = parse(md, baseDir)
        assertEquals(1, blocks.size, "blocks: $blocks")
        return assertIs<T>(blocks.single())
    }

    private fun paragraph(
        md: String,
        baseDir: String? = "/docs",
    ) = single<Block.Paragraph>(md, baseDir).content

    private fun text(s: String) = Inline.Text(s)

    // ---- blocks ----

    @Test
    fun atxHeadingsOneToSix() {
        val blocks = parse((1..6).joinToString("\n\n") { "#".repeat(it) + " Title $it" })
        assertEquals((1..6).toList(), blocks.map { assertIs<Block.Heading>(it).level })
        assertEquals(listOf(text("Title 3")), (blocks[2] as Block.Heading).content)
    }

    @Test
    fun setextHeadings() {
        val blocks = parse("One\n===\n\nTwo\n---")
        assertEquals(listOf(1, 2), blocks.map { assertIs<Block.Heading>(it).level })
    }

    @Test
    fun paragraphsAreSeparated() {
        assertEquals(2, parse("first\n\nsecond").size)
    }

    @Test
    fun softAndHardLineBreaks() {
        assertEquals(listOf(text("a"), Inline.SoftBreak, text("b")), paragraph("a\nb"))
        assertEquals(listOf(text("a"), Inline.HardBreak, text("b")), paragraph("a  \nb"))
        assertEquals(listOf(text("a"), Inline.HardBreak, text("b")), paragraph("a\\\nb"))
    }

    @Test
    fun fencedCodeBlockKeepsWhitespaceAndLanguage() {
        val code = single<Block.CodeBlock>("```kotlin\nfun x() {\n    return 1\n}\n\n\ttabbed\n```")
        assertEquals("kotlin", code.language)
        assertEquals("fun x() {\n    return 1\n}\n\n\ttabbed", code.code)
    }

    @Test
    fun fencedCodeBlockWithoutLanguageAndTildes() {
        val code = single<Block.CodeBlock>("~~~\n  <b>*not markup*</b>\n~~~")
        assertNull(code.language)
        assertEquals("  <b>*not markup*</b>", code.code)
    }

    @Test
    fun indentedCodeBlock() {
        val code = single<Block.CodeBlock>("    one\n      two")
        assertNull(code.language)
        assertEquals("one\n  two", code.code)
    }

    @Test
    fun blockQuotesNest() {
        val quote = single<Block.BlockQuote>("> outer\n> > inner")
        assertIs<Block.Paragraph>(quote.children[0])
        val inner = assertIs<Block.BlockQuote>(quote.children[1])
        assertEquals(listOf(text("inner")), assertIs<Block.Paragraph>(inner.children.single()).content)
    }

    @Test
    fun nestedOrderedAndUnorderedLists() {
        val list = single<Block.ListBlock>("1. a\n   - b\n   - c\n2. d")
        assertTrue(list.ordered)
        assertEquals(1, list.start)
        assertEquals(2, list.items.size)
        val nested = assertIs<Block.ListBlock>(list.items[0].blocks[1])
        assertFalse(nested.ordered)
        assertEquals(2, nested.items.size)
    }

    @Test
    fun orderedListKeepsStartNumber() {
        assertEquals(5, single<Block.ListBlock>("5. five\n6. six").start)
    }

    @Test
    fun taskListItems() {
        val list = single<Block.ListBlock>("- [ ] todo\n- [x] done\n- plain")
        assertEquals(listOf(false, true, null), list.items.map { it.checked })
        assertEquals(listOf(text("todo")), assertIs<Block.Paragraph>(list.items[0].blocks.single()).content)
    }

    @Test
    fun tableWithAlignmentAndInlineContent() {
        val table = single<Block.Table>("| a | b | c |\n|:--|:-:|--:|\n| 1 | **2** | `3` |\n| x | y | z |")
        assertEquals(listOf(ColumnAlignment.Start, ColumnAlignment.Center, ColumnAlignment.End), table.alignments)
        assertEquals(listOf(listOf(text("a")), listOf(text("b")), listOf(text("c"))), table.header)
        assertEquals(2, table.rows.size)
        assertEquals(listOf(Inline.Strong(listOf(text("2")))), table.rows[0][1])
        assertEquals(listOf(Inline.Code("3")), table.rows[0][2])
    }

    @Test
    fun thematicBreak() {
        assertEquals(listOf(Block.ThematicBreak), parse("---"))
        assertEquals(3, parse("a\n\n***\n\nb").size)
    }

    // ---- inlines ----

    @Test
    fun emphasisStrongStrikethroughAndCode() {
        assertEquals(
            listOf(
                Inline.Emphasis(listOf(text("e"))),
                text(" "),
                Inline.Strong(listOf(text("s"))),
                text(" "),
                Inline.Strikethrough(listOf(text("d"))),
                text(" "),
                Inline.Code("c"),
            ),
            paragraph("*e* **s** ~~d~~ `c`"),
        )
    }

    @Test
    fun nestedFormatting() {
        assertEquals(
            listOf(Inline.Strong(listOf(text("a "), Inline.Emphasis(listOf(text("b")))))),
            paragraph("**a *b***"),
        )
    }

    @Test
    fun escapesAndEntitiesAreResolved() {
        assertEquals(listOf(text("*lit* & © <")), paragraph("\\*lit\\* &amp; &copy; &lt;"))
    }

    @Test
    fun inlineCodeIsNotParsedAsMarkdown() {
        assertEquals(listOf(Inline.Code("*x* <b>")), paragraph("`*x* <b>`"))
    }

    @Test
    fun autolinks() {
        val links =
            paragraph("<https://a.example/x> and https://b.example and www.c.example")
                .filterIsInstance<Inline.Link>()
        assertEquals(
            listOf("https://a.example/x", "https://b.example", "https://www.c.example"),
            links.map { (it.target as LinkTarget.External).url },
        )
    }

    @Test
    fun emailAutolinkDropsAngleBrackets() {
        val content = paragraph("Mail <a@example.com> now")
        assertEquals(
            listOf(text("Mail "), Inline.Link(LinkTarget.External("mailto:a@example.com"), listOf(text("a@example.com"))), text(" now")),
            content,
        )
    }

    @Test
    fun imageWithAlt() {
        val image = assertIs<Inline.Image>(paragraph("![a *b* c](pics/x.png)").single())
        assertEquals("a b c", image.alt)
        assertEquals("pics/x.png", image.url)
    }

    @Test
    fun referenceLinks() {
        val link = assertIs<Inline.Link>(paragraph("[text][ref] and [ref]\n\n[ref]: https://example.com").first())
        assertEquals(LinkTarget.External("https://example.com"), link.target)
        assertEquals(listOf(text("text")), link.children)
    }

    @Test
    fun undefinedReferenceIsPlainText() {
        val content = paragraph("[nothing here]")
        assertTrue(content.none { it is Inline.Link })
        assertEquals("[nothing here]", plainText(content))
    }

    // ---- link safety ----

    private fun linkTarget(
        dest: String,
        baseDir: String? = "/docs",
    ): LinkTarget = assertIs<Inline.Link>(paragraph("[x]($dest)", baseDir).single()).target

    @Test
    fun onlyHttpHttpsAndMailtoAreExternal() {
        assertEquals(LinkTarget.External("http://example.com"), linkTarget("http://example.com"))
        assertEquals(LinkTarget.External("https://example.com/a?b=c#d"), linkTarget("https://example.com/a?b=c#d"))
        assertEquals(LinkTarget.External("mailto:a@example.com"), linkTarget("mailto:a@example.com"))
        assertEquals(LinkTarget.External("HTTPS://EXAMPLE.COM"), linkTarget("HTTPS://EXAMPLE.COM"))
    }

    @Test
    fun otherSchemesAreBlocked() {
        listOf(
            "javascript:alert(1)",
            "JavaScript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,hi",
            "vbscript:x",
            "ftp://example.com",
            "custom-app://open",
            "tel:123",
            "//example.com/x",
            "  javascript:alert(1)",
        ).forEach { assertEquals(LinkTarget.Blocked, linkTarget(it), it) }
    }

    @Test
    fun blockedLinkStillShowsItsText() {
        val link = assertIs<Inline.Link>(paragraph("[click me](javascript:alert(1))").single())
        assertEquals(LinkTarget.Blocked, link.target)
        assertEquals("click me", plainText(link.children))
    }

    @Test
    fun anchorsAreInPageLinksAndMissingBaseDirIsBlocked() {
        assertEquals(LinkTarget.Anchor("section"), linkTarget("#section"))
        assertEquals(LinkTarget.Blocked, linkTarget("other.md", baseDir = null))
    }

    @Test
    fun relativeMarkdownLinksResolveAgainstDocumentDirectory() {
        assertEquals(LinkTarget.Document("/docs/other.md"), linkTarget("other.md"))
        assertEquals(LinkTarget.Document("/docs/sub/page.markdown"), linkTarget("./sub/page.markdown"))
        assertEquals(LinkTarget.Document("/other/readme.md"), linkTarget("../other/readme.md"))
        assertEquals(LinkTarget.Document("/docs/a b.md"), linkTarget("a%20b.md"))
        assertEquals(LinkTarget.Document("/docs/other.md", "intro"), linkTarget("other.md#intro"))
    }

    @Test
    fun relativeLinksToNonMarkdownFilesAreBlocked() {
        assertEquals(LinkTarget.Blocked, linkTarget("script.sh"))
        assertEquals(LinkTarget.Blocked, linkTarget("/etc/passwd.md"))
    }

    // ---- images ----

    private fun image(
        dest: String,
        baseDir: String? = "/docs",
    ) = assertIs<Inline.Image>(paragraph("![alt]($dest)", baseDir).single())

    @Test
    fun remoteImagesAreNeverResolvedToLocalPaths() {
        listOf(
            "https://example.com/a.png",
            "http://example.com/a.png",
            "file:///etc/hosts.png",
            "data:image/png;base64,AAAA",
            "//cdn.example/a.png",
        ).forEach { assertNull(image(it).localPath, it) }
    }

    @Test
    fun relativeImagesResolveAgainstDocumentDirectory() {
        assertEquals("/docs/img/a.png", image("img/a.png").localPath)
        assertEquals("/docs/a.jpg", image("./a.jpg").localPath)
        assertEquals("/pics/a.webp", image("../pics/a.webp").localPath)
        assertEquals("/docs/my pic.gif", image("my%20pic.gif").localPath)
    }

    @Test
    fun unsupportedOrUnresolvableImagesHaveNoLocalPath() {
        assertNull(image("a.svg").localPath)
        assertNull(image("a.png", baseDir = null).localPath)
        assertNull(image("/abs/a.png").localPath)
    }

    // ---- raw HTML ----

    @Test
    fun htmlBlockIsInertText() {
        val html = single<Block.Html>("<script>alert(1)</script>")
        assertEquals("<script>alert(1)</script>", html.raw)
    }

    @Test
    fun inlineHtmlBecomesLiteralText() {
        val content = paragraph("a <img src=x onerror=alert(1)> b <b>bold</b>")
        assertTrue(content.all { it is Inline.Text }, "$content")
        assertEquals("a <img src=x onerror=alert(1)> b <b>bold</b>", plainText(content))
    }

    @Test
    fun htmlInsideLinkDestinationDoesNotCreateLinks() {
        val content = paragraph("<a href=\"https://evil.example\">x</a>")
        assertTrue(content.none { it is Inline.Link })
    }

    @Test
    fun brTagIsALineBreak() {
        assertEquals(listOf(text("a"), Inline.HardBreak, text("b")), paragraph("a<br>b"))
    }

    // ---- robustness ----

    @Test
    fun emptyAndWhitespaceDocuments() {
        assertEquals(emptyList(), parse(""))
        assertEquals(emptyList(), parse("  \n\n"))
    }

    @Test
    fun windowsLineEndings() {
        assertEquals(2, parse("# a\r\n\r\ntext\r\n").size)
    }
}
