package io.github.marker

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Immutable
private class MarkdownContext(
    val onLinkClick: (LinkTarget) -> Unit,
    val loadImage: suspend (path: String) -> ImageBitmap?,
)

private val LocalMarkdownContext = compositionLocalOf<MarkdownContext> { error("No MarkdownContext") }

private val ContentMaxWidth = 860.dp

/**
 * Renders a [MarkdownDocument]. Text is selectable. [loadImage] is asked only for local files; remote
 * images are never requested.
 */
@Composable
fun MarkdownView(
    document: MarkdownDocument,
    onLinkClick: (LinkTarget) -> Unit,
    loadImage: suspend (path: String) -> ImageBitmap?,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val context = remember(onLinkClick, loadImage) { MarkdownContext(onLinkClick, loadImage) }
    CompositionLocalProvider(LocalMarkdownContext provides context) {
        SelectionContainer(modifier) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(document.blocks) { block ->
                    Box(Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth()) {
                        BlockView(block, depth = 0)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockView(block: Block, depth: Int) {
    when (block) {
        is Block.Heading -> HeadingView(block)
        is Block.Paragraph -> ParagraphView(block.content)
        is Block.CodeBlock -> CodeBlockView(block.code)
        is Block.Html -> CodeBlockView(block.raw)
        is Block.BlockQuote -> BlockQuoteView(block, depth)
        is Block.ListBlock -> ListView(block, depth)
        is Block.Table -> TableView(block)
        Block.ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun BlocksColumn(blocks: List<Block>, depth: Int, spacing: Int = 10) {
    Column(verticalArrangement = Arrangement.spacedBy(spacing.dp)) {
        blocks.forEach { BlockView(it, depth) }
    }
}

// ---- headings & paragraphs ------------------------------------------------------------------------

private val HeadingSizes = listOf(32.sp, 26.sp, 22.sp, 18.sp, 16.sp, 14.sp)

@Composable
private fun HeadingView(heading: Block.Heading) {
    val level = heading.level.coerceIn(1, 6)
    Column(Modifier.padding(top = if (level <= 2) 8.dp else 4.dp)) {
        Text(
            text = rememberInlineText(heading.content),
            fontSize = HeadingSizes[level - 1],
            fontWeight = FontWeight.Bold,
            lineHeight = 1.25.em,
            color = if (level == 6) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        if (level <= 2) {
            HorizontalDivider(Modifier.padding(top = 6.dp))
        }
    }
}

/** A run of paragraph content: either text or a block-level image (possibly wrapped in a link). */
private sealed interface Segment {
    data class Text(val inlines: List<Inline>) : Segment
    data class Picture(val image: Inline.Image, val link: LinkTarget?) : Segment
}

private fun segmentsOf(inlines: List<Inline>): List<Segment> {
    val segments = ArrayList<Segment>()
    val pending = ArrayList<Inline>()
    fun flush() {
        if (pending.isNotEmpty()) segments += Segment.Text(pending.toList())
        pending.clear()
    }
    for (inline in inlines) {
        val picture = pictureOf(inline)
        if (picture != null) {
            flush()
            segments += picture
        } else {
            pending += inline
        }
    }
    flush()
    return segments
}

private fun pictureOf(inline: Inline): Segment.Picture? = when {
    inline is Inline.Image -> Segment.Picture(inline, null)
    inline is Inline.Link && inline.children.size == 1 && inline.children.single() is Inline.Image ->
        Segment.Picture(inline.children.single() as Inline.Image, inline.target.takeIf { it != LinkTarget.Blocked })
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParagraphView(inlines: List<Inline>) {
    val segments = remember(inlines) { segmentsOf(inlines) }
    if (segments.none { it is Segment.Picture }) {
        Text(rememberInlineText(inlines), style = bodyStyle())
        return
    }
    // Whitespace between pictures does not count as text, so badge rows flow together.
    val blank = { s: Segment -> s is Segment.Text && plainText(s.inlines).isBlank() }
    val visible = segments.filterNot(blank)
    if (visible.all { it is Segment.Picture }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            visible.forEach { PictureView(it as Segment.Picture) }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            visible.forEach {
                when (it) {
                    is Segment.Text -> Text(rememberInlineText(it.inlines), style = bodyStyle())
                    is Segment.Picture -> PictureView(it)
                }
            }
        }
    }
}

@Composable
private fun bodyStyle() = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.5.em)

// ---- inline text ----------------------------------------------------------------------------------

@Composable
private fun rememberInlineText(inlines: List<Inline>): AnnotatedString {
    val context = LocalMarkdownContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceVariant
    return remember(inlines, context, linkColor, codeBackground) {
        buildAnnotatedString {
            InlineBuilder(this, context, linkColor, codeBackground).append(inlines)
        }
    }
}

private class InlineBuilder(
    private val out: AnnotatedString.Builder,
    private val context: MarkdownContext,
    private val linkColor: Color,
    private val codeBackground: Color,
) {
    fun append(inlines: List<Inline>) {
        for (inline in inlines) {
            when (inline) {
                is Inline.Text -> out.append(inline.text)
                is Inline.Code -> styled(
                    SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em, background = codeBackground),
                ) { out.append(inline.code) }
                is Inline.Emphasis -> styled(SpanStyle(fontStyle = FontStyle.Italic)) { append(inline.children) }
                is Inline.Strong -> styled(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline.children) }
                is Inline.Strikethrough ->
                    styled(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(inline.children) }
                is Inline.Link -> link(inline)
                // Images nested in running text are shown as their alt text.
                is Inline.Image -> styled(SpanStyle(fontStyle = FontStyle.Italic)) {
                    out.append("[" + inline.alt.ifBlank { "image" } + "]")
                }
                Inline.HardBreak -> out.append('\n')
                Inline.SoftBreak -> out.append(' ')
            }
        }
    }

    private inline fun styled(style: SpanStyle, block: () -> Unit) {
        out.pushStyle(style)
        block()
        out.pop()
    }

    private fun link(link: Inline.Link) {
        if (link.target == LinkTarget.Blocked) {
            append(link.children) // unsafe or unresolvable: plain text, not clickable
            return
        }
        out.pushLink(
            LinkAnnotation.Clickable(
                tag = "link",
                styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                linkInteractionListener = { context.onLinkClick(link.target) },
            ),
        )
        append(link.children)
        out.pop()
    }
}

// ---- code, quotes, lists, tables, images -----------------------------------------------------------

@Composable
private fun CodeBlockView(code: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
            .horizontalScroll(rememberScrollState())
            .padding(12.dp),
    ) {
        Text(
            text = code,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 1.4.em,
            softWrap = false,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BlockQuoteView(quote: Block.BlockQuote, depth: Int) {
    Row(Modifier.height(IntrinsicSize.Min)) {
        Box(
            Modifier
                .fillMaxHeight()
                .padding(end = 12.dp)
                .widthIn(min = 4.dp, max = 4.dp)
                .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
        )
        Box(Modifier.padding(vertical = 2.dp)) {
            CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                BlocksColumn(quote.children, depth)
            }
        }
    }
}

private val Bullets = listOf("•", "◦", "▪")

@Composable
private fun ListView(list: Block.ListBlock, depth: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        list.items.forEachIndexed { index, item ->
            Row {
                val marker = when {
                    item.checked != null -> if (item.checked) "☑" else "☐"
                    list.ordered -> "${list.start + index}."
                    else -> Bullets[depth % Bullets.size]
                }
                Text(
                    text = marker,
                    style = bodyStyle(),
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 28.dp).padding(end = 8.dp),
                )
                Box(Modifier.weight(1f)) { BlocksColumn(item.blocks, depth + 1, spacing = 6) }
            }
        }
    }
}

@Composable
private fun TableView(table: Block.Table) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)
    @Composable
    fun TableRow(cells: List<List<Inline>>, header: Boolean) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            for (c in 0 until columns) {
                val align = when (table.alignments.getOrElse(c) { ColumnAlignment.Start }) {
                    ColumnAlignment.Start -> TextAlign.Start
                    ColumnAlignment.Center -> TextAlign.Center
                    ColumnAlignment.End -> TextAlign.End
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (header) Modifier.background(MaterialTheme.colorScheme.surfaceVariant) else Modifier)
                        .border(0.5.dp, outline)
                        .padding(8.dp),
                ) {
                    Text(
                        text = rememberInlineText(cells.getOrElse(c) { emptyList() }),
                        style = bodyStyle(),
                        fontWeight = if (header) FontWeight.Bold else null,
                        textAlign = align,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
    Column {
        TableRow(table.header, header = true)
        table.rows.forEach { TableRow(it, header = false) }
    }
}

@Composable
private fun PictureView(picture: Segment.Picture) {
    val context = LocalMarkdownContext.current
    val image = picture.image
    val bitmap by produceState<ImageBitmap?>(null, image.localPath) {
        value = image.localPath?.let { context.loadImage(it) }
    }
    val clickable = picture.link?.let { target -> Modifier.clickable { context.onLinkClick(target) } } ?: Modifier
    val loaded = bitmap
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = image.alt, modifier = clickable)
    } else {
        // Remote (never fetched) or undecodable image: show the alt text in a placeholder.
        val note = if (image.localPath == null) "remote image not loaded" else "image unavailable"
        Column(
            Modifier
                .then(clickable)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text("🖼  " + image.alt.ifBlank { "image" }, style = MaterialTheme.typography.bodyMedium)
            Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
