package com.xiaqui.bubble

/** Presentation state only. Recognition and retry decisions are made by the existing pipeline. */
internal class RecognitionIndicator {
    var pending = false
        private set
    private var verifiedEmpty = false

    fun waiting() { pending = true }

    fun failed(exhausted: Boolean) {
        pending = !exhausted
    }

    fun verifiedResult(empty: Boolean) {
        verifiedEmpty = empty
        if (empty) pending = false
    }

    fun selectorsLaidOut() { pending = false }

    fun unchangedPage() {
        if (verifiedEmpty) pending = false
    }

    fun reset() {
        verifiedEmpty = false
        pending = false
    }
}
