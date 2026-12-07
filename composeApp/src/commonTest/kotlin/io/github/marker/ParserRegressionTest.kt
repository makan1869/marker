package io.github.marker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Regression tests for review findings (quotes, code, entities, tables, comments, anchors, depth limits). */
class ParserRegressionTest {
    private fun parse(md: String, baseDir: String? = "/docs") = parseMarkdown(md, baseDir)
    private fun blocks(md: String) = parse(md).blocks
    private fun text(s: String) = Inline.Text(s)

    private fun paragraphText(block: Block): String = plainText(assertIs<Block.Paragraph>(block).content)

    // ---- block quote continuation markers ----

    @Test
    fun multiLineQuoteParagraphDoesNotLeakMarkers() {
        val quote = assertIs<Block.BlockQuote>(blocks("> a\n> b").single())
        assertEquals(listOf(text("a"), Inline.SoftBreak, text("b")), assertIs<Block.Paragraph>(quote.children.single()).content)
    }

    @Test
    fun nestedQuoteContinuationDoesNotLeakMarkers() {
        val outer = assertIs<Block.BlockQuote>(blocks("> > a\n> > b").single())
        val inner = assertIs<Block.BlockQuote>(outer.children.single())
        assertEquals("a b", paragraphText(inner.children.single()))
    }

    @Test
    fun quoteInsideListContinuationDoesNotLeakMarkers() {
        val list = assertIs<Block.ListBlock>(blocks("- > a\n  > b").single())
        val quote = assertIs<Block.BlockQuote>(list.items.single().blocks.single())
        assertEquals("a b", paragraphText(quote.children.single()))
    }

    @Test
    fun listInsideQuoteContinuationDoesNotLeakMarkers() {
        val quote = assertIs<Block.BlockQuote>(blocks("> - x\n>   y").single())
        val list = assertIs<Block.ListBlock>(quote.children.single())
        assertEquals("x y", paragraphText(list.items.single().blocks.single()))
    }

    @Test
    fun orderedListInsideQuoteContinuationDoesNotLeakMarkers() {
        val quote = assertIs<Block.BlockQuote>(blocks("> 1. a\n>    b").single())
        val list = assertIs<Block.ListBlock>(quote.children.single())
        assertEquals("a b", paragraphText(list.items.single().blocks.single()))
    }

    // ---- indented code ----

    @Test
    fun indentedCodeKeepsBlankLines() {
        val code = assertIs<Block.CodeBlock>(blocks("    a\n\n    b").single())
        assertEquals("a\n\nb", code.code)
        val spaced = assertIs<Block.CodeBlock>(blocks("    a\n\n\n      b\n").single())
        assertEquals("a\n\n\n  b", spaced.code)
    }

    // ---- character references ----

    @Test
    fun supplementaryNumericReferencesAreDecoded() {
        assertEquals("😀", plainText((blocks("&#x1F600;").single() as Block.Paragraph).content))
        assertEquals("😀", plainText((blocks("&#128512;").single() as Block.Paragraph).content))
        assertEquals("A", plainText((blocks("&#65;").single() as Block.Paragraph).content))
        assertEquals("a 😀 b &amp; c", plainText((blocks("a &#x1f600; b &amp;amp; c").single() as Block.Paragraph).content))
    }

    @Test
    fun invalidNumericReferencesBecomeReplacementCharacter() {
        for (ref in listOf("&#0;", "&#xD800;", "&#55357;", "&#x110000;", "&#1114112;")) {
            assertEquals("�", plainText((blocks(ref).single() as Block.Paragraph).content), ref)
        }
    }

    @Test
    fun numericReferenceDoesNotDoubleDecode() {
        // &#38; is "&", so "&#38;lt;" is the literal text "&lt;", not "<".
        assertEquals("&lt;", plainText((blocks("&#38;lt;").single() as Block.Paragraph).content))
    }

    // ---- tables ----

    @Test
    fun escapedPipeInTableCodeSpan() {
        val table = assertIs<Block.Table>(blocks("| a |\n|---|\n| `x\\|y` |").single())
        assertEquals(listOf(Inline.Code("x|y")), table.rows.single().single())
    }

    @Test
    fun escapedPipeInTableTextStillWorks() {
        val table = assertIs<Block.Table>(blocks("| a |\n|---|\n| p\\|q |").single())
        assertEquals("p|q", plainText(table.rows.single().single()))
    }

