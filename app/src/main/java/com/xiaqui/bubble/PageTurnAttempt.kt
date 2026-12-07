package com.xiaqui.bubble

internal val BOOKLIVE_PACKAGES = setOf("jp.booklive.reader", "jp.booklive.reader2")

// Object identity changes on each accessibility window-state event, even for the same activity.
internal class ReaderWindow(val pkg: String, val activity: String, val windowId: Int)

/** Capture may confirm a window only within an enabled, opted-in reader activation. */
internal fun confirmPageTurnWindow(
    optedIn: Boolean, mode: ReadingMode, readerConfirmed: Boolean, currentWindow: () -> ReaderWindow?
): ReaderWindow? = if (optedIn && mode.allowsPageTurn && readerConfirmed) currentWindow() else null

/** A late window event can fill an empty confirmation, never replace an earlier identity. */
internal fun confirmLatePageTurnWindow(
    beforeCapture: ReaderWindow?, shot: PageSignature, verification: PageSignature?,
    currentWindow: () -> ReaderWindow?
): ReaderWindow? = beforeCapture ?: if (shot.matchesForTurn(verification)) currentWindow() else null

internal data class PageTurnPoint(val x: Int, val y: Int)

internal fun pageTurnPoint(area: Box, leftGuard: Int): PageTurnPoint? {
    if (area.width <= leftGuard * 2 || area.height < 2) return null
    return PageTurnPoint(area.left + maxOf(area.width / 10, leftGuard), area.centerY)
}

internal data class ReaderSurface(val id: Int, val bounds: Box, val focusedApplication: Boolean)

internal fun canTapReader(windowId: Int, usable: Box, point: PageTurnPoint, topFirst: List<ReaderSurface>): Boolean {
    val index = topFirst.indexOfFirst { it.id == windowId }
    if (index < 0 || !usable.contains(point.x, point.y)) return false
    val reader = topFirst[index]
    if (!reader.focusedApplication || reader.bounds.intersect(usable) != usable) return false
    return topFirst.take(index).none { it.bounds.contains(point.x, point.y) }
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
