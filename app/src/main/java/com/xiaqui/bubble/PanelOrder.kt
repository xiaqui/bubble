package com.xiaqui.bubble

/** Finds continuous light gutters in a small sample of the original page. */
internal fun panelReadingOrder(
    bubbles: List<Bubble>, width: Int, height: Int, pixel: (Int, Int) -> Int
): List<Bubble> {
    if (bubbles.size < 2) return bubbles
    val columns = minOf(width, 144)
    val rows = minOf(height, 144)
    val light = BooleanArray(columns * rows) { index ->
        luma(pixel((index % columns * width + width / 2) / columns,
            (index / columns * height + height / 2) / rows)) >= 237
    }

    fun order(group: List<Bubble>): List<Bubble> {
        if (group.size < 2) return group
        val left = group.minOf { it.bounds.left } * columns / width
        val top = group.minOf { it.bounds.top } * rows / height
        val right = (group.maxOf { it.bounds.right } * columns + width - 1) / width
        val bottom = (group.maxOf { it.bounds.bottom } * rows + height - 1) / height

        fun split(acrossRows: Boolean): Pair<List<Bubble>, List<Bubble>>? {
            val start = if (acrossRows) top else left
            val end = if (acrossRows) bottom else right
            val crossStart = if (acrossRows) left else top
            val crossEnd = if (acrossRows) right else bottom
            if (end - start < 5 || crossEnd - crossStart < 4) return null

            fun isLight(offset: Int, cross: Int): Boolean {
                val line = start + offset
                return if (acrossRows) light[line * columns + cross] else light[cross * columns + line]
            }

            val lightCounts = IntArray(end - start) { offset ->
                (crossStart until crossEnd).count { cross -> isLight(offset, cross) }
            }
            val span = crossEnd - crossStart
            val gutters = mutableListOf<IntRange>()
            var line = 0
            while (line < lightCounts.size) {
                val first = line
                while (line < lightCounts.size && lightCounts[line] * 100 >= span * 96) line++
                if (line - first >= 2 && first > 0 && line < lightCounts.size)
                    gutters.add(first until line)
                if (line == first) line++
            }

            val probe = maxOf(3, (end - start) / 12)
            for (gutter in gutters.sortedByDescending { it.last - it.first }) {
                val before = (maxOf(0, gutter.first - probe) until gutter.first)
                val after = (gutter.last + 1 until minOf(lightCounts.size, gutter.last + 1 + probe))
                if (before.none { lightCounts[it] * 100 <= span * 80 } ||
                    after.none { lightCounts[it] * 100 <= span * 80 }) continue
                // A dark line continuing through the gap can be the frame of a panel spanning it.
                val crossedByFrame = (crossStart until crossEnd).any { cross ->
                    gutter.all { !isLight(it, cross) } &&
                        before.all { !isLight(it, cross) } && after.all { !isLight(it, cross) }
                }
                if (crossedByFrame) continue
                val center = start + (gutter.first + gutter.last + 1) / 2
                val cut = if (acrossRows) center * height / rows else center * width / columns
                if (group.any { bubble ->
                    val box = bubble.bounds
                    if (acrossRows) box.top < cut && box.bottom > cut else box.left < cut && box.right > cut
                }) continue
                val (first, second) = group.partition { bubble ->
                    if (acrossRows) bubble.bounds.bottom <= cut else bubble.bounds.right <= cut
                }
                if (first.isNotEmpty() && second.isNotEmpty())
                    return if (acrossRows) first to second else second to first
            }
            return null
        }

        // Full-width gutters define rows. If they stop at another panel, split the columns first.
        val (first, second) = split(acrossRows = true) ?: split(acrossRows = false)
            ?: return readingOrder(group)
        return order(first) + order(second)
    }

    return order(bubbles)
}
