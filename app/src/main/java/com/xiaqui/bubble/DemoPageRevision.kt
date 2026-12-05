package com.xiaqui.bubble

/** Rejects queued turns when the demonstration page or resumed activity has changed. */
internal class DemoPageRevision {
    var token: Any = Any()
        private set

    fun invalidate() { token = Any() }

    fun consume(expected: Any): Boolean {
        if (token !== expected) return false
        invalidate()
        return true
    }
}
