package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleGeometryTest {
    @Test fun letterboxClipsPaddingAndRestoresSourceCoordinates() {
        val mapping = Letterbox(200, 100, 100, 100)
        assertEquals(Box(0, 25, 100, 75), mapping.content)
        assertEquals(Box(0, 0, 200, 100), mapping.source(Box(-7, 0, 105, 77)))
        assertEquals(Box(40, 10, 80, 50), mapping.source(Box(20, 30, 40, 50)))
        assertNull(mapping.source(Box(0, 0, 100, 25)))
    }

    @Test fun extractsOnlyConfidentSeparatePartsAndPreservesMaskShape() {
        val mapping = Letterbox(120, 80, 120, 80)
        val bubbles = extractMasks(120, 80, mapping) { x, y, _ ->
            when {
                x in 10 until 32 && y in 10 until 32 && !(x >= 22 && y >= 22) -> 5f
                x in 52 until 76 && y in 10 until 32 -> 5f
                x in 80 until 102 && y in 20 until 40 -> .1f
                else -> -5f
            }
        }
        assertEquals(setOf(Box(10, 10, 32, 32), Box(52, 10, 76, 32)), bubbles.map { it.bounds }.toSet())
        val first = bubbles.first { it.bounds.left == 10 }
        assertTrue(first.mask.any { it.contains(18, 24) })
        assertFalse(first.mask.any { it.contains(28, 24) })
    }

    @Test fun rightToLeftWithinRowsAndSelectionEndsAfterLastBubble() {
        val upperLeft = Bubble(Box(10, 20, 40, 70))
        val upperRight = Bubble(Box(60, 24, 90, 68))
        val lowerRight = Bubble(Box(70, 90, 95, 120))
        val order = readingOrder(listOf(lowerRight, upperLeft, upperRight))
        assertEquals(listOf(upperRight, upperLeft, lowerRight), order)
        val selection = BubbleSelection(order)
        assertFalse(selection.hasPrevious)
        selection.previous()
        assertEquals(upperRight, selection.current)
        assertTrue(selection.next())
        assertEquals(upperLeft, selection.current)
        selection.previous()
        assertEquals(upperRight, selection.current)
        assertTrue(selection.next())
        assertTrue(selection.next())
        assertFalse(selection.next())
        assertEquals(lowerRight, selection.current)
    }

    @Test fun zoomFitsEvenIfBubbleIsAtScreenEdgeOrWiderThanUsableArea() {
        val screen = Box(12, 24, 330, 480)
        val edge = zoomPlacement(Box(280, 396, 338, 471), screen, 48, 156).window
        assertEquals(edge, edge.intersect(screen))
        assertEquals(156, edge.width)
        assertEquals(480, edge.bottom)
        val wide = zoomPlacement(Box(0, 15, 350, 478), screen, 48, 156).window
        assertEquals(wide, wide.intersect(screen))
    }

    @Test fun pageChangeIgnoresOverlayAndRejectsBlackCapture() {
        val covered = Box(0, 0, 100, 150)
        val original = PageSignature.sample(200, 300) { _, _ -> 0xffeeeeee.toInt() }
        val overlay = PageSignature.sample(200, 300) { x, y ->
            if (covered.contains(x, y)) 0xff181818.toInt() else 0xffeeeeee.toInt()
        }
        val other = PageSignature.sample(200, 300) { _, _ -> 0xff777777.toInt() }
        val black = PageSignature.sample(200, 300) { _, _ -> 0xff000000.toInt() }
        assertTrue(original.matches(overlay, covered))
        assertFalse(original.matches(other, covered))
        assertTrue(black.isBlack)
        assertFalse(original.isBlack)
    }

    @Test fun preDisplayRecheckAcceptsSamePageAndRejectsAPageTurn() {
        val original = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xff444444.toInt() else 0xffeeeeee.toInt()
        }
        val afterTurn = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xffbbbbbb.toInt() else 0xffeeeeee.toInt()
        }
        val same = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xff444444.toInt() else 0xffeeeeee.toInt()
        }
        assertTrue(original.matches(same))
        assertFalse(original.matches(afterTurn))
        assertTrue(original.matches(afterTurn, Box(0, 0, 100, 150)))
    }

    @Test fun preDisplayRecheckRejectsMissingBlackAndResizedFrames() {
        val original = PageSignature.sample(200, 300) { _, _ -> -1 }
        val black = PageSignature.sample(200, 300) { _, _ -> 0xff000000.toInt() }
        val resized = PageSignature.sample(300, 200) { _, _ -> -1 }
        assertFalse(original.matches(null))
        assertFalse(original.matches(black))
        assertFalse(original.matches(resized))
    }

    @Test fun supportedZoomStepsAndInvalidStoredValues() {
        assertEquals(listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f),
            List(ZoomLevels.COUNT, ZoomLevels::scale))
        assertEquals(ZoomLevels.DEFAULT_INDEX, ZoomLevels.index(-1))
        assertEquals(1.75f, ZoomLevels.scale(9), 0f)
    }

    @Test fun footerWidthDoesNotIncreaseImageScale() {
        val area = Box(0, 24, 400, 580)
        val narrow = Box(175, 180, 215, 250)
        for (scale in listOf(1f, 1.75f, 2.25f, 3f)) {
            val result = zoomPlacement(narrow, area, 48, 156, scale)
            assertEquals(scale, result.scale, 0f)
            assertEquals(156, result.window.width)
            assertEquals(result.window, result.window.intersect(area))
        }
    }

    @Test fun fitsLargePortraitAndLandscapeBubblesWithoutChangingAspectRatio() {
        val portrait = Box(0, 24, 300, 620)
        val landscape = Box(24, 0, 620, 300)
        val tall = Box(235, 260, 309, 600)
        val wide = Box(240, 210, 640, 290)
        for ((area, bubble) in listOf(portrait to tall, landscape to wide)) {
            val result = zoomPlacement(bubble, area, 48, 156, 3f)
            assertTrue(result.scale < 3f)
            assertTrue(bubble.width * result.scale <= result.window.width + .01f)
            assertTrue(bubble.height * result.scale <= result.window.height - 48 + .01f)
            assertEquals(result.window, result.window.intersect(area))
        }
    }

    @Test fun narrowImageKeepsItsCenterNearBothHorizontalEdges() {
        val screen = Box(0, 0, 400, 600)
        for (source in listOf(Box(350, 200, 380, 300), Box(20, 200, 50, 300))) {
            val placement = zoomPlacement(source, screen, 48, 156, 1.75f)
            // The existing BubbleImage is centered in the full-width window.
            val drawnCenter = placement.window.left + placement.window.width / 2f
            assertEquals(source.centerX.toFloat(), drawnCenter, .001f)
        }
    }
}
