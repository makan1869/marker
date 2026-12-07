package io.github.marker

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.file.Path

/** Scroll position of a document: first visible item and the offset into it. */
data class ScrollPosition(val index: Int, val offset: Int)

/**
 * Which document is open in a window, what is shown for it, the navigation history between linked
 * documents, and the scroll positions to restore when navigating back.
 */
class ViewerState {
    var path: Path? by mutableStateOf(null)
        private set
    var content: ViewerContent by mutableStateOf(ViewerContent.Empty)

    /** True while a (re)load is in flight; used for a progress hint on slow documents. */
    var loading: Boolean by mutableStateOf(false)

    val snackbar = SnackbarHostState()

    private val history = ArrayDeque<Path>()
    private val scrollPositions = HashMap<Path, ScrollPosition>()
    var canGoBack: Boolean by mutableStateOf(false)
        private set

    /** Opens [newPath]; returns false if it cannot be turned into a normalized absolute path. */
    fun open(newPath: Path, recordHistory: Boolean = true): Boolean {
        val normalized = try {
            newPath.toAbsolutePath().normalize()
        } catch (e: Exception) {
            return false // e.g. InvalidPathException / IOError
        }
        if (normalized == path) return true
        if (recordHistory) path?.let { history.addLast(it) }
        show(normalized)
        canGoBack = history.isNotEmpty()
        return true
    }

    fun back() {
        val previous = history.removeLastOrNull() ?: return
        show(previous)
        canGoBack = history.isNotEmpty()
    }

    /** Switches documents immediately: the old document must not stay on screen under the new title. */
    private fun show(newPath: Path) {
        path = newPath
        content = ViewerContent.Loading(newPath)
    }

    fun saveScroll(of: Path, state: LazyListState) {
        scrollPositions[of] = ScrollPosition(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
    }

    /** A list state for [of], restored to where the user left that document (if they did). */
    fun listStateFor(of: Path?): LazyListState {
        val saved = of?.let(scrollPositions::get) ?: return LazyListState()
        return LazyListState(saved.index, saved.offset)
    }
}
