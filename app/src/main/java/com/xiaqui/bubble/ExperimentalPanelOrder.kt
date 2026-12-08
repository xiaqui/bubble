package com.xiaqui.bubble

import java.util.BitSet

internal const val PANEL_ORDER_PREFERENCE = "experimental_panel_order"

internal fun experimentalPanelOrderEnabled(value: String?): Boolean = value == "on"

internal enum class PanelOrderFallback {
    NO_SPLIT, AMBIGUOUS_ORDER, AMBIGUOUS_ASSIGNMENT, DETECTION_FAILED
}

internal data class ExperimentalPanelResult(
    val panels: List<Box>,
    val bubbles: List<Bubble>?,
    val fallback: PanelOrderFallback? = null
)

/** Resolves the trial order or leaves the original product sorter in charge of the entire page. */
internal fun tryExperimentalPanelOrder(
    enabled: Boolean, bubbles: List<Bubble>, width: Int, height: Int,
    readRow: (Int, IntArray) -> Unit
): ExperimentalPanelResult? {
    if (!enabled) return null
    return try {
        assignPanelBubbles(bubbles, detectFixedPanels(width, height, readRow))
    } catch (_: RuntimeException) {
        ExperimentalPanelResult(emptyList(), null, PanelOrderFallback.DETECTION_FAILED)
    }
}

internal fun assignPanelBubbles(bubbles: List<Bubble>, panels: List<Box>): ExperimentalPanelResult {
    if (panels.size < 2) return ExperimentalPanelResult(panels, null, PanelOrderFallback.NO_SPLIT)
    val ordered = strictPanelOrder(panels)
        ?: return ExperimentalPanelResult(panels, null, PanelOrderFallback.AMBIGUOUS_ORDER)
    val groups = ordered.associateWith { mutableListOf<Bubble>() }
    for (bubble in bubbles) {
        val box = bubble.bounds
        val panel = ordered.singleOrNull { panel ->
            panel.left < box.right && box.left < panel.right &&
                panel.top < box.bottom && box.top < panel.bottom
        }
        if (panel == null || box.left < panel.left || box.right > panel.right ||
            box.top < panel.top || box.bottom > panel.bottom) {
            return ExperimentalPanelResult(ordered, null, PanelOrderFallback.AMBIGUOUS_ASSIGNMENT)
        }
        groups.getValue(panel).add(bubble)
    }
    return ExperimentalPanelResult(ordered, ordered.flatMap { readingOrder(groups.getValue(it)) })
}

internal fun strictPanelOrder(panels: List<Box>): List<Box>? {
    if (panels.size <= 1) return panels
    for (horizontal in listOf(true, false)) {
        val sorted = panels.sortedBy { if (horizontal) it.top else it.left }
        for (index in 1 until sorted.size) {
            val first = sorted.take(index)
            val second = sorted.drop(index)
            val start = if (horizontal) second.first().top else second.first().left
            if (first.any { (if (horizontal) it.bottom else it.right) > start }) continue
            val leading = strictPanelOrder(if (horizontal) first else second) ?: continue
            val trailing = strictPanelOrder(if (horizontal) second else first) ?: continue
            return leading + trailing
        }
    }
    return null
}

/** Reads each source row once. Recursive cuts use only a packed bit per pixel. */
internal fun detectFixedPanels(width: Int, height: Int, readRow: (Int, IntArray) -> Unit): List<Box> {
    if (width <= 0 || height <= 0 || width > Int.MAX_VALUE / height) return emptyList()
    val ink = BitSet(width * height)
    val row = IntArray(width)
    val pageColumns = IntArray(width)
    val pageRows = IntArray(height)
    val rowLeft = IntArray(height) { width }
    val rowRight = IntArray(height)
    for (y in 0 until height) {
        readRow(y, row)
        for (x in row.indices) if (luma(row[x]) < 237) {
            ink.set(y * width + x)
            pageColumns[x]++
            if (pageRows[y]++ == 0) rowLeft[y] = x
            rowRight[y] = x + 1
        }
    }

    fun split(box: Box, depth: Int): List<Box> {
        val columns = if (depth == 0) pageColumns else IntArray(box.width)
        val rows = if (depth == 0) pageRows else IntArray(box.height)
        if (depth > 0) {
            for (y in box.top until box.bottom) {
                val start = y * width
                val left = maxOf(box.left, rowLeft[y])
                val right = minOf(box.right, rowRight[y])
                for (x in left until right) {
                    if (ink[start + x]) {
                        columns[x - box.left]++
                        rows[y - box.top]++
                    }
                }
            }
        }
        val left = columns.indexOfFirst { it > 0 }
        if (left < 0) return emptyList()
        val right = columns.indexOfLast { it > 0 } + 1
        val top = rows.indexOfFirst { it > 0 }
        val bottom = rows.indexOfLast { it > 0 } + 1
        val bounds = Box(box.left + left, box.top + top, box.left + right, box.top + bottom)
        for (horizontal in listOf(true, false)) {
            if (depth == 8) break
            val profile = if (horizontal) rows else columns
            val axisStart = if (horizontal) top else left
            val axisEnd = if (horizontal) bottom else right
            var index = axisStart + 40
            while (index < axisEnd - 40) {
                val first = index
                while (index < axisEnd - 40 && profile[index] == 0) index++
                if (index - first >= 3) {
                    val cut = (first + index) / 2
                    val parts = if (horizontal) {
                        val y = box.top + cut
                        listOf(bounds.copy(bottom = y), bounds.copy(top = y))
                    } else {
                        val x = box.left + cut
                        listOf(bounds.copy(right = x), bounds.copy(left = x))
                    }
                    return parts.flatMap { split(it, depth + 1) }
                }
                if (index == first) index++
            }
        }
        return listOf(bounds).filter { it.width * it.height >= width * height / 100 }
    }

    return split(Box(0, 0, width, height), 0)
}
