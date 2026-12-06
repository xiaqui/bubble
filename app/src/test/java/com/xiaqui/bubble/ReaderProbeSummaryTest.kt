package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderProbeSummaryTest {
    private val area = Box(0, 24, 480, 752)
    private val pkg = "jp.booklive.reader"
    private val reader = "jp.booklive.reader.PageScrollView"
    private val left = setOf(ReaderDirection.LEFT)

    @Test fun standardClassHorizontalOperationsAreReportedWithoutEnablingAnAction() {
        val summary = ReaderProbeSummary(area)
        repeat(2) {
            summary.record(pkg, "android.widget.HorizontalScrollView", area, listOf(16908345), left)
        }
        val result = summary.result(true)
        assertEquals(ProbeReason.CLASS, result.reason)
        assertEquals(2, result.groups.values.single())
        assertTrue(result.groups.keys.single().type.contains("HorizontalScrollView (標準)"))
        assertNull(result.candidate)
    }

    @Test fun forwardBackwardAndClickAreReportedButNeverBecomeTrialCandidates() {
        val summary = ReaderProbeSummary(area)
        summary.record(pkg, reader, area, listOf(4096, 8192, 16, 16, 999), emptySet())
        val result = summary.result(true)
        assertEquals(ProbeReason.NO_HORIZONTAL, result.reason)
        assertEquals(setOf(4096, 8192, 16), result.groups.keys.map { it.action }.toSet())
        assertTrue(result.groups.values.all { it == 1 })
        assertNull(result.candidate)
    }

    @Test fun emptyCompletedAndIncompleteScansAreDistinct() {
        val summary = ReaderProbeSummary(area)
        assertEquals(ProbeReason.NO_ACTIONS, summary.result(true).reason)
        assertEquals(ProbeReason.INCOMPLETE, summary.result(false).reason)
        summary.record(pkg, reader, area, listOf(16908345), left)
        val incomplete = summary.result(false)
        assertEquals(ProbeReason.INCOMPLETE, incomplete.reason)
        assertEquals(1, incomplete.groups.values.single())
        assertNull(incomplete.candidate)
        assertEquals(ProbeReason.UNIQUE, summary.result(true).reason)
    }

    @Test fun distinguishesSmallReaderViewFromMultipleCandidates() {
        val summary = ReaderProbeSummary(area)
        summary.record(pkg, reader, Box(0, 24, 100, 152), listOf(16908345), left)
        assertEquals(ProbeReason.AREA, summary.result(true).reason)
        repeat(2) { summary.record(pkg, reader, area, listOf(16908345), left) }
        assertEquals(ProbeReason.MULTIPLE, summary.result(true).reason)
        assertNull(summary.result(true).candidate)
    }

    @Test fun invalidClassMetadataAndUnknownOperationIdsAreNotShown() {
        val summary = ReaderProbeSummary(area)
        summary.record(pkg, "free text, not a class", area, listOf(16, 12345), emptySet())
        val group = summary.result(true).groups.keys.single()
        assertEquals(16, group.action)
        assertEquals("不明 (独自・不明)", group.type)
    }

    @Test fun limitedDisplayRetainsReaderScrollEvidenceAheadOfClickTargets() {
        val summary = ReaderProbeSummary(area)
        repeat(20) { summary.record(pkg, "Button$it", area, listOf(16), emptySet()) }
        summary.record(pkg, "android.widget.HorizontalScrollView", area, listOf(4096), emptySet())
        val result = summary.result(true)
        assertEquals(16, result.groups.size)
        assertEquals(4096, result.groups.keys.first().action)
        assertEquals(5, result.omitted)
    }

    @Test fun inspectionRequiresOptInAndAnAuthorizedCurrentWindowAndPage() {
        val page = PageSignature.sample(480, 800) { _, _ -> 0xffeeeeee.toInt() }
        val black = PageSignature.sample(480, 800) { _, _ -> 0xff000000.toInt() }
        val expected = ReaderWindow(pkg, "Reader", 1)
        val changed = ReaderWindow(pkg, "Reader", 1)
        val other = ReaderWindow("other.app", "Reader", 1)
        assertTrue(canInspectReaderProbe(true, expected, expected, page))
        assertFalse(canInspectReaderProbe(false, expected, expected, page))
        assertFalse(canInspectReaderProbe(true, expected, null, page))
        assertFalse(canInspectReaderProbe(true, expected, changed, page))
        assertFalse(canInspectReaderProbe(true, other, other, page))
        assertFalse(canInspectReaderProbe(true, expected, expected, black))
    }
}
