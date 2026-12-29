package com.xiaqui.bubble

internal data class Screen(val width: Int, val height: Int, val dpi: Int, val rotation: Int)

/** Ignore completion of an earlier resize, including portrait -> landscape -> portrait. */
internal class DisplayGeometry {
    private var revision = 0L
    var resizing = false
        private set

    fun begin(): Long {
        resizing = true
        return ++revision
    }

    fun complete(token: Long): Boolean {
        if (!resizing || revision != token) return false
        resizing = false
        return true
    }
}

/** Window positions are screen coordinates. Negative offsets are valid. */
internal class StatusMask(width: Int, height: Int, bounds: List<Box>) {
    private val screen = Box(0, 0, width, height)
    val boxes = bounds.mapNotNull { it.intersect(screen) }
    val active get() = boxes.isNotEmpty()

    fun covers(x: Int, y: Int): Boolean {
        for (i in boxes.indices) if (boxes[i].contains(x, y)) return true
        return false
    }

    fun erase(y: Int, row: IntArray) {
        for (i in boxes.indices) {
            val box = boxes[i]
            if (y in box.top until box.bottom) row.fill(-1, box.left, box.right)
        }
    }
}
