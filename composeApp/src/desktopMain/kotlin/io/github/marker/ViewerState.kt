package io.github.marker

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.file.Path

/** Which document is open, what is shown for it, and the navigation history between linked documents. */
class ViewerState {
    var path: Path? by mutableStateOf(null)
        private set
    var content: ViewerContent by mutableStateOf(ViewerContent.Empty)

    private val history = ArrayDeque<Path>()
    var canGoBack: Boolean by mutableStateOf(false)
        private set

    fun open(newPath: Path, recordHistory: Boolean = true) {
        val normalized = newPath.toAbsolutePath().normalize()
        if (normalized == path) return
        if (recordHistory) path?.let { history.addLast(it) }
        path = normalized
        canGoBack = history.isNotEmpty()
    }

    fun back() {
        val previous = history.removeLastOrNull() ?: return
        path = previous
        canGoBack = history.isNotEmpty()
    }
}
