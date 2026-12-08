package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTraceTest {
    @Test fun keepsOnlyTheTailWhilePreservingCountersAndTheLastClosedRecord() {
        var time = 100L
        val record = ReadingTraceSession("0.4.5", { time }, 3)
        val frame = record.frame("stability_shot", 7, 2, 1)
        record.recognitionRequested(redetection = true)
        record.event("selectors_install")
        frame.event("frame_start")
        time += 12
        record.inference(InferencePhase.START, frame)
        record.inference(InferencePhase.COMPLETE, frame)
        record.close()
        val text = record.copyText()
        assertFalse(text.contains("selectors_install"))
        assertTrue(text.contains("retained=3 dropped=1 recognition_requests=1 redetection_requests=1 inference_starts=1 inference_completions=1"))
        assertTrue(text.contains("+12ms inference request=1 purpose=stability_shot window=7 operation=2 reading=1 phase=COMPLETE"))
        frame.event("frame_result")
        assertEquals(text, record.copyText())
    }

    @Test fun replacingARecordingRejectsOldWorkersAndResetsIdentifiers() {
        val first = ReadingTrace.start("0.4.5") { 0 }
        val oldFrame = first.frame("monitor", 1, 1, 1)
        oldFrame.event("frame_start")
        first.close()
        assertTrue(ReadingTrace.copyText()!!.contains("monitor"))
        val next = ReadingTrace.start("0.4.5") { 10 }
        oldFrame.event("late_previous_session")
        assertFalse(ReadingTrace.copyText()!!.contains("monitor"))
        next.frame("selection", 2, 1, next.nextReading()).event("frame_start")
        assertTrue(ReadingTrace.copyText()!!.contains("request=1 purpose=selection"))
    }

    @Test fun copiedTailSeparatesCandidateReadinessFailureFromMonitorInitiatedInference() {
        val record = ReadingTraceSession("0.4.5", { 0 })
        record.event("original_size", "reason=outside_tap previously_zoomed=true")
        record.event("selectors_install", "candidates=2")
        record.event("selectors_ready", "available=false")
        val monitor = record.frame("monitor", 4, 3, 1)
        monitor.event("frame_start")
        val a = PageSignature.sample(240, 360) { _, _ -> 0xffeeeeee.toInt() }
        val b = PageSignature.sample(240, 360) { _, _ -> 0xff666666.toInt() }
        b.traceFrame = monitor
        val follow = PageFollow().apply { submitted(a) }
        assertTrue(follow.changed(b))
        record.recognitionRequested(redetection = true)
        record.event("recognition_request", "reason=monitor selection_recovery=false")
        assertTrue(record.copyText().contains("redetection_requests=1 inference_starts=0"))
        val shot = record.frame("stability_shot", 5, 4, 1)
        record.inference(InferencePhase.START, shot)
        record.inference(InferencePhase.COMPLETE, shot)
        val text = record.copyText()
        assertTrue(text.contains("selectors_ready available=false"))
        assertFalse(text.contains("candidate_touch"))
        assertTrue(text.contains("purpose=monitor"))
        assertTrue(text.contains("redetection_requests=1 inference_starts=1 inference_completions=1"))
    }

    @Test fun recordsActualStrictAndNormalPredicatesAndOnlyBoundedCoordinateDeltas() {
        val record = ReadingTraceSession("0.4.5", { 0 })
        val a = PageSignature.sample(240, 360) { _, _ -> 0xffeeeeee.toInt() }
        val b = PageSignature.sample(240, 360) { x, y ->
            if (x < 48 && y < 72) 0xffcccccc.toInt() else 0xffeeeeee.toInt()
        }
        assertEquals(PageMatch.SAME, a.compare(b))
        assertEquals(PageMatch.CHANGED, a.compare(b, strict = true))
        assertTrue(record.copyText().contains("retained=0"))
        b.traceFrame = record.frame("selection", 3, 1, 7)
        assertEquals(PageMatch.SAME, a.compare(b))
        assertEquals(PageMatch.CHANGED, a.compare(b, strict = true))
        val text = record.copyText()
        assertTrue(text.contains("mode=normal result=SAME"))
        assertTrue(text.contains("mode=strict result=CHANGED"))
        assertTrue(text.contains("compared=1280"))
        assertTrue(text.contains("max_delta=34"))
        assertEquals(4, Regex("\\d+,\\d+:34").findAll(text.lineSequence().last { it.contains("mode=strict") }).count())
        assertFalse(text.contains("238"))
    }

    @Test fun directChecksDistinguishNoFrameFromAFirstTapMatchWithoutExtraComparison() {
        val record = ReadingTraceSession("0.4.5", { 0 })
        val a = PageSignature.sample(240, 360) { _, _ -> 0xffeeeeee.toInt() }
        val b = PageSignature.sample(240, 360) { _, _ -> 0xff666666.toInt() }
        val page = ReadingPage(a, BubbleSelection(List(3) { Bubble(Box(it, 0, it + 1, 1)) }))
        val check = DirectSelectionCheck(page, 2, onCompared = { result ->
            record.event("selection_check", "index=2 mode=strict result=$result")
        })
        check.inspect(null, showSelection = { error("unavailable") }, recheck = {},
            changed = { error("unavailable") }, unavailable = { error("first attempt") })
        b.traceFrame = record.frame("selection", 7, 2, 1)
        check.inspect(b, showSelection = { error("different page") }, recheck = { error("second attempt") },
            changed = {}, unavailable = { error("different page") })
        check.inspect(a, showSelection = { record.event("display", "index=${page.selection.currentIndex}") },
            recheck = { error("same page") }, changed = { error("same page") }, unavailable = { error("same page") })
        val text = record.copyText()
        assertTrue(text.contains("selection_check index=2 mode=strict result=UNAVAILABLE"))
        assertTrue(text.contains("selection_check index=2 mode=strict result=CHANGED"))
        assertEquals(1, text.lineSequence().count { it.contains("compare request=") })
        assertTrue(text.contains("selection_check index=2 mode=strict result=SAME"))
        assertTrue(text.contains("display index=2"))
        assertTrue(text.contains("inference_starts=0"))
    }

    @Test fun selectionEventsDistinguishApplicationExpiryExhaustionAndReplacement() {
        var time = 0L
        val record = ReadingTraceSession("0.4.5", { time })
        val a = PageSignature.sample(240, 360) { _, _ -> 0xffeeeeee.toInt() }
        val b = PageSignature.sample(240, 360) { _, _ -> 0xff666666.toInt() }
        val page = ReadingPage(a, BubbleSelection(List(3) { Bubble(Box(it, 0, it + 1, 1)) }),
            { reason, index -> record.event("pending_selection", "reason=$reason index=$index") }) { time }
        val recovery = RecognitionRecovery()
        val follow = PageFollow()
        follow.submitted(a)

        page.beginSelection(2, 8000)
        recovery.failed(null, page)
        assertTrue(follow.restore(page, a))
        assertTrue(page.applyPendingSelection())
        assertFalse(page.applyPendingSelection())

        page.beginSelection(1, 8000)
        time = 8000
        assertFalse(page.applyPendingSelection())
        page.beginSelection(1, 8000)
        repeat(3) { recovery.failed(b, page) }
        page.beginSelection(2, 8000)
        assertEquals(PageFollow.Adoption.KEEP_ORIGINAL, follow.complete(page, b, b))
        page.beginSelection(0, 8000)
        page.cancelSelection("zoom_disabled")

        val text = record.copyText()
        for (event in listOf("applied_after_recovery index=2", "expired index=1", "retry_limit index=1",
            "replacement index=2", "zoom_disabled index=0")) assertTrue(event, text.contains(event))
    }
}
