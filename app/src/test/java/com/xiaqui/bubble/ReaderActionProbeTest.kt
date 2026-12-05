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

    @Test fun emptyOrMultipleNodesNeverSelectAnOperation() {
        val selection = ReaderActionSelection()
        val candidate = ReaderActionCandidate(view, area, left)
        assertNull(selection.unique)
        assertTrue(selection.add(candidate))
        assertEquals(candidate, selection.unique)
        assertFalse(selection.add(candidate))
        assertNull(selection.unique)
    }

    @Test fun explicitTrialCallsTheSelectedOperationOnlyOnceEvenOnRejection() {
        val target = ReaderWindow(pkg, "Reader", 1)
        val page = signature(0xffeeeeee.toInt())
        val candidate = ReaderActionCandidate(view, area, left)
        val trial = ReaderActionTrial(target, page, candidate)
        var calls = 0
        val rejected = trial.run(page, target, ReaderDirection.LEFT) { actual, direction ->
            assertEquals(candidate, actual)
            assertEquals(ReaderDirection.LEFT, direction)
            calls++
            false
        }
        assertEquals(false, rejected)
        assertNull(trial.run(page, target, ReaderDirection.LEFT) { _, _ -> error("Repeated operation") })
        assertEquals(1, calls)
    }

    @Test fun trialsWithChangedPageMissingPermissionWindowChangeOrWrongDirectionAreConsumed() {
        val target = ReaderWindow(pkg, "Reader", 1)
        val page = signature(0xffeeeeee.toInt())
        val candidate = ReaderActionCandidate(view, area, left)
        val invalid = listOf(
            Triple(signature(0xff666666.toInt()), target, ReaderDirection.LEFT),
            Triple(null, target, ReaderDirection.LEFT),
            Triple(page, null, ReaderDirection.LEFT),
            Triple(page, ReaderWindow(pkg, "Reader", 1), ReaderDirection.LEFT),
            Triple(page, target, ReaderDirection.RIGHT)
        )
        for ((current, window, direction) in invalid) {
            val trial = ReaderActionTrial(target, page, candidate)
            assertNull(trial.run(current, window, direction) { _, _ -> error("Invalid operation") })
            assertNull(trial.run(page, target, ReaderDirection.LEFT) { _, _ -> error("Stale operation") })
        }
    }

    private fun signature(color: Int): PageSignature = PageSignature.sample(480, 800) { _, _ -> color }
}
