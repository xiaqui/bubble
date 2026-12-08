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

    /** Decide whether a clean frame restores the held page or warrants sampling a replacement. */
    fun prepare(
        held: ReadingPage?, current: PageSignature, candidate: PageSignature?, recovery: RecognitionRecovery
    ): Preparation {
        if (restore(held, current)) return Preparation.RESTORED
        val proceed = if (held != null) recovery.mayTry(current) else recovery.needsRecognition(this, current)
        if (!proceed) return Preparation.IDLE
        return if (candidate == null || candidate.matchesForTurn(current)) Preparation.READY
        else Preparation.UNSTABLE
    }

    fun restore(held: ReadingPage?, current: PageSignature?): Boolean = held?.confirm(current) == true

    /** Verify the analyzed bitmap and recover the held page if it returned during inference. */
    fun complete(
        held: ReadingPage?, captured: PageSignature, observed: PageSignature?, selectionCapture: Boolean = false
    ): Adoption {
        if (restore(held, observed)) return Adoption.RESTORED
        if (!captured.matchesForTurn(observed)) return Adoption.REJECTED
        val previous = submitted
        val selectionRecovery = selectionCapture || held?.hasPendingSelection() == true
        val autoExpand = !selectionRecovery && (previous == null || previous.compare(captured) == PageMatch.CHANGED)
        held?.cancelSelection()
        submitted(captured)
        return if (autoExpand) Adoption.NEW_PAGE else Adoption.KEEP_ORIGINAL
    }

    enum class Preparation { RESTORED, UNSTABLE, READY, IDLE }
    enum class Adoption { RESTORED, REJECTED, NEW_PAGE, KEEP_ORIGINAL }

    /** Carries a valid strict mismatch into the ordinary two-frame stability check. */
    fun noteKnownChange(): Boolean {
        if (submitted == null) return false
        knownChangePending = true
        return true
    }

    fun samePage(current: PageSignature, covered: List<Box> = emptyList()): Boolean =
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

/** The selection and its proof always refer to the same captured bitmap. */
internal class ReadingPage(
    private val signature: PageSignature,
    val selection: BubbleSelection,
    private val elapsedRealtime: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private var pendingSelection: PendingSelection? = null

    fun beginSelection(index: Int, validMs: Long) {
        pendingSelection = PendingSelection(index, elapsedRealtime() + validMs)
    }

    private fun pending(): PendingSelection? {
        val pending = pendingSelection ?: return null
        if (elapsedRealtime() < pending.expiresAt) return pending
        cancelSelection()
        return null
    }

    fun hasPendingSelection(): Boolean = pending() != null

    fun cancelSelection() { pendingSelection = null }

    fun applyPendingSelection(): Boolean {
        if (awaitingFrame) return false
        val pending = pending() ?: return false
        cancelSelection()
        selection.select(pending.index)
        return true
    }

    private data class PendingSelection(val index: Int, val expiresAt: Long)

    var awaitingFrame = false
        private set

    fun awaitFrame() { awaitingFrame = true }

    fun compare(frame: PageSignature?): PageMatch = signature.compare(frame, strict = true)

    fun mightMatch(frame: PageSignature, covered: List<Box>): Boolean =
        signature.compare(frame, covered, strict = true) == PageMatch.SAME

    fun confirm(frame: PageSignature?): Boolean {
        if (compare(frame) != PageMatch.SAME) return false
        awaitingFrame = false
        return true
    }

    fun select(frame: PageSignature?, index: Int): Boolean {
        if (!confirm(frame)) return false
        selection.select(index)
        return true
    }
}

/** One user tap may wait for one more clean frame after an overlay transition. */
internal class DirectSelectionCheck(
    private val page: ReadingPage,
    private val index: Int,
    private var mayRecheck: Boolean = true
) {
    fun inspect(
        current: PageSignature?, showSelection: () -> Unit, recheck: () -> Unit,
        changed: () -> Unit, unavailable: () -> Unit
    ) {
        if (page.select(current, index)) {
            showSelection()
        } else if (mayRecheck) {
            mayRecheck = false
            recheck()
        } else if (page.compare(current) == PageMatch.UNAVAILABLE) {
            unavailable()
        } else {
            changed()
        }
    }
}
