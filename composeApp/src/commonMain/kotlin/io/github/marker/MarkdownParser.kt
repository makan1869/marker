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
 * @param cancellation polled by the parser; throwing from it aborts the parse (used for timeouts).
 *
 * Block quotes and lists nested deeper than [MAX_RENDER_DEPTH] are flattened into their parent so the
 * renderer never has to deal with unbounded nesting. Very deeply nested input can still exhaust the stack of
 * the parser itself; callers should reject pathological input first (see `excessiveNesting`) and/or parse on
 * a thread with a large stack.
 */
fun parseMarkdown(
    source: String,
    baseDir: String? = null,
    cancellation: CancellationToken = CancellationToken.NonCancellable,
): MarkdownDocument {
    val text = source.replace("\r\n", "\n").replace('\r', '\n')
    val parser = MarkdownParser(GFMFlavourDescriptor(), true, cancellation)
    val chars: CharSequence = text // select the (non-deprecated) CharSequence overload
    val tree = parser.buildMarkdownTreeFromString(chars)
    val blocks = AstMapper(text, LinkMap.Builder.buildLinkMap(tree, text), baseDir, cancellation).blocks(tree.children, 0)
    return MarkdownDocument(blocks, headingAnchors(blocks, cancellation))
}

/** Maximum depth of nested block quotes / lists that is kept; deeper levels are merged into their parent. */
const val MAX_RENDER_DEPTH = 32

/**
 * Maximum nesting of inline formatting (emphasis, strong, strikethrough, links); deeper levels are flattened
 * into their parent (their text is kept), so the renderer's recursion stays shallow.
 */
const val MAX_INLINE_DEPTH = 32

private val INLINE_HTML_TAG = Regex("</?[A-Za-z][^<>]*>")
private val NOT_SLUG_CHARACTER = Regex("[^\\p{L}\\p{M}\\p{N}\\p{Pc}\\- ]")

/**
 * GitHub-style heading slug: inline HTML tags removed, lower-cased, everything except letters, marks, numbers,
 * connector punctuation (`_`) and `-` removed (by code point, so characters outside the BMP survive), and
 * spaces turned into `-`.
 */
fun githubSlug(headingText: String): String =
    NOT_SLUG_CHARACTER.replace(INLINE_HTML_TAG.replace(headingText, "").trim().lowercase(), "").replace(' ', '-')

/** Maps every heading slug (de-duplicated as `slug`, `slug-1`, `slug-2`, ...) to its top-level block index. */
private fun headingAnchors(
    blocks: List<Block>,
    cancellation: CancellationToken,
): Map<String, Int> {
    val anchors = LinkedHashMap<String, Int>()
    val used = HashMap<String, Int>() // slug -> next suffix

    fun visit(
        block: Block,
        topLevelIndex: Int,
    ) {
        cancellation.checkCancelled()
        when (block) {
            is Block.Heading -> {
                val slug = githubSlug(plainText(block.content))
                var candidate = slug
                var n = used[slug] ?: 0
                while (candidate in anchors) candidate = slug + "-" + (++n)
                used[slug] = n
                anchors[candidate] = topLevelIndex
            }

            is Block.BlockQuote -> {
                block.children.forEach { visit(it, topLevelIndex) }
            }

            is Block.ListBlock -> {
                block.items.forEach { item -> item.blocks.forEach { visit(it, topLevelIndex) } }
            }

            else -> {
                Unit
            }
        }
    }
    blocks.forEachIndexed { index, block -> visit(block, index) }
    return anchors
}

