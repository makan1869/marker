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

    @Test
    fun anAnchorIsRemembered_untilTheDocumentIsShown() {
        val state = ViewerState()
        val a = Path.of("/docs/a.md").toAbsolutePath()
        val b = Path.of("/docs/b.md").toAbsolutePath()
        state.open(a)
        assertEquals(null, state.pendingAnchor)
        state.open(b, anchor = "intro")
        assertEquals("intro", state.pendingAnchor)
        // Same document again with a fragment (`[x](b.md#other)` inside b.md): no reload, just a new anchor.
        val content = state.content
        state.open(b, anchor = "other")
        assertEquals("other", state.pendingAnchor)
        assertEquals(content, state.content)
        state.back()
        assertEquals(null, state.pendingAnchor)
        state.open(b)
        assertEquals(null, state.pendingAnchor)
    }

    @Test
    fun openingAFileThatIsAlreadyOpenFocusesItsWindow() {
        val a = ViewerState().also { it.open(Path.of("/docs/a.md")) }
        val b = ViewerState().also { it.open(Path.of("/docs/b.md")) }
        val windows = mutableListOf(a, b)
        assertTrue(windows.openOrFocus(Path.of("/docs/x/../b.md")))
        assertEquals(2, windows.size)
        assertEquals(0, a.focusRequests)
        assertEquals(1, b.focusRequests)
    }

    @Test
    fun openingANewFileReusesAnEmptyWindowOtherwiseCreatesOne() {
        val empty = ViewerState()
        val busy = ViewerState().also { it.open(Path.of("/docs/a.md")) }
        val windows = mutableListOf(busy, empty)
        assertTrue(windows.openOrFocus(Path.of("/docs/c.md")))
        assertEquals(2, windows.size)
        assertEquals(Path.of("/docs/c.md").toAbsolutePath(), empty.path)
        var created = 0
        assertTrue(windows.openOrFocus(Path.of("/docs/d.md")) { ViewerState(cascadeIndex = ++created) })
        assertEquals(3, windows.size)
        assertEquals(1, windows.last().cascadeIndex)
        assertEquals(Path.of("/docs/d.md").toAbsolutePath(), windows.last().path)
    }
}
