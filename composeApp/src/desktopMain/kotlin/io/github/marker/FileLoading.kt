package io.github.marker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

/** A document that takes longer than [parseTimeoutMillis] to parse is abandoned with an error. */
const val BASE_PARSE_TIMEOUT_MILLIS = 10_000L
const val PARSE_TIMEOUT_MILLIS_PER_MB = 2_000L
const val MAX_PARSE_TIMEOUT_MILLIS = 60_000L

/** The parse time allowed for a document of [sizeBytes]: 10 s plus 2 s per MB, at most 60 s. */
fun parseTimeoutMillis(sizeBytes: Long): Long =
    (BASE_PARSE_TIMEOUT_MILLIS + PARSE_TIMEOUT_MILLIS_PER_MB * sizeBytes / (1024 * 1024)).coerceAtMost(MAX_PARSE_TIMEOUT_MILLIS)

/** Stack size of the parser thread; the markdown parser is recursive. */
const val PARSER_STACK_BYTES = 256L * 1024 * 1024

/** Documents nesting block quotes / lists deeper than this (estimated per line) are refused. */
const val MAX_NESTING_DEPTH = 100

/** What the viewer window currently shows. */
sealed interface ViewerContent {
    data object Empty : ViewerContent

    /** [path] is being read and parsed for the first time. */
    data class Loading(
        val path: Path,
    ) : ViewerContent

    data class Loaded(
        val path: Path,
        val document: MarkdownDocument,
    ) : ViewerContent

    /** [retryable] failures (I/O) may be transient, e.g. while an editor replaces the file atomically. */
    data class Failed(
        val path: Path,
        val message: String,
        val retryable: Boolean = false,
    ) : ViewerContent
}

