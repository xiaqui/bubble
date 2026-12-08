package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

class PanelEvaluationTest {
    private data class Page(
        val name: String,
        val panels: List<Box>,
        val bubbles: List<Bubble>,
        val pixel: (Int, Int) -> Int
    )

    private fun bubble(x: Int, y: Int) = Bubble(Box(x, y, x + 35, y + 28))

    private fun tallLeft(gap: Int, phase: Int = 0): Page {
        val boundary = 540 + phase
        val panels = listOf(
            Box(boundary + gap, 60, 1040, 980),
            Box(boundary + gap, 1030, 1040, 2340),
            Box(40, 60, boundary, 2340)
        )
        return Page("tall-left-gap-$gap-phase-$phase", panels,
            listOf(bubble(780, 220), bubble(780, 1350), bubble(270, 800))
        ) { x, y -> if (panels.any { it.contains(x, y) }) DARK else WHITE }
    }

    private fun current(page: Page): List<Bubble> =
        panelReadingOrder(page.bubbles.reversed(), WIDTH, HEIGHT, pixel = page.pixel)

    @Test fun reproducesPointSamplingFailureInProductionKotlin() {
        for (gap in listOf(5, 10, 15, 20, 30)) {
            val page = tallLeft(gap)
            val expected = if (gap <= 10) listOf(0, 2, 1) else listOf(0, 1, 2)
            assertEquals(page.name, expected, current(page).map(page.bubbles::indexOf))
        }
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val DARK = 0xff626270.toInt()
        const val WHITE = -1
    }
}
