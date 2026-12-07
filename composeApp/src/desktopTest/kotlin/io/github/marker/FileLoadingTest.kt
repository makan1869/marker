package io.github.marker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FileLoadingTest {
    private val dir: Path = createTempDirectory("marker-test")

    @AfterTest
    fun cleanup() {
        dir.toFile().deleteRecursively()
    }

    @Test
    fun loadsAndParsesFile() =
        runBlocking<Unit> {
            val file = dir.resolve("a.md").also { it.writeText("# Hello\n\n[next](b.md)") }
            val loaded = assertIs<ViewerContent.Loaded>(loadMarkdown(file))
            assertIs<Block.Heading>(loaded.document.blocks[0])
            val link = (loaded.document.blocks[1] as Block.Paragraph).content.single() as Inline.Link
            assertEquals(
                LinkTarget.Document(
                    dir
                        .toAbsolutePath()
                        .normalize()
                        .resolve("b.md")
                        .toString(),
                ),
                link.target,
            )
        }

    @Test
    fun missingFileFailsGracefully() =
        runBlocking<Unit> {
            val failed = assertIs<ViewerContent.Failed>(loadMarkdown(dir.resolve("nope.md")))
            assertTrue(failed.message.contains("does not exist"))
        }

    @Test
    fun directoryFailsGracefully() =
        runBlocking<Unit> {
            assertIs<ViewerContent.Failed>(loadMarkdown(dir))
        }

    @Test
    fun oversizedFileIsRejected() =
        runBlocking<Unit> {
            val file = dir.resolve("big.md")
            Files.newOutputStream(file).use { out ->
                val chunk = ByteArray(1024 * 1024) { 'a'.code.toByte() }
                repeat(11) { out.write(chunk) }
            }
            val failed = assertIs<ViewerContent.Failed>(loadMarkdown(file))
            assertTrue(failed.message.contains("too large"), failed.message)
        }

    @Test
    fun invalidUtf8DoesNotFail() =
        runBlocking<Unit> {
            val file = dir.resolve("bad.md")
            Files.write(file, byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()))
            assertIs<ViewerContent.Loaded>(loadMarkdown(file))
        }

    @Test
    fun utf8ByteOrderMarkIsStripped() =
        runBlocking<Unit> {
            val file = dir.resolve("bom.md")
            Files.write(file, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "# Title".toByteArray())
            val loaded = assertIs<ViewerContent.Loaded>(loadMarkdown(file))
            val heading = assertIs<Block.Heading>(loaded.document.blocks.single())
            assertEquals(Block.Heading(1, listOf(Inline.Text("Title"))), heading)
        }

    @Test
    fun watchFileReportsInitialAndSubsequentChanges() =
        runBlocking<Unit> {
            val file = dir.resolve("w.md").also { it.writeText("one") }
            val seen = ArrayList<String>()
            val second = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    watchFile(file, intervalMillis = 20) {
                        seen += Files.readString(file)
                        if (seen.size == 2) second.complete(Unit)
                    }
                }
            delay(100)
            file.writeText("two!")
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000))
            withTimeout(5000) { second.await() }
            job.cancel()
            job.join()
            assertEquals(listOf("one", "two!"), seen)
        }

    @Test
    fun cancellingTheWatchStopsIt() =
        runBlocking<Unit> {
            val file = dir.resolve("c.md").also { it.writeText("x") }
            var calls = 0
            val job = launch(Dispatchers.Default) { watchFile(file, intervalMillis = 10) { calls++ } }
            delay(50)
            job.cancel()
            job.join()
            val before = calls
            file.writeText("changed")
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 9000))
            delay(100)
            assertEquals(before, calls)
        }

    // ---- robustness against pathological input ----

    private fun write(
        name: String,
        text: String,
    ): Path = dir.resolve(name).also { it.writeText(text) }

    @Test
    fun deeplyNestedQuotesFailGracefullyInsteadOfOverflowingTheStack() =
        runBlocking<Unit> {
            for (md in listOf(">".repeat(3000) + " a", ">".repeat(20000), ">".repeat(100_000))) {
                val failed = assertIs<ViewerContent.Failed>(loadMarkdown(write("q.md", md)))
                assertTrue(failed.message.contains("nests"), failed.message)
            }
        }

    @Test
    fun deeplyNestedListsFailGracefully() =
        runBlocking<Unit> {
            val md = (0 until 2000).joinToString("\n") { " ".repeat(it * 2) + "- item" }
            assertIs<ViewerContent.Failed>(loadMarkdown(write("l.md", md)))
        }

    @Test
    fun moderatelyDeepQuotesStillLoad() =
        runBlocking<Unit> {
            val loaded = assertIs<ViewerContent.Loaded>(loadMarkdown(write("q50.md", ">".repeat(50) + " deep")))
            assertEquals(1, loaded.document.blocks.size)
        }

    /** A parser that never finishes by itself: it only ends when its cancellation token fires. */
    private val blockingParser: (String, String?, org.intellij.markdown.parser.CancellationToken) -> MarkdownDocument =
        { _, _, token ->
            while (true) {
                token.checkCancelled()
                Thread.sleep(5)
            }
            @Suppress("UNREACHABLE_CODE")
            MarkdownDocument(emptyList())
        }

    private suspend fun awaitNoParserThreads() {
        val deadline = System.currentTimeMillis() + 15_000
        while (parserThreads() > 0 && System.currentTimeMillis() < deadline) delay(50)
        assertEquals(0, parserThreads(), "parser thread still running")
    }

    @Test
    fun zeroTimeoutBecomesAFailedState() =
        runBlocking<Unit> {
            val failed = assertIs<ViewerContent.Failed>(loadMarkdown(write("x.md", "# ok"), timeoutMillis = 0))
            assertTrue(failed.message.contains("longer"), failed.message)
            assertTrue(!failed.retryable)
            awaitNoParserThreads()
        }

    @Test
    fun parseTimeoutScalesWithTheSizeOfTheDocument() {
        assertEquals(10_000, parseTimeoutMillis(0))
        assertEquals(12_000, parseTimeoutMillis(1024 * 1024))
        assertEquals(30_000, parseTimeoutMillis(10L * 1024 * 1024))
        assertEquals(60_000, parseTimeoutMillis(1024L * 1024 * 1024))
    }

    @Test
    fun slowParseTimesOutWithAnErrorAndTheParserThreadStops() =
        runBlocking<Unit> {
            val file = write("slow.md", "# never finishes")
            val started = System.nanoTime()
            val failed = assertIs<ViewerContent.Failed>(loadMarkdown(file, timeoutMillis = 300, parser = blockingParser))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(failed.message.contains("longer"), failed.message)
            assertTrue(elapsedMs < 10_000, "returned after $elapsedMs ms")
            awaitNoParserThreads() // the abandoned parse notices the cancellation token and ends
        }

    private fun parserThreads() = Thread.getAllStackTraces().keys.count { it.name == "marker-parser" && it.isAlive }

    @Test
    fun cancellingTheLoadPropagatesAndAbandonsTheParse() =
        runBlocking<Unit> {
            val file = write("slow2.md", "# never finishes")
            val job = launch(Dispatchers.Default) { loadMarkdown(file, parser = blockingParser) }
            val deadline = System.currentTimeMillis() + 15_000
            while (parserThreads() == 0 && System.currentTimeMillis() < deadline) delay(10)
            assertEquals(1, parserThreads(), "the parse never started")
            job.cancel()
            withTimeout(10_000) { job.join() }
            assertTrue(job.isCancelled)
            awaitNoParserThreads()
        }

    @Test
    fun transientMissingFileIsRetriedOnce() =
        runBlocking<Unit> {
            val file = dir.resolve("atomic.md")
            val loading = async(Dispatchers.Default) { loadMarkdownWithRetry(file, retryDelayMillis = 400) }
            delay(100)
            file.writeText("# back") // the file reappears within the retry delay
            assertIs<ViewerContent.Loaded>(loading.await())
            assertIs<ViewerContent.Failed>(loadMarkdownWithRetry(dir.resolve("never.md"), retryDelayMillis = 10))
        }

    @Test
    fun nestingEstimate() {
        assertTrue(excessiveNesting(">".repeat(101) + " a"))
        assertTrue(!excessiveNesting(">".repeat(100) + " a"))
        assertTrue(excessiveNesting((0 until 300).joinToString("\n") { " ".repeat(it * 2) + "- x" }))
        assertTrue(excessiveNesting("> ".repeat(60) + "- ".repeat(60) + "x"))
        assertTrue(!excessiveNesting("a > b > c\n- one\n  - two\n1. x\n    code"))
        assertTrue(!excessiveNesting("    ".repeat(500) + "code"))
        assertTrue(!excessiveNesting("-----\n***\n**bold** text\n2020. year"))
    }

    @Test
    fun nestingEstimateHandlesCrAndCrlfLineEnds() {
        val deep = ">".repeat(200) + " x"
        assertTrue(excessiveNesting("a\r" + deep))
        assertTrue(excessiveNesting("a\r\n" + deep))
        assertTrue(excessiveNesting("a\r\n\r\n" + (0 until 300).joinToString("\r\n") { " ".repeat(it * 2) + "- x" }))
        assertTrue(excessiveNesting((0 until 300).joinToString("\r") { " ".repeat(it * 2) + "- x" }))
        assertTrue(!excessiveNesting("a\r\nb\r\n- c\r\n  - d\r"))
    }

    @Test
    fun nestingEstimateCountsAListMarkerAtTheEndOfALine() {
        assertTrue(excessiveNesting((0 until 300).joinToString("\n") { " ".repeat(it * 2) + "-" }))
        assertTrue(excessiveNesting((0 until 300).joinToString("\n") { " ".repeat(it * 4) + "1." }))
        assertTrue(excessiveNesting(">".repeat(150) + "-")) // marker is the last character of the text
        assertTrue(excessiveNesting(">".repeat(100) + " -"))
        assertTrue(!excessiveNesting(">".repeat(99) + " -"))
    }

    @Test
    fun nestingCannotHideBehindAFenceThatIsReallyInsideRawHtml() {
        val deep = ">".repeat(5000) + " x"
        // The fence line is part of the HTML block, so the quote markers below it are real.
        assertTrue(excessiveNesting("<div>\n```\n</div>\n$deep"))
        assertTrue(excessiveNesting("<pre>\n~~~\n$deep"))
        // A fence that is not closed (or closed by a different character) hides nothing.
        assertTrue(excessiveNesting("```\ncode\n~~~\n```\n$deep"))
        assertTrue(excessiveNesting("> ```\n$deep"))
    }

    @Test
    fun thematicBreaksOfMarkersAreNotNesting() {
        assertTrue(!excessiveNesting("* ".repeat(200)))
        assertTrue(!excessiveNesting("- ".repeat(200) + "\n"))
        assertTrue(!excessiveNesting("* * * ".repeat(100) + "\n\ntext"))
        assertTrue(!excessiveNesting("*\t".repeat(150)))
        assertTrue(!excessiveNesting("> " + "* ".repeat(200)))
        // ...but the same markers in front of content are a real (and too deep) list.
        assertTrue(excessiveNesting("* ".repeat(200) + "x"))
        assertTrue(excessiveNesting("- ".repeat(200) + "x"))
        assertTrue(excessiveNesting("1. ".repeat(200) + "x"))
    }

    @Test
    fun nestingEstimateIsLinearForLongMarkerRuns() {
        val started = System.nanoTime()
        excessiveNesting("- ".repeat(500_000) + "x")
        excessiveNesting("* ".repeat(500_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
    }

    // ---- file watching ----

    @Test
    fun aNewChangeCancelsTheReloadThatIsStillRunning() =
        runBlocking<Unit> {
            val file = dir.resolve("slowwatch.md").also { it.writeText("one") }
            val calls =
                java.util.concurrent.atomic
                    .AtomicInteger()
            val firstCancelled = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    watchFile(file, intervalMillis = 20, debounceMillis = 20) {
                        if (calls.incrementAndGet() == 1) {
                            try {
                                kotlinx.coroutines.awaitCancellation() // a "parse" that never ends on its own
                            } finally {
                                firstCancelled.complete(Unit)
                            }
                        } else {
                            secondStarted.complete(Unit)
                        }
                    }
                }
            delay(100)
            file.writeText("two!")
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000))
            withTimeout(10_000) {
                firstCancelled.await()
                secondStarted.await()
            }
            job.cancel()
            job.join()
            assertEquals(2, calls.get())
        }

    @Test
    fun aBurstOfWritesIsReloadedOnce() =
        runBlocking<Unit> {
            val file = dir.resolve("burst.md").also { it.writeText("one") }
            val calls =
                java.util.concurrent.atomic
                    .AtomicInteger()
            val job =
                launch(Dispatchers.Default) {
                    watchFile(file, intervalMillis = 20, debounceMillis = 800) { calls.incrementAndGet() }
                }
            delay(200)
            val base = System.currentTimeMillis()
            file.writeText("two!")
            Files.setLastModifiedTime(file, FileTime.fromMillis(base + 5000))
            delay(100) // well inside the debounce window
            file.writeText("three!!")
            Files.setLastModifiedTime(file, FileTime.fromMillis(base + 6000))
            val deadline = System.currentTimeMillis() + 15_000
            while (calls.get() < 2 && System.currentTimeMillis() < deadline) delay(20)
            delay(1500) // a (wrong) second reload would have happened by now
            job.cancel()
            job.join()
            assertEquals(2, calls.get(), "initial load + one reload for the whole burst")
        }

    private suspend fun delay(ms: Long) = withContext(Dispatchers.IO) { Thread.sleep(ms) }
}
