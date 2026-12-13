package com.xiaqui.bubble

internal const val PANEL_ORDER_PREFERENCE = "experimental_panel_order"

internal fun experimentalPanelOrderEnabled(value: String?): Boolean = value == "on"

internal enum class PanelOrderFallback {
    NO_SPLIT, AMBIGUOUS_ORDER, AMBIGUOUS_ASSIGNMENT, DETECTION_FAILED,
    ROI_UNKNOWN, UNCERTAIN_COMPONENTS, CONFLICTING_ORDERS, BUDGET_EXCEEDED
}

internal data class ExperimentalPanelResult(
    val panels: List<Box>,
    val bubbles: List<Bubble>?,
    val fallback: PanelOrderFallback? = null,
    val roi: Box? = null
)

internal data class PanelSpan(val y: Int, val left: Int, val right: Int) {
    val width get() = right - left
}

internal data class PanelShape(
    val bounds: Box, val rows: List<PanelSpan>, val narrowHorizontalConnection: Boolean = false
)

private const val MAX_PIXELS = 4_200_000L
private const val MAX_DIMENSION = 4096
private const val MAX_RUNS = 96_000
private const val MAX_PANELS = 24
private const val MAX_BUBBLES = 64
internal const val MAX_PANEL_HYPOTHESES = 128

private class PanelBudgetExceeded : RuntimeException()

private fun panelFallback(reason: PanelOrderFallback, roi: Box? = null, panels: List<Box> = emptyList()) =
    ExperimentalPanelResult(panels, null, reason, roi)

/** All coordinates stay in the source bitmap. OFF does not ask for any rows. */
internal fun tryExperimentalPanelOrder(
    enabled: Boolean, bubbles: List<Bubble>, width: Int, height: Int,
    usable: Box = Box(0, 0, width, height), overlay: Box? = null,
    readRow: (Int, IntArray) -> Unit
): ExperimentalPanelResult? {
    if (!enabled) return null
    val usableRoi = Box(0, 0, width, height).intersect(usable)
        ?: return panelFallback(PanelOrderFallback.ROI_UNKNOWN)
    if (usableRoi.width < 48 || usableRoi.height < 48) return panelFallback(PanelOrderFallback.ROI_UNKNOWN)
    if (width > MAX_DIMENSION || height > MAX_DIMENSION ||
        usableRoi.width.toLong() * usableRoi.height > MAX_PIXELS || bubbles.size > MAX_BUBBLES)
        return panelFallback(PanelOrderFallback.BUDGET_EXCEEDED, usableRoi)

    return try {
        val page = scanPanels(width, usableRoi, overlay, readRow)
        val roi = shadowFreeRoi(usableRoi, page, bubbles)
            ?: return panelFallback(PanelOrderFallback.ROI_UNKNOWN, usableRoi)
        val shapes = connectedPanels(roi, page)
        val boxes = shapes.map { it.bounds }
        when {
            shapes.size < 2 -> panelFallback(PanelOrderFallback.NO_SPLIT, roi, boxes)
            shapes.size > MAX_PANELS -> panelFallback(PanelOrderFallback.BUDGET_EXCEEDED, roi, boxes)
            hasUncertainComponents(shapes) ->
                panelFallback(PanelOrderFallback.UNCERTAIN_COMPONENTS, roi, boxes)
            else -> {
                val order = shapeOrder(shapes)
                    ?: return panelFallback(PanelOrderFallback.AMBIGUOUS_ORDER, roi, boxes)
                val orderedBoxes = order.map { it.bounds }
                val options = panelMembership(bubbles, order)
                    ?: return panelFallback(PanelOrderFallback.AMBIGUOUS_ASSIGNMENT, roi, orderedBoxes)
                val (indices, fallback) = resolvePanelHypotheses(bubbles, order.size, options)
                ExperimentalPanelResult(orderedBoxes, indices?.map(bubbles::get), fallback, roi)
            }
        }
    } catch (_: PanelBudgetExceeded) {
        panelFallback(PanelOrderFallback.BUDGET_EXCEEDED, usableRoi)
    } catch (_: RuntimeException) {
        panelFallback(PanelOrderFallback.DETECTION_FAILED, usableRoi)
    }
}

private data class InkRows(
    val runs: List<PanelSpan>,
    val inkByRow: IntArray,
    val toneByRow: IntArray,
    val variationByRow: IntArray
)

