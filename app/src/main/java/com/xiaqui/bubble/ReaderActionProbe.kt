package com.xiaqui.bubble

internal enum class ReaderDirection { LEFT, RIGHT }

internal data class ReaderActionCandidate(
    val className: String,
    val bounds: Box,
    val directions: Set<ReaderDirection>
)

internal enum class ProbeReason {
    WINDOW, ROOT, INCOMPLETE, NO_ACTIONS, NO_HORIZONTAL, CLASS, AREA, MULTIPLE, UNIQUE
}

internal data class ProbeGroup(val type: String, val area: String, val action: Int)

internal data class ReaderActionProbeResult(
    val reason: ProbeReason, val candidate: ReaderActionCandidate? = null,
    val groups: Map<ProbeGroup, Int> = emptyMap(), val omitted: Int = 0
)

internal class ReaderProbeSummary(private val usable: Box) {
    private val groups = linkedMapOf<ProbeGroup, Int>()
    private val selection = ReaderActionSelection()
    private var horizontal = false
    private var readerClass = false
    private var multiple = false

    // Only these platform operation IDs are included in the summary.
    fun record(pkg: String, type: String?, bounds: Box, ids: List<Int>, dirs: Set<ReaderDirection>): ReaderActionCandidate? {
        val size = bounds.intersect(usable)
        val extent = when {
            size == null -> "領域外"
            readerSized(size, usable) -> READER_AREA
            else -> "部分領域"
        }
        val className = type?.takeIf { it.length <= 120 && CLASS_NAME.matches(it) }
        val label = className?.substringAfterLast('.') ?: "不明"
        val category = if (className?.startsWith("android.") == true ||
            className?.startsWith("androidx.") == true) "標準" else "独自・不明"
        val actions = ids.filter { it in REPORTED_IDS }.toSet()
        for (action in actions) {
            val key = ProbeGroup("$label ($category)", extent, action)
            groups[key] = (groups[key] ?: 0) + 1
        }
        if (dirs.isEmpty()) return null
        horizontal = true
        if (!knownReaderClass(type)) return null
        readerClass = true
        return readerActionCandidate(pkg, type, bounds, usable, dirs)?.also {
            if (!selection.add(it)) multiple = true
        }
    }

    fun result(complete: Boolean): ReaderActionProbeResult {
        val candidate = selection.unique.takeIf { complete }
        val reason = when {
            !complete -> ProbeReason.INCOMPLETE
            multiple -> ProbeReason.MULTIPLE
            candidate != null -> ProbeReason.UNIQUE
            groups.isEmpty() -> ProbeReason.NO_ACTIONS
            !horizontal -> ProbeReason.NO_HORIZONTAL
            !readerClass -> ProbeReason.CLASS
            else -> ProbeReason.AREA
        }
        // Keep screen-sized scroll evidence visible even if the tree contains many click targets.
        val displayOrder = groups.entries.sortedBy {
            when {
                it.key.action == CLICK -> 2
                it.key.area == READER_AREA -> 0
                else -> 1
            }
        }
        val visible = displayOrder.take(16).associate { it.key to it.value }
        val omitted = displayOrder.drop(16).sumOf { it.value }
        return ReaderActionProbeResult(reason, candidate, visible, omitted)
    }

    private companion object {
        const val READER_AREA = "読書領域大"
        const val CLICK = 16
        val CLASS_NAME = Regex("[A-Za-z_][A-Za-z0-9_.$]*")
        // ACTION_CLICK, SCROLL_FORWARD/BACKWARD and directional SCROLL_UP/LEFT/DOWN/RIGHT.
        val REPORTED_IDS = setOf(CLICK, 4096, 8192, 16908344, 16908345, 16908346, 16908347)
    }
}

internal class ReaderActionSelection {
    private var first: ReaderActionCandidate? = null
    private var ambiguous = false

    val unique: ReaderActionCandidate? get() = first.takeUnless { ambiguous }

    fun add(candidate: ReaderActionCandidate): Boolean {
        if (first != null) {
            ambiguous = true
            return false
        }
        first = candidate
        return true
    }
}

private val READER_CLASSES = setOf("PageScrollView", "AbsViewPager", "PagerSurfaceView")

private fun knownReaderClass(type: String?): Boolean =
    type?.substringAfterLast('.')?.let { it in READER_CLASSES } == true

private fun readerSized(bounds: Box, area: Box): Boolean =
    bounds.width >= area.width * 4 / 5 && bounds.height >= area.height / 2

/** Strict criterion for the existing one-shot trial. */
internal fun readerActionCandidate(
    pkg: String, className: String?, bounds: Box, area: Box, directions: Set<ReaderDirection>
): ReaderActionCandidate? {
    if (pkg !in BOOKLIVE_PACKAGES || className == null ||
        !knownReaderClass(className) ||
        directions.isEmpty()) return null
    val visible = bounds.intersect(area) ?: return null
    if (!readerSized(visible, area)) return null
    return ReaderActionCandidate(className, bounds, directions)
}

internal fun canInspectReaderProbe(
    optedIn: Boolean, expected: ReaderWindow, current: ReaderWindow?, page: PageSignature?
): Boolean = optedIn && expected.pkg in BOOKLIVE_PACKAGES && current === expected &&
    page != null && !page.isBlack

internal fun isProbeWindowClear(windowId: Int, area: Box, topFirst: List<ReaderSurface>): Boolean {
    val index = topFirst.indexOfFirst { it.id == windowId }
    if (index < 0) return false
    val target = topFirst[index]
    return target.focusedApplication && target.bounds.intersect(area) == area &&
        topFirst.take(index).none { it.bounds.intersect(area) != null }
}

internal class ReaderActionTrial(
    val reader: ReaderWindow, private val page: PageSignature, val candidate: ReaderActionCandidate
) {
    private val attempt = PageTurnAttempt()

    fun run(
        current: PageSignature?, target: ReaderWindow?, direction: ReaderDirection,
        send: (ReaderActionCandidate, ReaderDirection) -> Boolean?
    ): Boolean? {
        var accepted: Boolean? = null
        attempt.complete(page.matchesForTurn(current), reader === target && direction in candidate.directions) {
            accepted = send(candidate, direction)
        }
        return accepted
    }
}
