package io.github.marker

import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

const val MAX_IMAGE_BYTES = 20L * 1024 * 1024

/** Images with more pixels than this (about 40 megapixels, ~160 MB decoded) are refused. */
const val MAX_IMAGE_PIXELS = 40_000_000L
const val MAX_IMAGE_SIDE = 16_384

/** Why an image of this size must not be decoded, or null if it is acceptable. */
internal fun imageSizeProblem(width: Int, height: Int): String? = when {
    width <= 0 || height <= 0 -> "image has no size"
    width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE ->
        "image too large (${width}×$height px; the limit is $MAX_IMAGE_SIDE px per side)"
    width.toLong() * height > MAX_IMAGE_PIXELS ->
        "image too large (${width}×$height px; the limit is ${MAX_IMAGE_PIXELS / 1_000_000} megapixels)"
    else -> null
}

/**
 * Loads local images for display. Dimensions are read from the file header before anything is decoded, decoded
 * bitmaps are kept in a small LRU cache keyed by (path, modification time, size) so scrolling and re-checks do
 * not decode again, and at most [concurrentDecodes] images are decoded at the same time.
 */
class ImageCache(
    private val maxEntries: Int = 32,
    private val maxPixels: Long = 64_000_000L, // 256 MB of RGBA pixels
    concurrentDecodes: Int = 2,
) {
    private data class Key(val path: String, val modifiedMillis: Long, val size: Long)
    private class Entry(val result: ImageResult, val pixels: Long)

    private val decodePermits = Semaphore(concurrentDecodes)
    private val keyLocks = ConcurrentHashMap<Key, Mutex>() // so one image is never decoded twice at once
    private val entries = object : LinkedHashMap<Key, Entry>(16, 0.75f, true) {} // access order = LRU
    private var totalPixels = 0L

    /** Number of cached results (for tests). */
    val size: Int get() = synchronized(entries) { entries.size }

    private fun cached(key: Key): ImageResult? = synchronized(entries) { entries[key]?.result }

    private fun store(key: Key, result: ImageResult, pixels: Long) = synchronized(entries) {
        // A changed file replaces its older versions.
        val stale = entries.keys.filter { it.path == key.path && it != key }
        stale.forEach { totalPixels -= entries.remove(it)!!.pixels }
        entries.put(key, Entry(result, pixels))?.let { totalPixels -= it.pixels }
        totalPixels += pixels
        val iterator = entries.entries.iterator()
        while ((entries.size > maxEntries || totalPixels > maxPixels) && entries.size > 1 && iterator.hasNext()) {
            val eldest = iterator.next()
            if (eldest.key == key) continue
            totalPixels -= eldest.value.pixels
            iterator.remove()
        }
    }

    suspend fun load(path: String): ImageResult {
        val file = try {
            Path.of(path)
        } catch (e: InvalidPathException) {
            return ImageResult.Unavailable("invalid file name")
        }
        val attrs = withContext(Dispatchers.IO) {
            try {
                Files.readAttributes(file, BasicFileAttributes::class.java) // follows symlinks
            } catch (e: IOException) {
                null
            }
        } ?: return ImageResult.Unavailable("image file not found")
        if (!attrs.isRegularFile) return ImageResult.Unavailable("not a regular file")
        if (attrs.size() > MAX_IMAGE_BYTES) {
            return ImageResult.Unavailable("image file too large (${attrs.size() / 1024 / 1024} MB; the limit is ${MAX_IMAGE_BYTES / 1024 / 1024} MB)")
        }
        val key = Key(path, attrs.lastModifiedTime().toMillis(), attrs.size())
        cached(key)?.let { return it }
        val lock = keyLocks.computeIfAbsent(key) { Mutex() }
        try {
            return lock.withLock {
                cached(key) ?: decodePermits.withPermit {
                    val (result, pixels) = withContext(Dispatchers.IO) { decode(file) }
                    store(key, result, pixels)
                    result
                }
            }
        } finally {
            keyLocks.remove(key, lock)
        }
    }

    private fun decode(file: Path): Pair<ImageResult, Long> = try {
        val bytes = Files.readAllBytes(file)
        val (width, height) = Data.makeFromBytes(bytes).use { data ->
            Codec.makeFromData(data).use { codec -> codec.width to codec.height }
        }
        val problem = imageSizeProblem(width, height)
        if (problem != null) {
            ImageResult.Unavailable(problem) to 0L
        } else {
            val bitmap = org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
            ImageResult.Loaded(bitmap) to width.toLong() * height
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        ImageResult.Unavailable("not enough memory to show this image") to 0L
    } catch (e: Exception) {
        ImageResult.Unavailable("image could not be decoded") to 0L
    }
}

private val sharedImageCache = ImageCache()

/** Loads a local image for display (cached); see [ImageCache]. */
suspend fun loadLocalImage(path: String): ImageResult = sharedImageCache.load(path)
