package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun fixture(
        name: String,
        panels: List<Box>,
        bubbles: List<Bubble>,
        ink: (Box, Int, Int) -> Boolean = { box, x, y -> box.contains(x, y) },
        background: Int = WHITE
    ): Page = Page(name, panels, bubbles) { x, y ->
        if (panels.any { ink(it, x, y) }) DARK else background
    }

    private val grid = listOf(
        Box(554, 40, 1040, 1110), Box(40, 40, 545, 1110),
        Box(554, 1240, 1040, 2360), Box(40, 1240, 545, 2360)
    )
    private val gridBubbles = listOf(bubble(800, 200), bubble(200, 240),
        bubble(800, 1440), bubble(200, 1500))

    private fun evaluationPages(): List<Page> {
        val mirror = listOf(Box(550, 40, 1040, 2360), Box(40, 40, 543, 1110),
            Box(40, 1240, 543, 2360))
        val uneven = listOf(Box(552, 40, 1040, 1810), Box(552, 1840, 1040, 2360),
            Box(40, 40, 545, 2360))
        val unevenBubbles = listOf(bubble(800, 210), bubble(800, 2050), bubble(210, 810))
        fun frame(box: Box, x: Int, y: Int): Boolean =
            box.contains(x, y) && (x < box.left + 3 || x >= box.right - 3 ||
                y < box.top + 3 || y >= box.bottom - 3)
        return listOf(
            fixture("rows", grid, gridBubbles),
            tallLeft(5, 2), tallLeft(10, -2), tallLeft(20, 4),
            fixture("mirror", mirror, listOf(bubble(800, 210), bubble(210, 240), bubble(210, 1510))),
            fixture("uneven", uneven, unevenBubbles),
            fixture("white-interior", grid, gridBubbles, ::frame),
            fixture("broken-frame", grid, gridBubbles, { box, x, y ->
                frame(box, x, y) && !(x in 140..450 && y in 1240..1243)
            }),
            fixture("diagonal", uneven, unevenBubbles, { box, x, y ->
                box.contains(x, y) && (box != uneven.last() || x + y > 630)
            }),
            fixture("inset-panel", listOf(grid[0], grid[1], Box(600, 550, 880, 850)),
                listOf(gridBubbles[0], bubble(700, 660), gridBubbles[1])),
            fixture("colored-margin", grid, gridBubbles, background = 0xffdfd9d0.toInt()),
            fixture("spread", listOf(grid[0], grid[2], grid[1], grid[3]),
                listOf(gridBubbles[0], gridBubbles[2], gridBubbles[1], gridBubbles[3])),
            fixture("borderless", emptyList(), readingOrder(gridBubbles), background = DARK),
            fixture("crossing", grid, readingOrder(gridBubbles + bubble(535, 510))),
            fixture("silent-last", grid, gridBubbles.dropLast(1)),
            fixture("zero", grid, emptyList()),
            fixture("one", grid, gridBubbles.take(1))
        )
    }

    // Separate panel geometry from assignment. An ambiguous page uses the current product order.
    private fun assign(page: Page, panels: List<Box>): List<Bubble>? {
        // Oracle uses the same assignment as the trial, with independently labeled boxes.
        return assignPanelBubbles(page.bubbles.reversed(), panels).bubbles
    }

    private fun strictOrder(panels: List<Box>, overlapPercent: Int = 0): List<Box>? {
        if (panels.size <= 1) return panels
        for (horizontal in listOf(true, false)) {
            val sorted = panels.sortedBy { if (horizontal) it.top else it.left }
            for (index in 1 until sorted.size) {
                val first = sorted.take(index)
                val second = sorted.drop(index)
                val start = if (horizontal) second.first().top else second.first().left
                val crosses = first.any {
                    val near = if (horizontal) it.top else it.left
                    val far = if (horizontal) it.bottom else it.right
                    (far - start) * 100 > (far - near) * overlapPercent
                }
                if (crosses) continue
                val leading = strictOrder(if (horizontal) first else second, overlapPercent) ?: continue
                val trailing = strictOrder(if (horizontal) second else first, overlapPercent) ?: continue
                return leading + trailing
            }
        }
        return null
    }

    private fun area(box: Box) = (box.right - box.left) * (box.bottom - box.top)

    private fun overlap(a: Box, b: Box) =
        (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0) *
            (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)

    private fun matchedPanels(predictions: List<Box>, truth: List<Box>): Int {
        val owners = IntArray(truth.size) { -1 }

        fun match(prediction: Int, visited: BooleanArray): Boolean {
            val panel = predictions[prediction]
            for ((index, expected) in truth.withIndex()) {
                val common = overlap(panel, expected)
                if (visited[index] || 2 * common < area(panel) + area(expected) - common) continue
                visited[index] = true
                if (owners[index] == -1 || match(owners[index], visited)) {
                    owners[index] = prediction
                    return true
                }
            }
            return false
        }

        return predictions.indices.count { match(it, BooleanArray(truth.size)) }
    }

    private fun detect(page: Page): List<Box> = detectFixedPanels(WIDTH, HEIGHT) { y, row ->
        for (x in row.indices) row[x] = page.pixel(x, y)
    }

    @Test fun strictBoundingBoxesAvoidTheQuarterOverlapCounterexample() {
        val rightTop = Box(550, 0, 1040, 800)
        val rightBottom = Box(550, 820, 1040, 1000)
        val left = Box(40, 0, 545, 1000)
        val input = listOf(left, rightBottom, rightTop)
        assertEquals(listOf(rightTop, rightBottom, left), strictPanelOrder(input))
        // Allowing 25% overlap admits the row cut at y=820 through the tall left panel.
        assertEquals(listOf(rightTop, left, rightBottom), strictOrder(input, overlapPercent = 25))
    }

    @Test fun oracleKeepsTallPanelGroupingAndRejectsACrossingAssignment() {
        val split = tallLeft(5)
        assertEquals(split.bubbles, assign(split, split.panels))
        val crossing = evaluationPages().single { it.name == "crossing" }
        assertEquals(null, assign(crossing, crossing.panels))
    }

    @Test fun trialOffNeverReadsPixelsAndOnlyThePersistedOptInEnablesIt() {
        for (value in listOf(null, "off", "true", "invalid")) {
            assertFalse(experimentalPanelOrderEnabled(value))
            assertEquals(null, tryExperimentalPanelOrder(experimentalPanelOrderEnabled(value),
                gridBubbles, WIDTH, HEIGHT) { _, _ -> error("OFF must not read pixels") })
        }
        assertTrue(experimentalPanelOrderEnabled("on"))
    }

    private fun trial(page: Page, bubbles: List<Bubble> = page.bubbles.reversed()): ExperimentalPanelResult =
        checkNotNull(tryExperimentalPanelOrder(true, bubbles, WIDTH, HEIGHT) { y, row ->
            for (x in row.indices) row[x] = page.pixel(x, y)
        })

    @Test fun trialReturnsDiagnosticsWithZeroOrOneBubbleAndReasonsForFallback() {
        val page = tallLeft(5)
        for (count in 0..1) {
            val result = trial(page, page.bubbles.take(count))
            assertEquals(page.panels, result.panels)
            assertEquals(page.bubbles.take(count), result.bubbles)
        }
        val fixtures = evaluationPages().associateBy { it.name }
        assertEquals(PanelOrderFallback.NO_SPLIT, trial(fixtures.getValue("borderless")).fallback)
        assertEquals(PanelOrderFallback.AMBIGUOUS_ASSIGNMENT,
            trial(fixtures.getValue("crossing")).fallback)
        assertEquals(PanelOrderFallback.DETECTION_FAILED,
            tryExperimentalPanelOrder(true, page.bubbles, WIDTH, HEIGHT) { _, _ ->
                error("unavailable bitmap")
            }?.fallback)
    }

    @Test fun trialOrderTravelsThroughExistingReadingSelectionAndStopsAtTheLastBubble() {
        val page = tallLeft(5)
        val result = trial(page)
        val frame = PageSignature.sample(WIDTH, HEIGHT, pixel = page.pixel)
        val selection = BubbleSelection(checkNotNull(result.bubbles))
        val reading = ReadingPage(frame, selection)
        val visited = mutableListOf(selection.current)
        while (selection.next()) visited.add(selection.current)
        assertEquals(page.bubbles, visited)
        assertFalse(selection.hasNext)
        assertFalse(selection.next())

        reading.awaitFrame()
        DirectSelectionCheck(reading, 1).inspect(frame,
            showSelection = { assertEquals(page.bubbles[1], selection.current) },
            recheck = { error("same page should not request another frame") },
            changed = { error("same page should not trigger recognition") },
            unavailable = { error("page is available") })
        assertFalse(reading.awaitingFrame)
    }

    @Test fun comparesFixedFixturesWithoutDroppingOrDuplicatingBubbles() {
        val pages = evaluationPages()
        val pixels = IntArray(WIDTH * HEIGHT)
        val lanes = listOf("current", "oracle", "fixed", "components")
        for (lane in lanes) {
            var exact = 0
            var independentExact = 0
            var independentCount = 0
            var independentAdjacent = 0
            var independentTransitions = 0
            var compatibilityExact = 0
            var zeroOneExact = 0
            var spreadOrder = emptyList<Int>()
            var adjacent = 0
            var transitions = 0
            var matched = 0
            var predicted = 0
            var expected = 0
            var fallback = 0
            var acceptedWrong = 0
            var wrongLast = 0
            val times = mutableListOf<Long>()
            val failures = mutableListOf<String>()
            for (fixture in pages) {
                for (offset in pixels.indices) pixels[offset] = fixture.pixel(offset % WIDTH, offset / WIDTH)
                val page = fixture.copy(pixel = { x, y -> pixels[y * WIDTH + x] })
                fun detectPanels() = when (lane) {
                    "oracle" -> page.panels
                    "fixed" -> detect(page)
                    else -> emptyList()
                }
                fun measure(): Triple<List<Box>, Boolean, List<Bubble>> {
                    val start = System.nanoTime()
                    val trial = if (lane == "components") trial(page) else null
                    val panels = trial?.panels ?: detectPanels()
                    val ordered = when (lane) {
                        "current" -> current(page)
                        "components" -> trial?.bubbles
                        else -> assign(page, panels)
                    }
                    val actual = ordered ?: current(page)
                    times.add(System.nanoTime() - start)
                    return Triple(panels, ordered != null, actual)
                }
                val (panels, accepted, actual) = measure()
                repeat(2) { measure() }
                if (!accepted) fallback++
                if (accepted && page.name != "spread" && actual != page.bubbles) acceptedWrong++
                assertEquals(page.name, page.bubbles.toSet(), actual.toSet())
                assertEquals(page.name, page.bubbles.size, actual.size)
                if (actual == page.bubbles) exact++ else failures.add(page.name)
                if (actual.lastOrNull() != page.bubbles.lastOrNull()) wrongLast++
                val truth = page.bubbles.zipWithNext()
                val correctTransitions = actual.zipWithNext().count { it in truth }
                transitions += truth.size
                adjacent += correctTransitions
                when (page.name) {
                    "spread" -> spreadOrder = actual.map(page.bubbles::indexOf)
                    "borderless", "crossing" -> if (actual == page.bubbles) compatibilityExact++
                    "zero", "one" -> if (actual == page.bubbles) zeroOneExact++
                    else -> {
                        independentCount++
                        independentTransitions += truth.size
                        independentAdjacent += correctTransitions
                        if (actual == page.bubbles) independentExact++
                    }
                }
                val matchedHere = matchedPanels(panels, page.panels)
                if (lane == "fixed" || lane == "components") {
                    if (matchedHere != panels.size || matchedHere != page.panels.size || !accepted) {
                        println("$lane ${page.name} boxes=$matchedHere/${panels.size}/${page.panels.size} " +
                            "usedCurrent=${!accepted}")
                    }
                }
                matched += matchedHere
                predicted += panels.size
                expected += page.panels.size
            }
            val sortedTimes = times.sorted()
            println("$lane historicalExact=$exact/${pages.size} adjacent=$adjacent/$transitions " +
                "independent=$independentExact/$independentCount " +
                "independentAdjacent=$independentAdjacent/$independentTransitions " +
                "compatibility=$compatibilityExact/2 zeroOne=$zeroOneExact/2 spreadUnscored=$spreadOrder " +
                "panels=$matched/$predicted/$expected fallback=$fallback wrongAccepted=$acceptedWrong wrongLast=$wrongLast " +
                "medianMs=${sortedTimes[sortedTimes.size / 2] / 1e6} " +
                "p95Ms=${sortedTimes[(sortedTimes.size * 95 + 99) / 100 - 1] / 1e6} " +
                "failures=$failures")
        }
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val DARK = 0xff626270.toInt()
        const val WHITE = -1
    }
}
