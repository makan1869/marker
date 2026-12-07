package io.github.marker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Regression tests for review findings (quotes, code, entities, tables, comments, anchors, depth limits). */
class ParserRegressionTest {
    private fun parse(
        md: String,
        baseDir: String? = "/docs",
    ) = parseMarkdown(md, baseDir)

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
        val quote =
            assertIs<Block.BlockQuote>(
                list.items
                    .single()
                    .blocks
                    .single(),
            )
        assertEquals("a b", paragraphText(quote.children.single()))
    }

    @Test
    fun listInsideQuoteContinuationDoesNotLeakMarkers() {
        val quote = assertIs<Block.BlockQuote>(blocks("> - x\n>   y").single())
        val list = assertIs<Block.ListBlock>(quote.children.single())
        assertEquals(
            "x y",
            paragraphText(
                list.items
                    .single()
                    .blocks
                    .single(),
            ),
        )
    }

    @Test
    fun orderedListInsideQuoteContinuationDoesNotLeakMarkers() {
        val quote = assertIs<Block.BlockQuote>(blocks("> 1. a\n>    b").single())
        val list = assertIs<Block.ListBlock>(quote.children.single())
        assertEquals(
            "a b",
            paragraphText(
                list.items
                    .single()
                    .blocks
                    .single(),
            ),
        )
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
        val total = 70
        val md = (0 until total).joinToString("\n") { " ".repeat(it * 2) + "- item $it" }
        var blocks: List<Block> = parse(md).blocks
        for (level in 0 until MAX_RENDER_DEPTH) {
            val list = assertIs<Block.ListBlock>(blocks.single(), "level $level")
            val item = list.items.single()
            val first = assertIs<Block.Paragraph>(item.blocks.first())
            assertEquals("item $level", plainText(first.content))
            if (level < MAX_RENDER_DEPTH - 1) {
                assertEquals(2, item.blocks.size, "level $level")
                blocks = listOf(item.blocks[1])
            } else {
                // Everything deeper is merged into the last kept item, in order, as plain paragraphs.
                val merged = item.blocks.map { plainText(assertIs<Block.Paragraph>(it).content) }
                assertEquals((level until total).map { "item $it" }, merged)
            }
        }
    }

    @Test
    fun deepBlockQuotesAreFlattenedBeyondTheRenderLimit() {
        var blocks: List<Block> = parse(">".repeat(MAX_RENDER_DEPTH + 20) + " deep").blocks
        repeat(MAX_RENDER_DEPTH) { blocks = assertIs<Block.BlockQuote>(blocks.single()).children }
        assertEquals("deep", paragraphText(blocks.single()))
    }

    // ---- inline nesting ----

    /** Deepest nesting of emphasis / strong / strikethrough / link in [inlines]. */
    private fun inlineDepth(inlines: List<Inline>): Int =
        inlines.maxOfOrNull {
            when (it) {
                is Inline.Emphasis -> 1 + inlineDepth(it.children)
                is Inline.Strong -> 1 + inlineDepth(it.children)
                is Inline.Strikethrough -> 1 + inlineDepth(it.children)
                is Inline.Link -> 1 + inlineDepth(it.children)
                else -> 0
            }
        } ?: 0

    @Test
    fun deeplyNestedClosedEmphasisIsFlattenedWithoutLosingText() {
        for ((open, close) in listOf("*a " to "a* ", "**a " to "a** ", "~~a " to "a~~ ")) {
            val levels = 200
            val paragraph = assertIs<Block.Paragraph>(blocks(open.repeat(levels) + close.repeat(levels)).single())
            assertEquals(MAX_INLINE_DEPTH, inlineDepth(paragraph.content), open)
            val text = plainText(paragraph.content)
            assertEquals(2 * levels, text.count { it == 'a' }, open)
            assertTrue(text.none { it == '*' || it == '~' }, "markers leaked: $open")
        }
    }

    @Test
    fun nestingWithinTheCapIsKept() {
        val levels = MAX_INLINE_DEPTH
        val paragraph = assertIs<Block.Paragraph>(blocks("*a ".repeat(levels) + "a* ".repeat(levels)).single())
        assertEquals(levels, inlineDepth(paragraph.content))
    }

    @Test
    fun linksInsideDeepEmphasisKeepTheirTextWhenFlattened() {
        val levels = MAX_INLINE_DEPTH + 10
        val md = "*a ".repeat(levels) + "[label](other.md)" + " a*".repeat(levels)
        val paragraph = assertIs<Block.Paragraph>(blocks(md).single())
        assertTrue(inlineDepth(paragraph.content) <= MAX_INLINE_DEPTH)
        assertTrue("label" in plainText(paragraph.content))
    }

    @Test
    fun headingSlugIgnoresInlineHtmlAndHandlesSupplementaryCharacters() {
        assertEquals("x", githubSlug("<b>x</b>"))
        assertEquals("x", parse("# <b>x</b>").anchors.keys.single())
        // A lone "<" that does not start a tag stays in the text (and is then dropped as punctuation).
        assertEquals("a--b", githubSlug("a < b"))
        // Letters outside the BMP survive and are lower-cased by code point (Deseret capital long I).
        assertEquals("\uD801\uDC28bc", githubSlug("\uD801\uDC00bc"))
        // Mathematical bold capital A is a letter without a lower-case form: kept as it is.
        assertEquals("\uD835\uDC00bc", githubSlug("\uD835\uDC00bc"))
        assertEquals("½-cup", githubSlug("½ cup"))
        assertEquals("a_b", githubSlug("a_b"))
        assertEquals("日本語-test", githubSlug("日本語 Test!"))
    }
}
