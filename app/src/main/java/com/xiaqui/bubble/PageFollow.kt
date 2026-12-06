package com.xiaqui.bubble

/** Tracks the last page submitted for recognition, including a page with no detections. */
internal class PageFollow {
    @Volatile private var submitted: PageSignature? = null

    val active: Boolean get() = submitted != null

    fun observes(fixedOverlayVisible: Boolean): Boolean = active || fixedOverlayVisible

    fun reset() {
        submitted = null
    }

    fun submitted(page: PageSignature) {
        submitted = page
    }

    fun changed(current: PageSignature?, covered: List<Box> = emptyList()): Boolean =
        current != null && !current.isBlack && submitted?.matches(current, covered) == false

    fun changed(current: PageSignature?, covered: Box?): Boolean =
        changed(current, covered?.let(::listOf).orEmpty())

    fun ready(candidate: PageSignature, current: PageSignature?): Boolean =
        changed(candidate) && candidate.matches(current) && changed(current)
}
