package com.xiaqui.bubble

import kotlin.math.exp

/**
 * Detect candidates from the raw foreground and confidence outputs on a two-pixel grid.
 * After selection, create their display masks as horizontal runs in source coordinates.
 */
internal fun extractMasks(
    width: Int,
    height: Int,
    mapping: Letterbox,
    modeButton: Box? = null,
    status: StatusMask? = null,
    logit: (x: Int, y: Int, channel: Int) -> Float
): List<Bubble> {
    val step = 2
    val columns = (width + step - 1) / step
    val rows = (height + step - 1) / step
    val blockers = status?.boxes.orEmpty() + listOfNotNull(modeButton)
    // Mark once per covered cell, without scanning every window at every pixel.
    val labels = IntArray(columns * rows)
    for (box in blockers) {
        val rect = mapping.modelBounds(box).intersect(Box(0, 0, width, height)) ?: continue
        for (y in rect.top / step..(rect.bottom - 1) / step) {
            labels.fill(EXCLUDED, y * columns + rect.left / step, y * columns + (rect.right - 1) / step + 1)
        }
    }
    for (index in labels.indices) {
        if (labels[index] == EXCLUDED) continue
        val x = index % columns * step
        val y = index / columns * step
        if (mapping.content.contains(x, y) && logit(x, y, 0) >= 0f) labels[index] = UNVISITED
    }
    val queue = IntArray(labels.size)
    val detections = mutableListOf<DetectedComponent>()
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
        detections.add(DetectedComponent(component, score, tail, Box(left, top, right + 1, bottom + 1), bounds))
    }
    val adopted = detections.sortedByDescending { it.score }.take(48)
    val isAdopted = BooleanArray(component + 1)
    for (candidate in adopted) isAdopted[candidate.label] = true
    return adopted.map { candidate ->
        val cells = candidate.cells
        val display = DisplayMask(labels, columns, candidate, isAdopted, queue)
        val strips = mutableListOf<Box>()
        for (y in cells.top until cells.bottom) {
            var x = cells.left
            while (x < cells.right) {
                if (!display.contains(x, y)) {
                    x++
                    continue
                }
                val first = x++
                while (x < cells.right && display.contains(x, y)) x++
                val source = mapping.source(Box(first * step, y * step, x * step, (y + 1) * step)) ?: continue
                // Inverse rounding can reach a window even from a neighboring cell.
                if (blockers.none { it.left < source.right && it.right > source.left &&
                        it.top < source.bottom && it.bottom > source.top }) strips.add(source)
                else {
                    var parts = listOf(source)
                    for (box in blockers) parts = parts.flatMap { excluding(it, box) }
                    strips.addAll(parts)
                }
            }
        }
        Bubble(candidate.bounds, strips)
    }
}

private data class DetectedComponent(
    val label: Int, val score: Double, val foregroundCells: Int, val cells: Box, val bounds: Box
)

/** Classify the complement of this candidate without changing the raw component labels. */
private class DisplayMask(
    private val labels: IntArray, private val columns: Int, candidate: DetectedComponent,
    isAdopted: BooleanArray, queue: IntArray
) {
    private val cells = candidate.cells
    private val component = candidate.label
    private val interior = if (cells.width >= 3 && cells.height >= 3 &&
        candidate.foregroundCells * 4 >= cells.width * cells.height) {
        findInterior(isAdopted, queue)
    } else null

    fun contains(x: Int, y: Int): Boolean {
        val label = labels[y * columns + x]
        return label == component ||
            label != EXCLUDED && interior?.get(localIndex(x, y)) == RESTORED
    }

    private fun localIndex(x: Int, y: Int): Int =
        (y - cells.top) * cells.width + x - cells.left

    private fun findInterior(isAdopted: BooleanArray, queue: IntArray): ByteArray {
        val state = ByteArray(cells.width * cells.height)
        var tail = 0
        fun enqueue(x: Int, y: Int) {
            val offset = localIndex(x, y)
            val index = y * columns + x
            if (state[offset] != UNSEEN || labels[index] == component) return
            state[offset] = VISITED
            queue[tail++] = index
        }

        for (y in cells.top until cells.bottom) {
            for (x in cells.left until cells.right) {
                tail = 0
                enqueue(x, y)
                if (tail == 0) continue
                var head = 0
                var canRestore = true
                while (head < tail) {
                    val index = queue[head++]
                    val cx = index % columns
                    val cy = index / columns
                    val label = labels[index]
                    if (cx == cells.left || cx == cells.right - 1 ||
                        cy == cells.top || cy == cells.bottom - 1 ||
                        label > BACKGROUND && isAdopted[label]) canRestore = false

                    // Diagonal openings reach the outside too. An excluded region can connect
                    // to the outside, but its own samples never become part of the display.
                    for (ny in maxOf(cy - 1, cells.top)..minOf(cy + 1, cells.bottom - 1)) {
                        for (nx in maxOf(cx - 1, cells.left)..minOf(cx + 1, cells.right - 1)) {
                            enqueue(nx, ny)
                        }
                    }
                }
                if (canRestore) {
                    for (i in 0 until tail) {
                        val index = queue[i]
                        state[localIndex(index % columns, index / columns)] = RESTORED
                    }
                }
            }
        }
        return state
    }

    private companion object {
        const val UNSEEN: Byte = 0
        const val VISITED: Byte = 1
        const val RESTORED: Byte = 2
    }
}

private const val BACKGROUND = 0
private const val UNVISITED = -1
private const val EXCLUDED = -2
private fun sigmoid(logit: Float): Double = 1.0 / (1.0 + exp(-logit.toDouble()))
