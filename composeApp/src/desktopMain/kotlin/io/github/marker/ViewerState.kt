package io.github.marker

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.file.Path

/** Scroll position of a document: first visible item and the offset into it. */
data class ScrollPosition(
    val index: Int,
    val offset: Int,
)

/**
 * Which document is open in a window, what is shown for it, the navigation history between linked
 * documents, and the scroll positions to restore when navigating back.
 */
class ViewerState(
    /** 0 for the first window; later windows are offset by this many steps so they do not stack exactly. */
    val cascadeIndex: Int = 0,
) {
    var path: Path? by mutableStateOf(null)
        private set
    var content: ViewerContent by mutableStateOf(ViewerContent.Empty)

    /** True while a (re)load is in flight; used for a progress hint on slow documents. */
    var loading: Boolean by mutableStateOf(false)

    val snackbar = SnackbarHostState()

    /** Heading slug to scroll to once the document is shown (from a `file.md#heading` link); null if none. */
    var pendingAnchor: String? by mutableStateOf(null)

    /** Incremented to ask the window to come to the front (the file is already open here). */
    var focusRequests: Int by mutableStateOf(0)
        private set

    fun requestFocus() {
        focusRequests++
    }

    private val history = ArrayDeque<Path>()
    private val scrollPositions = HashMap<Path, ScrollPosition>()
    var canGoBack: Boolean by mutableStateOf(false)
        private set

    /**
     * Opens [newPath] (and scrolls to the heading [anchor] once it is shown, if given); returns false if it
     * cannot be turned into a normalized absolute path.
     */
    fun open(
        newPath: Path,
        recordHistory: Boolean = true,
        anchor: String? = null,
    ): Boolean {
        val normalized = normalizedPath(newPath) ?: return false
        if (normalized == path) {
            if (anchor != null) pendingAnchor = anchor
            return true
        }
        if (recordHistory) path?.let { history.addLast(it) }
        pendingAnchor = anchor
        show(normalized)
        canGoBack = history.isNotEmpty()
        return true
    }

    fun back() {
        val previous = history.removeLastOrNull() ?: return
        pendingAnchor = null
        show(previous)
        canGoBack = history.isNotEmpty()
    }

    /** Switches documents immediately: the old document must not stay on screen under the new title. */
    private fun show(newPath: Path) {
        path = newPath
        content = ViewerContent.Loading(newPath)
    }

    fun saveScroll(
        of: Path,
        state: LazyListState,
    ) {
        scrollPositions[of] = ScrollPosition(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
    }

    /** A list state for [of], restored to where the user left that document (if they did). */
    fun listStateFor(of: Path?): LazyListState {
        val saved = of?.let(scrollPositions::get) ?: return LazyListState()
        return LazyListState(saved.index, saved.offset)
    }
}

/** [path] as an absolute, normalized path, or null if it cannot be (e.g. an invalid path). */
internal fun normalizedPath(path: Path): Path? =
    try {
        path.toAbsolutePath().normalize()
    } catch (e: Exception) {
        null // e.g. InvalidPathException / IOError
    }

/**
 * Routes a request to open [requested] from outside the app (Finder, command line) to a window: a window that
 * already shows the file is brought to the front; otherwise an untouched empty window is reused, otherwise a new
 * window made by [create] is added. Returns false if the file cannot be opened at all.
 */
fun MutableList<ViewerState>.openOrFocus(
    requested: Path,
    create: () -> ViewerState = { ViewerState() },
): Boolean {
    val normalized = normalizedPath(requested) ?: return false
    firstOrNull { it.path == normalized }?.let {
        it.requestFocus()
        return true
    }
    val empty = firstOrNull { it.path == null }
    if (empty != null && empty.open(normalized)) {
        empty.requestFocus()
        return true
    }
    val fresh = create()
    if (!fresh.open(normalized)) return false
    add(fresh)
    return true
}
