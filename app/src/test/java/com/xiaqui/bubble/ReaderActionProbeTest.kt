package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderActionProbeTest {
    private val area = Box(0, 24, 480, 752)
    private val reader = ReaderSurface(1, Box(0, 0, 480, 800), true)
    private val pkg = "jp.booklive.reader"
    private val view = "jp.booklive.reader.view.PageScrollView"
    private val left = setOf(ReaderDirection.LEFT)

    @Test fun onlyKnownFullReadingViewsWithDirectionAreCandidates() {
        assertEquals(ReaderActionCandidate(view, area, left), readerActionCandidate(pkg, view, area, area, left))
        assertNull(readerActionCandidate(pkg, "android.widget.HorizontalScrollView", area, area, left))
        assertNull(readerActionCandidate("other.app", view, area, area, left))
        assertNull(readerActionCandidate(pkg, view, Box(0, 24, 480, 120), area, left))
        assertNull(readerActionCandidate(pkg, view, area, area, emptySet()))
    }

    @Test fun requiresKnownFocusedFullWindowAndNoOverlappingWindowsAbove() {
        val overlap = ReaderSurface(2, Box(320, 40, 480, 160), false)
        val bars = ReaderSurface(3, Box(0, 0, 480, 24), false)
        assertTrue(isProbeWindowClear(1, area, listOf(bars, reader, overlap)))
        assertFalse(isProbeWindowClear(1, area, listOf(overlap, reader)))
        assertFalse(isProbeWindowClear(1, area, listOf(bars)))
        assertFalse(isProbeWindowClear(1, area, listOf(reader.copy(focusedApplication = false))))
        assertFalse(isProbeWindowClear(1, area, listOf(reader.copy(bounds = Box(0, 0, 240, 800)))))
    }
}
