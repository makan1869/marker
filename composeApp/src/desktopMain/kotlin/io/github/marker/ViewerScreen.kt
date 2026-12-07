package io.github.marker

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.net.URI
import java.nio.file.Path

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ViewerScreen(
    content: ViewerContent,
    onOpenRequest: () -> Unit,
    onFileDropped: (Path) -> Unit,
    onLinkClick: (LinkTarget) -> Unit,
) {
    var dragging by remember { mutableStateOf(false) }
    val dropTarget = remember(onFileDropped) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragging = true }
            override fun onExited(event: DragAndDropEvent) { dragging = false }
            override fun onEnded(event: DragAndDropEvent) { dragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty()
                val path = files.firstNotNullOfOrNull { runCatching { Path.of(URI(it)) }.getOrNull() }
                path?.let(onFileDropped)
                return path != null
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .dragAndDropTarget(
                shouldStartDragAndDrop = { it.dragData() is DragData.FilesList },
                target = dropTarget,
            ),
    ) {
        when (content) {
            ViewerContent.Empty -> Message(
                title = "Open a Markdown file",
                detail = "Choose File › Open… or drop a .md file onto this window.",
                onOpenRequest = onOpenRequest,
            )
            is ViewerContent.Failed -> Message(
                title = "Couldn’t open ${content.path.fileName}",
                detail = content.message,
                onOpenRequest = onOpenRequest,
            )
            is ViewerContent.Loaded -> {
                // Keyed by file so the scroll position survives live reloads but not switching documents.
                val listState = remember(content.path) { LazyListState() }
                MarkdownView(
                    document = content.document,
                    onLinkClick = onLinkClick,
                    loadImage = ::loadLocalImage,
                    listState = listState,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (dragging) {
            Box(Modifier.fillMaxSize().padding(8.dp).border(3.dp, MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun Message(title: String, detail: String, onOpenRequest: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            detail,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onOpenRequest) { Text("Open…") }
    }
}