private fun scanPanels(width: Int, roi: Box, overlay: Box?, readRow: (Int, IntArray) -> Unit): InkRows {
    val runs = ArrayList<PanelSpan>()
    val counts = IntArray(roi.height)
    val tones = IntArray(roi.height)
    val variations = IntArray(roi.height)
    val row = IntArray(width)
    for (y in roi.top until roi.bottom) {
        val offset = y - roi.top
        readRow(y, row)
        var start = -1
        var minimum = 256
        var maximum = -1
        for (x in roi.left until roi.right) {
            val tone = if (overlay?.contains(x, y) == true) -1 else luma(row[x])
            if (tone >= 0) {
                minimum = minOf(minimum, tone)
                maximum = maxOf(maximum, tone)
            }
            if (tone in 0 until 237) {
                if (start < 0) start = x
            } else if (start >= 0) {
                if (runs.size == MAX_RUNS) throw PanelBudgetExceeded()
                runs.add(PanelSpan(y, start, x))
                counts[offset] += x - start
                start = -1
            }
        }
        if (start >= 0) {
            if (runs.size == MAX_RUNS) throw PanelBudgetExceeded()
            runs.add(PanelSpan(y, start, roi.right))
            counts[offset] += roi.right - start
        }
        if (minimum <= maximum) {
            tones[offset] = (minimum + maximum) / 2
            variations[offset] = maximum - minimum
        } else variations[offset] = 255
    }
    return InkRows(runs, counts, tones, variations)
}

private fun shadowFreeRoi(roi: Box, page: InkRows, bubbles: List<Bubble>): Box? {
    // Edge-attached system separators may precede a much longer blank fringe.
    fun edgeTrim(row: (Int) -> Int): Int? {
        val edgeTone = page.toneByRow[row(0)]
        if (edgeTone >= 160) return 0
        var end = 0
        while (end < roi.height && page.inkByRow[row(end)] * 100 >= roi.width * 99 &&
            page.variationByRow[row(end)] <= 18 &&
            page.toneByRow[row(end)] <= edgeTone + 12) end++
        if (end == 0 || end + 3 > roi.height) return 0
        if ((end until end + 3).any {
                val index = row(it)
                page.variationByRow[index] > 18 || page.toneByRow[index] < maxOf(160, edgeTone + 13)
            }) return 0
        return end.takeIf { it * 100 < roi.height * 3 }
    }

    fun viewportTrim(row: (Int) -> Int): Int? {
        val edge = edgeTrim(row) ?: return null
        var fringeTone = page.toneByRow[row(edge)]
        if (fringeTone < 160 || page.variationByRow[row(edge)] > 18) return edge
        val minFringe = (roi.height / 64).coerceIn(6, 24)
        var fringeStart = edge
        var bandStart = edge + 1
        while (bandStart < roi.height) {
            val index = row(bandStart)
            val tone = page.toneByRow[index]
            if (page.variationByRow[index] > 18 || tone < fringeTone - 12) break
            if (tone > fringeTone + 12) {
                fringeStart = bandStart
                fringeTone = tone
            }
            bandStart++
        }
        if (bandStart - fringeStart < minFringe || bandStart == roi.height) return edge

        // A change in a quiet fringe alone cannot locate white page content.
        fun shadow(index: Int): Boolean = page.variationByRow[index] <= 18 &&
            page.toneByRow[index] < 237 && page.toneByRow[index] <= fringeTone - 13

        if (!shadow(row(bandStart))) {
            return if (page.inkByRow[row(edge)] * 100 >= roi.width * 99) null else edge
        }
        var bandEnd = bandStart + 1
        while (bandEnd < roi.height && shadow(row(bandEnd))) bandEnd++
        // An interior band large enough to be a full-width panel is ambiguous.
        val bandHeight = bandEnd - bandStart
        if (bandHeight * 100 >= roi.height * 3 || bandHeight > roi.width / 24) return null

        // Confirm that the far side contains art, but keep any white panel rows
        // immediately after the band inside the proposed viewport.
        val confirmationEnd = minOf(roi.height, bandEnd + (roi.height / 8).coerceIn(12, 160))
        val activity = (bandEnd until confirmationEnd).count { page.variationByRow[row(it)] >= 28 }
        return if (activity >= 3) bandEnd else null
    }

    val topTrim = viewportTrim { it } ?: return null
    val bottomTrim = viewportTrim { roi.height - 1 - it } ?: return null
    val crop = roi.copy(top = roi.top + topTrim, bottom = roi.bottom - bottomTrim)
    if (crop.height < maxOf(48, roi.height / 3) ||
        bubbles.any { bubble -> bubble.bounds.intersect(crop) == null ||
            bubble.bounds.top < crop.top && crop.top > roi.top ||
            bubble.bounds.bottom > crop.bottom && crop.bottom < roi.bottom }) return null
    return crop
}

