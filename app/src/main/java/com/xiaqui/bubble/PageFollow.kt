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

/** One user tap may wait for one more clean frame after an overlay transition. */
internal class DirectSelectionCheck(
    private val held: PageSignature,
    private val selection: BubbleSelection,
    private val index: Int,
    private var mayRecheck: Boolean = true
) {
    fun inspect(
        current: PageSignature?, showSelection: () -> Unit, recheck: () -> Unit,
        changed: () -> Unit, unavailable: () -> Unit
    ) {
        val match = held.compare(current, strict = true)
        if (match == PageMatch.SAME) {
            selection.select(index)
            showSelection()
        } else if (mayRecheck) {
            mayRecheck = false
            recheck()
        } else if (match == PageMatch.CHANGED) {
            changed()
        } else {
            unavailable()
        }
    }
}