    // ---- html comments ----

    @Test
    fun blockHtmlCommentsAreDropped() {
        val doc = blocks("before\n\n<!-- hidden\nacross lines -->\n\nafter")
        assertEquals(listOf("before", "after"), doc.map(::paragraphText))
    }

    @Test
    fun unterminatedBlockCommentHidesTheRest() {
        assertEquals(listOf("before"), blocks("before\n\n<!-- hidden\n\nstill hidden").map(::paragraphText))
    }

    @Test
    fun inlineHtmlCommentsAreDropped() {
        val content = assertIs<Block.Paragraph>(blocks("x <!-- c --> y").single()).content
        assertTrue("c" !in plainText(content) && "<" !in plainText(content), plainText(content))
        assertTrue(plainText(content).startsWith("x") && plainText(content).endsWith("y"))
    }

    @Test
    fun otherHtmlIsStillShownLiterally() {
        val html = assertIs<Block.Html>(blocks("<div>hi</div>").single())
        assertEquals("<div>hi</div>", html.raw)
    }

    // ---- empty link and footnotes ----

    @Test
    fun emptyLinkDestinationRendersLinklessText() {
        val content = assertIs<Block.Paragraph>(blocks("[a]() z").single()).content
        assertEquals("a z", plainText(content))
        assertTrue(content.filterIsInstance<Inline.Link>().all { it.target == LinkTarget.Blocked })
    }

    @Test
    fun footnoteReferencesBecomeSuperscriptInlines() {
        val content = assertIs<Block.Paragraph>(blocks("text[^1] more [^note]").single()).content
        assertEquals(listOf("1", "note"), content.filterIsInstance<Inline.FootnoteRef>().map { it.label })
        assertTrue(content.none { it is Inline.Link })
    }

    // ---- anchors ----

    @Test
    fun githubSlugs() {
        assertEquals("hello-world", githubSlug("Hello World"))
        assertEquals("what-is-this", githubSlug("What is this?!"))
        assertEquals("a_b-c", githubSlug("A_B-C"))
        assertEquals("c-and-c", githubSlug("C++ and C#"))
        assertEquals("über-café", githubSlug("Über Café"))
        assertEquals("a---b", githubSlug("a - b"))
    }

    @Test
    fun headingAnchorsAreDeduplicated() {
        val doc = parse("# Intro\n\ntext\n\n## Intro\n\n## Intro\n\n> ### Quoted heading\n\n- ## In list")
        assertEquals(0, doc.anchors["intro"])
        assertEquals(2, doc.anchors["intro-1"])
        assertEquals(3, doc.anchors["intro-2"])
        assertEquals(4, doc.anchors["quoted-heading"])
        assertEquals(5, doc.anchors["in-list"])
        assertNull(doc.anchors["missing"])
    }

    @Test
    fun anchorLinksAreClassified() {
        val content = assertIs<Block.Paragraph>(blocks("[x](#My-Section) [y](#)").single()).content
        val links = content.filterIsInstance<Inline.Link>()
        assertEquals(LinkTarget.Anchor("my-section"), links[0].target)
        assertEquals(LinkTarget.Blocked, links[1].target)
    }

    // ---- nesting limits ----

    @Test
    fun deepQuotesAreFlattenedBeyondTheRenderLimit() {
        val depth = 80
        val doc = parse(">".repeat(depth) + " deep")
        var levels = 0
        var current: Block = doc.blocks.single()
        while (current is Block.BlockQuote) {
            levels++
            current = current.children.single()
        }
        assertEquals(MAX_RENDER_DEPTH, levels)
        assertEquals("deep", paragraphText(current))
    }

    @Test
    fun deepListsAreFlattenedBeyondTheRenderLimit() {
        val md = (0 until 70).joinToString("\n") { " ".repeat(it * 2) + "- item $it" }
        var levels = 0
        var blocks: List<Block> = parse(md).blocks
        while (true) {
            val list = blocks.filterIsInstance<Block.ListBlock>().firstOrNull() ?: break
            levels++
            blocks = list.items.first().blocks
        }
        assertTrue(levels in 1..MAX_RENDER_DEPTH, "levels=$levels")
    }
}
