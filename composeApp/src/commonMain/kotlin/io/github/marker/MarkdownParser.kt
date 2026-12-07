package io.github.marker

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

/**
 * Parses GitHub-flavoured markdown into the platform-agnostic [MarkdownDocument] model.
 *
 * @param baseDir directory of the document, used to resolve relative links and images. When null,
 * relative links and images are not resolved.
 */
fun parseMarkdown(source: String, baseDir: String? = null): MarkdownDocument {
    val text = source.replace("\r\n", "\n").replace('\r', '\n')
    val parser = MarkdownParser(GFMFlavourDescriptor(), true, CancellationToken.NonCancellable)
    val chars: CharSequence = text // select the (non-deprecated) CharSequence overload
    val tree = parser.buildMarkdownTreeFromString(chars)
    return MarkdownDocument(AstMapper(text, LinkMap.Builder.buildLinkMap(tree, text), baseDir).blocks(tree.children))
}

private class AstMapper(
    private val text: String,
    private val linkMap: LinkMap,
    private val baseDir: String?,
) {
    private fun ASTNode.source(): String = getTextInNode(text).toString()

    // ---- blocks -------------------------------------------------------------------------------

    fun blocks(nodes: List<ASTNode>): List<Block> = nodes.mapNotNull(::block)

    private fun block(node: ASTNode): Block? = when (node.type) {
        MarkdownElementTypes.PARAGRAPH -> Block.Paragraph(inlines(node.children))
        MarkdownElementTypes.ATX_1 -> heading(1, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.ATX_2 -> heading(2, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.ATX_3 -> heading(3, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.ATX_4 -> heading(4, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.ATX_5 -> heading(5, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.ATX_6 -> heading(6, node, MarkdownTokenTypes.ATX_CONTENT)
        MarkdownElementTypes.SETEXT_1 -> heading(1, node, MarkdownTokenTypes.SETEXT_CONTENT)
        MarkdownElementTypes.SETEXT_2 -> heading(2, node, MarkdownTokenTypes.SETEXT_CONTENT)
        MarkdownElementTypes.CODE_FENCE -> fencedCode(node)
        MarkdownElementTypes.CODE_BLOCK -> indentedCode(node)
        MarkdownElementTypes.BLOCK_QUOTE -> Block.BlockQuote(blocks(node.children))
        MarkdownElementTypes.UNORDERED_LIST -> list(node, ordered = false)
        MarkdownElementTypes.ORDERED_LIST -> list(node, ordered = true)
        MarkdownElementTypes.HTML_BLOCK -> Block.Html(node.source().trim('\n'))
        MarkdownTokenTypes.HORIZONTAL_RULE -> Block.ThematicBreak
        GFMElementTypes.TABLE -> table(node)
        else -> null // EOL, link definitions, ...
    }

    private fun heading(level: Int, node: ASTNode, contentType: IElementType): Block {
        val content = node.findChildOfType(contentType)?.children.orEmpty()
        return Block.Heading(level, inlines(content))
    }

    private fun fencedCode(node: ASTNode): Block {
        val language = node.findChildOfType(MarkdownTokenTypes.FENCE_LANG)?.source()?.trim()?.takeIf { it.isNotEmpty() }
        val code = StringBuilder()
        var pastOpeningLine = false
        for (child in node.children) {
            when (child.type) {
                MarkdownTokenTypes.CODE_FENCE_END -> break
                MarkdownTokenTypes.EOL -> if (pastOpeningLine) code.append('\n') else pastOpeningLine = true
                MarkdownTokenTypes.CODE_FENCE_CONTENT -> if (pastOpeningLine) code.append(child.source())
            }
        }
        return Block.CodeBlock(language?.substringBefore(' '), code.toString().removeSuffix("\n"))
    }

    private fun indentedCode(node: ASTNode): Block {
        val lines = node.children.filter { it.type == MarkdownTokenTypes.CODE_LINE }.map { it.source() }
        return Block.CodeBlock(null, lines.joinToString("\n") { it.removePrefix("    ").removePrefix("\t") })
    }

    private fun list(node: ASTNode, ordered: Boolean): Block {
        val items = node.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }.map(::listItem)
        val start = node.children
            .firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }
            ?.findChildOfType(MarkdownTokenTypes.LIST_NUMBER)
            ?.source()?.trim()?.trimEnd('.', ')')?.toIntOrNull()
        return Block.ListBlock(ordered, start ?: 1, items)
    }

    private fun listItem(node: ASTNode): ListItem {
        val checkBox = node.findChildOfType(GFMTokenTypes.CHECK_BOX)?.source()
        val checked = checkBox?.let { it.contains('x') || it.contains('X') }
        return ListItem(blocks(node.children), checked)
    }

    private fun table(node: ASTNode): Block {
        val separator = node.findChildOfType(GFMTokenTypes.TABLE_SEPARATOR)?.source().orEmpty()
        val header = node.findChildOfType(GFMElementTypes.HEADER)?.let(::cells).orEmpty()
        val rows = node.children.filter { it.type == GFMElementTypes.ROW }.map(::cells)
        return Block.Table(alignments(separator, header.size), header, rows)
    }

    private fun cells(row: ASTNode): List<List<Inline>> =
        row.children.filter { it.type == GFMTokenTypes.CELL }.map { inlines(it.children) }

    private fun alignments(separator: String, columns: Int): List<ColumnAlignment> {
        val specs = separator.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        return List(columns) { i ->
            val spec = specs.getOrNull(i).orEmpty()
            when {
                spec.startsWith(":") && spec.endsWith(":") && spec.length > 1 -> ColumnAlignment.Center
                spec.endsWith(":") -> ColumnAlignment.End
                else -> ColumnAlignment.Start
            }
        }
    }

    // ---- inlines ------------------------------------------------------------------------------

    /** Maps the inline content of a block, trimming surrounding whitespace. */
    fun inlines(nodes: List<ASTNode>): List<Inline> {
        val list = normalize(mapInlines(nodes)).toMutableList()
        (list.firstOrNull() as? Inline.Text)?.let { list[0] = Inline.Text(it.text.trimStart()) }
        (list.lastOrNull() as? Inline.Text)?.let { list[list.lastIndex] = Inline.Text(it.text.trimEnd()) }
        while (list.lastOrNull().let { it is Inline.SoftBreak || it is Inline.HardBreak || (it is Inline.Text && it.text.isEmpty()) }) {
            list.removeLast()
        }
        return list.filterNot { it is Inline.Text && it.text.isEmpty() }
    }

    private fun mapInlines(nodes: List<ASTNode>): List<Inline> {
        val out = ArrayList<Inline>()
        var skipEol = false
        for ((index, node) in nodes.withIndex()) {
            val wasHardBreak = skipEol
            skipEol = false
            when {
                node.type == MarkdownTokenTypes.EOL -> if (!wasHardBreak) out += Inline.SoftBreak
                node.type == MarkdownTokenTypes.HARD_LINE_BREAK -> {
                    out += Inline.HardBreak
                    skipEol = true
                }
                isEmailAutolinkBracket(nodes, index) -> Unit // `<` and `>` around <user@host>
                else -> appendInline(node, out)
            }
        }
        return out
    }

    private fun isEmailAutolinkBracket(nodes: List<ASTNode>, index: Int): Boolean {
        val type = nodes[index].type
        return (type == MarkdownTokenTypes.LT && nodes.getOrNull(index + 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK) ||
            (type == MarkdownTokenTypes.GT && nodes.getOrNull(index - 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK)
    }

    private fun nested(children: List<ASTNode>): List<Inline> = normalize(mapInlines(children))

    private fun appendInline(node: ASTNode, out: MutableList<Inline>) {
        val mapped = inline(node)
        when {
            mapped != null -> out += mapped
            // Unknown composite nodes are flattened; unknown leaf tokens (brackets, quotes, ...) are literal text.
            node.children.isNotEmpty() -> out += mapInlines(node.children)
            else -> out += Inline.Text(unescape(node.source()))
        }
    }

    private fun inline(node: ASTNode): Inline? = when (node.type) {
        MarkdownElementTypes.EMPH -> Inline.Emphasis(nested(stripMarkers(node.children, MarkdownTokenTypes.EMPH)))
        MarkdownElementTypes.STRONG -> Inline.Strong(nested(stripMarkers(node.children, MarkdownTokenTypes.EMPH)))
        GFMElementTypes.STRIKETHROUGH ->
            Inline.Strikethrough(nested(stripMarkers(node.children, GFMTokenTypes.TILDE)))
        MarkdownElementTypes.CODE_SPAN -> Inline.Code(codeSpan(node))
        MarkdownElementTypes.INLINE_LINK,
        MarkdownElementTypes.FULL_REFERENCE_LINK,
        MarkdownElementTypes.SHORT_REFERENCE_LINK -> link(node)
        MarkdownElementTypes.IMAGE -> image(node)
        MarkdownElementTypes.AUTOLINK -> autolink(node)
        GFMTokenTypes.GFM_AUTOLINK -> {
            val url = node.source()
            val dest = if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
            Inline.Link(classifyLink(dest, baseDir), listOf(Inline.Text(url)))
        }
        MarkdownTokenTypes.EMAIL_AUTOLINK -> {
            val email = node.source()
            Inline.Link(classifyLink("mailto:$email", baseDir), listOf(Inline.Text(email)))
        }
        MarkdownTokenTypes.HTML_TAG -> htmlTag(node.source())
        MarkdownTokenTypes.TEXT -> Inline.Text(unescape(node.source()))
        MarkdownTokenTypes.WHITE_SPACE -> Inline.Text(" ")
        else -> null
    }

    private fun stripMarkers(children: List<ASTNode>, marker: IElementType): List<ASTNode> =
        children.dropWhile { it.type == marker }.dropLastWhile { it.type == marker }

    private fun codeSpan(node: ASTNode): String {
        val inner = stripMarkers(node.children, MarkdownTokenTypes.BACKTICK).joinToString("") { it.source() }
        val stripped = inner.replace('\n', ' ')
        return if (stripped.length > 1 && stripped.startsWith(" ") && stripped.endsWith(" ") && stripped.isNotBlank()) {
            stripped.substring(1, stripped.length - 1)
        } else {
            stripped
        }
    }

    private fun linkParts(node: ASTNode): Pair<String?, List<ASTNode>> {
        val label = node.findChildOfType(MarkdownElementTypes.LINK_TEXT)
        val labelChildren = label?.children?.let {
            it.drop(1).dropLast(1) // the [ and ] tokens
        } ?: emptyList()
        val destination = when (node.type) {
            MarkdownElementTypes.INLINE_LINK ->
                node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.source()?.removeSurrounding("<", ">")
            else -> {
                val labelNode = node.findChildOfType(MarkdownElementTypes.LINK_LABEL) ?: label
                labelNode?.let { linkMap.getLinkInfo(it.source())?.destination?.toString() }
            }
        }
        // `[text]` without a definition is plain text, not a link; a short reference's label is its text.
        val children = if (node.type == MarkdownElementTypes.SHORT_REFERENCE_LINK) {
            node.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.children.orEmpty().drop(1).dropLast(1)
        } else {
            labelChildren
        }
        return destination to children
    }

    private fun link(node: ASTNode): Inline? {
        val (destination, children) = linkParts(node)
        if (destination == null) {
            // Unresolved reference: show the source text literally.
            return Inline.Text(unescape(node.source()))
        }
        return Inline.Link(classifyLink(unescape(destination), baseDir), normalize(mapInlines(children)))
    }

    private fun image(node: ASTNode): Inline? {
        val linkNode = node.children.firstOrNull {
            it.type == MarkdownElementTypes.INLINE_LINK ||
                it.type == MarkdownElementTypes.FULL_REFERENCE_LINK ||
                it.type == MarkdownElementTypes.SHORT_REFERENCE_LINK
        } ?: return Inline.Text(node.source())
        val (destination, children) = linkParts(linkNode)
        val alt = plainText(normalize(mapInlines(children)))
        if (destination == null) return Inline.Text(node.source())
        val url = unescape(destination)
        return Inline.Image(alt, url, resolveLocalImage(url, baseDir))
    }

    private fun autolink(node: ASTNode): Inline {
        val url = node.source().removeSurrounding("<", ">")
        val dest = if (urlScheme(url) == null && '@' in url) "mailto:$url" else url
        return Inline.Link(classifyLink(dest, baseDir), listOf(Inline.Text(url)))
    }

    private fun htmlTag(raw: String): Inline =
        if (BREAK_TAG.matches(raw)) Inline.HardBreak else Inline.Text(raw) // shown literally, never interpreted

    /** Resolves backslash escapes and character references. The library emits HTML, so undo its escaping. */
    private fun unescape(s: String): String = EntityConverter.replaceEntities(s, true, true)
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    // ---- helpers ------------------------------------------------------------------------------

    private fun normalize(list: List<Inline>): List<Inline> {
        val out = ArrayList<Inline>()
        for (item in list) {
            val prev = out.lastOrNull()
            when {
                item is Inline.Text && prev is Inline.Text -> out[out.lastIndex] = Inline.Text(prev.text + item.text)
                // Leading whitespace of a continuation line is not significant.
                item is Inline.Text && (prev is Inline.SoftBreak || prev is Inline.HardBreak) -> {
                    val trimmed = item.text.trimStart()
                    if (trimmed.isNotEmpty()) out += Inline.Text(trimmed)
                }
                else -> out += item
            }
        }
        return out
    }

    private companion object {
        val BREAK_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    }
}

/** Flattens inline content to unformatted text (used for image alt text and previews). */
fun plainText(inlines: List<Inline>): String = buildString {
    for (inline in inlines) {
        when (inline) {
            is Inline.Text -> append(inline.text)
            is Inline.Code -> append(inline.code)
            is Inline.Emphasis -> append(plainText(inline.children))
            is Inline.Strong -> append(plainText(inline.children))
            is Inline.Strikethrough -> append(plainText(inline.children))
            is Inline.Link -> append(plainText(inline.children))
            is Inline.Image -> append(inline.alt)
            Inline.HardBreak, Inline.SoftBreak -> append(' ')
        }
    }
}
