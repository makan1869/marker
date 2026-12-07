package io.github.marker

/**
 * A parsed markdown document: a flat list of top-level blocks.
 *
 * [anchors] maps GitHub-style heading slugs (`my-heading`, `my-heading-1`, ...) to the index in [blocks] of the
 * top-level block that contains the heading, so `#anchor` links can scroll to it.
 */
data class MarkdownDocument(
    val blocks: List<Block>,
    val anchors: Map<String, Int> = emptyMap(),
)

sealed interface Block {
    data class Heading(
        val level: Int,
        val content: List<Inline>,
    ) : Block

    data class Paragraph(
        val content: List<Inline>,
    ) : Block

    data class CodeBlock(
        val language: String?,
        val code: String,
    ) : Block

    data class BlockQuote(
        val children: List<Block>,
    ) : Block

    data class ListBlock(
        val ordered: Boolean,
        val start: Int,
        val items: List<ListItem>,
    ) : Block

    data class Table(
        val alignments: List<ColumnAlignment>,
        val header: List<List<Inline>>,
        val rows: List<List<List<Inline>>>,
    ) : Block

    /** Raw HTML is never interpreted; it is kept only so it can be shown as inert text. */
    data class Html(
        val raw: String,
    ) : Block

    data object ThematicBreak : Block
}

/** A list item. [checked] is null for ordinary items and true/false for GFM task list items. */
data class ListItem(
    val blocks: List<Block>,
    val checked: Boolean? = null,
)

enum class ColumnAlignment { Start, Center, End }

sealed interface Inline {
    data class Text(
        val text: String,
    ) : Inline

    data class Code(
        val code: String,
    ) : Inline

    data class Emphasis(
        val children: List<Inline>,
    ) : Inline

    data class Strong(
        val children: List<Inline>,
    ) : Inline

    data class Strikethrough(
        val children: List<Inline>,
    ) : Inline

    data class Link(
        val target: LinkTarget,
        val children: List<Inline>,
    ) : Inline

    /**
     * An image. Remote images are never fetched: only [localPath] (a path resolved against the document's
     * directory) may be loaded; otherwise [alt] is shown as a placeholder.
     */
    data class Image(
        val alt: String,
        val url: String,
        val localPath: String?,
    ) : Inline

    /** A footnote reference such as `[^1]`; [label] is the text after the caret. Rendered as superscript text. */
    data class FootnoteRef(
        val label: String,
    ) : Inline

    data object HardBreak : Inline

    data object SoftBreak : Inline
}

/** What happens when a link is activated. Only [External], [Document] and [Anchor] ever do anything. */
sealed interface LinkTarget {
    /** An `http`, `https` or `mailto` URL to hand to the system. */
    data class External(
        val url: String,
    ) : LinkTarget

    /**
     * A relative link to another markdown file, resolved to a normalized path. [fragment] is the lower-case,
     * percent-decoded heading slug after `#`, if the link has one.
     */
    data class Document(
        val path: String,
        val fragment: String? = null,
    ) : LinkTarget

    /** A `#fragment` link to a heading of the current document; [slug] is lower-case and percent-decoded. */
    data class Anchor(
        val slug: String,
    ) : LinkTarget

    /** Anything else (unsafe scheme, unresolvable): rendered as plain text. */
    data object Blocked : LinkTarget
}
