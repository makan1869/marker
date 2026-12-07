package io.github.marker

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

const val MAX_DOCUMENT_BYTES = 10L * 1024 * 1024
const val MAX_IMAGE_BYTES = 20L * 1024 * 1024

/** What the viewer window currently shows. */
sealed interface ViewerContent {
    data object Empty : ViewerContent
    data class Loaded(val path: Path, val document: MarkdownDocument) : ViewerContent
    data class Failed(val path: Path, val message: String) : ViewerContent
}

/** Reads and parses [path] off the UI thread. Never throws (except on cancellation). */
suspend fun loadMarkdown(path: Path): ViewerContent = try {
    val text = withContext(Dispatchers.IO) { readTextCapped(path, MAX_DOCUMENT_BYTES) }
    val baseDir = path.toAbsolutePath().normalize().parent?.toString()
    ViewerContent.Loaded(path, withContext(Dispatchers.Default) { parseMarkdown(text, baseDir) })
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    ViewerContent.Failed(path, e.message ?: "The file could not be read.")
} catch (e: Exception) {
    ViewerContent.Failed(path, "The file could not be displayed: ${e.message ?: e::class.simpleName}")
}

internal fun readTextCapped(path: Path, maxBytes: Long): String {
    if (!Files.exists(path)) throw IOException("The file does not exist.")
    if (!Files.isRegularFile(path)) throw IOException("This is not a regular file.")
    val size = Files.size(path)
    if (size > maxBytes) throw IOException("The file is too large (${size / 1024 / 1024} MB; the limit is ${maxBytes / 1024 / 1024} MB).")
    return try {
        // Decode leniently: invalid bytes become U+FFFD instead of failing.
        String(Files.readAllBytes(path), StandardCharsets.UTF_8).removePrefix("﻿")
    } catch (e: IOException) {
        throw IOException("The file could not be read: ${e.message ?: "I/O error"}", e)
    }
}

/** Loads a local image for display, or returns null if it is missing, too large or not decodable. */
suspend fun loadLocalImage(path: String): ImageBitmap? = withContext(Dispatchers.IO) {
    try {
        val file = Path.of(path)
        if (!Files.isRegularFile(file) || Files.size(file) > MAX_IMAGE_BYTES) return@withContext null
        org.jetbrains.skia.Image.makeFromEncoded(Files.readAllBytes(file)).toComposeImageBitmap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

private data class FileStamp(val modified: FileTime, val size: Long)

private fun stampOf(path: Path): FileStamp? = try {
    val attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java)
    FileStamp(attrs.lastModifiedTime(), attrs.size())
} catch (e: IOException) {
    null // missing or unreadable
}

/**
 * Calls [onChange] immediately and then again whenever the file's modification time or size changes
 * (or it appears/disappears). Polling is used on purpose: the JDK's macOS WatchService only polls every
 * ten seconds. Runs in the caller's coroutine, so cancelling it stops the watch; no threads are created.
 */
suspend fun watchFile(path: Path, intervalMillis: Long = 500, onChange: suspend () -> Unit) {
    var last = withContext(Dispatchers.IO) { stampOf(path) }
    onChange()
    while (true) {
        delay(intervalMillis)
        val current = withContext(Dispatchers.IO) { stampOf(path) }
        if (current != last) {
            delay(50) // let a writer finish before reading
            last = withContext(Dispatchers.IO) { stampOf(path) }
            onChange()
        }
    }
}
