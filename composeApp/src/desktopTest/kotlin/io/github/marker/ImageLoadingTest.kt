package io.github.marker

import androidx.compose.ui.graphics.asSkiaBitmap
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImageLoadingTest {
    private val dir: Path = createTempDirectory("marker-img")

    @AfterTest
    fun cleanup() {
        dir.toFile().deleteRecursively()
    }

    private fun png(
        name: String,
        width: Int,
        height: Int,
        rgb: Int = 0xFF0000,
    ): Path {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, rgb)
        val file = dir.resolve(name)
        ImageIO.write(image, "png", file.toFile())
        return file
    }

    /** A PNG whose header claims [width] x [height] pixels but which has no pixel data: a decompression bomb. */
    private fun bombHeader(
        name: String,
        width: Int,
        height: Int,
    ): Path {
        fun chunk(
            type: String,
            data: ByteArray,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val typeAndData = type.toByteArray(Charsets.US_ASCII) + data
            out.write(
                java.nio.ByteBuffer
                    .allocate(4)
                    .putInt(data.size)
                    .array(),
            )
            out.write(typeAndData)
            out.write(
                java.nio.ByteBuffer
                    .allocate(4)
                    .putInt(CRC32().also { it.update(typeAndData) }.value.toInt())
                    .array(),
            )
            return out.toByteArray()
        }
        val ihdr =
            java.nio.ByteBuffer
                .allocate(13)
                .putInt(width)
                .putInt(height)
                .put(1)
                .put(0)
                .put(0)
                .put(0)
                .put(0)
                .array()
        val bytes =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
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
    fun decompressionBombIsRefusedBeforeDecoding() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val huge = assertIs<ImageResult.Unavailable>(cache.load(bombHeader("bomb.png", 12000, 12000).toString()))
            assertTrue(huge.reason.contains("too large"), huge.reason)
            val wide = assertIs<ImageResult.Unavailable>(cache.load(bombHeader("wide.png", 20000, 2).toString()))
            assertTrue(wide.reason.contains("too large"), wide.reason)
        }

    @Test
    fun decodedBitmapsAreCachedByPathModificationTimeAndSize() =
        runBlocking<Unit> {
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
    fun cacheEvictsLeastRecentlyUsed() =
        runBlocking<Unit> {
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
    fun pixelBudgetEvicts() =
        runBlocking<Unit> {
            val cache = ImageCache(maxPixels = 20)
            cache.load(png("a.png", 4, 4).toString())
            cache.load(png("b.png", 4, 4).toString())
            assertEquals(1, cache.size)
        }

    @Test
    fun missingCorruptAndOversizedFilesGiveReasons() =
        runBlocking<Unit> {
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
    fun concurrentLoadsOfTheSameImageDecodeOnce() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val file = png("p.png", 64, 64).toString()
            val results = (1..8).map { async(Dispatchers.Default) { cache.load(file) } }
            val loaded = results.map { it.await() }
            assertTrue(loaded.all { it === loaded.first() })
        }

    @Test
    fun fortyImagesLoadedTwiceComeBackAsTheSameCachedInstances() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val files = (0 until 40).map { png("img$it.png", 2 + it % 5, 3, rgb = it * 5).toString() }
            val first = files.map { cache.load(it) }
            assertTrue(first.all { it is ImageResult.Loaded })
            val second = files.map { cache.load(it) }
            first.zip(second).forEach { (a, b) -> assertSame(a, b) }
            assertEquals(40, cache.size)
        }

    @Test
    fun theDefaultEntryCapIsWellAboveTheTypicalNumberOfImagesInADocument() =
        runBlocking<Unit> {
            val cache = ImageCache()
            // The entry count is capped at 256 (the pixel budget is what really bounds memory).
            val many = (0 until 300).map { png("m$it.png", 1, 1, rgb = it).toString() }
            many.forEach { cache.load(it) }
            assertEquals(256, cache.size)
        }

    @Test
    fun decodedPixelsAreAvailableWithoutAnyDrawing() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val loaded = assertIs<ImageResult.Loaded>(cache.load(png("px.png", 5, 3, rgb = 0x2040E0).toString()))
            assertEquals(5, loaded.bitmap.width)
            assertEquals(3, loaded.bitmap.height)
            val pixels = IntArray(5 * 3)
            loaded.bitmap.readPixels(pixels)
            assertTrue(pixels.all { it == 0xFF2040E0.toInt() }, pixels.joinToString { it.toUInt().toString(16) })
        }

    @Test
    fun theBitmapIsAlreadyDecodedWhenTheCacheReturns() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val loaded = assertIs<ImageResult.Loaded>(cache.load(png("eager.png", 4, 4).toString()))
            val skia = loaded.bitmap.asSkiaBitmap()
            assertEquals(4, skia.width)
            assertEquals(0xFFFF0000.toInt(), skia.getColor(1, 1))
        }

    @Test
    fun onlySuccessAndPermanentRefusalsAreCached() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val junk = dir.resolve("junk.png").also { Files.write(it, "not an image".toByteArray()) }
            assertIs<ImageResult.Unavailable>(cache.load(junk.toString()))
            assertIs<ImageResult.Unavailable>(cache.load(dir.resolve("gone.png").toString()))
            assertEquals(0, cache.size, "failures that may be transient must not be cached")
            assertIs<ImageResult.Unavailable>(cache.load(bombHeader("bomb.png", 12000, 12000).toString()))
            assertEquals(1, cache.size, "an image that is too large stays refused without re-reading it")
            assertIs<ImageResult.Loaded>(cache.load(png("ok.png", 2, 2).toString()))
            assertEquals(2, cache.size)
        }

    @Test
    fun aHalfWrittenImageIsRetriedOnceItIsComplete() =
        runBlocking<Unit> {
            val cache = ImageCache()
            val file = png("growing.png", 20, 20)
            val complete = Files.readAllBytes(file)
            Files.write(file, complete.copyOf(complete.size / 2)) // truncated, as while a writer is still going
            assertIs<ImageResult.Unavailable>(cache.load(file.toString()))
            Files.write(file, complete)
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 10_000))
            assertIs<ImageResult.Loaded>(cache.load(file.toString()))
        }

    @Test
    fun anUnchangedFileHasAnEqualStampAndAChangedOneDoesNot() =
        runBlocking<Unit> {
            val file = png("stamp.png", 4, 4)
            val before = localImageStamp(file.toString())
            assertEquals(before, localImageStamp(file.toString()))
            png("stamp.png", 8, 8)
            assertNotEquals(before, localImageStamp(file.toString()))
            assertEquals(localImageStamp(dir.resolve("none.png").toString()), localImageStamp(dir.resolve("none2.png").toString()))
        }
}
