package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderContinuityTest {
    private val pkg = BOOKLIVE_PACKAGES.first()
    private val screen = Box(0, 0, 240, 360)
    private val page = PageSignature.sample(240, 360) { _, _ -> -1 }
    private val next = PageSignature.sample(240, 360) { _, _ -> 0xffaaaaaa.toInt() }
    private val black = PageSignature.sample(240, 360) { _, _ -> 0xff000000.toInt() }

    @Test fun automaticStartRequiresConfirmedActivityAndLeavesTheShelfAndOtherAppsAlone() {
        val reader = ReaderContinuity(pkg, setOf("Launcher", "Shelf"), null)
        assertFalse(reader.isReader(pkg, "Reader"))
        assertTrue(reader.canOfferConfirmation(pkg, "Reader"))
        reader.confirmManually("Reader")
        reader.enter()
        assertTrue(reader.verifiedManualActivity("Reader"))
        assertFalse(reader.verifiedManualActivity("Reader"))
        reader.pause()
        assertTrue(reader.isReader(pkg, "Reader"))
        assertFalse(reader.isReader(pkg, "Shelf"))
        assertFalse(reader.canOfferConfirmation(pkg, "Menu"))
        assertTrue(reader.canOfferConfirmation(pkg, "OtherReader", userRequested = true))
        assertFalse(reader.canOfferConfirmation("another.app", "OtherReader", userRequested = true))
        assertFalse(reader.isReader(pkg, "OtherReader"))
        assertFalse(reader.isReader("another.app", "Reader"))
        assertFalse(reader.isReader(pkg, null))
        assertTrue(ReaderContinuity(pkg, setOf("Shelf"), "Reader").isReader(pkg, "Reader"))
    }

    @Test fun aScreenSharedWithTheLauncherStaysManualAfterLeavingOrLocking() {
        val reader = ReaderContinuity(pkg, setOf("Launcher", "Shelf"), "Shelf")
        assertFalse(reader.isReader(pkg, "Shelf"))
        reader.confirmManually("Shelf")
        assertTrue(reader.isReader(pkg, "Shelf"))
        assertFalse(reader.verifiedManualActivity("Shelf"))
        reader.pause()
        assertFalse(reader.isReader(pkg, "Shelf"))
        assertTrue(reader.canOfferConfirmation(pkg, "Shelf"))
    }

    @Test fun pauseInvalidatesDelayedWorkWithoutRestartingAnExplicitlyReleasedMode() {
        val reader = ReaderContinuity(pkg, setOf("Shelf"), "Reader")
        val mode = ZoomModeRevision()
        val beforeLeaving = mode.enable()
        reader.enter()
        reader.pause()
        mode.refresh()
        assertFalse(mode.accepts(beforeLeaving))
        assertTrue(mode.active)
        assertTrue(reader.isReader(pkg, "Reader"))
        mode.disable()
        reader.pause()
        assertFalse(mode.active)
        assertFalse(mode.accepts(mode.token))
    }

    @Test fun initialFailureThenSamePageRecoveryAndVerifiedEmptyPageDoNotLoop() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        assertFalse(recovery.needsRecognition(follow, null))
        assertFalse(recovery.failed(null))
        assertFalse(recovery.needsRecognition(follow, black))
        assertTrue(recovery.needsRecognition(follow, page))
        follow.submitted(page)
        recovery.reset()
        assertFalse(recovery.needsRecognition(follow, page))
        assertTrue(recovery.needsRecognition(follow, next))
    }

    @Test fun discardedCandidatesRecoverWhenPageReturnsDuringEitherStabilityFrame() {
        for (firstFrame in listOf(page, next)) {
            val follow = PageFollow().apply { submitted(page) }
            val recovery = RecognitionRecovery()
            assertFalse(recovery.needsRecognition(follow, page))
            assertTrue(recovery.needsRecognition(follow, next))
            recovery.candidatesDiscarded(hadCandidates = true)
            assertTrue(recovery.needsRecognition(follow, firstFrame))
            assertEquals(firstFrame == page, recovery.ready(follow, firstFrame, page))

            // A B-to-A mismatch defers inference, leaving A eligible at the next poll.
            assertTrue(recovery.needsRecognition(follow, page))
            assertTrue(recovery.ready(follow, page, page))
            follow.submitted(page)
            recovery.reset()
            assertFalse(recovery.needsRecognition(follow, page))
        }
    }

    @Test fun returningToAConfirmedEmptyPageDoesNotTriggerInference() {
        val follow = PageFollow().apply { submitted(page) }
        val recovery = RecognitionRecovery()
        assertTrue(recovery.needsRecognition(follow, next))
        recovery.candidatesDiscarded(hadCandidates = false)
        assertFalse(recovery.ready(follow, next, page))
        assertFalse(recovery.needsRecognition(follow, page))
    }

    @Test fun repeatedMissingFramesBackOffWithoutSpendingInferenceAttempts() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        assertEquals(listOf(1800L, 3600L, 7200L, 7200L), List(4) {
            assertFalse(recovery.failed(null))
            assertFalse(recovery.needsRecognition(follow, null))
            recovery.frameUnavailable(900)
        })
        assertTrue(recovery.ready(follow, page, page))
        recovery.frameAvailable()
        assertEquals(1800L, recovery.frameUnavailable(900))
        recovery.reset()
        assertEquals(1800L, recovery.frameUnavailable(900))
    }

    @Test fun selectionOrVerificationFailureCanRetryTheSamePageButIsBounded() {
        val follow = PageFollow().apply { submitted(page) }
        val recovery = RecognitionRecovery()
        assertFalse(recovery.needsRecognition(follow, page))
        recovery.invalidate()
        assertFalse(recovery.needsRecognition(follow, page, listOf(screen)))
        assertTrue(recovery.needsRecognition(follow, page))
        repeat(2) {
            assertFalse(recovery.failed(page))
            assertTrue(recovery.needsRecognition(follow, page))
        }
        assertTrue(recovery.failed(page))
        assertFalse(recovery.needsRecognition(follow, page))
        assertTrue(recovery.needsRecognition(follow, next))
        follow.reset()
        recovery.reset()
        assertTrue(recovery.needsRecognition(follow, page))
    }
}
