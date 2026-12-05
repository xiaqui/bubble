package com.xiaqui.bubble

internal enum class ReaderDirection { LEFT, RIGHT }

internal data class ReaderActionCandidate(
    val className: String,
    val bounds: Box,
    val directions: Set<ReaderDirection>
)

internal data class ReaderActionProbeResult(val knownWindow: Boolean, val candidate: ReaderActionCandidate? = null)

internal class ReaderActionSelection {
    private var first: ReaderActionCandidate? = null
    private var ambiguous = false

    val unique: ReaderActionCandidate? get() = first.takeUnless { ambiguous }

    fun add(candidate: ReaderActionCandidate): Boolean {
        if (first != null) {
            ambiguous = true
            return false
        }
        first = candidate
        return true
    }
}

/** Inspect only reader view types identified in the BookLive 3.3.0 APK. */
internal fun readerActionCandidate(
    pkg: String, className: String?, bounds: Box, area: Box, directions: Set<ReaderDirection>
): ReaderActionCandidate? {
    if (pkg !in BOOKLIVE_PACKAGES || className == null ||
        className.substringAfterLast('.') !in setOf("PageScrollView", "AbsViewPager", "PagerSurfaceView") ||
        directions.isEmpty()) return null
    val visible = bounds.intersect(area) ?: return null
    if (visible.width < area.width * 4 / 5 || visible.height < area.height / 2) return null
    return ReaderActionCandidate(className, bounds, directions)
}

internal fun isProbeWindowClear(windowId: Int, area: Box, topFirst: List<ReaderSurface>): Boolean {
    val index = topFirst.indexOfFirst { it.id == windowId }
    if (index < 0) return false
    val target = topFirst[index]
    return target.focusedApplication && target.bounds.intersect(area) == area &&
        topFirst.take(index).none { it.bounds.intersect(area) != null }
}

internal class ReaderActionTrial(
    val reader: ReaderWindow, private val page: PageSignature, val candidate: ReaderActionCandidate
) {
    private val attempt = PageTurnAttempt()

    fun run(
        current: PageSignature?, target: ReaderWindow?, direction: ReaderDirection,
        send: (ReaderActionCandidate, ReaderDirection) -> Boolean?
    ): Boolean? {
        var accepted: Boolean? = null
        attempt.complete(page.matchesForTurn(current), reader === target && direction in candidate.directions) {
            accepted = send(candidate, direction)
        }
        return accepted
    }
}
