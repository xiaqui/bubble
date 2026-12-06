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
    val labels = IntArray(columns * rows) { index ->
        val x = index % columns * step
        val y = index / columns * step
        val covered = excluded != null && x < excluded.right && x + step > excluded.left &&
            y < excluded.bottom && y + step > excluded.top
        if (!covered && mapping.content.contains(x, y) && logit(x, y, 0) >= 0f) UNVISITED else 0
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

private const val UNVISITED = -1
private fun sigmoid(logit: Float): Double = 1.0 / (1.0 + exp(-logit.toDouble()))
