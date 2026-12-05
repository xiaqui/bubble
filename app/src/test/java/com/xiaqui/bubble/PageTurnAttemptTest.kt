package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTurnAttemptTest {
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
