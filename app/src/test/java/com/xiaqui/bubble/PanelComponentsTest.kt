package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelComponentsTest {
    private val width = 400
    private val height = 480
    private val dark = 0xff202020.toInt()
    private val frame = Box(0, 20, width, height - 16)

    private fun candidate(x: Int, y: Int) = Bubble(Box(x, y, x + 28, y + 24))

    private fun analyze(
        bubbles: List<Bubble>, usable: Box = frame, ink: (Int, Int) -> Boolean
    ): ExperimentalPanelResult = checkNotNull(
        tryExperimentalPanelOrder(true, bubbles, width, height, usable) { y, row ->
            for (x in row.indices) row[x] = if (ink(x, y)) dark else -1
        }
    )

    @Test fun cropsSystemBarsAndBothFullWidthShadowsWithOnePixelGutters() {
        val expected = listOf(candidate(280, 80), candidate(260, 310), candidate(80, 155))
        val panels = listOf(Box(200, 36, 390, 220), Box(200, 221, 390, 448), Box(10, 36, 199, 448))
        val result = analyze(expected.reversed()) { x, y ->
            y < 30 || y in 452 until height || panels.any { it.contains(x, y) }
        }
        assertEquals(Box(0, 30, width, 452), result.roi)
        assertEquals(panels, result.panels)
        assertEquals(expected, result.bubbles)
    }

    @Test fun cropsInteriorShadowsAcrossLongWhiteAndGrayFringes() {
        val screenHeight = 1200
        val usable = Box(0, 32, width, 1140)
        val left = Box(10, 260, 199, 936)
        val rightTop = Box(200, 260, 390, 530)
        val rightBottom = Box(200, 531, 390, 936)
        data class Margins(
            val topOffset: Int, val bottomOffset: Int, val topGray: Int, val bottomGray: Int,
            val stepFromGray: Boolean = false, val separator: Boolean = true
        )
        for ((topOffset, bottomOffset, topGray, bottomGray, stepFromGray, separator) in listOf(
            Margins(0, 0, 254, 224),
            Margins(49, -40, 211, 243),
            Margins(53, -36, 253, 220, stepFromGray = true),
            Margins(68, -42, 253, 218, stepFromGray = true, separator = false)
        )) {
            val top = 260 + topOffset
            val bottom = 936 + bottomOffset
            val leftPanel = left.copy(top = top, bottom = bottom)
            val upperPanel = rightTop.copy(top = top)
            val lowerPanel = rightBottom.copy(bottom = bottom)
            val bubbles = listOf(candidate(265, top + 54), candidate(90, 400))
            val result = checkNotNull(tryExperimentalPanelOrder(true, bubbles.reversed(), width,
                screenHeight, usable) { y, row ->
                for (x in row.indices) {
                    fun gray(value: Int) = 0xff000000.toInt() or (value * 0x010101)
                    row[x] = when {
                        y < usable.top || y >= usable.bottom -> dark
                        separator && (y == usable.top || y == usable.bottom - 1) -> dark
                        stepFromGray && y < 111 -> gray(224)
                        y < top - 5 -> gray(topGray)
                        y < top -> gray(topGray - 32)
                        y in bottom until bottom + 7 -> gray(bottomGray - 35)
                        y >= bottom + 7 -> gray(bottomGray)
                        leftPanel.contains(x, y) || lowerPanel.contains(x, y) -> dark
                        upperPanel.contains(x, y) && (y == upperPanel.top ||
                            y == upperPanel.bottom - 1 || x == upperPanel.left ||
                            x == upperPanel.right - 1) -> dark
                        else -> -1
                    }
                }
            })
            assertEquals(Box(0, top, width, bottom), result.roi)
            assertEquals(listOf(upperPanel, lowerPanel, leftPanel), result.panels)
            assertEquals(bubbles, result.bubbles)
        }
    }

    @Test fun distantBlankFringesAloneDoNotCutWhitePanelsOrEdgeContent() {
        val first = Box(220, frame.top, 380, frame.bottom)
        val second = Box(20, frame.top, 185, frame.bottom)
        val bubbles = listOf(candidate(280, 90), candidate(85, 110))
        val framed = analyze(bubbles) { x, y ->
            first.contains(x, y) && (y == frame.top || y == frame.bottom - 1 ||
                x == first.left || x == first.right - 1) || second.contains(x, y)
        }
        assertEquals(frame, framed.roi)
        assertEquals(listOf(first, second), framed.panels)
        val borderless = analyze(emptyList()) { x, y -> y in 150..340 && x in y / 2 until y / 2 + 70 }
        assertEquals(frame, borderless.roi)
        assertEquals(PanelOrderFallback.NO_SPLIT, borderless.fallback)
    }

    @Test fun ambiguousInteriorBandsAndExcludedCandidatesUseTheOldOrder() {
        val thick = analyze(emptyList()) { x, y ->
            y in 145..172 || y in 173..350 && x in 25..180
        }
        assertEquals(PanelOrderFallback.ROI_UNKNOWN, thick.fallback)
        val noActivity = analyze(emptyList()) { _, y -> y == 155 }
        assertEquals(PanelOrderFallback.ROI_UNKNOWN, noActivity.fallback)
        val excludedCandidate = analyze(listOf(candidate(150, 141))) { x, y ->
            y in 151..155 || y in 156..360 && (x in 22..180 || x in 220..375)
        }
        assertEquals(PanelOrderFallback.ROI_UNKNOWN, excludedCandidate.fallback)
    }

    @Test fun anEdgeBandLargeEnoughToBeASilentPanelIsAmbiguous() {
        val result = analyze(emptyList()) { x, y ->
            y in 20 until 41 || y in 52 until 445 && (x in 30 until 190 || x in 210 until 370)
        }
        assertEquals(PanelOrderFallback.ROI_UNKNOWN, result.fallback)
        assertNull(result.bubbles)
    }

    @Test fun separatesSlantedComponentsWhoseBoundingBoxesOverlap() {
        val expected = listOf(candidate(280, 140), candidate(70, 100))
        val result = analyze(expected.reversed()) { x, y ->
            y in 45 until 420 && run {
                val boundary = 150 + (y - 45) * 17 / 100
                x in 15 until boundary - 2 || x in boundary + 2 until 380
            }
        }
        assertEquals(2, result.panels.size)
        assertTrue(result.panels[0].intersect(result.panels[1]) != null)
        assertEquals(expected, result.bubbles)
    }

    @Test fun handlesWhiteInteriorsAndBlackAtPageEdgeWithSilentPanel() {
        val solid = Box(0, 52, 194, 430)
        val white = Box(203, 50, 397, 216)
        val silent = Box(203, 225, 397, 430)
        val expected = listOf(candidate(290, 90), candidate(60, 230))
        val result = analyze(expected.reversed()) { x, y ->
            solid.contains(x, y) || silent.contains(x, y) || white.contains(x, y) &&
                (x == white.left || x == white.right - 1 || y == white.top ||
                    y == white.bottom - 1 && x !in 220..290)
        }
        assertEquals(listOf(white, silent, solid), result.panels)
        assertEquals(expected, result.bubbles)
    }

    @Test fun refusesInsetAndAnUnderconstrainedPageRegion() {
        val result = analyze(emptyList()) { x, y ->
            val box = Box(10, 45, 390, 425)
            box.contains(x, y) && (x == box.left || x == box.right - 1 ||
                y == box.top || y == box.bottom - 1) || x in 220..330 && y in 130..230
        }
        assertEquals(PanelOrderFallback.UNCERTAIN_COMPONENTS, result.fallback)
        assertEquals(PanelOrderFallback.ROI_UNKNOWN,
            analyze(emptyList(), Box(0, 10, 15, 30)) { _, _ -> error("invalid region read") }.fallback)
    }

    @Test fun refusesTwoPanelsConnectedByASingleHorizontalInkBridge() {
        val top = listOf(Box(20, 45, 165, 210), Box(220, 45, 380, 210))
        val bottom = Box(20, 235, 380, 440)
        val bubbles = listOf(candidate(280, 90), candidate(60, 110), candidate(290, 300))
        val result = analyze(bubbles) { x, y ->
            bottom.contains(x, y) || top.any { it.contains(x, y) } || y == 125 && x in 165 until 220
        }
        assertEquals(PanelOrderFallback.UNCERTAIN_COMPONENTS, result.fallback)
        assertNull(result.bubbles)
    }

    @Test fun coverageToleratesAOnePixelOverrunWithoutCountingDuplicateRuns() {
        val right = PanelShape(Box(205, 30, 380, 400), (30 until 400).map { PanelSpan(it, 205, 380) })
        val left = PanelShape(Box(15, 30, 195, 400), (30 until 400).map { PanelSpan(it, 15, 195) })
        val onePixel = candidate(210, 377)
        val cross = Bubble(Box(165, 90, 235, 110))
        val duplicate = cross.copy(mask = listOf(cross.bounds, Box(205, 90, 235, 110), Box(205, 90, 235, 110)))
        val mostlyRight = Bubble(Box(155, 90, 355, 110))
        val assignments = panelMembership(listOf(onePixel, cross, duplicate, mostlyRight), listOf(right, left))
        assertEquals(listOf(listOf(0), listOf(0, 1), listOf(0, 1), listOf(0, 1)), assignments)
    }

    @Test fun verifiesUnanimityAcrossAllMembershipsAndRejectsInvalidOrExcessiveChoices() {
        val first = candidate(270, 75)
        val second = candidate(260, 215)
        val third = candidate(75, 340)
        val bubbles = listOf(first, second, third)
        assertEquals(listOf(0, 1, 2) to null, resolvePanelHypotheses(bubbles, 3,
            listOf(listOf(0), listOf(0, 1), listOf(2))))
        assertEquals(null to PanelOrderFallback.CONFLICTING_ORDERS,
            resolvePanelHypotheses(bubbles, 3, listOf(listOf(0, 2), listOf(1), listOf(2))))
        assertEquals(null to PanelOrderFallback.BUDGET_EXCEEDED,
            resolvePanelHypotheses(List(8) { candidate(15, it * 25) }, 2, List(8) { listOf(0, 1) }))
        assertEquals(null to PanelOrderFallback.AMBIGUOUS_ASSIGNMENT,
            resolvePanelHypotheses(bubbles, 2, listOf(listOf(0), listOf(1, 1), listOf(0))))
        assertNull(resolvePanelHypotheses(listOf(first, first), 2, List(2) { listOf(0) }).first)
        val capped = tryExperimentalPanelOrder(true, emptyList(), 3000, 3000) { _, _ ->
            error("over-budget page must not be read")
        }
        assertEquals(PanelOrderFallback.BUDGET_EXCEEDED, capped?.fallback)
    }
}
