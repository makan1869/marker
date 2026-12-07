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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Result of loading a local image: pixels, or a short reason shown in the placeholder. */
sealed interface ImageResult {
    data class Loaded(
        val bitmap: ImageBitmap,
    ) : ImageResult

    data class Unavailable(
        val reason: String,
    ) : ImageResult
}

/**
 * The link description shown in the status line, reported through [report]. [clear] only takes effect while the
 * status still shows the description it is called for, so a pointer handler that is torn down (or sees the
 * pointer leave) late cannot wipe the description of the link the pointer has meanwhile moved onto.
 */
internal class HoverStatus(
    private val report: (String?) -> Unit,
) {
    private var shown: String? = null

    fun set(description: String?) {
        shown = description
        report(description)
    }

    fun clear(description: String?) {
        if (description != null && shown == description) set(null)
    }
}

@Immutable
private class MarkdownContext(
    val onLinkClick: (LinkTarget) -> Unit,
    reportHover: (String?) -> Unit,
    val loadImage: suspend (path: String) -> ImageResult,
    val imageVersion: suspend (path: String) -> Any?,
    val imageRefreshMillis: Long,
) {
    private val hover = HoverStatus(reportHover)

    fun onLinkHover(description: String?) = hover.set(description)

    fun clearHover(description: String?) = hover.clear(description)
}

private val LocalMarkdownContext = compositionLocalOf<MarkdownContext> { error("No MarkdownContext") }

private val ContentMaxWidth = 860.dp

/** How often a visible image is re-checked on disk so edits show up without reloading the document. */
private const val IMAGE_REFRESH_MILLIS = 1500L

/** What to show for a link: the real target, as in a browser's status line. Null for inert links. */
fun linkDescription(target: LinkTarget): String? =
    when (target) {
        is LinkTarget.External -> target.url
        is LinkTarget.Document -> target.path + (target.fragment?.let { "#$it" } ?: "")
        is LinkTarget.Anchor -> "#" + target.slug
        LinkTarget.Blocked -> null
    }

/**
 * Scrolls [listState] to the top-level block holding the heading with [slug]. Returns false (and does
 * nothing) for unknown anchors.
 */
suspend fun scrollToAnchor(
    document: MarkdownDocument,
    slug: String,
    listState: LazyListState,
): Boolean {
    val index = document.anchors[slug.lowercase()]?.takeIf { it in document.blocks.indices } ?: return false
    listState.scrollToItem(index)
    return true
}

/**
 * Renders a [MarkdownDocument]. Text is selectable. [loadImage] is asked only for local files; remote
 * images are never requested. [imageVersion] is a cheap check (e.g. modification time and size) used to poll visible
 * images every [imageRefreshMillis]: [loadImage] is only called again when the returned value changes (a null
 * result means "unknown" and always reloads). [onLinkHover] receives the real target of the link under the pointer
 * (or null). `#anchor` links scroll to the matching heading and are not forwarded to [onLinkClick].
 */
