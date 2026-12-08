package com.xiaqui.bubble

import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleMasksTest {
    private val pageWidth = 200
    private val pageHeight = 160
    private val outer = Box(24, 18, 174, 146)
    private val hole = Box(48, 38, 152, 126)
    private val island = Box(78, 70, 104, 76) // 39 cells at two-pixel sampling.
    private val notch = Box(24, 80, 38, 98)

    @Test fun largeHoleRestoresInteriorWithARejectedForegroundIsland() {
        // The shell is barely above threshold on its raw foreground. The enclosed area
        // must not lower its score or turn the low-confidence island into a second candidate.
        val bubble = extractFixture(outerScore = 1.3f, islandScore = .58f).single()
        assertEquals(outer, bubble.bounds)
        for (y in 0 until pageHeight) {
            for (x in 0 until pageWidth) {
                assertEquals("Unexpected display membership at ($x,$y)",
                    hole.contains(x, y) || rawShell(x, y), bubble.covers(x, y))
            }
        }
    }

    @Test fun adoptedInnerIslandPreventsRestorationAndRetainsBothCandidatesInScoreOrder() {
        val before = Box(4, 2, 20, 16)
        val after = Box(180, 144, 196, 160)
        val outside = listOf(before, after)
        val outerFirst = extractFixture(outerScore = 5f, islandScore = 3f, outside = outside)
        val islandFirst = extractFixture(outerScore = 3f, islandScore = 5f, outside = outside)
        assertEquals(listOf(outer, island, before, after), outerFirst.map { it.bounds })
        assertEquals(listOf(island, outer, before, after), islandFirst.map { it.bounds })

        for (bubbles in listOf(outerFirst, islandFirst)) {
            val shell = bubbles.single { it.bounds == outer }
            val inner = bubbles.single { it.bounds == island }
            assertTrue(inner.covers(80, 72))
            assertTrue(shell.mask.none { it.intersect(hole) != null })
            assertTrue(shell.covers(44, 60))
        }
    }

    @Test fun sparseDetectedContourStaysOpenDespiteAnEnclosedInterior() {
        val bounds = Box(12, 10, 140, 142)
        val middle = Box(14, 12, 138, 140)
        val mapping = Letterbox(pageWidth, pageHeight, pageWidth, pageHeight)
        val bubble = extractMasks(pageWidth, pageHeight, mapping) { x, y, _ ->
            if (bounds.contains(x, y) && !middle.contains(x, y)) 6f else -6f
        }.single()

        assertEquals(bounds, bubble.bounds)
        assertTrue(bubble.covers(12, 13))
        assertFalse(bubble.covers(65, 61))
    }

    @Test fun buttonExclusionSurvivesLargeHoleRestorationAndFractionalInverseMapping() {
        val mapping = Letterbox(103, 79, 128, 120)
        val modeButton = Box(33, 27, 56, 58)
        val shell = Box(8, 18, 120, 104)
        val opening = Box(30, 36, 96, 88)
        val bubble = extractMasks(128, 120, mapping, modeButton) { x, y, _ ->
            if (shell.contains(x, y) && !opening.contains(x, y)) 6f else -6f
        }.single()

        // The original rectangle maps back from non-integral model coordinates.
        assertEquals(Box(6, 5, 97, 75), bubble.bounds)
        assertTrue(bubble.covers(61, 45))
        assertTrue(bubble.covers(15, 16))
        assertTrue(bubble.mask.none { it.intersect(modeButton) != null })
    }

    @Test fun restoredTextMatchesAnUnclippedLinearRenderOnTheSameTransform() {
        val bubble = extractFixture(outerScore = 3f, islandScore = .58f).single()
        val image = zoomPlacement(outer, Box(0, 0, 380, 320), 0, 0, 1.75f).image
        val panelInk = Box(58, 55, 142, 108)
        val pixels = IntArray(pageWidth * pageHeight) { index ->
            val x = index % pageWidth
            val y = index / pageWidth
            if (panelInk.contains(x, y) && (x % 16 < 4 || y % 14 < 3)) 22 else 236
        }

        var referenceInk = 0
        var rawMissing = 0
        for (y in image.enclosingBox().top until image.enclosingBox().bottom) {
            for (x in image.enclosingBox().left until image.enclosingBox().right) {
                val sourceX = outer.left + (x + .5f - image.left) / 1.75f
                val sourceY = outer.top + (y + .5f - image.top) / 1.75f
                val ix = floor(sourceX).toInt()
                val iy = floor(sourceY).toInt()
                if (!panelInk.contains(ix, iy)) continue

                val reference = linearPixel(pixels, sourceX, sourceY)
                val clipped = if (bubble.covers(ix, iy)) reference else 236
                assertEquals("Missing zoomed text at ($x,$y)", reference, clipped)
                if (reference < 115) {
                    referenceInk++
                    if (!rawShell(ix, iy)) rawMissing++
                }
            }
        }
        assertTrue(referenceInk > 1_000)
        assertEquals(referenceInk, rawMissing)
    }

    private fun extractFixture(
        outerScore: Float, islandScore: Float, outside: List<Box> = emptyList()
    ): List<Bubble> {
        val mapping = Letterbox(pageWidth, pageHeight, pageWidth, pageHeight)
        return extractMasks(pageWidth, pageHeight, mapping) { x, y, _ ->
            when {
                rawShell(x, y) -> outerScore
                island.contains(x, y) -> islandScore
                outside.any { it.contains(x, y) } -> 2f
                else -> -6f
            }
        }
    }

    private fun rawShell(x: Int, y: Int): Boolean =
        outer.contains(x, y) && !hole.contains(x, y) && !notch.contains(x, y)

    private fun Bubble.covers(x: Int, y: Int): Boolean = mask.any { it.contains(x, y) }

    private fun linearPixel(pixels: IntArray, x: Float, y: Float): Int {
        val left = floor(x - .5f).toInt()
        val top = floor(y - .5f).toInt()
        val dx = x - .5f - left
        val dy = y - .5f - top
        fun horizontal(row: Int): Float =
            pixels[row * pageWidth + left] * (1 - dx) + pixels[row * pageWidth + left + 1] * dx
        return (horizontal(top) * (1 - dy) + horizontal(top + 1) * dy).roundToInt()
    }
}
