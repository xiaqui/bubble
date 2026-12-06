package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherBoundsTest {
    @Test fun anchorsToSafeBottomRightInPortraitAndLandscape() {
        val portrait = Box(0, 24, 400, 752)
        assertEquals(Box(336, 688, 392, 744), launcherBounds(portrait, 56, 56, 8, 48))
        val landscape = Box(24, 24, 752, 360)
        assertEquals(Box(688, 296, 744, 352), launcherBounds(landscape, 56, 56, 8, 48))
    }

    @Test fun reducesMarginToPreserveSmallTouchTarget() {
        assertEquals(Box(1, 2, 50, 50), launcherBounds(Box(0, 0, 51, 52), 56, 56, 8, 48))
    }

    @Test fun fullscreenLauncherUsesTheSameOffsetFromBothDisplayEdges() {
        assertEquals(Box(336, 736, 392, 792),
            launcherBounds(Box(0, 0, 400, 800), 56, 56, 8, 48))
        assertEquals(Box(736, 336, 792, 392),
            launcherBounds(Box(0, 0, 800, 400), 56, 56, 8, 48))
    }

    @Test fun pageFollowMasksActualLauncherWindowAndStillDetectsNewPage() {
        val bounds = launcherBounds(Box(0, 24, 240, 368), 224, 144, 8, 48)
        val paper = 0xffeeeeee.toInt()
        val ink = 0xff222222.toInt()
        val old = PageSignature.sample(240, 400) { _, _ -> paper }
        val withErrorPanel = PageSignature.sample(240, 400) { x, y ->
            if (bounds.contains(x, y)) ink else paper
        }
        val next = PageSignature.sample(240, 400) { _, _ -> ink }
        val follow = PageFollow().apply { submitted(old) }
        assertTrue(follow.changed(withErrorPanel))
        assertFalse(follow.changed(withErrorPanel, bounds))
        assertTrue(follow.changed(next, bounds))
    }
}
