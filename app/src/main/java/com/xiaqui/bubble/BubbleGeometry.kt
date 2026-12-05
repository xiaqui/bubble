package com.xiaqui.bubble

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom

    fun union(other: Box) = Box(
        minOf(left, other.left), minOf(top, other.top),
        maxOf(right, other.right), maxOf(bottom, other.bottom)
    )

    fun intersect(other: Box): Box? {
        val intersection = Box(
            maxOf(left, other.left), maxOf(top, other.top),
            minOf(right, other.right), minOf(bottom, other.bottom)
        )
        return intersection.takeIf { it.width > 0 && it.height > 0 }
    }
}

internal data class Bubble(val bounds: Box, val mask: List<Box> = listOf(bounds))

internal fun readingOrder(bubbles: List<Bubble>): List<Bubble> {
    val remaining = bubbles.sortedWith(compareBy({ it.bounds.top }, { -it.bounds.right })).toMutableList()
    val ordered = ArrayList<Bubble>(remaining.size)
    while (remaining.isNotEmpty()) {
        val anchor = remaining.first().bounds
        val row = remaining.filter {
            val box = it.bounds
            val overlap = minOf(box.bottom, anchor.bottom) - maxOf(box.top, anchor.top)
            overlap >= minOf(anchor.height, box.height) * 0.5f
        }
        ordered.addAll(row.sortedByDescending { it.bounds.centerX })
        remaining.removeAll(row.toSet())
    }
    return ordered
}

internal fun zoomPlacement(source: Box, view: Box, footer: Int, minWidth: Int): Box {
    val scale = minOf(1.75f, view.width.toFloat() / source.width,
        (view.height - footer).coerceAtLeast(1).toFloat() / source.height)
    val width = maxOf(minWidth, (source.width * scale).roundToInt()).coerceIn(1, view.width)
    val height = (source.height * scale).roundToInt().coerceIn(1, (view.height - footer).coerceAtLeast(1)) + footer
    val left = (source.centerX - width / 2).coerceIn(view.left, (view.right - width).coerceAtLeast(view.left))
    val top = (source.centerY - (height - footer) / 2).coerceIn(view.top, (view.bottom - height).coerceAtLeast(view.top))
    return Box(left, top, left + width, top + height)
}

internal class BubbleSelection(val bubbles: List<Bubble>) {
    private var index = 0
    val current: Bubble get() = bubbles[index]
    val hasPrevious: Boolean get() = index > 0
    fun previous() { if (hasPrevious) index-- }
    fun next(): Boolean {
        if (index >= bubbles.lastIndex) return false
        index++
        return true
    }
}

internal class Letterbox(private val width: Int, private val height: Int, modelWidth: Int, modelHeight: Int) {
    private val scale = minOf(modelWidth.toFloat() / width, modelHeight.toFloat() / height)
    private val contentWidth = (width * scale).roundToInt().coerceIn(1, modelWidth)
    private val contentHeight = (height * scale).roundToInt().coerceIn(1, modelHeight)
    private val left = (modelWidth - contentWidth) / 2
    private val top = (modelHeight - contentHeight) / 2
    val content = Box(left, top, left + contentWidth, top + contentHeight)

    fun source(rect: Box): Box? = rect.intersect(content)?.let {
        Box(
            floor((it.left - left) * width.toDouble() / contentWidth).toInt(),
            floor((it.top - top) * height.toDouble() / contentHeight).toInt(),
            ceil((it.right - left) * width.toDouble() / contentWidth).toInt(),
            ceil((it.bottom - top) * height.toDouble() / contentHeight).toInt()
        )
    }
}

internal class PageSignature private constructor(
    private val width: Int, private val height: Int, private val samples: IntArray
) {
    val isBlack get() = samples.count { it > 12 } < samples.size / 25

    fun matches(current: PageSignature?, covered: Box? = null): Boolean =
        current != null && !current.isBlack && !current.changedFrom(this, covered)

    private fun changedFrom(previous: PageSignature, covered: Box?): Boolean {
        if (width != previous.width || height != previous.height) return true
        var compared = 0
        var changed = 0
        for (index in samples.indices) {
            val x = coordinate(index % COLUMNS, width, COLUMNS, 2)
            val y = coordinate(index / COLUMNS, height, ROWS, 8)
            if (covered?.contains(x, y) == true) continue
            compared++
            if (abs(samples[index] - previous.samples[index]) >= 30) changed++
        }
        return compared > 0 && changed * 100 >= compared * 12
    }

    companion object {
        private const val COLUMNS = 32
        private const val ROWS = 40
        private fun coordinate(index: Int, size: Int, count: Int, margin: Int): Int =
            ((margin + (index + .5f) * (100 - margin * 2) / count) * size / 100)
                .toInt().coerceIn(0, size - 1)

        fun sample(width: Int, height: Int, pixel: (Int, Int) -> Int): PageSignature =
            PageSignature(width, height, IntArray(COLUMNS * ROWS) { index ->
                val x = coordinate(index % COLUMNS, width, COLUMNS, 2)
                val y = coordinate(index / COLUMNS, height, ROWS, 8)
                luma(pixel(x, y))
            })
    }
}

internal fun luma(color: Int): Int =
    (77 * ((color ushr 16) and 255) + 150 * ((color ushr 8) and 255) + 29 * (color and 255)) ushr 8
