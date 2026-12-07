package com.xiaqui.bubble

/** Tracks the last page submitted for recognition, including a page with no detections. */
internal class PageFollow {
    @Volatile private var submitted: PageSignature? = null
    @Volatile private var knownChangePending = false

    val active: Boolean get() = submitted != null

    fun observes(fixedOverlayVisible: Boolean): Boolean = active || fixedOverlayVisible

    fun reset() {
        submitted = null
        knownChangePending = false
    }

    fun submitted(page: PageSignature) {
        submitted = page
        knownChangePending = false
    }

    /** Carries a valid strict mismatch into the ordinary two-frame stability check. */
    fun noteKnownChange(): Boolean {
        if (submitted == null) return false
        knownChangePending = true
        return true
    }

    fun samePage(current: PageSignature, covered: List<Box>): Boolean =
        submitted?.matches(current, covered) == true

    fun canCompare(current: PageSignature, covered: List<Box>): Boolean =
        submitted?.compare(current, covered) != PageMatch.UNAVAILABLE

    fun changed(current: PageSignature?, covered: List<Box> = emptyList()): Boolean =
        current != null && !current.isBlack &&
            submitted?.compare(current, covered)?.let { match ->
                match == PageMatch.CHANGED || knownChangePending && match == PageMatch.SAME
            } == true

    fun changed(current: PageSignature?, covered: Box?): Boolean =
        changed(current, covered?.let(::listOf).orEmpty())

    fun ready(
        candidate: PageSignature, current: PageSignature?, covered: List<Box> = emptyList()
    ): Boolean = changed(candidate, covered) && candidate.matches(current, covered) && changed(current)
}
