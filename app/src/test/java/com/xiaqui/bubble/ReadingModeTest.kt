package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingModeTest {
    @Test fun preferencesRoundTripAndLegacyValuesDefaultToFullAuto() {
        for (mode in ReadingMode.entries) {
            assertEquals(mode, ReadingMode.fromPreference(mode.preference))
        }
        for (value in listOf(null, "", "unknown", "0", "FULL_AUTO")) {
            assertEquals(ReadingMode.FULL_AUTO, ReadingMode.fromPreference(value))
        }
    }

    @Test fun onlyNormalFullAutoReadingEnablesImageSwipes() {
        assertTrue(ReadingMode.FULL_AUTO.allowsImageSwipe(normalReading = true))
        assertFalse(ReadingMode.FULL_AUTO.allowsImageSwipe(normalReading = false))
        assertFalse(ReadingMode.SELECT_BUBBLE.allowsImageSwipe(normalReading = true))
        assertFalse(ReadingMode.SELECT_BUBBLE.allowsImageSwipe(normalReading = false))
    }

    @Test fun activationSnapshotsThePreferenceAndPauseDoesNotApplyAnEdit() {
        val zoom = ZoomModeRevision()
        val selectedToken = zoom.enable(ReadingMode.SELECT_BUBBLE)
        val updatedPreference = ReadingMode.fromPreference("full_auto")
        val returnedToken = zoom.refresh()
        assertFalse(zoom.accepts(selectedToken))
        assertTrue(zoom.accepts(returnedToken))
        assertEquals(ReadingMode.SELECT_BUBBLE, zoom.mode)
        assertFalse(zoom.mode.expandsOnRecognition)

        zoom.disable()
        assertFalse(zoom.accepts(returnedToken))
        assertEquals(ReadingMode.SELECT_BUBBLE, zoom.mode)
        val newToken = zoom.enable(updatedPreference)
        assertTrue(zoom.accepts(newToken))
        assertTrue(zoom.mode.expandsOnRecognition)
    }

    @Test fun selectedImageClosesAndControlsCannotSendAtTheLastCandidate() {
        val mode = ReadingMode.SELECT_BUBBLE
        val candidates = BubbleSelection(listOf(Bubble(Box(0, 0, 20, 20)), Bubble(Box(30, 0, 50, 20))))
        assertFalse(mode.expandsOnRecognition)
        assertTrue(candidates.select(1))
        assertTrue(mode.closesOnImageTap)
        assertFalse(mode.nextEnabled(candidates.hasNext))
        assertFalse(mode.allowsPageTurn)
        candidates.previous()
        assertTrue(mode.nextEnabled(candidates.hasNext))
        assertTrue(candidates.next())
        // Closing the image only dismisses the view, so the same candidates can be selected again.
        assertTrue(candidates.select(0))
    }

    @Test fun candidateOnlyModeSurvivesRecoveryPageUpdatesAndPause() {
        val zoom = ZoomModeRevision()
        val beforePause = zoom.enable(ReadingMode.SELECT_BUBBLE)
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        val page = PageSignature.sample(240, 360) { _, _ -> -1 }
        val nextPage = PageSignature.sample(240, 360) { _, _ -> 0xff888888.toInt() }

        assertFalse(recovery.failed(null))
        assertTrue(recovery.ready(follow, page, page))
        follow.submitted(page) // Confirmed zero detections.
        recovery.reset()
        assertFalse(recovery.needsRecognition(follow, page))
        assertTrue(recovery.ready(follow, nextPage, nextPage))
        assertFalse(zoom.mode.expandsOnRecognition)

        follow.reset()
        recovery.reset()
        val afterPause = zoom.refresh()
        assertFalse(zoom.accepts(beforePause))
        assertTrue(zoom.accepts(afterPause))
        assertTrue(recovery.ready(follow, nextPage, nextPage))
        assertFalse(zoom.mode.expandsOnRecognition)
    }

    @Test fun fullAutoKeepsTheLastCandidateActionAndThePageTurnGate() {
        val mode = ReadingMode.FULL_AUTO
        assertTrue(mode.expandsOnRecognition)
        assertFalse(mode.closesOnImageTap)
        assertTrue(mode.nextEnabled(hasNext = false))
        var sent = 0
        assertFalse(PageTurnAttempt().complete(true, targetValid = false) { sent++ })
        assertFalse(PageTurnAttempt().complete(false, mode.allowsPageTurn) { sent++ })
        assertTrue(PageTurnAttempt().complete(true, mode.allowsPageTurn) { sent++ })
        assertEquals(1, sent)
    }
}
