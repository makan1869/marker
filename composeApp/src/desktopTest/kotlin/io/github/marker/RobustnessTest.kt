package io.github.marker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.intellij.markdown.parser.CancellationToken
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pathological inputs: the conversion of the syntax tree into the document model must be linear and must
 * poll the cancellation token. Time limits are far above what a correct implementation needs (a quadratic
 * one took 20 to 50 seconds on these inputs).
 */
class RobustnessTest {
    private fun parseTimed(md: String): Pair<MarkdownDocument, Long> {
        val start = System.nanoTime()
        val doc = runBlocking { parseGuarded(md, null, 120_000) }
        return doc to (System.nanoTime() - start) / 1_000_000
    }

    private fun assertFast(
        name: String,
        md: String,
        limitMillis: Long = 25_000,
    ) {
        parseTimed("warm up (a)b") // JIT
        val (doc, millis) = parseTimed(md)
        assertTrue(millis < limitMillis, "$name: ${md.length} chars took $millis ms")
        assertTrue(doc.blocks.isNotEmpty(), name)
    }

    @Test
    fun manySmallTextTokensParseInLinearTime() {
        assertFast("punctuation", "a(b)c,d!e".repeat(100_000))
    }

    @Test
    fun manyQuotesParseInLinearTime() {
        assertFast("quotes", "a\"".repeat(200_000))
    }

    @Test
    fun manyBangsParseInLinearTime() {
        assertFast("bangs", "!".repeat(500_000))
    }

    @Test
    fun textIsNotLostWhenAdjacentRunsAreMerged() {
        val doc = parseMarkdown("a(b)c,d!e\n  continued 'q' \"z\"")
        val text = plainText((doc.blocks.single() as Block.Paragraph).content)
        assertEquals("a(b)c,d!e continued 'q' \"z\"", text)
    }

    /** True while the current thread is inside the conversion of the syntax tree (not the library's parser). */
    private fun inMapper(): Boolean = Throwable().stackTrace.any { it.className.endsWith("AstMapper") }

    @Test
    fun theMappingPhasePollsTheCancellationToken() {
        var calls = 0
        var cancelledInMapper = false
        val token =
            CancellationToken {
                // Sampling the stack on every call would be slow; every 16th call is plenty.
                if (++calls % 16 == 0 && inMapper()) {
                    cancelledInMapper = true
                    throw CancellationException("cancelled while mapping")
                }
            }
        val failure = runCatching { parseMarkdown("a(b)c,d!e *x* [l](u) `c`\n\n".repeat(2000), "/docs", token) }.exceptionOrNull()
        assertTrue(failure is CancellationException, "parse was not interrupted: $failure")
        assertTrue(cancelledInMapper)
    }

    @Test
    fun headingAnchorComputationPollsTheCancellationToken() {
        val md = (1..3000).joinToString("\n\n") { "# Heading $it" }
        var inAnchors = false
        val token =
            CancellationToken {
                if (Throwable().stackTrace.any { it.methodName.contains("headingAnchors") }) {
                    inAnchors = true
                    throw CancellationException("cancelled while computing anchors")
                }
            }
        val failure = runCatching { parseMarkdown(md, null, token) }.exceptionOrNull()
        assertTrue(failure is CancellationException, "$failure")
        assertTrue(inAnchors)
    }

    @Test
    fun theParserThreadExitsPromptlyWhenCancelledDuringMapping() =
        runBlocking<Unit> {
            val md = "a(b)c,d!e *x* ".repeat(150_000)
            val mapping = CompletableDeferred<Unit>()
            var calls = 0
            val sniffing = { text: String, base: String?, token: CancellationToken ->
                parseMarkdown(
                    text,
                    base,
                    CancellationToken {
                        if (++calls % 64 == 0 && !mapping.isCompleted && inMapper()) mapping.complete(Unit)
                        token.checkCancelled()
                    },
                )
            }
            val job = launch(Dispatchers.Default) { parseGuarded(md, null, 120_000, sniffing) }
            withTimeout(60_000) { mapping.await() } // the parse is now converting the tree
            val cancelledAt = System.nanoTime()
            job.cancel()
            val deadline = System.currentTimeMillis() + 15_000
            while (parserThreads() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            val exitMillis = (System.nanoTime() - cancelledAt) / 1_000_000
            assertEquals(0, parserThreads(), "parser thread still running $exitMillis ms after the cancellation")
        }

    private fun parserThreads() = Thread.getAllStackTraces().keys.count { it.name == "marker-parser" && it.isAlive }

    @Test
    fun deeplyNestedClosedEmphasisIsFlattenedByTheMapperOnTheParserThread() {
        val md = "*a ".repeat(5000) + "a* ".repeat(5000)
        val (doc, millis) = parseTimed(md)
        assertTrue(millis < 25_000, "took $millis ms")
        val content = (doc.blocks.single() as Block.Paragraph).content

        fun depth(inlines: List<Inline>): Int =
            inlines.maxOfOrNull {
                when (it) {
                    is Inline.Emphasis -> 1 + depth(it.children)
                    is Inline.Strong -> 1 + depth(it.children)
                    is Inline.Strikethrough -> 1 + depth(it.children)
                    is Inline.Link -> 1 + depth(it.children)
                    else -> 0
                }
            } ?: 0
        assertEquals(MAX_INLINE_DEPTH, depth(content))
        assertEquals(10_000, plainText(content).count { it == 'a' }, "no text may be lost")
    }
}
