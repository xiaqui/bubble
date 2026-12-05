package com.xiaqui.bubble

/** The whole visible label must fit in the reader's left area and avoid the touchable zoom window. */
internal fun legacyPageGuide(
    sdk: Int, confirmed: Boolean, last: Boolean, area: Box, zoom: Box, width: Int, height: Int, guard: Int
): Box? {
    if (sdk != 23 || !confirmed || !last || width <= 0 || height <= 0) return null
    val rightLimit = area.left + area.width / 4
    val leftLimit = area.left + guard
    if (width > rightLimit - leftLimit || height > area.height) return null
    val left = (area.left + area.width / 10 - width / 2).coerceIn(leftLimit, rightLimit - width)
    for (center in listOf(area.centerY, area.top + area.height / 4, area.bottom - area.height / 4)) {
        val top = (center - height / 2).coerceIn(area.top, area.bottom - height)
        val guide = Box(left, top, left + width, top + height)
        if (guide.intersect(zoom) == null) return guide
    }
    return null
}
