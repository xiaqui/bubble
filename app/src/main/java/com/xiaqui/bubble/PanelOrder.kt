package com.xiaqui.bubble

/** Finds continuous light gutters in a small sample of the original page. */
internal fun panelReadingOrder(
    bubbles: List<Bubble>, width: Int, height: Int, modeButton: Box? = null, status: StatusMask? = null, pixel: (Int, Int) -> Int
): List<Bubble> {
    if (bubbles.size < 2) return bubbles
    val columns = minOf(width, 144)
    val rows = minOf(height, 144)
    val light = BooleanArray(columns * rows)
    val known = BooleanArray(light.size)
    for (index in light.indices) {
        val x = (index % columns * width + width / 2) / columns
        val y = (index / columns * height + height / 2) / rows
        known[index] = modeButton?.contains(x, y) != true && status?.covers(x, y) != true
        light[index] = known[index] && luma(pixel(x, y)) >= 237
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

            fun sampleIndex(offset: Int, cross: Int): Int {
                val line = start + offset
                return if (acrossRows) line * columns + cross else cross * columns + line
            }

            val span = crossEnd - crossStart
            val lineTone = IntArray(end - start) { offset ->
                var compared = 0
                var lit = 0
                for (cross in crossStart until crossEnd) {
                    val index = sampleIndex(offset, cross)
                    if (known[index]) compared++
                    if (light[index]) lit++
                }
                when {
                    compared * 2 < span -> 0
                    lit * 100 >= compared * 96 -> 1
                    lit * 100 <= compared * 80 -> -1
                    else -> 0
                }
            }
            val gutters = mutableListOf<IntRange>()
            var line = 0
            while (line < lineTone.size) {
                val first = line
                while (line < lineTone.size && lineTone[line] == 1) line++
                if (line - first >= 2 && first > 0 && line < lineTone.size)
                    gutters.add(first until line)
                if (line == first) line++
            }

            val probe = maxOf(3, (end - start) / 12)
            for (gutter in gutters.sortedByDescending { it.last - it.first }) {
                val before = (maxOf(0, gutter.first - probe) until gutter.first)
                val after = (gutter.last + 1 until minOf(lineTone.size, gutter.last + 1 + probe))
                if (before.none { lineTone[it] == -1 } ||
                    after.none { lineTone[it] == -1 }) continue
                // A dark line continuing through the gap can be the frame of a panel spanning it.
                val crossedByFrame = (crossStart until crossEnd).any { cross ->
                    fun isDark(offset: Int): Boolean {
                        val index = sampleIndex(offset, cross)
                        return known[index] && !light[index]
                    }
                    gutter.all(::isDark) && before.all(::isDark) && after.all(::isDark)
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
