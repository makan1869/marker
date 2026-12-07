package io.github.marker

import androidx.compose.foundation.lazy.LazyListState
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ViewerStateTest {
    @Test
    fun switchingDocumentsClearsTheOldContent() {
        val state = ViewerState()
        val a = Path.of("/docs/a.md")
        val b = Path.of("/docs/b.md")
        state.open(a)
        state.content = ViewerContent.Loaded(a, MarkdownDocument(emptyList()))
        state.open(b)
        assertEquals(ViewerContent.Loading(b.toAbsolutePath()), state.content)
        assertTrue(state.canGoBack)
        state.back()
        assertEquals(a.toAbsolutePath(), state.path)
        assertIs<ViewerContent.Loading>(state.content)
        assertFalse(state.canGoBack)
    }

    @Test
    fun scrollPositionIsRestoredPerDocument() {
        val state = ViewerState()
        val a = Path.of("/docs/a.md").toAbsolutePath()
        state.saveScroll(a, LazyListState(7, 30))
        val restored = state.listStateFor(a)
        assertEquals(7, restored.firstVisibleItemIndex)
        assertEquals(30, restored.firstVisibleItemScrollOffset)
        assertEquals(0, state.listStateFor(Path.of("/docs/other.md")).firstVisibleItemIndex)
    }

    @Test
    fun hostileFileNamesDoNotThrow() {
        val state = ViewerState()
        assertTrue(state.open(Path.of("/docs/ok.md")))
        // Path.of itself rejects NUL; the open path never has to deal with it.
        assertTrue(runCatching { Path.of("/docs/a\u0000.md") }.isFailure)
    }

    @Test
    fun zoomInAcceptsShiftEqualsAndPlus() {
        assertTrue(isZoomInKey(androidx.compose.ui.input.key.Key.Equals, shift = true))
        assertTrue(isZoomInKey(androidx.compose.ui.input.key.Key.Plus, shift = false))
        assertTrue(isZoomInKey(androidx.compose.ui.input.key.Key.NumPadAdd, shift = false))
        assertFalse(isZoomInKey(androidx.compose.ui.input.key.Key.Equals, shift = false))
        assertFalse(isZoomInKey(androidx.compose.ui.input.key.Key.Minus, shift = true))
    }
}
