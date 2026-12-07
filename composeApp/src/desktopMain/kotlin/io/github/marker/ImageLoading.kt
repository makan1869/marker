package io.github.marker

import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.ImageInfo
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
internal fun imageSizeProblem(
    width: Int,
    height: Int,
): String? =
    when {
        width <= 0 || height <= 0 -> {
            "image has no size"
        }

        width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE -> {
            "image too large ($width×$height px; the limit is $MAX_IMAGE_SIDE px per side)"
        }

        width.toLong() * height > MAX_IMAGE_PIXELS -> {
            "image too large ($width×$height px; the limit is ${MAX_IMAGE_PIXELS / 1_000_000} megapixels)"
        }

        else -> {
            null
        }
    }

/**
 * Loads local images for display. Dimensions are read from the file header before anything is decoded, decoded
 * bitmaps are kept in an LRU cache (bounded by entry count and by total pixels) keyed by (path, modification
 * time, size) so scrolling and re-checks do not decode again, and at most [concurrentDecodes] images are decoded
 * at the same time. Pixels are decoded eagerly inside the decode permit, never lazily on the UI thread.
 *
 * Only successful decodes and permanent refusals (an image that is too large) are cached; failures that may be
 * transient (unreadable or half-written files, running out of memory) are retried by the next call.
 */
class ImageCache(
    private val maxEntries: Int = 256,
    private val maxPixels: Long = 64_000_000L, // 256 MB of RGBA pixels
    concurrentDecodes: Int = 2,
) {
    private data class Key(
        val path: String,
        val modifiedMillis: Long,
        val size: Long,
    )

    private class Entry(
        val result: ImageResult,
        val pixels: Long,
    )

    private val decodePermits = Semaphore(concurrentDecodes)
    private val keyLocks = ConcurrentHashMap<Key, Mutex>() // so one image is never decoded twice at once
    private val entries = object : LinkedHashMap<Key, Entry>(16, 0.75f, true) {} // access order = LRU
    private var totalPixels = 0L

    /** Number of cached results (for tests). */
    val size: Int get() = synchronized(entries) { entries.size }

    private fun cached(key: Key): ImageResult? = synchronized(entries) { entries[key]?.result }

    private fun store(
        key: Key,
        result: ImageResult,
        pixels: Long,
    ) = synchronized(entries) {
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
        val file =
            try {
                Path.of(path)
            } catch (e: InvalidPathException) {
                return ImageResult.Unavailable("invalid file name")
            }
        val attrs =
            withContext(Dispatchers.IO) {
                try {
                    Files.readAttributes(file, BasicFileAttributes::class.java) // follows symlinks
                } catch (e: IOException) {
                    null
                }
            } ?: return ImageResult.Unavailable("image file not found")
        if (!attrs.isRegularFile) return ImageResult.Unavailable("not a regular file")
        if (attrs.size() > MAX_IMAGE_BYTES) {
            return ImageResult.Unavailable(
                "image file too large (${attrs.size() / 1024 / 1024} MB; the limit is ${MAX_IMAGE_BYTES / 1024 / 1024} MB)",
            )
        }
        val key = Key(path, attrs.lastModifiedTime().toMillis(), attrs.size())
        cached(key)?.let { return it }
        val lock = keyLocks.computeIfAbsent(key) { Mutex() }
        try {
            return lock.withLock {
                cached(key) ?: decodePermits.withPermit {
                    val decoded = withContext(Dispatchers.IO) { decode(file) }
                    if (decoded.cacheable) store(key, decoded.result, decoded.pixels)
                    decoded.result
                }
            }
        } finally {
            keyLocks.remove(key, lock)
        }
    }

    private class Decoded(
        val result: ImageResult,
        val pixels: Long = 0L,
        val cacheable: Boolean = false,
    )

    private fun decode(file: Path): Decoded =
        try {
            val bytes = Files.readAllBytes(file)
            Data.makeFromBytes(bytes).use { data ->
                Codec.makeFromData(data).use { codec ->
                    val problem = imageSizeProblem(codec.width, codec.height)
                    if (problem != null) {
                        Decoded(ImageResult.Unavailable(problem), cacheable = true) // permanent: the file is what it is
                    } else {
                        // Decode the pixels now (here, inside the permit and off the UI thread). An encoded
                        // Image would defer decoding to the first draw.
                        val bitmap = Bitmap()
                        bitmap.allocPixels(ImageInfo.makeN32Premul(codec.width, codec.height))
                        codec.readPixels(bitmap)
                        bitmap.setImmutable()
                        Decoded(ImageResult.Loaded(bitmap.asComposeImageBitmap()), bitmap.width.toLong() * bitmap.height, cacheable = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            Decoded(ImageResult.Unavailable("not enough memory to show this image"))
        } catch (e: Exception) {
            Decoded(ImageResult.Unavailable("image could not be decoded"))
        }
}

/** Identifies a version of an image file; equal stamps mean the file has not changed (see [localImageStamp]). */
data class ImageStamp(
    val modifiedMillis: Long,
    val size: Long,
)

private val MISSING_IMAGE = ImageStamp(-1, -1)

/** Modification time and size of the image at [path]: a single cheap stat call, no decoding. */
suspend fun localImageStamp(path: String): ImageStamp =
    withContext(Dispatchers.IO) {
        try {
            val attrs = Files.readAttributes(Path.of(path), BasicFileAttributes::class.java)
            ImageStamp(attrs.lastModifiedTime().toMillis(), attrs.size())
        } catch (e: IOException) {
            MISSING_IMAGE
        } catch (e: InvalidPathException) {
            MISSING_IMAGE
        }
    }

private val sharedImageCache = ImageCache()

/** Loads a local image for display (cached); see [ImageCache]. */
suspend fun loadLocalImage(path: String): ImageResult = sharedImageCache.load(path)
