package io.github.marker

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.GraphicsEnvironment
import java.awt.Taskbar
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Path
import javax.imageio.ImageIO

private val isMac = System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)

private fun shortcut(key: Key) = KeyShortcut(key, meta = isMac, ctrl = !isMac)

private const val MIN_ZOOM = 0.5f
private const val MAX_ZOOM = 3f
private const val ZOOM_STEP = 1.1f

/** New windows are offset by [CASCADE_OFFSET_DP] per step, wrapping after [CASCADE_STEPS] windows. */
private const val CASCADE_STEPS = 8
private const val CASCADE_OFFSET_DP = 28

/**
 * With `-Dmarker.smoke=true` (used by scripts/smoke_test.sh) prints one line to stderr once a document has been
 * parsed, so the smoke test can tell "shown" from "silently stuck or failed".
 */
private fun reportForSmokeTest(
    path: Path,
    content: ViewerContent,
) {
    if (System.getProperty("marker.smoke") != "true") return
    when (content) {
        is ViewerContent.Loaded -> System.err.println("Marker: loaded ${path.fileName} (${content.document.blocks.size} blocks)")
        is ViewerContent.Failed -> System.err.println("Marker: failed ${path.fileName}: ${content.message}")
        else -> Unit
    }
}

/**
 * True for Cmd/Ctrl + "+" typed the usual way (Shift + "=") or on the numeric keypad. Plain Cmd/Ctrl + "="
 * is the menu shortcut.
 */
internal fun isZoomInKey(
    key: Key,
    shift: Boolean,
): Boolean = key == Key.Plus || key == Key.NumPadAdd || (key == Key.Equals && shift)

fun main(args: Array<String>) {
    // Must be set before AWT starts: follow the system light/dark appearance for the title bar and menus.
    System.setProperty("apple.awt.application.appearance", "system")
    System.setProperty("apple.awt.application.name", "Marker")

    // Files requested before/while the UI runs: command line, Finder "open with", double-click.
    val openRequests = Channel<Path>(Channel.UNLIMITED)
    for (arg in args) runCatching { Path.of(arg) }.getOrNull()?.let { openRequests.trySend(it) }
    registerOpenFileHandler { openRequests.trySend(it) }
    setDockIcon()

    application {
        // One window per document opened from outside (Finder, command line); links and the Open dialog
        // navigate inside the window they were used in. An untouched empty window is reused.
        val windows = remember { mutableStateListOf(ViewerState()) }
        val openedWindows = remember { intArrayOf(1) }

        LaunchedEffect(Unit) {
            for (requested in openRequests) {
                val opened =
                    windows.openOrFocus(requested) {
                        ViewerState(cascadeIndex = openedWindows[0]++ % CASCADE_STEPS)
                    }
                if (!opened) {
                    val message = "Couldn’t open ${requested.toString().printable()}"
                    val host = windows.lastOrNull()
                    if (host != null) launch { host.snackbar.showSnackbar(message) } else System.err.println(message)
                }
            }
        }

        for (state in windows.toList()) {
            key(state) {
                ViewerWindow(state, onClose = {
                    windows.remove(state)
                    if (windows.isEmpty()) exitApplication()
                })
            }
        }
    }
}

