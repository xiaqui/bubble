package com.xiaqui.bubble

/** The latest opt-in log stays available to the activity until another recording or process exit. */
internal object ReadingTrace {
    private var latest: ReadingTraceSession? = null

    @Synchronized
    fun start(version: String, clock: () -> Long): ReadingTraceSession {
        latest?.close()
        return ReadingTraceSession(version, clock).also { latest = it }
    }

    @Synchronized
    fun copyText(): String? = latest?.copyText()
}

internal class ReadingTraceSession(
    private val version: String,
    private val clock: () -> Long,
    private val capacity: Int = 512
) {
    private val started = clock()
    private val entries = ArrayDeque<String>()
    private var closed = false
    private var dropped = 0L
    private var frameId = 0L
    private var readingId = 0L
    private var requested = 0L
    private var redetectionRequests = 0L
    private var inferenceStarts = 0L
    private var inferenceCompletions = 0L

    @Synchronized
    fun event(name: String, fields: String = "") {
        if (closed) return
        if (entries.size == capacity) {
            entries.removeFirst()
            dropped++
        }
        entries.addLast("+${clock() - started}ms $name" + if (fields.isEmpty()) "" else " $fields")
    }

    @Synchronized fun nextReading(): Long = ++readingId

    @Synchronized
    fun frame(purpose: String, generation: Int, operation: Int?, reading: Long?): TraceFrame =
        TraceFrame(this, ++frameId, purpose, generation, operation, reading)

    @Synchronized
    fun recognitionRequested(redetection: Boolean) {
        if (closed) return
        requested++
        if (redetection) redetectionRequests++
    }

    @Synchronized
    fun inference(phase: InferencePhase, frame: TraceFrame?) {
        if (closed) return
        when (phase) {
            InferencePhase.START -> inferenceStarts++
            InferencePhase.COMPLETE -> inferenceCompletions++
            InferencePhase.FAILED -> Unit
        }
        frame?.event("inference", "phase=$phase") ?: event("inference", "phase=$phase")
    }

    @Synchronized
    fun copyText(): String = buildString {
        append("Bubble ").append(version).append(" | retained=").append(entries.size)
            .append(" dropped=").append(dropped)
            .append(" recognition_requests=").append(requested)
            .append(" redetection_requests=").append(redetectionRequests)
            .append(" inference_starts=").append(inferenceStarts)
            .append(" inference_completions=").append(inferenceCompletions).append('\n')
        for (entry in entries) append(entry).append('\n')
    }

    @Synchronized fun close() { closed = true }
}

internal enum class InferencePhase { START, COMPLETE, FAILED }

internal class TraceFrame(
    private val session: ReadingTraceSession, val requestId: Long, private val purpose: String,
    private val generation: Int, private val operation: Int?, private val reading: Long?
) {
    fun event(name: String, fields: String = "") {
        session.event(name, "request=$requestId purpose=$purpose window=$generation operation=$operation reading=$reading $fields")
    }
}
