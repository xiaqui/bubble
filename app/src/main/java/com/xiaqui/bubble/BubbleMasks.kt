package com.xiaqui.bubble

import kotlin.math.exp

/**
 * Extract connected foreground regions from BubblePop's mask and confidence outputs.
 * The prototype samples every second pixel and preserves the mask as horizontal runs.
 */
internal fun extractMasks(
    width: Int,
    height: Int,
    mapping: Letterbox,
    modeButton: Box? = null,
    logit: (x: Int, y: Int, channel: Int) -> Float
): List<Bubble> {
    val step = 2
    val columns = (width + step - 1) / step
    val rows = (height + step - 1) / step
    val excluded = modeButton?.let(mapping::modelBounds)
    fun isCovered(x: Int, y: Int): Boolean = excluded != null &&
        x < excluded.right && x + step > excluded.left && y < excluded.bottom && y + step > excluded.top

    val labels = IntArray(columns * rows) { index ->
        val x = index % columns * step
        val y = index / columns * step
        if (!isCovered(x, y) && mapping.content.contains(x, y) && logit(x, y, 0) >= 0f) UNVISITED else 0
    }
    val queue = IntArray(labels.size)
    val detections = mutableListOf<Pair<Double, Bubble>>()
    var component = 0
    for (start in labels.indices) {
        if (labels[start] != UNVISITED) continue
        component++
        var tail = 1
        queue[0] = start
        labels[start] = component
        var left = columns
        var top = rows
        var right = 0
        var bottom = 0
        var confidence = 0.0
        var head = 0
        fun enqueue(index: Int) {
            if (labels[index] != UNVISITED) return
            labels[index] = component
            queue[tail++] = index
        }
        while (head < tail) {
            val index = queue[head++]
            val x = index % columns
            val y = index / columns
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
            confidence += (sigmoid(logit(x * step, y * step, 0)) +
                sigmoid(logit(x * step, y * step, 2))) / 2
            if (x > 0) enqueue(index - 1)
            if (x + 1 < columns) enqueue(index + 1)
            if (y > 0) enqueue(index - columns)
            if (y + 1 < rows) enqueue(index + columns)
        }
        val score = confidence / tail
        if (tail < 15 || score < .78) continue
        val bounds = mapping.source(Box(left * step, top * step, (right + 1) * step, (bottom + 1) * step))
            ?: continue
        if (bounds.width < 6 || bounds.height < 6) continue
        val cells = Box(left, top, right + 1, bottom + 1)
        // Skip sparse contours and bound the total scanned area across disjoint components.
        if (tail * 4 >= cells.width * cells.height) {
            fillSmallMaskHoles(labels, columns, component, cells, queue, maxCells = minOf(64, tail / 8)) {
                x, y -> isCovered(x * step, y * step)
            }
        }
        val strips = mutableListOf<Box>()
        for (y in top..bottom) {
            var x = left
            while (x <= right) {
                if (labels[y * columns + x] != component) {
                    x++
                    continue
                }
                val first = x++
                while (x <= right && labels[y * columns + x] == component) x++
                mapping.source(Box(first * step, y * step, x * step, (y + 1) * step))?.let(strips::add)
            }
        }
        detections.add(score to Bubble(bounds, strips))
    }
    return detections.sortedByDescending { it.first }.take(48).map { it.second }
}

/** Restore small enclosed holes to the clip so it draws the original page pixels there. */
private fun fillSmallMaskHoles(
    labels: IntArray, columns: Int, component: Int, bounds: Box, queue: IntArray,
    maxCells: Int, isCovered: (Int, Int) -> Boolean
) {
    if (bounds.width < 3 || bounds.height < 3) return
    val visited = BooleanArray(bounds.width * bounds.height)
    var tail = 0
    fun enqueue(x: Int, y: Int) {
        val offset = (y - bounds.top) * bounds.width + x - bounds.left
        val index = y * columns + x
        if (visited[offset] || labels[index] == component) return
        visited[offset] = true
        queue[tail++] = index
    }

    for (y in bounds.top until bounds.bottom) {
        for (x in bounds.left until bounds.right) {
            tail = 0
            enqueue(x, y)
            if (tail == 0) continue
            var head = 0
            var canFill = true
            while (head < tail) {
                val index = queue[head++]
                val cx = index % columns
                val cy = index / columns
                if (cx == bounds.left || cx == bounds.right - 1 ||
                    cy == bounds.top || cy == bounds.bottom - 1 ||
                    labels[index] != 0 || isCovered(cx, cy)) canFill = false

                // An opening through a diagonal also connects this background to the outside.
                for (ny in maxOf(cy - 1, bounds.top)..minOf(cy + 1, bounds.bottom - 1)) {
                    for (nx in maxOf(cx - 1, bounds.left)..minOf(cx + 1, bounds.right - 1)) {
                        enqueue(nx, ny)
                    }
                }
            }
            if (canFill && tail <= maxCells) {
                for (i in 0 until tail) labels[queue[i]] = component
            }
        }
    }
}

private const val UNVISITED = -1
private fun sigmoid(logit: Float): Double = 1.0 / (1.0 + exp(-logit.toDouble()))
