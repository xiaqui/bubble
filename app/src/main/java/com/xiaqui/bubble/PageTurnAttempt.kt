package com.xiaqui.bubble

internal val BOOKLIVE_PACKAGES = setOf("jp.booklive.reader", "jp.booklive.reader2")

// Object identity changes on each accessibility window-state event, even for the same activity.
internal class ReaderWindow(val pkg: String, val activity: String)

internal data class PageTurnPoint(val x: Int, val y: Int)

internal fun pageTurnPoint(area: Box, leftGuard: Int): PageTurnPoint? {
    if (area.width <= leftGuard * 2 || area.height < 2) return null
    return PageTurnPoint(area.left + maxOf(area.width / 10, leftGuard), area.centerY)
}

/** A failed or successful request is consumed. The caller never repeats a gesture. */
internal class PageTurnAttempt {
    private var pending = true

    fun complete(pageMatches: Boolean, targetValid: Boolean, send: () -> Unit): Boolean {
        if (!pending) return false
        pending = false
        if (!pageMatches || !targetValid) return false
        send()
        return true
    }
}