@Composable
private fun ApplicationScope.ViewerWindow(
    state: ViewerState,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableStateOf(1f) }
    val zoomIn = { zoom = (zoom * ZOOM_STEP).coerceAtMost(MAX_ZOOM) }

    // Load the current file and reload it whenever it changes on disk. Restarted (and the old watch and any
    // parse in progress cancelled) when another file is opened; cancelled with the window.
    val current = state.path
    LaunchedEffect(current) {
        if (current != null) {
            watchFile(current) {
                state.loading = true
                try {
                    val loaded = loadMarkdownWithRetry(current)
                    state.content = loaded
                    reportForSmokeTest(current, loaded)
                } finally {
                    state.loading = false
                }
            }
        }
    }

    // The scroll position survives reloads and transient failures (same list state), and is restored when
    // coming back to a document with Back.
    val listState = remember(current) { state.listStateFor(current) }
    DisposableEffect(current) {
        onDispose { current?.let { state.saveScroll(it, listState) } }
    }

    // `other.md#heading` links: scroll to the heading once the new document has loaded.
    val content = state.content
    LaunchedEffect(content, state.pendingAnchor) {
        val anchor = state.pendingAnchor
        if (anchor != null && content is ViewerContent.Loaded) {
            state.pendingAnchor = null
            scrollToAnchor(content.document, anchor, listState)
        }
    }

    val onLinkClick: (LinkTarget) -> Unit =
        remember(state) {
            { target ->
                when (target) {
                    is LinkTarget.External -> {
                        scope.launch {
                            val opened = withContext(Dispatchers.IO) { openExternal(target.url) }
                            if (!opened) state.snackbar.showSnackbar("Couldn’t open ${target.url}")
                        }
                    }

                    is LinkTarget.Document -> {
                        scope.launch {
                            val path = runCatching { Path.of(target.path) }.getOrNull()
                            if (path == null ||
                                !state.open(path, anchor = target.fragment)
                            ) {
                                state.snackbar.showSnackbar("Couldn’t open ${target.path.printable()}")
                            }
                        }
                    }

                    is LinkTarget.Anchor, LinkTarget.Blocked -> {
                        Unit
                    } // anchors are handled by the markdown view
                }
            }
        }

    Window(
        onCloseRequest = onClose,
        title = current?.fileName?.toString() ?: "Marker",
        // macOS shows no window icons (the Dock icon comes from the bundle or setDockIcon), so skip the decode there.
        icon = if (isMac) null else remember { appIcon?.toPainter() },
        state =
            rememberWindowState(
                position =
                    if (state.cascadeIndex == 0) {
                        WindowPosition.PlatformDefault
                    } else {
                        WindowPosition((80 + CASCADE_OFFSET_DP * state.cascadeIndex).dp, (80 + CASCADE_OFFSET_DP * state.cascadeIndex).dp)
                    },
                size = DpSize(1000.dp, 800.dp),
            ),
        onKeyEvent = { event: KeyEvent ->
            val modifier = if (isMac) event.isMetaPressed else event.isCtrlPressed
            if (event.type == KeyEventType.KeyDown && modifier && isZoomInKey(event.key, event.isShiftPressed)) {
                zoomIn()
                true
            } else {
                false
            }
        },
    ) {
        // Bring this window to the front when its file is opened again from outside.
        LaunchedEffect(state.focusRequests) {
            if (state.focusRequests > 0) {
                if (window.extendedState and java.awt.Frame.ICONIFIED != 0) window.extendedState = java.awt.Frame.NORMAL
                window.toFront()
                window.requestFocus()
            }
        }
        val openDialog: () -> Unit = {
            val chosen = chooseFile(window)
            if (chosen != null && !state.open(chosen)) {
                scope.launch { state.snackbar.showSnackbar("Couldn’t open ${chosen.toString().printable()}") }
            }
        }
        MenuBar {
            Menu("File") {
                Item("Open…", shortcut = shortcut(Key.O), onClick = openDialog)
                Item("Back", shortcut = shortcut(Key.LeftBracket), enabled = state.canGoBack, onClick = state::back)
            }
            Menu("View") {
                Item("Zoom In", shortcut = shortcut(Key.Equals), onClick = zoomIn)
                Item("Zoom Out", shortcut = shortcut(Key.Minus)) { zoom = (zoom / ZOOM_STEP).coerceAtLeast(MIN_ZOOM) }
                Item("Actual Size", shortcut = shortcut(Key.Zero)) { zoom = 1f }
            }
        }

        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * zoom)) {
            MarkerTheme {
                ViewerScreen(
                    content = state.content,
                    listState = listState,
                    snackbar = state.snackbar,
                    onOpenRequest = openDialog,
                    onFileDropped = { state.open(it) },
                    onLinkClick = onLinkClick,
                    reloading = state.loading,
                )
            }
        }
    }
}

/** Replaces control characters (which can occur in hostile link targets) so the text is safe to show. */
private fun String.printable(): String = map { if (it.code < 0x20 || it.code == 0x7F) '�' else it }.joinToString("")

/** Shows the native open dialog and returns the chosen file, or null if cancelled. */
private fun chooseFile(parent: java.awt.Frame): Path? {
    val dialog = FileDialog(parent, "Open Markdown File", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.lowercase().let { it.endsWith(".md") || it.endsWith(".markdown") } }
    dialog.isVisible = true // blocks until closed
    val name = dialog.file ?: return null
    return runCatching { Path.of(dialog.directory.orEmpty(), name) }.getOrNull()
}

/** Handles the macOS "open document" event (Finder double-click, drop on the Dock icon); every file is opened. */
private fun registerOpenFileHandler(onOpen: (Path) -> Unit) {
    if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_OPEN_FILE)) {
        desktop.setOpenFileHandler { event ->
            for (file: File in event.files) runCatching { file.toPath() }.getOrNull()?.let(onOpen)
        }
    }
}

/** The app logo (generated by scripts/generate_icon.sh); null if the resource is missing or unreadable. */
private val appIcon: BufferedImage? by lazy {
    runCatching { ViewerState::class.java.getResourceAsStream("/marker-icon.png")?.use(ImageIO::read) }.getOrNull()
}

/**
 * Shows the logo in the Dock for `./gradlew run`. The packaged app (jpackage sets `jpackage.app-path`) already gets
 * the sharper .icns from its bundle.
 */
private fun setDockIcon() {
    if (System.getProperty("jpackage.app-path") != null || GraphicsEnvironment.isHeadless()) return
    val icon = appIcon ?: return
    runCatching {
        if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
            Taskbar.getTaskbar().iconImage = icon
        }
    }
}
