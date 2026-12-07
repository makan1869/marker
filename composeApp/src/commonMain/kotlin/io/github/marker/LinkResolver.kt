package io.github.marker

private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
private val ALLOWED_SCHEMES = setOf("http", "https", "mailto")
private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")

/** Returns the lower-cased URL scheme of [url], or null if it has none (i.e. it is relative). */
fun urlScheme(url: String): String? = SCHEME.find(url.trim())?.groupValues?.get(1)?.lowercase()

fun isAllowedExternalUrl(url: String): Boolean = urlScheme(url) in ALLOWED_SCHEMES

/**
 * Decides what a link destination means. [baseDir] is the directory of the current document (or null
 * when the document has no location, in which case relative links are blocked).
 */
fun classifyLink(destination: String, baseDir: String?): LinkTarget {
    val dest = destination.trim()
    if (dest.isEmpty() || dest.startsWith("#") || dest.startsWith("//")) return LinkTarget.Blocked
    val scheme = urlScheme(dest)
    if (scheme != null) {
        return if (scheme in ALLOWED_SCHEMES) LinkTarget.External(dest) else LinkTarget.Blocked
    }
    val path = relativePathOf(dest) ?: return LinkTarget.Blocked
    if (baseDir == null || extensionOf(path) !in MARKDOWN_EXTENSIONS) return LinkTarget.Blocked
    return LinkTarget.Document(resolvePath(baseDir, path))
}

/** Resolves an image destination to a local file path, or null for remote/unsupported sources. */
fun resolveLocalImage(destination: String, baseDir: String?): String? {
    val dest = destination.trim()
    if (baseDir == null || dest.isEmpty() || dest.startsWith("//") || urlScheme(dest) != null) return null
    val path = relativePathOf(dest) ?: return null
    if (extensionOf(path) !in IMAGE_EXTENSIONS) return null
    return resolvePath(baseDir, path)
}

/** Strips query/fragment and percent-decoding; null for absolute paths (only relative ones are followed). */
private fun relativePathOf(destination: String): String? {
    val raw = destination.substringBefore('#').substringBefore('?')
    if (raw.isEmpty() || raw.startsWith("/") || raw.startsWith("\\")) return null
    return percentDecode(raw)
}

private fun extensionOf(path: String): String =
    path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

/** Joins [relative] onto [baseDir] and normalizes `.` and `..` segments (POSIX style). */
fun resolvePath(baseDir: String, relative: String): String {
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

internal fun percentDecode(s: String): String {
    if ('%' !in s) return s
    val out = ArrayList<Byte>(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val hex = if (c == '%' && i + 2 < s.length) s.substring(i + 1, i + 3) else null
        val byte = hex?.toIntOrNull(16)
        if (byte != null) {
            out.add(byte.toByte())
            i += 3
        } else {
            out.addAll(c.toString().encodeToByteArray().toList())
            i++
        }
    }
    return out.toByteArray().decodeToString()
}