/** The path a state refers to, or null for [ViewerContent.Empty]. */
val ViewerContent.path: Path?
    get() =
        when (this) {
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
suspend fun loadMarkdown(
    path: Path,
    timeoutMillis: Long? = null,
    parser: (String, String?, CancellationToken) -> MarkdownDocument = { t, b, c -> parseMarkdown(t, b, c) }, // for tests
): ViewerContent {
    var limit = timeoutMillis ?: BASE_PARSE_TIMEOUT_MILLIS
    return try {
        val text = withContext(Dispatchers.IO) { readTextCapped(path, MAX_DOCUMENT_BYTES) }
        if (timeoutMillis == null) limit = parseTimeoutMillis(text.length.toLong())
        val baseDir =
            path
                .toAbsolutePath()
                .normalize()
                .parent
                ?.toString()
        if (withContext(Dispatchers.Default) { excessiveNesting(text) }) {
            ViewerContent.Failed(
                path,
                "This document nests block quotes or lists more than $MAX_NESTING_DEPTH levels deep, which Marker refuses to display.",
            )
        } else {
            ViewerContent.Loaded(path, parseGuarded(text, baseDir, limit, parser))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        ViewerContent.Failed(path, e.message ?: "The file could not be read.", retryable = true)
    } catch (e: ParseTimeoutException) {
        ViewerContent.Failed(path, "The document took longer than ${limit / 1000.0} s to process and was abandoned.")
    } catch (e: StackOverflowError) {
        ViewerContent.Failed(path, "The document is too deeply nested to display.")
    } catch (e: OutOfMemoryError) {
        ViewerContent.Failed(path, "The document is too complex to display (out of memory).")
    } catch (e: Throwable) {
        ViewerContent.Failed(path, "The file could not be displayed: ${e.message ?: e::class.simpleName}")
    }
}

/**
 * [loadMarkdown], retried once after [retryDelayMillis] if the failure may be transient (an atomic save can
 * make the file briefly disappear).
 */
suspend fun loadMarkdownWithRetry(
    path: Path,
    retryDelayMillis: Long = 200,
    timeoutMillis: Long? = null,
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
 * calling coroutine is cancelled. The parser polls a cancellation token (while building the syntax tree and
 * while converting it to the document model), so an abandoned parse stops soon after (it never blocks the
 * caller). [parser] is replaceable for tests.
 */
internal suspend fun parseGuarded(
    text: String,
    baseDir: String?,
    timeoutMillis: Long,
    parser: (String, String?, CancellationToken) -> MarkdownDocument = { t, b, c -> parseMarkdown(t, b, c) },
): MarkdownDocument {
    val result = CompletableDeferred<MarkdownDocument>()
    val abandoned = AtomicBoolean(false)
    val token = CancellationToken { if (abandoned.get()) throw CancellationException("parsing abandoned") }
    val thread =
        Thread(null, {
            try {
                result.complete(parser(text, baseDir, token))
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
 * list markers (a marker may end the line) and indentation levels (4 columns each) in front of its content.
 * Fenced code is deliberately not treated specially: tracking fences correctly needs a full parse (raw HTML
 * blocks, quotes and lists all change what opens one), and a wrong guess would let nesting hide behind a
 * "fence". Only the markers at the very start of a line count, so ordinary code and prose are unaffected. A
 * line of only `* * * *` or `- - - -` is a thematic break, not nested lists. CR and CRLF line ends are
 * treated like LF. Linear in the size of [source].
 */
fun excessiveNesting(
    source: String,
    limit: Int = MAX_NESTING_DEPTH,
): Boolean {
    val text = if ('\r' in source) source.replace("\r\n", "\n").replace('\r', '\n') else source
    val n = text.length

    fun blankOrEol(index: Int) = index >= n || text[index] == ' ' || text[index] == '\t' || text[index] == '\n'
    var i = 0
    while (i < n) {
        var levels = 0
        var column = 0
        var j = i
        var checkedBreak = false
        scan@ while (j < n) {
            when (text[j]) {
                ' ' -> {
                    column++
                    j++
                }

                '\t' -> {
                    column += 4
                    j++
                }

                '>' -> {
                    levels++
                    j++
                }

                '-', '*', '+' -> {
                    if (!blankOrEol(j + 1)) break@scan
                    if (!checkedBreak) { // once per line, so a long run of markers stays linear
                        checkedBreak = true
                        if (isThematicBreak(text, j)) break@scan
                    }
                    levels++
                    j++
                }

                in '0'..'9' -> {
                    var k = j
                    while (k < n && k - j < 10 && text[k] in '0'..'9') k++
                    if (k < n && (text[k] == '.' || text[k] == ')') && blankOrEol(k + 1)) {
                        levels++
                        j = k + 1
                    } else {
                        break@scan
                    }
                }

                else -> {
                    break@scan
                }
            }
        }
        if (levels > 0 && levels + column / 4 > limit) return true
        val lineEnd = text.indexOf('\n', j)
        i = if (lineEnd < 0) n else lineEnd + 1
    }
    return false
}

/** True if the rest of the line from [start] is three or more `-` or `*` (same character) and blanks only. */
private fun isThematicBreak(
    text: String,
    start: Int,
): Boolean {
    val c = text[start]
    if (c == '+') return false
    var count = 0
    var k = start
    while (k < text.length && text[k] != '\n') {
        when (text[k]) {
            c -> count++
            ' ', '\t' -> Unit
            else -> return false
        }
        k++
    }
    return count >= 3
}

internal fun readTextCapped(
    path: Path,
    maxBytes: Long,
): String {
    if (!Files.exists(path)) throw IOException("The file does not exist.")
    if (!Files.isRegularFile(path)) throw IOException("This is not a regular file.")
    val size = Files.size(path)
    if (size > maxBytes) throw IOException("The file is too large (${size / 1024 / 1024} MB; the limit is ${maxBytes / 1024 / 1024} MB).")
    return try {
        // Decode leniently: invalid bytes become U+FFFD instead of failing. A UTF-8 byte-order mark is dropped.
        String(Files.readAllBytes(path), StandardCharsets.UTF_8).removePrefix("\uFEFF")
    } catch (e: IOException) {
        throw IOException("The file could not be read: ${e.message ?: "I/O error"}", e)
    }
}

private data class FileStamp(
    val modified: FileTime,
    val size: Long,
)

private fun stampOf(path: Path): FileStamp? =
    try {
        val attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java)
        FileStamp(attrs.lastModifiedTime(), attrs.size())
    } catch (e: IOException) {
        null // missing or unreadable
    }

/**
 * Calls [onChange] immediately and then again whenever the file's modification time or size changes
 * (or it appears/disappears). Polling is used on purpose: the JDK's macOS WatchService only polls every
 * ten seconds. Runs in the caller's coroutine scope, so cancelling it stops the watch; no threads are created.
 *
 * A change is only acted on once the file has been stable for [debounceMillis] (editors write in bursts), and
 * a new change cancels an [onChange] that is still running, so a slow or stuck parse of an outdated version
 * never delays or outlives the next one.
 */
suspend fun watchFile(
    path: Path,
    intervalMillis: Long = 500,
    debounceMillis: Long = 150,
    onChange: suspend () -> Unit,
): Unit =
    coroutineScope {
        var last = withContext(Dispatchers.IO) { stampOf(path) }
        var running: Job = launch { onChange() }
        while (true) {
            delay(intervalMillis)
            var current = withContext(Dispatchers.IO) { stampOf(path) }
            if (current == last) continue
            var settled = 0
            while (settled < MAX_DEBOUNCE_ROUNDS) { // wait for a writer to finish, but not forever
                delay(debounceMillis)
                val again = withContext(Dispatchers.IO) { stampOf(path) }
                if (again == current) break
                current = again
                settled++
            }
            last = current
            running.cancelAndJoin() // the previous load (if still running) is obsolete
            running = launch { onChange() }
        }
    }

private const val MAX_DEBOUNCE_ROUNDS = 20
