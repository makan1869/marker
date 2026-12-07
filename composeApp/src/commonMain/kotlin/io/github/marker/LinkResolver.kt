package io.github.marker

private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
private val ALLOWED_SCHEMES = setOf("http", "https", "mailto")
private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")

/** Returns the lower-cased URL scheme of [url], or null if it has none (i.e. it is relative). */
fun urlScheme(url: String): String? =
    SCHEME
        .find(url.trim())
        ?.groupValues
        ?.get(1)
        ?.lowercase()

fun isAllowedExternalUrl(url: String): Boolean = urlScheme(url) in ALLOWED_SCHEMES

/** Mail-client parameters that can attach local files to a draft. */
private val MAILTO_BLOCKED_PARAMETERS = setOf("attach", "attachment")

/**
 * Returns the URL that may be handed to the system for [url], or null if it must not be opened at all.
 * Only `http`, `https` and `mailto` pass; `attach` / `attachment` query parameters (which some mail clients
 * turn into file attachments, e.g. `mailto:a@b?attach=/etc/passwd`) are removed from `mailto:` URLs.
 */
fun sanitizeExternalUrl(url: String): String? {
    val trimmed = url.trim()
    val scheme = urlScheme(trimmed) ?: return null
    if (scheme !in ALLOWED_SCHEMES) return null
    if (scheme != "mailto") return trimmed
    val queryStart = trimmed.indexOf('?')
    if (queryStart < 0) return trimmed
    val kept =
        trimmed.substring(queryStart + 1).split('&').filter { parameter ->
            val name = percentDecode(parameter.substringBefore('=')).trim().lowercase()
            name !in MAILTO_BLOCKED_PARAMETERS
        }
    val base = trimmed.substring(0, queryStart)
    return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
}

/**
 * Decides what a link destination means. [baseDir] is the directory of the current document (or null
 * when the document has no location, in which case relative links are blocked).
 */
fun classifyLink(
    destination: String,
    baseDir: String?,
): LinkTarget {
    val dest = destination.trim()
    if (dest.isEmpty() || dest.startsWith("//")) return LinkTarget.Blocked
    if (dest.startsWith("#")) {
        val slug = percentDecode(dest.substring(1)).trim().lowercase()
        return if (slug.isEmpty() || hasControlCharacters(slug)) LinkTarget.Blocked else LinkTarget.Anchor(slug)
    }
    val scheme = urlScheme(dest)
    if (scheme != null) {
        val safe = sanitizeExternalUrl(dest) ?: return LinkTarget.Blocked
        return LinkTarget.External(safe)
    }
    val path = relativePathOf(dest) ?: return LinkTarget.Blocked
    if (baseDir == null || extensionOf(path) !in MARKDOWN_EXTENSIONS) return LinkTarget.Blocked
    val fragment = if ('#' in dest) percentDecode(dest.substringAfter('#')).trim().lowercase() else ""
    return LinkTarget.Document(resolvePath(baseDir, path), fragment.takeIf { it.isNotEmpty() && !hasControlCharacters(it) })
}

/** Resolves an image destination to a local file path, or null for remote/unsupported sources. */
fun resolveLocalImage(
    destination: String,
    baseDir: String?,
): String? {
    val dest = destination.trim()
    if (baseDir == null || dest.isEmpty() || dest.startsWith("//") || urlScheme(dest) != null) return null
    val path = relativePathOf(dest) ?: return null
    if (extensionOf(path) !in IMAGE_EXTENSIONS) return null
    return resolvePath(baseDir, path)
}

/**
 * Strips query/fragment and percent-decoding; null for absolute paths (only relative ones are followed) and
 * for paths containing control characters (U+0000-U+001F, U+007F), which are never valid file names here.
 */
private fun relativePathOf(destination: String): String? {
    val raw = destination.substringBefore('#').substringBefore('?')
    if (raw.isEmpty() || raw.startsWith("/") || raw.startsWith("\\")) return null
    val decoded = percentDecode(raw)
    return if (hasControlCharacters(decoded)) null else decoded
}

internal fun hasControlCharacters(s: String): Boolean = s.any { it.code < 0x20 || it.code == 0x7F }

private fun extensionOf(path: String): String = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

/** Joins [relative] onto [baseDir] and normalizes `.` and `..` segments (POSIX style). */
fun resolvePath(
    baseDir: String,
    relative: String,
): String {
    val segments = ArrayDeque<String>()
    for (part in (baseDir.trimEnd('/') + "/" + relative).split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> segments.removeLastOrNull()
            else -> segments.addLast(part)
        }
    }
    return "/" + segments.joinToString("/")
}

private fun hexValue(c: Char): Int =
    when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

/**
 * Decodes `%XX` escapes (exactly two hex digits) as UTF-8. Everything else, including non-BMP characters,
 * is copied through untouched; malformed sequences are left as they are, invalid UTF-8 becomes U+FFFD.
 */
internal fun percentDecode(s: String): String {
    if ('%' !in s) return s
    val out = StringBuilder(s.length)
    val bytes = ArrayList<Byte>()

    fun flushBytes() {
        if (bytes.isNotEmpty()) {
            out.append(bytes.toByteArray().decodeToString())
            bytes.clear()
        }
    }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%' && i + 2 < s.length && hexValue(s[i + 1]) >= 0 && hexValue(s[i + 2]) >= 0) {
            bytes.add((hexValue(s[i + 1]) * 16 + hexValue(s[i + 2])).toByte())
            i += 3
        } else {
            flushBytes()
            // copy the run up to the next '%' as a substring so surrogate pairs stay intact
            val next = s.indexOf('%', i + 1).let { if (it < 0) s.length else it }
            out.append(s, i, next)
            i = next
        }
    }
    flushBytes()
    return out.toString()
}
