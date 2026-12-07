package io.github.marker

/** A parsed markdown document: a flat list of top-level blocks. */
data class MarkdownDocument(val blocks: List<Block>)

sealed interface Block {
    data class Heading(val level: Int, val content: List<Inline>) : Block
    data class Paragraph(val content: List<Inline>) : Block
    data class CodeBlock(val language: String?, val code: String) : Block
    data class BlockQuote(val children: List<Block>) : Block
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<ListItem>) : Block
    data class Table(
        val alignments: List<ColumnAlignment>,
        val header: List<List<Inline>>,
        val rows: List<List<List<Inline>>>,
    ) : Block

    /** Raw HTML is never interpreted; it is kept only so it can be shown as inert text. */
    data class Html(val raw: String) : Block
    data object ThematicBreak : Block
}

/** A list item. [checked] is null for ordinary items and true/false for GFM task list items. */
data class ListItem(val blocks: List<Block>, val checked: Boolean? = null)

enum class ColumnAlignment { Start, Center, End }

sealed interface Inline {
    data class Text(val text: String) : Inline
    data class Code(val code: String) : Inline
    data class Emphasis(val children: List<Inline>) : Inline
    data class Strong(val children: List<Inline>) : Inline
    data class Strikethrough(val children: List<Inline>) : Inline
    data class Link(val target: LinkTarget, val children: List<Inline>) : Inline

    /**
     * An image. Remote images are never fetched: only [localPath] (a path resolved against the document's
     * directory) may be loaded; otherwise [alt] is shown as a placeholder.
     */
    data class Image(val alt: String, val url: String, val localPath: String?) : Inline
    data object HardBreak : Inline
    data object SoftBreak : Inline
}

/** What happens when a link is activated. Only [External] and [Document] ever do anything. */
sealed interface LinkTarget {
    /** An `http`, `https` or `mailto` URL to hand to the system. */
    data class External(val url: String) : LinkTarget

    /** A relative link to another markdown file, resolved to a normalized path. */
    data class Document(val path: String) : LinkTarget

    /** Anything else (unsafe scheme, in-page anchor, unresolvable): rendered as plain text. */
    data object Blocked : LinkTarget
}
