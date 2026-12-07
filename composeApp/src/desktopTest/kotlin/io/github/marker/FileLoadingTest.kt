package io.github.marker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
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
    fun loadsAndParsesFile() = runBlocking<Unit> {
        val file = dir.resolve("a.md").also { it.writeText("# Hello\n\n[next](b.md)") }
        val loaded = assertIs<ViewerContent.Loaded>(loadMarkdown(file))
        assertIs<Block.Heading>(loaded.document.blocks[0])
        val link = (loaded.document.blocks[1] as Block.Paragraph).content.single() as Inline.Link
        assertEquals(LinkTarget.Document(dir.toAbsolutePath().normalize().resolve("b.md").toString()), link.target)
    }

    @Test
    fun missingFileFailsGracefully() = runBlocking<Unit> {
        val failed = assertIs<ViewerContent.Failed>(loadMarkdown(dir.resolve("nope.md")))
        assertTrue(failed.message.contains("does not exist"))
    }

    @Test
    fun directoryFailsGracefully() = runBlocking<Unit> {
        assertIs<ViewerContent.Failed>(loadMarkdown(dir))
    }

    @Test
    fun oversizedFileIsRejected() = runBlocking<Unit> {
        val file = dir.resolve("big.md")
        Files.newOutputStream(file).use { out ->
            val chunk = ByteArray(1024 * 1024) { 'a'.code.toByte() }
            repeat(11) { out.write(chunk) }
        }
        val failed = assertIs<ViewerContent.Failed>(loadMarkdown(file))
        assertTrue(failed.message.contains("too large"), failed.message)
    }

    @Test
    fun invalidUtf8DoesNotFail() = runBlocking<Unit> {
        val file = dir.resolve("bad.md")
        Files.write(file, byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte()))
        assertIs<ViewerContent.Loaded>(loadMarkdown(file))
    }

    @Test
    fun watchFileReportsInitialAndSubsequentChanges() = runBlocking<Unit> {
        val file = dir.resolve("w.md").also { it.writeText("one") }
        val seen = ArrayList<String>()
        val second = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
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
    fun cancellingTheWatchStopsIt() = runBlocking<Unit> {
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

    private fun write(name: String, text: String): Path = dir.resolve(name).also { it.writeText(text) }

    @Test
    fun deeplyNestedQuotesFailGracefullyInsteadOfOverflowingTheStack() = runBlocking<Unit> {
        for (md in listOf(">".repeat(3000) + " a", ">".repeat(20000), ">".repeat(100_000))) {
            val failed = assertIs<ViewerContent.Failed>(loadMarkdown(write("q.md", md)))
            assertTrue(failed.message.contains("nests"), failed.message)
        }
    }

    @Test
    fun deeplyNestedListsFailGracefully() = runBlocking<Unit> {
        val md = (0 until 2000).joinToString("\n") { " ".repeat(it * 2) + "- item" }
        assertIs<ViewerContent.Failed>(loadMarkdown(write("l.md", md)))
    }

    @Test
    fun moderatelyDeepQuotesStillLoad() = runBlocking<Unit> {
        val loaded = assertIs<ViewerContent.Loaded>(loadMarkdown(write("q50.md", ">".repeat(50) + " deep")))
        assertEquals(1, loaded.document.blocks.size)
    }

    @Test
    fun timeoutBecomesFailedStateButCancellationPropagates() = runBlocking<Unit> {
        val failed = assertIs<ViewerContent.Failed>(loadMarkdown(write("x.md", "# ok"), timeoutMillis = 0))
        assertTrue(failed.message.contains("longer"), failed.message)
        val job = launch(Dispatchers.Default) { loadMarkdown(write("c.md", "*a ".repeat(100_000))) }
        delay(100)
        job.cancel()
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
    }

    @Test
    fun slowParseTimesOutWithAnErrorAndTheParserThreadStops() = runBlocking<Unit> {
        val file = write("slow.md", "~~a ".repeat(100_000))
        val started = System.nanoTime()
        val failed = assertIs<ViewerContent.Failed>(loadMarkdown(file, timeoutMillis = 300))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(failed.message.contains("longer"), failed.message)
        assertTrue(elapsedMs < 3000, "returned after $elapsedMs ms")
        // The abandoned parse notices the cancellation token and ends.
        val deadline = System.currentTimeMillis() + 15_000
        while (parserThreads() > 0 && System.currentTimeMillis() < deadline) delay(100)
        assertEquals(0, parserThreads(), "parser thread still running")
    }

    private fun parserThreads() = Thread.getAllStackTraces().keys.count { it.name == "marker-parser" && it.isAlive }

    @Test
    fun cancellingTheLoadAbandonsTheParse() = runBlocking<Unit> {
        val file = write("slow2.md", "*a ".repeat(100_000))
        val job = launch(Dispatchers.Default) { loadMarkdown(file) }
        delay(300)
        job.cancel()
        withTimeout(3000) { job.join() }
        val deadline = System.currentTimeMillis() + 15_000
        while (parserThreads() > 0 && System.currentTimeMillis() < deadline) delay(100)
        assertEquals(0, parserThreads(), "parser thread still running")
    }

    @Test
    fun transientMissingFileIsRetriedOnce() = runBlocking<Unit> {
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
        assertTrue(!excessiveNesting("```\n" + ">".repeat(5000) + "\n```"))
        assertTrue(!excessiveNesting("a > b > c\n- one\n  - two\n1. x\n    code"))
        assertTrue(!excessiveNesting("    ".repeat(500) + "code"))
        assertTrue(!excessiveNesting("-----\n***\n**bold** text\n2020. year"))
    }

    private suspend fun delay(ms: Long) = withContext(Dispatchers.IO) { Thread.sleep(ms) }
}
