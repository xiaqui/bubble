package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTurnAttemptTest {
    @Test fun automaticActivationAndResumeConfirmOnlyTheCurrentReaderWindow() {
        val pkg = BOOKLIVE_PACKAGES.first()
        val continuity = ReaderContinuity(pkg, setOf("Shelf"), "Reader")
        val first = ReaderWindow(pkg, "Reader", 4)
        val resumed = ReaderWindow(pkg, "Reader", 6)
        assertSame(first, confirmPageTurnWindow(true, ReadingMode.FULL_AUTO,
            continuity.isReader(pkg, "Reader")) { first })

        continuity.pause()
        assertNull(confirmPageTurnWindow(true, ReadingMode.FULL_AUTO,
            continuity.isReader(pkg, "Shelf")) { error("Opened a window lookup from the shelf") })
        assertNull(confirmPageTurnWindow(true, ReadingMode.FULL_AUTO,
            continuity.isReader("other.app", "Reader")) { error("Opened a lookup in another app") })
        assertSame(resumed, confirmPageTurnWindow(true, ReadingMode.FULL_AUTO,
            continuity.isReader(pkg, "Reader")) { resumed })

        val staleAttempt = PageTurnAttempt()
        assertFalse(staleAttempt.complete(true, first === resumed) { error("Window changed") })
        assertFalse(staleAttempt.complete(true, true) { error("Old reservation was reused") })
    }

    @Test fun autoTurnRequiresOptInFullAutoKnownReaderAndWindowPermission() {
        val window = ReaderWindow(BOOKLIVE_PACKAGES.first(), "Reader", 4)
        assertNull(confirmPageTurnWindow(false, ReadingMode.FULL_AUTO, true) { error("Not opted in") })
        assertNull(confirmPageTurnWindow(true, ReadingMode.SELECT_BUBBLE, true) { error("Selection mode") })
        assertNull(confirmPageTurnWindow(true, ReadingMode.FULL_AUTO, false) { error("Unknown reader") })
        assertNull(confirmPageTurnWindow(true, ReadingMode.FULL_AUTO, true) { null })
        assertSame(window, confirmPageTurnWindow(true, ReadingMode.FULL_AUTO, true) { window })
        assertFalse(PageTurnAttempt().complete(true, targetValid = false) { error("Permission revoked") })
    }

    @Test fun aLateWindowEventCanOnlyConfirmAnEmptySlotAfterStrictPageVerification() {
        val pkg = BOOKLIVE_PACKAGES.first()
        val earlier = ReaderWindow(pkg, "Reader", 4)
        val later = ReaderWindow(pkg, "Reader", 6)
        val shot = PageSignature.sample(240, 360) { _, _ -> -1 }
        val changed = PageSignature.sample(240, 360) { x, y ->
            if (x in 18..52 && y in 120..150) 0xff555555.toInt() else -1
        }
        assertTrue(shot.matches(changed))
        assertNull(confirmLatePageTurnWindow(null, shot, changed) { error("The page changed") })
        assertNull(confirmLatePageTurnWindow(null, shot, null) { error("No verified page") })
        assertSame(later, confirmLatePageTurnWindow(null, shot, shot) { later })
        assertSame(earlier, confirmLatePageTurnWindow(earlier, shot, shot) { error("Would replace identity") })
    }

    @Test fun aReservationCanSendAtMostOnceEvenIfNoPageChangeFollows() {
        val attempt = PageTurnAttempt()
        var calls = 0
        assertTrue(attempt.complete(pageMatches = true, targetValid = true) { calls++ })
        assertFalse(attempt.complete(pageMatches = true, targetValid = true) { calls++ })
        assertEquals(1, calls)
    }

    @Test fun staleFrameOrLostAuthorityConsumesWithoutSendingOrRetrying() {
        for ((pageMatches, targetValid) in listOf(false to true, true to false, false to false)) {
            val attempt = PageTurnAttempt()
            assertFalse(attempt.complete(pageMatches, targetValid) { error("Unexpected tap") })
            assertFalse(attempt.complete(true, true) { error("Unexpected retry") })
        }
    }

    @Test fun targetPointUsesUsableAreaAndAvoidsTheLeftSystemGestureStrip() {
        assertEquals(PageTurnPoint(82, 395), pageTurnPoint(Box(20, 40, 640, 750), 24))
        assertEquals(PageTurnPoint(112, 270), pageTurnPoint(Box(42, 20, 642, 520), 70))
        assertNull(pageTurnPoint(Box(40, 10, 80, 600), 24))
    }

    @Test fun coordinateTurnRejectsEvenLocalizedVisibleChanges() {
        val clean = PageSignature.sample(240, 360) { _, _ -> 0xffeeeeee.toInt() }
        val pane = PageSignature.sample(240, 360) { x, y ->
            if (x in 18..52 && y in 120..150) 0xff555555.toInt() else 0xffeeeeee.toInt()
        }
        assertTrue(clean.matches(clean))
        assertTrue(clean.matches(pane))
        assertTrue(clean.matchesForTurn(clean))
        assertFalse(clean.matchesForTurn(pane))
        assertFalse(clean.matchesForTurn(null))
    }

    @Test fun splitScreenAndAnObscuredTapPointCannotSend() {
        val area = Box(20, 40, 640, 750)
        val point = PageTurnPoint(82, 395)
        val reader = ReaderSurface(4, area, true)
        val unrelated = ReaderSurface(5, Box(60, 360, 110, 420), false)
        assertTrue(canTapReader(4, area, point, listOf(reader, unrelated)))
        assertFalse(canTapReader(4, area, point, listOf(unrelated, reader)))
        assertFalse(canTapReader(4, area, point, listOf(reader.copy(bounds = Box(320, 40, 640, 750)))))
        assertFalse(canTapReader(4, area, point, listOf(reader.copy(focusedApplication = false))))
        assertFalse(canTapReader(9, area, point, listOf(reader)))
        assertFalse(canTapReader(4, area, point, emptyList()))
    }
}
