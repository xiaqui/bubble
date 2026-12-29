package com.xiaqui.bubble

import org.junit.Assert.*
import org.junit.Test

class OfflineRecoveryTest {
    @Test fun whiteBlackAndOrangeStripAloneAreInsufficient() {
        assertEquals(ShelfFrame.UNKNOWN, shelfFrame(80, 68) { _, _ -> 0xffffff })
        assertEquals(ShelfFrame.UNKNOWN, shelfFrame(80, 68) { _, _ -> 0 })
        assertEquals(ShelfFrame.UNKNOWN, shelfFrame(80, 68) { _, y -> if (y > 52) 0xff8800 else 0xffffff })
    }

    @Test fun requiresLogoAndRepeatedDetailedContentEvenInOneActivity() {
        val splash = shelfFrame(80, 68) { x, y ->
            if (x in 24..56 && y in 30..35) 0xff8800 else 0xffffff
        }
        val content = shelfFrame(80, 68) { x, _ -> if (x % 8 < 4) 0xffffff else 0 }
        val banner = shelfFrame(80, 68) { x, y ->
            if (y > 52) 0xff8800 else if (x % 8 < 4) 0xffffff else 0
        }
        val evidence = ShelfEvidence()
        assertNull(evidence.observe(content))
        assertNull(evidence.observe(banner))
        assertNull(evidence.observe(splash))
        assertNull(evidence.observe(content))
        assertNull(evidence.observe(ShelfFrame.UNKNOWN))
        assertNull(evidence.observe(banner))
        assertEquals("splash_content_banner", evidence.observe(content))
        assertNull(evidence.observe(splash))
        assertNull(evidence.observe(content))
        assertEquals("splash_content", evidence.observe(content))
    }

    @Test fun timeoutStartsAtActualOffAndDoesNotClaimShelf() {
        val r = OfflineRecovery(100)
        assertEquals(RecoveryStep.WAIT, r.check(500, Radio.FALLING))
        assertEquals(RecoveryStep.WAIT, r.check(900, Radio.OFF))
        assertEquals(RecoveryStep.WAIT, r.check(20899, Radio.OFF))
        assertEquals(RecoveryStep.ENABLE, r.check(20900, Radio.OFF))
        assertEquals("timeout", r.reason)
        assertEquals(RecoveryStep.WAIT, r.check(21000, Radio.OFF, "sharing_end"))
        assertEquals(RecoveryStep.WAIT, r.check(21500, Radio.RISING))
        assertEquals(RecoveryStep.CONFIRMED, r.check(22000, Radio.ON))
        assertEquals(RecoveryStep.WAIT, r.check(23000, Radio.OFF, "late"))
    }

    @Test fun externalChangeRevokesOwnershipEvenIfOffAgain() {
        for (radio in listOf(Radio.RISING, Radio.ON, Radio.FALLING, Radio.UNKNOWN)) {
            val r = OfflineRecovery(0)
            r.check(500, Radio.OFF)
            assertEquals(RecoveryStep.MANUAL, r.check(600, radio, "splash_content"))
            assertEquals(RecoveryStep.WAIT, r.check(21000, Radio.OFF))
        }
    }

    @Test fun cancellationDuringDisableAndLaunchOrSharingFailureAreBounded() {
        for (reason in listOf("cancel", "launch_failed", "sharing_end", "splash_content")) {
            val r = OfflineRecovery(0)
            assertEquals(RecoveryStep.WAIT, r.check(100, Radio.FALLING, reason))
            assertEquals(RecoveryStep.ENABLE, r.check(500, Radio.OFF))
            assertEquals(reason, r.reason)
            assertEquals(RecoveryStep.MANUAL, r.check(8500, Radio.OFF))
            assertEquals(RecoveryStep.WAIT, r.check(9000, Radio.OFF, reason))
        }
    }

    @Test fun missingOffAndStaleWakeDoNotForceOn() {
        assertEquals(RecoveryStep.MANUAL, OfflineRecovery(0).check(8000, Radio.ON))
        assertEquals(RecoveryStep.MANUAL, OfflineRecovery(0).check(50000, Radio.OFF))
    }
}