@Composable
fun MarkdownView(
    document: MarkdownDocument,
    onLinkClick: (LinkTarget) -> Unit,
    loadImage: suspend (path: String) -> ImageResult,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onLinkHover: (String?) -> Unit = {},
    imageVersion: suspend (path: String) -> Any? = { null },
    imageRefreshMillis: Long = IMAGE_REFRESH_MILLIS,
) {
    val scope = rememberCoroutineScope()
    val currentDocument by rememberUpdatedState(document)
    val context =
        remember(onLinkClick, onLinkHover, loadImage, imageVersion, imageRefreshMillis, listState, scope) {
            MarkdownContext(
                onLinkClick = { target ->
                    if (target is LinkTarget.Anchor) {
                        scope.launch { scrollToAnchor(currentDocument, target.slug, listState) }
                    } else {
                        onLinkClick(target)
                    }
                },
                reportHover = onLinkHover,
                loadImage = loadImage,
                imageVersion = imageVersion,
                imageRefreshMillis = imageRefreshMillis,
            )
        }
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
                        BlockView(block, depth = 0, listLevel = 0)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockView(
    block: Block,
    depth: Int,
    listLevel: Int,
) {
    when (block) {
        is Block.Heading -> HeadingView(block)
        is Block.Paragraph -> ParagraphView(block.content)
        is Block.CodeBlock -> CodeBlockView(block.code)
        is Block.Html -> CodeBlockView(block.raw)
        is Block.BlockQuote -> BlockQuoteView(block, depth, listLevel)
        is Block.ListBlock -> ListView(block, depth, listLevel)
        is Block.Table -> TableView(block)
        Block.ThematicBreak -> HorizontalDivider(Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun BlocksColumn(
    blocks: List<Block>,
    depth: Int,
    listLevel: Int,
    spacing: Int = 10,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacing.dp)) {
        blocks.forEach { BlockView(it, depth, listLevel) }
    }
}

// ---- headings & paragraphs ------------------------------------------------------------------------

private val HeadingSizes = listOf(32.sp, 26.sp, 22.sp, 18.sp, 16.sp, 14.sp)

@Composable
private fun HeadingView(heading: Block.Heading) {
    val level = heading.level.coerceIn(1, 6)
    Column(Modifier.padding(top = if (level <= 2) 8.dp else 4.dp)) {
        MdText(
            text = rememberInlineText(heading.content),
            style =
                MaterialTheme.typography.headlineLarge.copy(
                    fontFamily = DocumentFontFamily,
                    fontSize = HeadingSizes[level - 1],
                    fontWeight = FontWeight.Bold,
                    lineHeight = 1.25.em,
                    color = if (level == 6) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                ),
        )
        if (level <= 2) {
            HorizontalDivider(Modifier.padding(top = 6.dp))
        }
    }
}

/** A run of paragraph content: either text or a block-level image (possibly wrapped in a link). */
private sealed interface Segment {
    data class Text(
        val inlines: List<Inline>,
    ) : Segment

    data class Picture(
        val image: Inline.Image,
        val link: LinkTarget?,
    ) : Segment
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

private fun pictureOf(inline: Inline): Segment.Picture? =
    when {
        inline is Inline.Image -> {
            Segment.Picture(inline, null)
        }

        inline is Inline.Link && inline.children.size == 1 && inline.children.single() is Inline.Image -> {
            Segment.Picture(inline.children.single() as Inline.Image, inline.target.takeIf { it != LinkTarget.Blocked })
        }

        else -> {
            null
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParagraphView(inlines: List<Inline>) {
    val segments = remember(inlines) { segmentsOf(inlines) }
    if (segments.none { it is Segment.Picture }) {
        MdText(rememberInlineText(inlines), style = bodyStyle())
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
                    is Segment.Text -> MdText(rememberInlineText(it.inlines), style = bodyStyle())
                    is Segment.Picture -> PictureView(it)
                }
            }
        }
    }
}

@Composable
private fun bodyStyle() = MaterialTheme.typography.bodyLarge.copy(fontFamily = DocumentFontFamily, lineHeight = 1.5.em)

/** Text that reports the link under the pointer (for the status line). */
@Composable
private fun MdText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val context = LocalMarkdownContext.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val hasLinks = remember(text) { text.getLinkAnnotations(0, text.length).isNotEmpty() }
    val hover =
        if (hasLinks) {
            Modifier.pointerInput(text, context) {
                var current: String? = null // what this text last reported

                fun show(description: String?) {
                    if (description != null) context.onLinkHover(description) else context.clearHover(current)
                    current = description
                }
                try {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            when (event.type) {
                                PointerEventType.Exit -> {
                                    show(null)
                                }

                                PointerEventType.Move, PointerEventType.Enter -> {
                                    show(layout?.let { linkAt(text, it, event.changes.first().position) })
                                }
                            }
                        }
                    }
                } finally {
                    show(null)
                }
            }
        } else {
            Modifier
        }
    Text(
        text = text,
        style = style,
        textAlign = textAlign,
        onTextLayout = { layout = it },
        modifier = modifier.then(hover),
    )
}