private class AstMapper(
    private val text: String,
    private val linkMap: LinkMap,
    private val baseDir: String?,
    private val cancellation: CancellationToken,
) {
    private var inTableCell = false

    /** Current nesting of emphasis / strong / strikethrough / links; see [MAX_INLINE_DEPTH]. */
    private var inlineDepth = 0

    private fun ASTNode.source(): String = getTextInNode(text).toString()

    // ---- blocks -------------------------------------------------------------------------------

    fun blocks(
        nodes: List<ASTNode>,
        depth: Int,
    ): List<Block> = nodes.flatMap { block(it, depth) }

    private fun block(
        node: ASTNode,
        depth: Int,
    ): List<Block> {
        cancellation.checkCancelled()
        val single: Block? =
            when (node.type) {
                MarkdownElementTypes.PARAGRAPH -> {
                    Block.Paragraph(inlines(node.children))
                }

                MarkdownElementTypes.ATX_1 -> {
                    heading(1, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.ATX_2 -> {
                    heading(2, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.ATX_3 -> {
                    heading(3, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.ATX_4 -> {
                    heading(4, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.ATX_5 -> {
                    heading(5, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.ATX_6 -> {
                    heading(6, node, MarkdownTokenTypes.ATX_CONTENT)
                }

                MarkdownElementTypes.SETEXT_1 -> {
                    heading(1, node, MarkdownTokenTypes.SETEXT_CONTENT)
                }

                MarkdownElementTypes.SETEXT_2 -> {
                    heading(2, node, MarkdownTokenTypes.SETEXT_CONTENT)
                }

                MarkdownElementTypes.CODE_FENCE -> {
                    fencedCode(node)
                }

                MarkdownElementTypes.CODE_BLOCK -> {
                    indentedCode(node)
                }

                MarkdownElementTypes.BLOCK_QUOTE -> {
                    if (depth >= MAX_RENDER_DEPTH) return blocks(node.children, depth) // too deep: merge into parent
                    Block.BlockQuote(blocks(node.children, depth + 1))
                }

                MarkdownElementTypes.UNORDERED_LIST -> {
                    return list(node, ordered = false, depth)
                }

                MarkdownElementTypes.ORDERED_LIST -> {
                    return list(node, ordered = true, depth)
                }

                MarkdownElementTypes.HTML_BLOCK -> {
                    htmlBlock(node)
                }

                MarkdownTokenTypes.HORIZONTAL_RULE -> {
                    Block.ThematicBreak
                }

                GFMElementTypes.TABLE -> {
                    table(node)
                }

                else -> {
                    null
                } // EOL, link definitions, ...
            }
        return listOfNotNull(single)
    }

    /** Raw HTML is shown as inert text, but comments are dropped entirely. */
    private fun htmlBlock(node: ASTNode): Block? {
        val raw = node.source().trim('\n')
        val visible = stripHtmlComments(raw)
        return if (visible.isBlank()) null else Block.Html(visible.trim('\n'))
    }

    private fun heading(
        level: Int,
        node: ASTNode,
        contentType: IElementType,
    ): Block {
        val content = node.findChildOfType(contentType)?.children.orEmpty()
        return Block.Heading(level, inlines(content))
    }

    private fun fencedCode(node: ASTNode): Block {
        val language =
            node
                .findChildOfType(MarkdownTokenTypes.FENCE_LANG)
                ?.source()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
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
        val code = StringBuilder()
        for (child in node.children) {
            when (child.type) {
                MarkdownTokenTypes.CODE_LINE -> code.append(child.source().removePrefix("    ").removePrefix("\t"))
                MarkdownTokenTypes.EOL -> code.append('\n') // keeps the blank lines between code lines
            }
        }
        return Block.CodeBlock(null, code.toString().trim('\n'))
    }

    private fun list(
        node: ASTNode,
        ordered: Boolean,
        depth: Int,
    ): List<Block> {
        val itemNodes = node.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
        if (depth >= MAX_RENDER_DEPTH) {
            // too deep: merge the items' content into the parent instead of nesting further
            return itemNodes.flatMap { blocks(it.children, depth) }
        }
        val items = itemNodes.map { listItem(it, depth + 1) }
        val start =
            itemNodes
                .firstOrNull()
                ?.findChildOfType(MarkdownTokenTypes.LIST_NUMBER)
                ?.source()
                ?.trim()
                ?.trimEnd('.', ')')
                ?.toIntOrNull()
        return listOf(Block.ListBlock(ordered, start ?: 1, items))
    }

    private fun listItem(
        node: ASTNode,
        depth: Int,
    ): ListItem {
        val checkBox = node.findChildOfType(GFMTokenTypes.CHECK_BOX)?.source()
        val checked = checkBox?.let { it.contains('x') || it.contains('X') }
        return ListItem(blocks(node.children, depth), checked)
    }

    private fun table(node: ASTNode): Block {
        val separator = node.findChildOfType(GFMTokenTypes.TABLE_SEPARATOR)?.source().orEmpty()
        val header = node.findChildOfType(GFMElementTypes.HEADER)?.let(::cells).orEmpty()
        val rows = node.children.filter { it.type == GFMElementTypes.ROW }.map(::cells)
        return Block.Table(alignments(separator, header.size), header, rows)
    }

    private fun cells(row: ASTNode): List<List<Inline>> =
        row.children.filter { it.type == GFMTokenTypes.CELL }.map {
            inTableCell = true
            try {
                inlines(it.children)
            } finally {
                inTableCell = false
            }
        }

    private fun alignments(
        separator: String,
        columns: Int,
    ): List<ColumnAlignment> {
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
            cancellation.checkCancelled()
            val wasHardBreak = skipEol
            skipEol = false
            when {
                node.type == MarkdownTokenTypes.EOL -> {
                    if (!wasHardBreak) out += Inline.SoftBreak
                }

                node.type == MarkdownTokenTypes.HARD_LINE_BREAK -> {
                    out += Inline.HardBreak
                    skipEol = true
                }

                // Continuation lines of a block quote repeat the `>` marker inside the paragraph; it is not text.
                node.type == MarkdownTokenTypes.BLOCK_QUOTE -> {
                    Unit
                }

                isEmailAutolinkBracket(nodes, index) -> {
                    Unit
                }

                // `<` and `>` around <user@host>
                else -> {
                    appendInline(node, out)
                }
            }
        }
        return out
    }

    private fun isEmailAutolinkBracket(
        nodes: List<ASTNode>,
        index: Int,
    ): Boolean {
        val type = nodes[index].type
        return (type == MarkdownTokenTypes.LT && nodes.getOrNull(index + 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK) ||
            (type == MarkdownTokenTypes.GT && nodes.getOrNull(index - 1)?.type == MarkdownTokenTypes.EMAIL_AUTOLINK)
    }

    private fun nested(children: List<ASTNode>): List<Inline> {
        inlineDepth++
        try {
            return normalize(mapInlines(children))
        } finally {
            inlineDepth--
        }
    }

    private fun isFormatting(node: ASTNode): Boolean =
        when (node.type) {
            MarkdownElementTypes.EMPH, MarkdownElementTypes.STRONG, GFMElementTypes.STRIKETHROUGH,
            MarkdownElementTypes.INLINE_LINK, MarkdownElementTypes.FULL_REFERENCE_LINK,
            MarkdownElementTypes.SHORT_REFERENCE_LINK,
            -> footnoteLabel(node) == null

            else -> false
        }

    /** The children of a formatting node without its own markers (or link brackets). */
    private fun contentOf(node: ASTNode): List<ASTNode> =
        when (node.type) {
            MarkdownElementTypes.EMPH, MarkdownElementTypes.STRONG -> stripMarkers(node.children, MarkdownTokenTypes.EMPH)
            GFMElementTypes.STRIKETHROUGH -> stripMarkers(node.children, GFMTokenTypes.TILDE)
            else -> linkParts(node).second
        }

    /**
     * Beyond [MAX_INLINE_DEPTH] a formatting node is replaced by its content. The nodes are collected with an
     * explicit stack (not recursion), so arbitrarily deep input costs no stack here.
     */
    private fun flattenInto(
        node: ASTNode,
        out: MutableList<Inline>,
    ) {
        val flat = ArrayList<ASTNode>()
        val pending = ArrayDeque<ASTNode>()
        pending.addAll(contentOf(node).asReversed())
        while (pending.isNotEmpty()) {
            cancellation.checkCancelled()
            val next = pending.removeLast()
            if (isFormatting(next)) pending.addAll(contentOf(next).asReversed()) else flat += next
        }
        out += mapInlines(flat)
    }

    private fun appendInline(
        node: ASTNode,
        out: MutableList<Inline>,
    ) {
        if (inlineDepth >= MAX_INLINE_DEPTH && isFormatting(node)) {
            flattenInto(node, out)
            return
        }
        val mapped = inline(node)
        when {
            mapped != null -> out += mapped

            // Unknown composite nodes are flattened; unknown leaf tokens (brackets, quotes, ...) are literal text.
            node.children.isNotEmpty() -> out += mapInlines(node.children)

            else -> out += Inline.Text(unescape(node.source()))
        }
    }

    private fun inline(node: ASTNode): Inline? =
        when (node.type) {
            MarkdownElementTypes.EMPH -> {
                Inline.Emphasis(nested(stripMarkers(node.children, MarkdownTokenTypes.EMPH)))
            }

            MarkdownElementTypes.STRONG -> {
                Inline.Strong(nested(stripMarkers(node.children, MarkdownTokenTypes.EMPH)))
            }

            GFMElementTypes.STRIKETHROUGH -> {
                Inline.Strikethrough(nested(stripMarkers(node.children, GFMTokenTypes.TILDE)))
            }

            MarkdownElementTypes.CODE_SPAN -> {
                Inline.Code(codeSpan(node))
            }

            MarkdownElementTypes.INLINE_LINK,
            MarkdownElementTypes.FULL_REFERENCE_LINK,
            MarkdownElementTypes.SHORT_REFERENCE_LINK,
            -> {
                link(node)
            }

            MarkdownElementTypes.IMAGE -> {
                image(node)
            }

            MarkdownElementTypes.AUTOLINK -> {
                autolink(node)
            }

            GFMTokenTypes.GFM_AUTOLINK -> {
                val url = node.source()
                val dest = if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
                Inline.Link(classifyLink(dest, baseDir), listOf(Inline.Text(url)))
            }

            MarkdownTokenTypes.EMAIL_AUTOLINK -> {
                val email = node.source()
                Inline.Link(classifyLink("mailto:$email", baseDir), listOf(Inline.Text(email)))
            }

            MarkdownTokenTypes.HTML_TAG -> {
                htmlTag(node.source())
            }

            MarkdownTokenTypes.TEXT -> {
                Inline.Text(unescape(node.source()))
            }

            MarkdownTokenTypes.WHITE_SPACE -> {
                Inline.Text(" ")
            }

            else -> {
                null
            }
        }

    private fun stripMarkers(
        children: List<ASTNode>,
        marker: IElementType,
    ): List<ASTNode> = children.dropWhile { it.type == marker }.dropLastWhile { it.type == marker }

    private fun codeSpan(node: ASTNode): String {
        val inner = stripMarkers(node.children, MarkdownTokenTypes.BACKTICK).joinToString("") { it.source() }
        // In a table cell `\|` is the way to write a literal pipe, even inside a code span (GFM).
        val stripped = (if (inTableCell) inner.replace("\\|", "|") else inner).replace('\n', ' ')
        return if (stripped.length > 1 && stripped.startsWith(" ") && stripped.endsWith(" ") && stripped.isNotBlank()) {
            stripped.substring(1, stripped.length - 1)
        } else {
            stripped
        }
    }

    private fun linkParts(node: ASTNode): Pair<String?, List<ASTNode>> {
        val label = node.findChildOfType(MarkdownElementTypes.LINK_TEXT)
        val labelChildren =
            label?.children?.let {
                it.drop(1).dropLast(1) // the [ and ] tokens
            } ?: emptyList()
        val destination =
            when (node.type) {
                MarkdownElementTypes.INLINE_LINK -> {
                    node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.source()?.removeSurrounding("<", ">")
                }

                else -> {
                    val labelNode = node.findChildOfType(MarkdownElementTypes.LINK_LABEL) ?: label
                    labelNode?.let { linkMap.getLinkInfo(it.source())?.destination?.toString() }
                }
            }
        // `[text]` without a definition is plain text, not a link; a short reference's label is its text.
        val children =
            if (node.type == MarkdownElementTypes.SHORT_REFERENCE_LINK) {
                node
                    .findChildOfType(MarkdownElementTypes.LINK_LABEL)
                    ?.children
                    .orEmpty()
                    .drop(1)
                    .dropLast(1)
            } else {
                labelChildren
            }
        return destination to children
    }

    private fun link(node: ASTNode): Inline? {
        val (destination, children) = linkParts(node)
        footnoteLabel(node)?.let { return Inline.FootnoteRef(it) }
        if (destination == null && node.type == MarkdownElementTypes.INLINE_LINK) {
            // `[text]()` has no destination: show just the text, not a link.
            return Inline.Link(LinkTarget.Blocked, nested(children))
        }
        if (destination == null) {
            // Unresolved reference: show the source text literally.
            return Inline.Text(unescape(node.source()))
        }
        return Inline.Link(classifyLink(unescape(destination), baseDir), nested(children))
    }

    /** The label of a footnote reference `[^label]`, or null if [node] is not one. */
    private fun footnoteLabel(node: ASTNode): String? {
        if (node.type != MarkdownElementTypes.SHORT_REFERENCE_LINK) return null
        val label = node.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.source() ?: return null
        val inner = label.removePrefix("[").removeSuffix("]")
        return inner.removePrefix("^").takeIf { inner.startsWith("^") && it.isNotBlank() }
    }

    private fun image(node: ASTNode): Inline? {
        val linkNode =
            node.children.firstOrNull {
                it.type == MarkdownElementTypes.INLINE_LINK ||
                    it.type == MarkdownElementTypes.FULL_REFERENCE_LINK ||
                    it.type == MarkdownElementTypes.SHORT_REFERENCE_LINK
            } ?: return Inline.Text(node.source())
        val (destination, children) = linkParts(linkNode)
        val alt = plainText(nested(children))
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
        when {
            raw.startsWith("<!--") -> Inline.Text("")

            // comments are dropped
            BREAK_TAG.matches(raw) -> Inline.HardBreak

            else -> Inline.Text(raw) // shown literally, never interpreted
        }

    /**
     * Resolves backslash escapes and character references. The library emits HTML, so undo its escaping.
     * Numeric references are decoded here because the library truncates them to 16 bits.
     */
    private fun unescape(s: String): String {
        if ('&' !in s) return unescapeNamed(s)
        val out = StringBuilder()
        var last = 0
        for (match in NUMERIC_REFERENCE.findAll(s)) {
            out.append(unescapeNamed(s.substring(last, match.range.first)))
            out.append(decodeNumericReference(match.groupValues[1]))
            last = match.range.last + 1
        }
        out.append(unescapeNamed(s.substring(last)))
        return out.toString()
    }

    private fun unescapeNamed(s: String): String =
        EntityConverter
            .replaceEntities(s, true, true)
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")

    /** [body] is `#123` or `#x1F600` without the `&` and `;`. Invalid code points become U+FFFD (CommonMark). */
    private fun decodeNumericReference(body: String): String {
        val code = if (body[1] == 'x' || body[1] == 'X') body.substring(2).toIntOrNull(16) else body.substring(1).toIntOrNull()
        if (code == null || code == 0 || code > 0x10FFFF || code in 0xD800..0xDFFF) return "\uFFFD"
        return codePointToString(code)
    }

    private fun codePointToString(code: Int): String =
        if (code < 0x10000) {
            code.toChar().toString()
        } else {
            val c = code - 0x10000
            charArrayOf((0xD800 + (c shr 10)).toChar(), (0xDC00 + (c and 0x3FF)).toChar()).concatToString()
        }

    // ---- helpers ------------------------------------------------------------------------------

    /** Merges adjacent text and trims text after line breaks. Linear: text runs are built in one buffer. */
    private fun normalize(list: List<Inline>): List<Inline> {
        val out = ArrayList<Inline>(list.size)
        var run: StringBuilder? = null
        for (item in list) {
            if (item is Inline.Text) {
                val current = run
                if (current != null) {
                    current.append(item.text)
                } else {
                    val prev = out.lastOrNull()
                    // Leading whitespace of a continuation line is not significant.
                    val text = if (prev is Inline.SoftBreak || prev is Inline.HardBreak) item.text.trimStart() else item.text
                    if (text.isNotEmpty() || (prev !is Inline.SoftBreak && prev !is Inline.HardBreak)) run = StringBuilder(text)
                }
            } else {
                run?.let { out += Inline.Text(it.toString()) }
                run = null
                out += item
            }
        }
        run?.let { out += Inline.Text(it.toString()) }
        return out
    }

    private companion object {
        val BREAK_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        val NUMERIC_REFERENCE = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6});")
    }
}

private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

/** Removes `<!-- ... -->` comments; an unterminated comment hides the rest of the text (CommonMark). */
private fun stripHtmlComments(raw: String): String {
    val terminated = HTML_COMMENT.replace(raw, "")
    val open = terminated.indexOf("<!--")
    return if (open >= 0) terminated.substring(0, open) else terminated
}

/** Flattens inline content to unformatted text (used for image alt text and previews). */
fun plainText(inlines: List<Inline>): String =
    buildString {
        for (inline in inlines) {
            when (inline) {
                is Inline.Text -> append(inline.text)
                is Inline.Code -> append(inline.code)
                is Inline.Emphasis -> append(plainText(inline.children))
                is Inline.Strong -> append(plainText(inline.children))
                is Inline.Strikethrough -> append(plainText(inline.children))
                is Inline.Link -> append(plainText(inline.children))
                is Inline.Image -> append(inline.alt)
                is Inline.FootnoteRef -> append("[^" + inline.label + "]")
                Inline.HardBreak, Inline.SoftBreak -> append(' ')
            }
        }
    }
