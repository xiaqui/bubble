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

    @Test fun pendingTapSurvivesSuspectPageThroughStabilizationAndResultVerification() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(null, pageA, pageA))
        val selection = candidates()
        val held = ReadingPage(pageA, selection)
        val tap = DirectSelectionCheck(held, 2, mayRecheck = false)
        var recheckSelection = false
        tap.inspect(pageB, showSelection = { error("unverified selection") }, recheck = { error("recheck") },
            changed = { recheckSelection = true }, unavailable = { error("available frame expected") })
        assertTrue(recheckSelection)
        held.awaitFrame()
        assertEquals(PageFollow.Preparation.READY, follow.prepare(held, pageB, null, recovery))
        assertEquals(PageFollow.Preparation.READY, follow.prepare(held, pageB, pageB, recovery))
        assertEquals(0, selection.currentIndex)
        assertEquals(PageFollow.Adoption.RESTORED, follow.complete(held, pageB, pageA, selectingOriginal = recheckSelection))
        assertTrue(tap.applyToConfirmed(held))
        assertEquals(2, selection.currentIndex)
        assertFalse(follow.changed(pageA))
    }

    @Test fun tapTriggeredRecoveryForDifferentPixelsKeepsOriginalAndCannotReuseTheIndex() {
        val follow = PageFollow()
        val recovery = RecognitionRecovery()
        follow.complete(null, pageA, pageA)
        val held = ReadingPage(pageA, candidates())
        held.awaitFrame()
        val tap = DirectSelectionCheck(held, 2)
        assertEquals(PageFollow.Preparation.READY, follow.prepare(held, pageB, pageB, recovery))
        assertEquals(PageFollow.Adoption.KEEP_ORIGINAL, follow.complete(held, pageB, pageB, selectingOriginal = true))
        val replacement = ReadingPage(pageB, candidates())
        assertFalse(tap.applyToConfirmed(replacement))
        assertEquals(0, replacement.selection.currentIndex)
        assertEquals(PageFollow.Adoption.NEW_PAGE, follow.complete(replacement, pageC, pageC))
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
