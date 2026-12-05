package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyPageGuideTest {
    private val usable = Box(20, 40, 420, 640)

    @Test fun onlyApi23AndConfirmedFinalBubbleShowsTheGuide() {
        val zoom = Box(180, 240, 400, 440)
        assertEquals(Box(32, 318, 92, 362), legacyPageGuide(23, true, true, usable, zoom, 60, 44, 12))
        assertNull(legacyPageGuide(24, true, true, usable, zoom, 60, 44, 12))
        assertNull(legacyPageGuide(23, false, true, usable, zoom, 60, 44, 12))
        assertNull(legacyPageGuide(23, true, false, usable, zoom, 60, 44, 12))
    }

    @Test fun seeksOpenSpaceOnTheLeftAndNeverCoversTheTouchableZoom() {
        val middle = Box(20, 280, 232, 400)
        assertEquals(Box(32, 168, 92, 212), legacyPageGuide(23, true, true, usable, middle, 60, 44, 12))
        assertNull(legacyPageGuide(23, true, true, usable, Box(20, 40, 260, 640), 60, 44, 12))
        assertNull(legacyPageGuide(23, true, true, usable, middle, 90, 44, 12))
    }

    @Test fun reservesSpaceForASideSystemBarOrFallsBackToManual() {
        val zoom = Box(180, 240, 400, 440)
        assertEquals(Box(60, 318, 120, 362), legacyPageGuide(23, true, true, usable, zoom, 60, 44, 40))
        assertNull(legacyPageGuide(23, true, true, usable, zoom, 60, 44, 41))
    }

    @Test fun separateGuideAndZoomMasksLeaveOtherPageChangesVisible() {
        val guide = Box(25, 115, 90, 320)
        val zoom = Box(260, 80, 385, 480)
        val background = 0xffeeeeee.toInt()
        val ink = 0xff222222.toInt()
        val before = PageSignature.sample(400, 600) { _, _ -> background }
        val overlay = PageSignature.sample(400, 600) { x, y ->
            if (guide.contains(x, y) || zoom.contains(x, y)) ink else background
        }
        assertTrue(before.matches(overlay, zoom, guide))
        val changed = PageSignature.sample(400, 600) { x, y ->
            if (x in 95..255 && y in 100..495) ink else background
        }
        assertFalse(before.matches(changed, zoom, guide))
    }
}
