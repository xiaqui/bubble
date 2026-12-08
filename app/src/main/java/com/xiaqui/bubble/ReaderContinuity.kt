package com.xiaqui.bubble

/** Only a user-confirmed, distinct activity is eligible for automatic reading. */
internal class ReaderContinuity(
    val pkg: String,
    private val launcherActivities: Set<String>,
    remembered: String?
) {
    private var manual: String? = null
    private var opened = false
    private var confirmed: String? = remembered?.takeUnless { it in launcherActivities }

    fun isReader(pkg: String?, activity: String?): Boolean =
        pkg == this.pkg && activity != null && (activity == manual || activity == confirmed)

    fun canOfferConfirmation(pkg: String?, activity: String?, userRequested: Boolean = false): Boolean =
        pkg == this.pkg && activity != null &&
            (userRequested || confirmed == null || !opened && activity !in launcherActivities)

    fun enter() { opened = true }

    fun confirmManually(activity: String) {
        manual = activity
    }

    fun verifiedManualActivity(activity: String): Boolean {
        if (activity != manual || activity in launcherActivities || activity == confirmed) return false
        confirmed = activity
        return true
    }

    fun pause() { manual = null }
}

/** A transient failure can be retried on a stable page without retrying a verified empty one. */
internal class RecognitionRecovery {
    var required = false
        private set
    val exhausted: Boolean get() = failures >= MAX_FAILURES
    private var failed: PageSignature? = null
    private var failures = 0
    private var frameFailures = 0

    fun reset() {
        required = false
        failed = null
        failures = 0
        frameAvailable()
    }

    fun invalidate() { required = true }

    fun candidatesDiscarded(hadCandidates: Boolean) {
        if (hadCandidates) invalidate()
    }

    // Probe more slowly while capture is unavailable, independent of the inference budget.
    fun frameUnavailable(pollMs: Long): Long {
        frameFailures = (frameFailures + 1).coerceAtMost(3)
        return pollMs shl frameFailures
    }

    fun frameAvailable() { frameFailures = 0 }

    fun ready(follow: PageFollow, candidate: PageSignature, current: PageSignature): Boolean =
        candidate.matches(current) && needsRecognition(follow, current)

    fun failed(page: PageSignature?, held: ReadingPage? = null): Boolean {
        invalidate()
        if (page != null) {
            failures = if (failed?.compare(page) == PageMatch.SAME) failures + 1 else 1
            failed = page
        }
        held?.awaitFrame()
        if (exhausted) held?.cancelSelection("retry_limit")
        return exhausted
    }

    fun needsRecognition(
        follow: PageFollow, current: PageSignature?, covered: List<Box> = emptyList()
    ): Boolean {
        if (current == null || current.isBlackOutside(covered)) return false
        if (!mayTry(current, covered)) return false
        return if (required || !follow.active) follow.canCompare(current, covered)
        else follow.changed(current, covered)
    }

    fun mayTry(current: PageSignature, covered: List<Box> = emptyList()): Boolean =
        when (failed?.compare(current, covered)) {
            PageMatch.SAME -> !exhausted
            PageMatch.UNAVAILABLE -> false
            else -> true
        }

    private companion object { const val MAX_FAILURES = 3 }
}
