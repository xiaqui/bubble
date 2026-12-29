package com.xiaqui.bubble.status

import org.junit.Assert.*
import org.junit.Test

class StatusModeTest {
    @Test fun offCannotBeResumedEvenWithAStalePauseFlag() {
        for (paused in listOf(false, true)) {
            val off = StatusMode.from(enabled = false, paused = paused)
            assertFalse(off.enabled)
            assertFalse(off.running)
            assertEquals(StatusMode.OFF, off.togglePause())
        }
    }

    @Test fun failureWhileRunningOrPausedDisablesPauseAndBlocksQueuedStart() {
        for (mode in listOf(StatusMode.RUNNING, StatusMode.PAUSED)) {
            assertTrue(mode.enabled)
            val failed = StatusMode.from(enabled = false, paused = mode == StatusMode.PAUSED)
            assertFalse(failed.enabled)
            assertFalse(failed.running)
            assertFalse(failed.togglePause().running)
        }
    }

    @Test fun pauseKeepsTheSwitchOnAndOnlyResumeAllowsOpen() {
        val on = StatusMode.from(enabled = true, paused = false)
        assertTrue(on.running)
        val paused = on.togglePause()
        assertEquals(StatusMode.from(enabled = true, paused = true), paused)
        assertTrue(paused.enabled)
        assertFalse(paused.running)
        assertEquals(on, paused.togglePause())
        assertTrue(paused.togglePause().running)
    }
}
