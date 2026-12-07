package io.github.marker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImageLoadingTest {
    private val dir: Path = createTempDirectory("marker-img")

    @AfterTest
    fun cleanup() {
        dir.toFile().deleteRecursively()
    }

    private fun png(name: String, width: Int, height: Int, rgb: Int = 0xFF0000): Path {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, rgb)
        val file = dir.resolve(name)
        ImageIO.write(image, "png", file.toFile())
        return file
    }

    /** A PNG whose header claims [width] x [height] pixels but which has no pixel data: a decompression bomb. */
    private fun bombHeader(name: String, width: Int, height: Int): Path {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            val typeAndData = type.toByteArray(Charsets.US_ASCII) + data
            out.write(java.nio.ByteBuffer.allocate(4).putInt(data.size).array())
            out.write(typeAndData)
            out.write(java.nio.ByteBuffer.allocate(4).putInt(CRC32().also { it.update(typeAndData) }.value.toInt()).array())
            return out.toByteArray()
        }
        val ihdr = java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height).put(1).put(0).put(0).put(0).put(0).array()
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", ihdr) + chunk("IDAT", ByteArray(0)) + chunk("IEND", ByteArray(0))
        return dir.resolve(name).also { Files.write(it, bytes) }
    }

    @Test
    fun sizeLimits() {
        assertEquals(null, imageSizeProblem(6000, 6000))
        assertEquals(null, imageSizeProblem(16384, 1))
        assertTrue(imageSizeProblem(12000, 12000) != null) // 144 megapixels
        assertTrue(imageSizeProblem(16385, 1) != null)
        assertTrue(imageSizeProblem(1, 20000) != null)
        assertTrue(imageSizeProblem(0, 5) != null)
    }

    @Test
    fun decompressionBombIsRefusedBeforeDecoding() = runBlocking<Unit> {
        val cache = ImageCache()
        val huge = assertIs<ImageResult.Unavailable>(cache.load(bombHeader("bomb.png", 12000, 12000).toString()))
        assertTrue(huge.reason.contains("too large"), huge.reason)
        val wide = assertIs<ImageResult.Unavailable>(cache.load(bombHeader("wide.png", 20000, 2).toString()))
        assertTrue(wide.reason.contains("too large"), wide.reason)
    }

    @Test
    fun decodedBitmapsAreCachedByPathModificationTimeAndSize() = runBlocking<Unit> {
        val cache = ImageCache()
        val file = png("a.png", 8, 4)
        val first = assertIs<ImageResult.Loaded>(cache.load(file.toString()))
        assertEquals(8, first.bitmap.width)
        assertSame(first, cache.load(file.toString()))
        // Edited image (different size and time): decoded again.
        png("a.png", 16, 4)
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 10_000))
        val second = assertIs<ImageResult.Loaded>(cache.load(file.toString()))
        assertNotSame(first, second)
        assertEquals(16, second.bitmap.width)
        assertEquals(1, cache.size, "the stale version is dropped")
    }

    @Test
    fun cacheEvictsLeastRecentlyUsed() = runBlocking<Unit> {
        val cache = ImageCache(maxEntries = 2)
        val a = png("a.png", 2, 2).toString()
        val b = png("b.png", 3, 3).toString()
        val c = png("c.png", 4, 4).toString()
        val firstA = cache.load(a)
        cache.load(b)
        cache.load(a) // a is now more recent than b
        cache.load(c) // evicts b
        assertEquals(2, cache.size)
        assertSame(firstA, cache.load(a))
    }

    @Test
    fun pixelBudgetEvicts() = runBlocking<Unit> {
        val cache = ImageCache(maxPixels = 20)
        cache.load(png("a.png", 4, 4).toString())
        cache.load(png("b.png", 4, 4).toString())
        assertEquals(1, cache.size)
    }

    @Test
    fun missingCorruptAndOversizedFilesGiveReasons() = runBlocking<Unit> {
        val cache = ImageCache()
        assertTrue(assertIs<ImageResult.Unavailable>(cache.load(dir.resolve("none.png").toString())).reason.contains("not found"))
        val junk = dir.resolve("junk.png").also { Files.write(it, "not an image".toByteArray()) }
        assertTrue(assertIs<ImageResult.Unavailable>(cache.load(junk.toString())).reason.contains("decoded"))
        assertTrue(assertIs<ImageResult.Unavailable>(cache.load(dir.toString())).reason.contains("regular"))
        assertTrue(assertIs<ImageResult.Unavailable>(cache.load("a\u0000b.png")).reason.contains("invalid"))
        val big = dir.resolve("big.png")
        Files.newOutputStream(big).use { out -> repeat(21) { out.write(ByteArray(1024 * 1024)) } }
        assertTrue(assertIs<ImageResult.Unavailable>(cache.load(big.toString())).reason.contains("too large"))
    }

    @Test
    fun concurrentLoadsOfTheSameImageDecodeOnce() = runBlocking<Unit> {
        val cache = ImageCache()
        val file = png("p.png", 64, 64).toString()
        val results = (1..8).map { async(Dispatchers.Default) { cache.load(file) } }
        val loaded = results.map { it.await() }
        assertTrue(loaded.all { it === loaded.first() })
    }
}
