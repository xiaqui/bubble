package com.xiaqui.bubble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionIndicatorTest {
    @Test fun nonemptyResultKeepsPendingUntilSelectorsAreLaidOut() {
        val indicator = RecognitionIndicator()
        assertFalse(indicator.pending)
        indicator.waiting()
        indicator.verifiedResult(empty = false)
        indicator.unchangedPage()
        assertTrue(indicator.pending)
        indicator.selectorsLaidOut()
        assertFalse(indicator.pending)
        indicator.waiting()
        assertTrue(indicator.pending)
    }

    @Test fun verifiedEmptyResultSettlesAndSurvivesAReadFailureWithoutNewInference() {
        val indicator = RecognitionIndicator()
        val recovery = RecognitionRecovery()
        val follow = PageFollow()
        val page = PageSignature.sample(240, 360) { _, _ -> -1 }

        indicator.waiting()
        follow.submitted(page)
        indicator.verifiedResult(empty = true)
        assertFalse(indicator.pending)
        indicator.waiting()
        assertTrue(indicator.pending)
        assertTrue(follow.samePage(page, emptyList()))
        assertFalse(recovery.needsRecognition(follow, page))
        indicator.unchangedPage()
        assertFalse(indicator.pending)
    }

    @Test fun retriesPulseUntilTheExistingBudgetIsExhaustedAndNewWorkResumes() {
        val indicator = RecognitionIndicator()
        val recovery = RecognitionRecovery()
        val page = PageSignature.sample(240, 360) { _, _ -> -1 }
        indicator.failed(recovery.failed(null))
        assertTrue(indicator.pending)
        repeat(2) {
            indicator.failed(recovery.failed(page))
            assertTrue(indicator.pending)
        }
        indicator.failed(recovery.failed(page))
        assertFalse(indicator.pending)
        indicator.waiting()
        assertTrue(indicator.pending)
        indicator.verifiedResult(empty = false)
        indicator.selectorsLaidOut()
        assertFalse(indicator.pending)
    }

    @Test fun resetAndGenerationChangeRejectLateCompletionDuringNewWork() {
        val zoom = ZoomModeRevision()
        val indicator = RecognitionIndicator()
        val old = zoom.enable(ReadingMode.SELECT_BUBBLE)
        indicator.waiting()

        zoom.disable()
        indicator.reset()
        assertFalse(indicator.pending)
        val resumed = zoom.enable(ReadingMode.SELECT_BUBBLE)
        indicator.waiting()
        if (zoom.accepts(old)) indicator.selectorsLaidOut()
        assertTrue(indicator.pending)
        assertTrue(zoom.accepts(resumed))
        indicator.selectorsLaidOut()
        assertFalse(indicator.pending)
    }
}
