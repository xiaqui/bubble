package com.xiaqui.bubble.status

/** Only used while there is no reader feed. Retain the last accepted event time
 * even after losing the foreground, since consecutive queries overlap. */
internal class StandaloneForeground {
    private var lastQuery = 0L
    private var timestamp = 0L
    private var activity: String? = null
    var pkg: String? = null
        private set

    fun reset() {
        lastQuery = 0
        timestamp = 0
        activity = null
        pkg = null
    }

    fun beginQuery(now: Long): Long {
        if (now < lastQuery) reset()
        val since = if (lastQuery == 0L) now - 86_400_000 else lastQuery - 1500
        lastQuery = now
        return since
    }

    fun foreground(packageName: String, className: String?, time: Long) {
        if (time < timestamp) return
        pkg = packageName
        activity = className
        timestamp = time
    }

    fun background(packageName: String, className: String?, time: Long) {
        if (time < timestamp || packageName != pkg || className != activity) return
        pkg = null
        activity = null
        timestamp = time
    }
}
