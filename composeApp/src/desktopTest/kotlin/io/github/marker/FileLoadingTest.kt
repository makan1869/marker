package io.github.marker

import kotlinx.coroutines.CompletableDeferred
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

    private suspend fun delay(ms: Long) = withContext(Dispatchers.IO) { Thread.sleep(ms) }
}