/** Eight-connected scanline components. The only labels are one parent per run. */
private fun connectedPanels(roi: Box, page: InkRows): List<PanelShape> {
    val first = page.runs.indexOfFirst { it.y >= roi.top }
    if (first < 0) return emptyList()
    val parents = IntArray(page.runs.size) { it }
    val sizes = IntArray(page.runs.size) { 1 }
    fun root(index: Int): Int {
        var i = index
        while (parents[i] != i) {
            parents[i] = parents[parents[i]]
            i = parents[i]
        }
        return i
    }
    var previousStart = first
    var rowStart = first
    for (y in roi.top until roi.bottom) {
        var current = rowStart
        var previous = previousStart
        while (current < page.runs.size && page.runs[current].y == y) {
            val run = page.runs[current]
            while (previous < rowStart && page.runs[previous].right < run.left) previous++
            var other = previous
            while (other < rowStart && page.runs[other].left <= run.right) {
                val a = root(current)
                val b = root(other++)
                if (a == b) continue
                if (sizes[a] >= sizes[b]) {
                    parents[b] = a
                    sizes[a] += sizes[b]
                } else {
                    parents[a] = b
                    sizes[b] += sizes[a]
                }
            }
            current++
        }
        previousStart = rowStart
        rowStart = current
    }

    val runsByRoot = mutableMapOf<Int, MutableList<PanelSpan>>()
    for (i in first until rowStart) {
        runsByRoot.getOrPut(root(i)) { mutableListOf() }.add(page.runs[i])
    }
    return runsByRoot.values.mapNotNull { runs ->
        val bounds = Box(runs.minOf { it.left }, runs.first().y, runs.maxOf { it.right }, runs.last().y + 1)
        if (bounds.width * 100 < roi.width * 3 || bounds.height * 100 < roi.height * 3 ||
            bounds.width.toLong() * bounds.height * 100 < roi.width.toLong() * roi.height) return@mapNotNull null
        val rows = ArrayList<PanelSpan>(bounds.height)
        val columnChanges = IntArray(bounds.width + 1)
        for (run in runs) {
            val last = rows.lastOrNull()
            if (last != null && last.y == run.y) rows[rows.lastIndex] = last.copy(right = run.right)
            else rows.add(run)
            columnChanges[run.left - bounds.left]++
            columnChanges[run.right - bounds.left]--
        }
        PanelShape(bounds, rows, hasNarrowHorizontalConnection(columnChanges, bounds.height))
    }
}

private fun hasNarrowHorizontalConnection(changes: IntArray, height: Int): Boolean {
    val width = changes.lastIndex
    var active = 0
    // Materialize the projection in place. Require two supported interior flanks.
    for (x in 0 until width) {
        active += changes[x]
        changes[x] = active
    }
    val support = maxOf(3, height / 6)
    val margin = maxOf(3, width / 8)
    var x = margin
    while (x < width - margin) {
        if (changes[x] * 12 >= height) {
            x++
            continue
        }
        val first = x
        while (x < width - margin && changes[x] * 12 < height) x++
        if (first >= margin + 3 && x <= width - margin - 3 && x - first <= width / 3 &&
            (first - 3 until first).all { changes[it] >= support } &&
            (x until x + 3).all { changes[it] >= support }) return true
    }
    return false
}

private fun hasUncertainComponents(shapes: List<PanelShape>): Boolean = shapes.any { shape ->
    val bounds = shape.bounds
    val isThinBridge = shape.rows.any { row ->
        row.y > bounds.top + bounds.height / 8 && row.y < bounds.bottom - bounds.height / 8 &&
            row.width * 12 < bounds.width
    }
    isThinBridge || shape.narrowHorizontalConnection || shapes.any { other ->
        shape !== other && bounds.intersect(other.bounds) == other.bounds
    }
}

/** A cut must clear every row span of every component. No bbox overlap relaxation. */
internal fun shapeOrder(shapes: List<PanelShape>): List<PanelShape>? {
    data class Projection(val shape: PanelShape, val low: Int, val high: Int)
    fun split(group: List<PanelShape>, horizontal: Boolean, shear: Int): Pair<List<PanelShape>, List<PanelShape>>? {
        val projected = group.map { shape ->
            val lo = shape.rows.minOf {
                if (horizontal) 100 * it.y + minOf(shear * it.left, shear * it.right)
                else 100 * it.left + shear * it.y
            }
            val hi = shape.rows.maxOf {
                if (horizontal) 100 * (it.y + 1) + maxOf(shear * it.left, shear * it.right)
                else 100 * it.right + shear * it.y + maxOf(0, shear)
            }
            Projection(shape, lo - if (!horizontal) maxOf(0, -shear) else 0, hi)
        }.sortedBy { it.low }
        var high = projected.first().high
        for (index in 1 until projected.size) {
            val next = projected[index]
            if (high <= next.low) {
                val left = projected.take(index).map { it.shape }
                val right = projected.drop(index).map { it.shape }
                return if (horizontal) left to right else right to left
            }
            high = maxOf(high, next.high)
        }
        return null
    }

    fun order(group: List<PanelShape>): List<PanelShape>? {
        if (group.size < 2) return group
        val axis = split(group, true, 0) ?: split(group, false, 0)
        val cut = axis ?: run {
            val diagonal = listOf(-26, -17, -8, 8, 17, 26).flatMap { shear ->
                listOfNotNull(split(group, true, shear), split(group, false, shear))
            }
            val unique = diagonal.distinctBy { (first, second) -> first.toSet() to second.toSet() }
            unique.singleOrNull()
        } ?: return null
        val first = order(cut.first) ?: return null
        val second = order(cut.second) ?: return null
        return first + second
    }

    return order(shapes)
}