private fun linkAt(
    text: AnnotatedString,
    layout: TextLayoutResult,
    position: Offset,
): String? {
    if (text.isEmpty()) return null
    val offset = layout.getOffsetForPosition(position).coerceIn(0, text.length - 1)
    if (!layout.getBoundingBox(offset).contains(position)) return null
    return text
        .getLinkAnnotations(offset, offset + 1)
        .firstNotNullOfOrNull { (it.item as? LinkAnnotation.Clickable)?.tag }
}

/** Reports [description] while the pointer is over this element (used for linked images). */
private fun Modifier.hoverDescription(
    context: MarkdownContext,
    description: String?,
): Modifier =
    if (description == null) {
        this
    } else {
        pointerInput(description, context) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        when (awaitPointerEvent(PointerEventPass.Initial).type) {
                            PointerEventType.Enter -> context.onLinkHover(description)
                            PointerEventType.Exit -> context.clearHover(description)
                        }
                    }
                }
            } finally {
                context.clearHover(description)
            }
        }
    }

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
                is Inline.Text -> {
                    out.append(inline.text)
                }

                is Inline.Code -> {
                    styled(
                        SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em, background = codeBackground),
                    ) { out.append(inline.code) }
                }

                is Inline.Emphasis -> {
                    styled(SpanStyle(fontStyle = FontStyle.Italic)) { append(inline.children) }
                }

                is Inline.Strong -> {
                    styled(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline.children) }
                }

                is Inline.Strikethrough -> {
                    styled(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(inline.children) }
                }

                is Inline.Link -> {
                    link(inline)
                }

                // Images nested in running text are shown as their alt text.
                is Inline.Image -> {
                    styled(SpanStyle(fontStyle = FontStyle.Italic)) {
                        out.append("[" + inline.alt.ifBlank { "image" } + "]")
                    }
                }

                is Inline.FootnoteRef -> {
                    styled(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em)) {
                        out.append(inline.label)
                    }
                }

                Inline.HardBreak -> {
                    out.append('\n')
                }

                Inline.SoftBreak -> {
                    out.append(' ')
                }
            }
        }
    }

    private inline fun styled(
        style: SpanStyle,
        block: () -> Unit,
    ) {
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
                tag = linkDescription(link.target).orEmpty(),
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
private fun BlockQuoteView(
    quote: Block.BlockQuote,
    depth: Int,
    listLevel: Int,
) {
    if (depth >= MAX_RENDER_DEPTH) { // defensive; the parser already flattens deeper quotes
        BlocksColumn(quote.children, depth, listLevel)
        return
    }
    val barColor = MaterialTheme.colorScheme.outlineVariant
    // The bar is drawn behind the content: no intrinsic measurements, so nesting costs nothing extra.
    Box(
        Modifier
            .drawBehind {
                drawRoundRect(barColor, size = Size(4.dp.toPx(), size.height), cornerRadius = CornerRadius(2.dp.toPx()))
            }.padding(start = 16.dp, top = 2.dp, bottom = 2.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
            BlocksColumn(quote.children, depth + 1, listLevel)
        }
    }
}

private val Bullets = listOf("•", "◦", "▪")

@Composable
private fun ListView(
    list: Block.ListBlock,
    depth: Int,
    listLevel: Int,
) {
    if (depth >= MAX_RENDER_DEPTH) { // defensive; the parser already flattens deeper lists
        BlocksColumn(list.items.flatMap { it.blocks }, depth, listLevel)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        list.items.forEachIndexed { index, item ->
            Row {
                val marker =
                    when {
                        item.checked != null -> if (item.checked) "☑" else "☐"
                        list.ordered -> "${list.start + index}."
                        else -> Bullets[listLevel % Bullets.size]
                    }
                Text(
                    text = marker,
                    style = bodyStyle(),
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 28.dp).padding(end = 8.dp),
                )
                Box(Modifier.weight(1f)) { BlocksColumn(item.blocks, depth + 1, listLevel + 1, spacing = 6) }
            }
        }
    }
}

