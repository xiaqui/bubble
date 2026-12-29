package com.xiaqui.bubble.status

import org.junit.Assert.*
import org.junit.Test

class StandaloneForegroundTest {
    private val front = StandaloneForeground()

    @Test fun delayedBackgroundOfEarlierActivityDoesNotClearSamePackage() {
        front.foreground("reader", "Shelf", 100)
        front.foreground("reader", "Book", 200)
        front.background("reader", "Shelf", 300)
        assertEquals("reader", front.pkg)
        front.background("reader", "Book", 350)
        assertNull(front.pkg)
    }

    @Test fun overlapCannotRevertSwitchOrResurrectFinishedActivity() {
        front.beginQuery(100_000)
        front.foreground("reader", "Book", 99_700)
        assertEquals(98_500L, front.beginQuery(101_000))
        front.foreground("reader", "Book", 99_700)
        front.foreground("other", "Book", 100_100)
        front.background("reader", "Book", 100_200)
        front.foreground("reader", "Book", 99_700)
        assertEquals("other", front.pkg)
        front.background("other", "Book", 100_300)
        front.foreground("other", "Book", 100_100)
        assertNull(front.pkg)
    }

    @Test fun staleMatchingComponentAndEqualTimeHandoff() {
        front.foreground("reader", "Shelf", 10)
        front.foreground("reader", "Book", 10)
        front.background("reader", "Shelf", 10)
        front.background("reader", "Book", 9)
        assertEquals("reader", front.pkg)
        front.background("reader", "Book", 10)
        assertNull(front.pkg)
    }

    @Test fun lossOfUsageAccessClearsBothComponentAndQueryHistory() {
        front.beginQuery(100_000_000)
        front.foreground("reader", "Shelf", 99_999_990)
        front.reset()
        assertNull(front.pkg)
        assertEquals(100_001_000L - 86_400_000, front.beginQuery(100_001_000))
        front.foreground("other", "Home", 99_990_000)
        assertEquals("other", front.pkg)
        front.beginQuery(90_000_000)
        assertNull(front.pkg)
    }
}