/** Merge source mask intervals row by row before counting coverage. */
internal fun panelMembership(bubbles: List<Bubble>, panels: List<PanelShape>): List<List<Int>>? {
    var maskRows = 0L
    return bubbles.map { bubble ->
        val rows = mutableMapOf<Int, MutableList<Box>>()
        for (run in bubble.mask) {
            val clipped = run.intersect(bubble.bounds) ?: continue
            maskRows += clipped.height
            if (maskRows > MAX_RUNS) throw PanelBudgetExceeded()
            for (y in clipped.top until clipped.bottom) rows.getOrPut(y) { mutableListOf() }.add(clipped)
        }
        val covered = LongArray(panels.size)
        var total = 0L
        fun tally(y: Int, left: Int, right: Int) {
            total += right - left
            for ((index, panel) in panels.withIndex()) {
                val span = panel.rows.getOrNull(y - panel.bounds.top) ?: continue
                covered[index] += (minOf(right, span.right) - maxOf(left, span.left)).coerceAtLeast(0).toLong()
            }
        }
        for ((y, runs) in rows) {
            val sorted = runs.sortedBy { it.left }
            var left = sorted.first().left
            var right = sorted.first().right
            for (run in sorted.drop(1)) {
                if (run.left > right) {
                    tally(y, left, right)
                    left = run.left
                    right = run.right
                } else right = maxOf(right, run.right)
            }
            tally(y, left, right)
        }
        if (total == 0L) return null
        val ranked = panels.indices.sortedByDescending { covered[it] }
        val best = ranked.firstOrNull() ?: return null
        val second = ranked.getOrNull(1)?.let { covered[it] } ?: 0
        if (covered[best] * 100 >= total * 75 && (covered[best] - second) * 100 >= total * 25 &&
            second * 100 < total * 20)
            listOf(best)
        else {
            // Significant membership in more than one shape is explicitly tested as alternatives.
            val plausible = ranked.filter { covered[it] * 100 >= total * 20 }
            if (plausible.size < 2 || plausible.sumOf { covered[it] } * 100 < total * 75) return null
            plausible
        }
    }
}

internal fun resolvePanelHypotheses(
    bubbles: List<Bubble>, panelCount: Int, options: List<List<Int>>
): Pair<List<Int>?, PanelOrderFallback?> {
    if (options.size != bubbles.size || options.any { optionsForBubble ->
            optionsForBubble.isEmpty() || optionsForBubble.any { it !in 0 until panelCount } ||
                optionsForBubble.distinct().size != optionsForBubble.size
        }) return null to PanelOrderFallback.AMBIGUOUS_ASSIGNMENT
    var hypotheses = 1
    for (choice in options) {
        if (hypotheses > MAX_PANEL_HYPOTHESES / choice.size) return null to PanelOrderFallback.BUDGET_EXCEEDED
        hypotheses *= choice.size
    }
    // Geometry lookup uses object identity so equal-value candidates do not collapse into one ID.
    val identities = java.util.IdentityHashMap<Bubble, Int>()
    for ((index, bubble) in bubbles.withIndex()) {
        if (identities.put(bubble, index) != null) return null to PanelOrderFallback.UNCERTAIN_COMPONENTS
    }
    val groups = List(panelCount) { mutableListOf<Bubble>() }
    var accepted: List<Int>? = null
    fun check(index: Int): Boolean {
        if (index == bubbles.size) {
            val ids = groups.flatMap { group -> readingOrder(group).map(identities::getValue) }
            if (ids.size != bubbles.size || ids.toSet().size != bubbles.size) return false
            if (accepted == null) accepted = ids
            return accepted == ids
        }
        for (panel in options[index]) {
            val group = groups[panel]
            group.add(bubbles[index])
            val matches = check(index + 1)
            group.removeAt(group.lastIndex)
            if (!matches) return false
        }
        return true
    }
    return if (check(0)) accepted to null else null to PanelOrderFallback.CONFLICTING_ORDERS
}
