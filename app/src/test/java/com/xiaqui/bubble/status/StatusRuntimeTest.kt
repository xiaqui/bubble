package com.xiaqui.bubble.status

import com.xiaqui.bubble.Box
import org.junit.Assert.*
import org.junit.Test

class StatusRuntimeTest {
    @Test fun oldProjectionCannotChangeTheNewFeedOrStopTheDisplay() {
        val old = Any()
        val current = Any()
        val clock = listOf(Box(0, 0, 30, 10))
        var changes = 0
        try {
            StatusRuntime.update(clock)
            StatusRuntime.attachReader(old) { fail("old reader") }
            StatusRuntime.attachReader(current) { changes++ }
            StatusRuntime.publish(current, "reader")
            StatusRuntime.publish(old, "stale")
            StatusRuntime.detachReader(old)
            assertTrue(StatusRuntime.shared)
            assertEquals("reader", StatusRuntime.foreground)
            StatusRuntime.update(clock.toList())
            assertEquals(0, changes)
            StatusRuntime.update(null)
            StatusRuntime.update(clock)
            assertEquals(2, changes)
            StatusRuntime.detachReader(current)
            assertFalse(StatusRuntime.shared)
            assertNull(StatusRuntime.foreground)
            assertEquals(clock, StatusRuntime.masks)
        } finally {
            StatusRuntime.detachReader(current)
            StatusRuntime.detachReader(old)
            StatusRuntime.update(emptyList())
        }
    }
}
