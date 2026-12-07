package io.github.marker

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.GraphicsEnvironment
import java.nio.file.Path

private val isMac = System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)

private fun shortcut(key: Key) = KeyShortcut(key, meta = isMac, ctrl = !isMac)

private const val MIN_ZOOM = 0.5f
private const val MAX_ZOOM = 3f
private const val ZOOM_STEP = 1.1f

fun main(args: Array<String>) {
    // Files requested before/while the UI runs: command line, Finder "open with", double-click.
    val openRequests = Channel<Path>(Channel.UNLIMITED)
    args.firstOrNull()?.let { runCatching { Path.of(it) }.getOrNull() }?.let { openRequests.trySend(it) }
    registerOpenFileHandler { openRequests.trySend(it) }

    application {
        val state = remember { ViewerState() }
        val scope = rememberCoroutineScope()
        var zoom by remember { mutableStateOf(1f) }

        LaunchedEffect(Unit) {
            for (requested in openRequests) state.open(requested)
        }

        // Load the current file and reload it whenever it changes on disk. Restarted (and the old watch
        // cancelled) when another file is opened; cancelled with the window.
        val current = state.path
        LaunchedEffect(current) {
            if (current != null) watchFile(current) { state.content = loadMarkdown(current) }
        }

        val onLinkClick: (LinkTarget) -> Unit = remember {
            { target ->
                when (target) {
                    is LinkTarget.External -> scope.launch(Dispatchers.IO) { openExternal(target.url) }
                    is LinkTarget.Document -> state.open(Path.of(target.path))
                    LinkTarget.Blocked -> Unit
                }
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = current?.fileName?.toString() ?: "Marker",
            state = rememberWindowState(size = DpSize(1000.dp, 800.dp)),
        ) {
            val openDialog: () -> Unit = {
                val chosen = chooseFile(window)
                if (chosen != null) state.open(chosen)
            }
            MenuBar {
                Menu("File") {
                    Item("Open…", shortcut = shortcut(Key.O), onClick = openDialog)
                    Item("Back", shortcut = shortcut(Key.LeftBracket), enabled = state.canGoBack, onClick = state::back)
                }
                Menu("View") {
                    Item("Zoom In", shortcut = shortcut(Key.Equals)) { zoom = (zoom * ZOOM_STEP).coerceAtMost(MAX_ZOOM) }
                    Item("Zoom Out", shortcut = shortcut(Key.Minus)) { zoom = (zoom / ZOOM_STEP).coerceAtLeast(MIN_ZOOM) }
                    Item("Actual Size", shortcut = shortcut(Key.Zero)) { zoom = 1f }
                }
            }

            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * zoom)) {
                MarkerTheme {
                    ViewerScreen(
                        content = state.content,
                        onOpenRequest = openDialog,
                        onFileDropped = { state.open(it) },
                        onLinkClick = onLinkClick,
                    )
                }
            }
        }
    }
}

/** Shows the native open dialog and returns the chosen file, or null if cancelled. */
private fun chooseFile(parent: java.awt.Frame): Path? {
    val dialog = FileDialog(parent, "Open Markdown File", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.lowercase().let { it.endsWith(".md") || it.endsWith(".markdown") } }
    dialog.isVisible = true // blocks until closed
    val name = dialog.file ?: return null
    return Path.of(dialog.directory.orEmpty(), name)
}

/** Handles the macOS "open document" event (Finder double-click, drop on the Dock icon). */
private fun registerOpenFileHandler(onOpen: (Path) -> Unit) {
    if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_OPEN_FILE)) {
        desktop.setOpenFileHandler { event -> event.files.firstOrNull()?.let { onOpen(it.toPath()) } }
    }
}
