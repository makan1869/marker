package io.github.marker

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Renders documents headlessly with an off-screen Compose scene. */
@OptIn(ExperimentalComposeUiApi::class)
class RenderingTest {
    private fun renderMillis(
        document: MarkdownDocument,
        listState: LazyListState = LazyListState(),
        loadImage: suspend (String) -> ImageResult = { ImageResult.Unavailable("test") },
        height: Int = 700,
        frames: Int = 3,
    ): Long {
        val start = System.nanoTime()
        val scene =
            ImageComposeScene(900, height, Density(1f)) {
                MarkerTheme { MarkdownView(document, onLinkClick = {}, loadImage = loadImage, listState = listState) }
            }
        try {
            repeat(frames) { scene.render(it * 16_000_000L) }
        } finally {
            scene.close()
        }
        return (System.nanoTime() - start) / 1_000_000
    }

    private fun nestedQuote(depth: Int): Block =
        (1..depth).fold(Block.Paragraph(listOf(Inline.Text("deep"))) as Block) { inner, _ -> Block.BlockQuote(listOf(inner)) }

    @Test
    fun deepBlockQuotesRenderQuickly() {
        renderMillis(parseMarkdown("warm up")) // class loading, fonts, JIT
        // Hand-built model at exactly the cap: with intrinsic measurements this took minutes (2^depth).
        val capped = renderMillis(MarkdownDocument(listOf(nestedQuote(MAX_RENDER_DEPTH))))
        assertTrue(capped < 3000, "depth $MAX_RENDER_DEPTH rendered in $capped ms")
        // Parsed input deeper than the cap is flattened first.
        val parsed = renderMillis(parseMarkdown(">".repeat(90) + " deep"))
        assertTrue(parsed < 3000, "90 nested quotes rendered in $parsed ms")
    }

    @Test
    fun nestingBeyondTheCapIsRenderedFlatByTheViewToo() {
        val millis = renderMillis(MarkdownDocument(listOf(nestedQuote(MAX_RENDER_DEPTH * 3))))
        assertTrue(millis < 3000, "rendered in $millis ms")
    }

    @Test
    fun deepListsAndMixedNestingRender() {
        val md =
            (0 until 60).joinToString("\n") { " ".repeat(it * 2) + "- item $it" } + "\n\n" +
                (1..40).joinToString("") { "> " } + "text"
        assertTrue(renderMillis(parseMarkdown(md)) < 3000)
    }

    @Test
    fun tablesRenderQuickly() {
        val md = "| a | b | c |\n|---|:-:|--:|\n" + (1..300).joinToString("\n") { "| cell $it | **bold** `code` | [l](https://x) |" }
        assertTrue(renderMillis(parseMarkdown(md), frames = 2) < 5000)
    }

    @Test
    fun sampleDocumentRenders() {
        val sample = File("../docs/sample.md").takeIf { it.exists() } ?: File("docs/sample.md")
        val doc = parseMarkdown(sample.readText(), sample.absoluteFile.parent)
        assertTrue(renderMillis(doc) < 5000)
        assertTrue(doc.anchors.isNotEmpty())
    }

    @Test
    fun visibleImagesAreRequestedFromTheLoader() {
        val asked =
            java.util.concurrent.atomic
                .AtomicInteger()
        val doc = parseMarkdown("![x](a.png)", "/docs")
        renderMillis(doc, loadImage = {
            asked.incrementAndGet()
            ImageResult.Unavailable("test")
        })
        assertTrue(asked.get() >= 1)
    }

    @Test
    fun anchorLinksScrollToTheHeading() {
        val md = (1..60).joinToString("\n\n") { "## Section $it\n\n" + "paragraph\n\n".repeat(3) }
        val doc = parseMarkdown(md)
        val listState = LazyListState()
        val scene =
            ImageComposeScene(900, 500, Density(1f)) {
                MarkerTheme { MarkdownView(doc, onLinkClick = {}, loadImage = { ImageResult.Unavailable("t") }, listState = listState) }
            }
        try {
            scene.render(0)
            val renderer =
                thread(isDaemon = true) {
                    var t = 16_000_000L
                    while (!Thread.currentThread().isInterrupted) {
                        try {
                            scene.render(t)
                        } catch (e: Exception) {
                            break
                        }
                        t += 16_000_000L
                        Thread.sleep(10)
                    }
                }
            val found = runBlocking { withTimeout(10_000) { scrollToAnchor(doc, "section-30", listState) } }
            assertTrue(found)
            assertEquals(doc.anchors["section-30"], listState.firstVisibleItemIndex)
            assertFalse(runBlocking { scrollToAnchor(doc, "no-such-heading", listState) })
            assertEquals(doc.anchors["section-30"], listState.firstVisibleItemIndex)
            renderer.interrupt()
            renderer.join(2000)
        } finally {
            scene.close()
        }
    }

    @Test
    fun deeplyNestedClosedEmphasisRendersWithoutOverflowingTheStack() {
        // 5000 levels of closed emphasis: the parser handles it, the renderer used to recurse once per level.
        val md = "*a ".repeat(5000) + "a* ".repeat(5000)
        val document = runBlocking { parseGuarded(md, null, 60_000) }
        // Renders on this (ordinary, small) test thread: it must not throw StackOverflowError.
        val millis = renderMillis(document)
        assertTrue(millis < 20_000, "rendered in $millis ms")
    }

    @Test
    fun deeplyNestedStrongStrikethroughAndLinksRender() {
        val md = "**a ~~b ".repeat(2000) + "[c](x.md)" + " b~~ a**".repeat(2000)
        val document = runBlocking { parseGuarded(md, "/docs", 60_000) }
        assertTrue(renderMillis(document) < 20_000)
    }

    @Test
    fun anUnchangedImageIsNotReloadedWhilePolling() {
        val loads =
            java.util.concurrent.atomic
                .AtomicInteger()
        val version =
            java.util.concurrent.atomic
                .AtomicReference<Any?>("v1")
        val doc = parseMarkdown("![x](a.png)", "/docs")
        val scene =
            ImageComposeScene(900, 400, Density(1f)) {
                MarkerTheme {
                    MarkdownView(
                        doc,
                        onLinkClick = {},
                        loadImage = {
                            loads.incrementAndGet()
                            ImageResult.Unavailable("test")
                        },
                        imageVersion = { version.get() },
                        imageRefreshMillis = 20,
                    )
                }
            }
        try {
            var t = 0L

            fun renderFor(millis: Long) {
                val end = System.currentTimeMillis() + millis
                while (System.currentTimeMillis() < end) {
                    scene.render(t)
                    t += 16_000_000L
                    Thread.sleep(10)
                }
            }
            renderFor(1000) // dozens of poll intervals
            assertEquals(1, loads.get(), "an unchanged file must not be loaded again")
            version.set("v2")
            var waited = 0
            while (loads.get() < 2 && waited < 100) {
                renderFor(100)
                waited++
            }
            assertEquals(2, loads.get(), "a changed file is loaded again")
            renderFor(500)
            assertEquals(2, loads.get())
        } finally {
            scene.close()
        }
    }
}
