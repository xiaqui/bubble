package com.xiaqui.bubble

import org.junit.Assert.*
import org.junit.Test

class DisplayGeometryTest {
    @Test fun clipsNegativeOffsetsAndErasesOnlyTheDrawnWindows() {
        val mask = StatusMask(12, 6, listOf(
            Box(-2, -1, 2, 2), Box(4, 0, 6, 2), Box(5, 0, 7, 1),
            Box(10, 5, 15, 8), Box(-8, 3, -1, 9)
        ))
        for (y in 0..5) {
            val row = IntArray(12) { it }
            mask.erase(y, row)
            for (x in row.indices) {
                val covered = y < 2 && (x < 2 || x in 4..5) || y == 0 && x == 6 || y == 5 && x >= 10
                assertEquals(covered, mask.covers(x, y))
                assertEquals(if (covered) -1 else x, row[x])
            }
        }
    }

    @Test fun strictChecksIgnoreClockBatteryCornersAndLauncherButSeeTheGap() {
        val regions = listOf(Box(0, 0, 90, 120), Box(340, 30, 560, 140),
            Box(670, 30, 980, 140), Box(900, 890, 1000, 1000))
        val status = StatusMask(1000, 1000, regions)
        val button = Box(780, 790, 900, 930)
        val clean = PageSignature.sample(1000, 1000) { _, _ -> -1 }
        val visible = PageSignature.sample(1000, 1000, button, status) { x, y ->
            assertFalse(regions.any { it.contains(x, y) } || button.contains(x, y))
            -1
        }
        assertTrue(clean.matchesForTurn(visible))
        val changed = PageSignature.sample(1000, 1000, button, status) { x, y ->
            if (x in 570..660 && y < 140) 0 else -1
        }
        assertFalse(visible.matchesForTurn(changed))
        assertEquals(PageFollow.Adoption.REJECTED, PageFollow().complete(null, visible, changed))
    }

    @Test fun overlaysCannotMakeProtectedContentReadable() {
        val mask = StatusMask(400, 800, listOf(Box(0, 0, 400, 240)))
        val black = PageSignature.sample(400, 800, status = mask) { _, y -> if (y < 240) -1 else 0 }
        assertTrue(black.isBlack)
        val large = StatusMask(400, 800, listOf(Box(0, 0, 400, 500)))
        val tooLittle = PageSignature.sample(400, 800, status = large) { _, _ -> -1 }
        assertEquals(PageMatch.UNAVAILABLE, tooLittle.compare(tooLittle, strict = true))
    }

    @Test fun rapidRotationAcceptsOnlyNewestResizeOnce() {
        val display = DisplayGeometry()
        assertFalse(display.resizing)
        val landscape = display.begin()
        val portrait = display.begin()
        assertFalse(display.complete(landscape))
        assertTrue(display.resizing)
        assertTrue(display.complete(portrait))
        assertFalse(display.resizing)
        assertFalse(display.complete(portrait))
    }

    @Test fun modelGridAndInverseScaledZoomExcludeAllWindows() {
        val regions = listOf(Box(1, 0, 38, 31), Box(44, 12, 59, 40), Box(119, 117, 157, 135))
        val mapping = Letterbox(157, 135, 128, 120)
        val mask = StatusMask(157, 135, regions)
        val button = Box(94, 105, 113, 123)
        val blocked = regions + button
        val model = blocked.map(mapping::modelBounds)
        val bubbles = extractMasks(128, 120, mapping, button, mask) { x, y, _ ->
            assertFalse(model.any { Box(x, y, x + 2, y + 2).intersect(it) != null })
            10f
        }
        val strips = bubbles.single().mask
        assertTrue(strips.any { it.contains(77, 65) })
        assertTrue(strips.none { strip -> blocked.any { it.intersect(strip) != null } })
    }
}