/** Lays out [content] as [columns] equally wide cells of equal height, without intrinsic measurements. */
@Composable
private fun EqualColumnsRow(
    columns: Int,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val columnWidth = if (columns > 0) width / columns else 0
        val placeables = measurables.map { it.measure(Constraints(minWidth = columnWidth, maxWidth = columnWidth)) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            placeables.forEachIndexed { i, placeable -> placeable.placeRelative(i * columnWidth, 0) }
        }
    }
}

@Composable
private fun TableView(table: Block.Table) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val headerBackground = MaterialTheme.colorScheme.surfaceVariant
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)

    @Composable
    fun TableRow(
        cells: List<List<Inline>>,
        header: Boolean,
    ) {
        // Backgrounds and cell borders are drawn from the row's final size, so every cell is as tall as the row.
        val decoration =
            Modifier.drawBehind {
                if (header) drawRect(headerBackground)
                val cellWidth = size.width / columns
                for (c in 0 until columns) {
                    drawRect(
                        outline,
                        topLeft = Offset(c * cellWidth, 0f),
                        size = Size(cellWidth, size.height),
                        style = Stroke(0.5.dp.toPx()),
                    )
                }
            }
        EqualColumnsRow(columns, decoration) {
            for (c in 0 until columns) {
                val align =
                    when (table.alignments.getOrElse(c) { ColumnAlignment.Start }) {
                        ColumnAlignment.Start -> TextAlign.Start
                        ColumnAlignment.Center -> TextAlign.Center
                        ColumnAlignment.End -> TextAlign.End
                    }
                MdText(
                    text = rememberInlineText(cells.getOrElse(c) { emptyList() }),
                    style = bodyStyle().let { if (header) it.copy(fontWeight = FontWeight.Bold) else it },
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                )
            }
        }
    }
    if (columns == 0) return
    Column {
        TableRow(table.header, header = true)
        table.rows.forEach { TableRow(it, header = false) }
    }
}

@Composable
private fun PictureView(picture: Segment.Picture) {
    val context = LocalMarkdownContext.current
    val image = picture.image
    // Re-checked periodically while visible, but only with a cheap version check (modification time and size):
    // nothing is loaded and no new state value is produced unless the file changed.
    val result by produceState<ImageResult?>(null, image.localPath, context) {
        val path = image.localPath ?: return@produceState
        var seen: Any? = context.imageVersion(path) // taken before loading, so a change in between is noticed
        value = context.loadImage(path)
        while (true) {
            delay(context.imageRefreshMillis)
            val version = context.imageVersion(path)
            if (version != null && version == seen) continue
            seen = version
            val latest = context.loadImage(path)
            if (latest != value) value = latest
        }
    }
    val description = picture.link?.let(::linkDescription)
    val clickable = picture.link?.let { target -> Modifier.clickable { context.onLinkClick(target) } } ?: Modifier
    val hover = Modifier.hoverDescription(context, description)
    val loaded = (result as? ImageResult.Loaded)?.bitmap
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = image.alt, modifier = clickable.then(hover))
    } else {
        // Remote (never fetched), still loading, or unusable image: show the alt text in a placeholder.
        val note =
            when {
                image.localPath == null -> "remote image not loaded"
                result is ImageResult.Unavailable -> (result as ImageResult.Unavailable).reason
                else -> "loading image"
            }
        Column(
            Modifier
                .then(clickable)
                .then(hover)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text("🖼  " + image.alt.ifBlank { "image" }, style = MaterialTheme.typography.bodyMedium)
            Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
