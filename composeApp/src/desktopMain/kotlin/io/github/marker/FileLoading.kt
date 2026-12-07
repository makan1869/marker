package io.github.marker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.intellij.markdown.parser.CancellationToken
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicBoolean

const val MAX_DOCUMENT_BYTES = 10L * 1024 * 1024

/** A document that takes longer than this to parse is abandoned with an error. */
const val PARSE_TIMEOUT_MILLIS = 10_000L

/** Stack size of the parser thread; the markdown parser is recursive. */
const val PARSER_STACK_BYTES = 256L * 1024 * 1024

/** Documents nesting block quotes / lists deeper than this (estimated per line) are refused. */
const val MAX_NESTING_DEPTH = 100

/** What the viewer window currently shows. */
sealed interface ViewerContent {
    data object Empty : ViewerContent

    /** [path] is being read and parsed for the first time. */
    data class Loading(val path: Path) : ViewerContent
    data class Loaded(val path: Path, val document: MarkdownDocument) : ViewerContent

    /** [retryable] failures (I/O) may be transient, e.g. while an editor replaces the file atomically. */
    data class Failed(val path: Path, val message: String, val retryable: Boolean = false) : ViewerContent
}

/** The path a state refers to, or null for [ViewerContent.Empty]. */
val ViewerContent.path: Path?
    get() = when (this) {
        ViewerContent.Empty -> null
        is ViewerContent.Loading -> path
        is ViewerContent.Loaded -> path
        is ViewerContent.Failed -> path
    }

private class ParseTimeoutException : Exception("parse timed out")

/**
 * Reads and parses [path] off the UI thread. Never throws (except [CancellationException]): every other
 * failure, including stack overflow or running out of memory on pathological input, becomes
 * [ViewerContent.Failed] with a readable message.
 */
suspend fun loadMarkdown(path: Path, timeoutMillis: Long = PARSE_TIMEOUT_MILLIS): ViewerContent = try {
    val text = withContext(Dispatchers.IO) { readTextCapped(path, MAX_DOCUMENT_BYTES) }
    val baseDir = path.toAbsolutePath().normalize().parent?.toString()
    if (withContext(Dispatchers.Default) { excessiveNesting(text) }) {
        ViewerContent.Failed(
            path,
            "This document nests block quotes or lists more than $MAX_NESTING_DEPTH levels deep, which Marker refuses to display.",
        )
    } else {
        ViewerContent.Loaded(path, parseGuarded(text, baseDir, timeoutMillis))
    }
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    ViewerContent.Failed(path, e.message ?: "The file could not be read.", retryable = true)
} catch (e: ParseTimeoutException) {
    ViewerContent.Failed(path, "The document took longer than ${timeoutMillis / 1000.0} s to process and was abandoned.")
} catch (e: StackOverflowError) {
    ViewerContent.Failed(path, "The document is too deeply nested to display.")
} catch (e: OutOfMemoryError) {
    ViewerContent.Failed(path, "The document is too complex to display (out of memory).")
} catch (e: Throwable) {
    ViewerContent.Failed(path, "The file could not be displayed: ${e.message ?: e::class.simpleName}")
}

/**
 * [loadMarkdown], retried once after [retryDelayMillis] if the failure may be transient (an atomic save can
 * make the file briefly disappear).
 */
suspend fun loadMarkdownWithRetry(
    path: Path,
    retryDelayMillis: Long = 200,
    timeoutMillis: Long = PARSE_TIMEOUT_MILLIS,
): ViewerContent {
    val first = loadMarkdown(path, timeoutMillis)
    if (first is ViewerContent.Failed && first.retryable) {
        delay(retryDelayMillis)
        return loadMarkdown(path, timeoutMillis)
    }
    return first
}

/**
 * Parses on a dedicated thread with a very large stack, abandoning it after [timeoutMillis] or when the
 * calling coroutine is cancelled. The parser polls a cancellation token, so an abandoned parse stops soon
 * after (it never blocks the caller).
 */
internal suspend fun parseGuarded(text: String, baseDir: String?, timeoutMillis: Long): MarkdownDocument {
    val result = CompletableDeferred<MarkdownDocument>()
    val abandoned = AtomicBoolean(false)
    val token = CancellationToken { if (abandoned.get()) throw CancellationException("parsing abandoned") }
    val thread = Thread(null, {
        try {
            result.complete(parseMarkdown(text, baseDir, token))
        } catch (t: Throwable) {
            result.completeExceptionally(t)
        }
    }, "marker-parser", PARSER_STACK_BYTES)
    thread.isDaemon = true
    thread.start()
    try {
        return withTimeoutOrNull(timeoutMillis) { result.await() } ?: throw ParseTimeoutException()
    } finally {
        if (!result.isCompleted) abandoned.set(true)
    }
}

/**
 * Cheap pre-check for pathological nesting: true if any line stacks more than [limit] block-quote markers,
 * list markers and indentation levels (4 columns each) in front of its content. Unprefixed fenced code blocks
 * are skipped, since nothing nests inside them. Linear in the size of [text].
 */
fun excessiveNesting(text: String, limit: Int = MAX_NESTING_DEPTH): Boolean {
    val n = text.length
    fun blankAt(index: Int) = index < n && (text[index] == ' ' || text[index] == '\t')
    var fenceChar = NO_FENCE // set while inside a fenced code block that was opened without any prefix
    var i = 0
    while (i < n) {
        var levels = 0
        var column = 0
        var j = i
        scan@ while (j < n) {
            when (text[j]) {
                ' ' -> { column++; j++ }
                '\t' -> { column += 4; j++ }
                '>' -> { levels++; j++ }
                '-', '*', '+' -> if (blankAt(j + 1)) { levels++; j++ } else break@scan
                in '0'..'9' -> {
                    var k = j
                    while (k < n && k - j < 10 && text[k] in '0'..'9') k++
                    if (k < n && (text[k] == '.' || text[k] == ')') && blankAt(k + 1)) { levels++; j = k + 1 } else break@scan
                }
                else -> break@scan
            }
        }
        val c = if (j < n) text[j] else NO_FENCE
        val atFence = (c == '`' || c == '~') && text.startsWith(c.toString().repeat(3), j)
        if (fenceChar != NO_FENCE) {
            if (atFence && c == fenceChar && levels == 0 && column < 4) fenceChar = NO_FENCE
        } else if (atFence && levels == 0 && column < 4) {
            fenceChar = c
        } else if (levels > 0 && levels + column / 4 > limit) {
            return true
        }
        val lineEnd = text.indexOf('\n', j)
        i = if (lineEnd < 0) n else lineEnd + 1
    }
    return false
}

private const val NO_FENCE = '\u0000'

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
