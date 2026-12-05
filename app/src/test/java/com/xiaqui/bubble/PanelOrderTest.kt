package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

class PanelOrderTest {
    private fun bubble(x: Int, y: Int) = Bubble(Box(x, y, x + 35, y + 28))

    private fun order(expected: List<Bubble>, panels: List<Box>, portrait: Boolean = true) {
        val w = if (portrait) 480 else 640
        val h = if (portrait) 640 else 480
        val actual = panelReadingOrder(expected.reversed(), w, h) { x, y ->
            if (panels.any { it.contains(x, y) }) 0xff626270.toInt() else -1
        }
        assertEquals(expected, actual)
    }

    @Test fun readsBothRightPanelsBeforeTheTallLeftPanel() {
        order(
            listOf(bubble(350, 60), bubble(280, 175), bubble(350, 350), bubble(280, 490),
                bubble(100, 70), bubble(50, 395)),
            listOf(Box(12, 12, 224, 626), Box(242, 12, 468, 306), Box(242, 326, 468, 626))
        )
    }

    @Test fun ignoresAFalseHorizontalGutterAcrossABrightOutlinedTallPanel() {
        order(
            listOf(bubble(350, 60), bubble(280, 175), bubble(350, 350), bubble(280, 490),
                bubble(100, 70), bubble(50, 395)),
            listOf(Box(221, 14, 224, 624), Box(242, 12, 468, 306), Box(242, 326, 468, 626))
        )
    }

    @Test fun fullWidthGutterKeepsOrdinaryTwoByTwoInRows() {
        order(
            listOf(bubble(350, 65), bubble(60, 80), bubble(350, 355), bubble(60, 370)),
            listOf(Box(12, 12, 224, 306), Box(242, 12, 468, 306),
                Box(12, 326, 224, 626), Box(242, 326, 468, 626))
        )
    }

    @Test fun readsWithinEachWidePanelBeforeMovingDown() {
        order(
            listOf(bubble(500, 55), bubble(70, 58), bubble(520, 299), bubble(80, 306)),
            listOf(Box(10, 10, 630, 220), Box(10, 248, 630, 470)), portrait = false
        )
    }

    @Test fun keepsCoordinateFallbackForAmbiguousBoundariesAndHandlesZeroOrOne() {
        val bubbles = listOf(bubble(20, 50), bubble(100, 55), bubble(75, 330))
        fun run(group: List<Bubble>) = panelReadingOrder(group, 480, 640) { _, _ -> -1 }
        assertEquals(readingOrder(bubbles), run(bubbles))
        assertEquals(emptyList<Bubble>(), run(emptyList()))
        assertEquals(bubbles.take(1), run(bubbles.take(1)))
    }
}
