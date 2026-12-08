package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFollowTest {
    private fun frame(color: Int) = PageSignature.sample(240, 360) { _, _ -> color }
    private val pageA = frame(0xffeeeeee.toInt())
    private val pageB = frame(0xff666666.toInt())
    private val pageC = frame(0xffbbbbbb.toInt())
    private val black = frame(0xff000000.toInt())

    private fun candidates() = BubbleSelection(List(3) { Bubble(Box(it, 0, it + 1, 1)) })

    @Test fun aSinglePersistentSampleCannotBeAdoptedAgainstTheOldBitmap() {
        val smallRevision = PageSignature.sample(240, 360) { x, y ->
            if (x == 8 && y == 32) 0xffcccccc.toInt() else 0xffeeeeee.toInt()
        }
        val follow = PageFollow()
        assertEquals(PageMatch.SAME, pageA.compare(smallRevision))
        assertEquals(PageMatch.CHANGED, pageA.compare(smallRevision, strict = true))
        assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageA, pageA))
        assertEquals(PageFollow.Adoption.REJECTED, follow.complete(null, pageA, smallRevision))
        assertEquals(PageFollow.Adoption.KEEP_ORIGINAL, follow.complete(null, smallRevision, smallRevision))
        assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageB, pageB))
    }

    @Test fun confirmedCandidatesSurviveAnUnavailableFrameAndAnUnstableDifferentPage() {
        for (unconfirmed in listOf(null, black, pageB)) {
            val follow = PageFollow()
            assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageA, pageA))
            val selection = candidates()
            val page = ReadingPage(pageA, selection)
            page.awaitFrame() // Leave the page at original size while checking.
            assertFalse(page.confirm(unconfirmed))
            assertTrue(page.awaitingFrame)
            assertTrue(page.confirm(pageA))
            assertFalse(page.awaitingFrame)
            assertFalse(follow.changed(pageA))
            val displayed = mutableListOf<Int>()
            DirectSelectionCheck(page, 2).inspect(pageA, showSelection = { displayed += selection.currentIndex },
                recheck = { error("unneeded capture") }, changed = { error("unneeded recognition") },
                unavailable = { error("unexpected recovery") })
            assertEquals(listOf(2), displayed)
        }
    }

    private inner class SelectionRecovery {
        var now = 0L
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        val held = ReadingPage(pageA, candidates()) { now }
        val opened = mutableListOf<Int>()
        var inferences = 0
        var firstCandidateOpenings = 0

        init { assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageA, pageA)) }

        fun tap(index: Int, first: PageSignature?, second: PageSignature?) {
            held.beginSelection(index, 8_000)
            val check = DirectSelectionCheck(held, index)
            for (frame in listOf(first, second)) {
                check.inspect(frame, showSelection = { error("unexpected direct selection") }, recheck = {},
                    changed = { held.awaitFrame() }, unavailable = { retry() })
            }
        }

        fun retry(failed: PageSignature? = null) {
            recovery.failed(failed, held)
            if (failed == null) now += recovery.frameUnavailable(900)
        }

        fun monitor(frame: PageSignature): Boolean {
            if (!follow.restore(held, frame)) return false
            resume()
            return true
        }

        private fun resume() {
            recovery.reset()
            if (held.applyPendingSelection()) opened += held.selection.currentIndex
        }

        fun stabilize(first: PageSignature, second: PageSignature?, observed: PageSignature?) {
            assertEquals(PageFollow.Preparation.READY, follow.prepare(held, first, null, recovery))
            if (second == null) {
                retry()
                return
            }
            when (follow.prepare(held, second, first, recovery)) {
                PageFollow.Preparation.UNSTABLE -> retry(first)
                PageFollow.Preparation.RESTORED -> resume()
                PageFollow.Preparation.READY -> {
                    inferences++
                    when (follow.complete(held, second, observed)) {
                        PageFollow.Adoption.REJECTED -> retry(second)
                        PageFollow.Adoption.RESTORED -> resume()
                        PageFollow.Adoption.NEW_PAGE -> firstCandidateOpenings++
                        PageFollow.Adoption.KEEP_ORIGINAL -> Unit
                    }
                }
                PageFollow.Preparation.IDLE -> error("unexpected idle capture")
            }
        }
    }

    @Test fun twoMissingDirectFramesKeepTheTapForTheRecoveryMonitor() {
        val session = SelectionRecovery()
        session.tap(2, null, null)
        assertTrue(session.held.awaitingFrame)
        assertTrue(session.monitor(pageA))
        assertTrue(session.monitor(pageA))
        assertEquals(listOf(2), session.opened)
        assertEquals(0, session.inferences)
        assertEquals(0, session.firstCandidateOpenings)
    }

    @Test fun missingOrUnstableReplacementFramesKeepTheTapForTheRecoveryMonitor() {
        for (second in listOf(null, pageC)) {
            val session = SelectionRecovery()
            session.tap(2, pageB, pageB)
            session.stabilize(pageB, second, observed = null)
            assertTrue(session.monitor(pageA))
            assertEquals(listOf(2), session.opened)
            assertEquals(0, session.inferences)
            assertEquals(0, session.firstCandidateOpenings)
        }
    }

    @Test fun rejectedInferenceKeepsTheTapForTheRecoveryMonitor() {
        val session = SelectionRecovery()
        session.tap(2, pageB, pageB)
        session.stabilize(pageB, pageB, observed = null)
        assertTrue(session.monitor(pageA))
        assertEquals(listOf(2), session.opened)
        assertEquals(1, session.inferences)
        assertEquals(0, session.firstCandidateOpenings)
    }

    @Test fun replacementAfterRetryStaysAtOriginalSizeAndDropsTheOldIndex() {
        val session = SelectionRecovery()
        session.tap(2, pageB, pageB)
        session.stabilize(pageB, null, observed = null)
        assertFalse(session.monitor(pageB))
        session.stabilize(pageB, pageB, observed = pageB)
        assertFalse(session.held.hasPendingSelection())
        assertEquals(emptyList<Int>(), session.opened)
        assertEquals(1, session.inferences)
        assertEquals(0, session.firstCandidateOpenings)
        val replacement = ReadingPage(pageB, candidates())
        assertFalse(replacement.applyPendingSelection())
        assertEquals(PageFollow.Adoption.NEW_PAGE, session.follow.complete(replacement, pageC, pageC))
    }

    @Test fun newerTapSupersedesOldTapDuringRecovery() {
        val session = SelectionRecovery()
        session.tap(2, null, null)
        session.tap(1, null, null)
        assertTrue(session.monitor(pageA))
        assertEquals(listOf(1), session.opened)
    }

    @Test fun expiredExhaustedAndCancelledTapsDoNotReopenABubble() {
        for (cancel in listOf<(SelectionRecovery) -> Unit>(
            { it.now = 8_000 },
            { repeat(3) { _ -> it.retry(pageB) }; assertTrue(it.recovery.exhausted) },
            { it.held.cancelSelection(); it.follow.reset() }
        )) {
            val session = SelectionRecovery()
            session.tap(2, null, null)
            cancel(session)
            assertTrue(session.monitor(pageA))
            assertEquals(emptyList<Int>(), session.opened)
        }
    }

    @Test fun alternatingFramesUseExistingRetryBudgetBeforeAnotherInference() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        repeat(3) {
            assertEquals(PageFollow.Preparation.UNSTABLE, follow.prepare(null, pageB, pageA, recovery))
            recovery.failed(pageA)
        }
        assertTrue(recovery.exhausted)
        assertEquals(PageFollow.Preparation.IDLE, follow.prepare(null, pageA, null, recovery))
        assertEquals(PageFollow.Preparation.READY, follow.prepare(null, pageC, pageC, recovery))
    }

    @Test fun confirmedEmptyPageDoesNotRetryWhenASuspectFrameDisappears() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageA, pageA))
        assertEquals(PageFollow.Preparation.READY, follow.prepare(null, pageB, null, recovery))
        assertEquals(PageFollow.Preparation.IDLE, follow.prepare(null, pageA, pageB, recovery))
        assertFalse(recovery.required)
    }

    @Test fun firstTapAfterClosingZoomSurvivesOneContaminatedOrMissingFrame() {
        for (transient in listOf(pageB, null)) {
            val selection = candidates()
            val check = DirectSelectionCheck(ReadingPage(pageA, selection), 2)
            val displayed = mutableListOf(selection.currentIndex)
            var rechecks = 0
            var recognitionRequests = 0
            for (frame in listOf(transient, pageA)) {
                check.inspect(frame, showSelection = { displayed += selection.currentIndex },
                    recheck = { rechecks++ }, changed = { recognitionRequests++ },
                    unavailable = { recognitionRequests++ })
            }
            assertEquals(1, rechecks)
            assertEquals(0, recognitionRequests)
            assertEquals(listOf(0, 2), displayed)
        }
    }

    @Test fun persistentStrictDifferenceOrMissingFrameNeverSelectsTheOldIndex() {
        val different = PageSignature.sample(240, 360) { x, y ->
            if (x < 48 && y < 72) 0xff111111.toInt() else 0xffeeeeee.toInt()
        }
        assertEquals(PageMatch.SAME, pageA.compare(different))
        for (second in listOf(different, null)) {
            val selection = candidates()
            val check = DirectSelectionCheck(ReadingPage(pageA, selection), 2)
            val actions = mutableListOf<String>()
            for (frame in listOf(different, second)) {
                check.inspect(frame, showSelection = { actions += "select" },
                    recheck = { actions += "recheck" }, changed = { actions += "changed" },
                    unavailable = { actions += "unavailable" })
            }
            assertEquals(0, selection.currentIndex)
            assertEquals(listOf("recheck", if (second == null) "unavailable" else "changed"), actions)
        }
    }

    @Test fun followsOnlyAfterManualStartAndDoesNotRepeatOrReopenTheSamePage() {
        val follow = PageFollow()
        assertFalse(follow.active)
        assertFalse(follow.ready(pageA, pageA))
        follow.submitted(pageA)
        assertTrue(follow.active)
        repeat(20) { assertFalse(follow.changed(pageA)) }
        assertTrue(follow.ready(pageB, pageB))
        follow.submitted(pageB)
        repeat(20) { assertFalse(follow.changed(pageB)) }
        assertTrue(follow.ready(pageA, pageA))
    }

    @Test fun middleAndInvalidFramesDoNotStartRecognition() {
        val follow = PageFollow()
        follow.submitted(pageA)
        assertFalse(follow.ready(pageB, pageC))
        assertFalse(follow.ready(pageB, null))
        assertFalse(follow.ready(pageB, black))
        assertFalse(follow.changed(black))
        assertFalse(follow.changed(null))
        assertTrue(follow.ready(pageC, pageC))
    }

    @Test fun aPageAttemptedWithoutDetectionsStillWaitsForANewPage() {
        val follow = PageFollow()
        follow.submitted(pageA)
        assertTrue(follow.ready(pageB, pageB))
        follow.submitted(pageB)
        assertFalse(follow.ready(pageB, pageB))
        assertTrue(follow.ready(pageC, pageC))
        assertFalse(pageB.matches(pageC))
    }

    @Test fun theButtonAndZoomWindowDoNotTriggerAChangeByThemselves() {
        val follow = PageFollow()
        follow.submitted(pageA)
        val covered = Box(0, 40, 100, 300)
        val overlay = PageSignature.sample(240, 360) { x, y ->
            if (covered.contains(x, y)) 0xff242424.toInt() else 0xffeeeeee.toInt()
        }
        assertFalse(follow.changed(overlay, covered))
        assertTrue(follow.changed(pageB, covered))
    }

    @Test fun automaticStabilityCheckUsesTheButtonBoundsOfBothFrames() {
        val follow = PageFollow().apply { submitted(pageA) }
        val first = Box(180, 280, 240, 360)
        val second = Box(180, 200, 240, 280)
        val candidate = PageSignature.sample(240, 360, first) { x, y ->
            if (second.contains(x, y)) 0xff222222.toInt() else 0xff666666.toInt()
        }
        val settled = PageSignature.sample(240, 360, second) { x, y ->
            if (first.contains(x, y)) 0xffeeeeee.toInt() else 0xff666666.toInt()
        }

        assertTrue(follow.changed(candidate))
        assertTrue(follow.ready(candidate, settled))
        assertFalse(follow.ready(candidate, pageC))
        follow.submitted(settled)
        assertFalse(follow.changed(candidate))
    }

    @Test fun aStableLookingIntermediateFrameCannotRestartTheSubmittedPage() {
        val follow = PageFollow()
        val candidate = frame(0xffc6c6c6.toInt())
        val current = frame(0xffd7d7d7.toInt())
        follow.submitted(pageA)
        assertTrue(follow.changed(candidate))
        assertTrue(candidate.matches(current))
        assertFalse(follow.ready(candidate, current))
    }

    @Test fun demoTurnCanBeConsumedOnlyOnceAndNeverAfterManualTurnOrReentry() {
        val demo = DemoPageRevision()
        val first = demo.token
        assertTrue(demo.consume(first))
        assertFalse(demo.consume(first))
        val pending = demo.token
        demo.invalidate()
        assertFalse(demo.consume(pending))
        assertFalse(DemoPageRevision().consume(demo.token))
    }

    @Test fun fixedOverlayChecksItsPageWithoutArmingAutomaticRecognition() {
        val follow = PageFollow()
        assertTrue(follow.observes(fixedOverlayVisible = true))
        assertFalse(follow.observes(fixedOverlayVisible = false))
        val covered = Box(0, 0, 20, 40)
        assertTrue(pageA.matches(pageA, covered))
        assertFalse(pageA.matches(pageB, covered))
        assertFalse(follow.ready(pageB, pageB))
    }

    @Test fun explicitReleaseStopsFollowingUntilAnotherManualCapture() {
        val follow = PageFollow()
        follow.submitted(pageA)
        assertFalse(follow.changed(pageA))
        assertTrue(follow.ready(pageB, pageB))
        follow.reset()
        assertFalse(follow.observes(fixedOverlayVisible = false))
        assertFalse(follow.ready(pageB, pageB))
        assertFalse(follow.ready(pageC, pageC))
        follow.submitted(pageC)
        assertTrue(follow.ready(pageA, pageA))
    }

    @Test fun strictDirectSelectionMismatchIsRecognizedOnceAfterStableFrames() {
        val old = PageSignature.sample(200, 300) { _, _ -> 0xffeeeeee.toInt() }
        val smallChange = PageSignature.sample(200, 300) { x, y ->
            if (x < 40 && y < 100) 0xff777777.toInt() else 0xffeeeeee.toInt()
        }
        val follow = PageFollow().apply { submitted(old) }

        assertTrue(old.matches(smallChange))
        assertFalse(old.matchesForTurn(smallChange))
        assertFalse(follow.changed(smallChange))
        assertTrue(follow.noteKnownChange())
        assertTrue(follow.changed(smallChange))
        assertTrue(follow.ready(smallChange, smallChange))

        follow.submitted(smallChange)
        assertFalse(follow.changed(smallChange))
        assertFalse(follow.ready(smallChange, smallChange))
    }

    @Test fun strictMismatchDoesNotTreatMissingOrBlackFramesAsStablePages() {
        val follow = PageFollow().apply { submitted(pageA) }
        assertTrue(follow.noteKnownChange())
        assertFalse(follow.changed(null))
        assertFalse(follow.changed(black))
        assertFalse(follow.ready(pageB, null))
        assertFalse(follow.ready(pageB, black))
        follow.reset()
        assertFalse(follow.noteKnownChange())
        assertFalse(follow.ready(pageB, pageB))
    }
}
