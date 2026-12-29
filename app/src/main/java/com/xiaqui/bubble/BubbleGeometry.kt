package com.xiaqui.bubble

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom

    fun union(other: Box) = Box(
        minOf(left, other.left), minOf(top, other.top),
        maxOf(right, other.right), maxOf(bottom, other.bottom)
    )

    fun intersect(other: Box): Box? {
        val intersection = Box(
            maxOf(left, other.left), maxOf(top, other.top),
            minOf(right, other.right), minOf(bottom, other.bottom)
        )
        return intersection.takeIf { it.width > 0 && it.height > 0 }
    }
}

/** The detector bounds drive selection and ordering. The mask only clips zoom display in source pixels. */
internal data class Bubble(val bounds: Box, val mask: List<Box> = listOf(bounds))

internal fun renderedOverlayBounds(regions: List<Pair<Box, Boolean>>): List<Box> =
    regions.filter { it.second }.map { it.first }

internal enum class PageMatch { SAME, CHANGED, UNAVAILABLE }

/** Add larger regions first so a smaller overlapping candidate is the stable topmost target. */
internal fun bubbleTouchOrder(bubbles: List<Bubble>): List<Int> =
    bubbles.indices.sortedWith(
        compareByDescending<Int> { bubbles[it].bounds.width * bubbles[it].bounds.height }
            .thenByDescending { it }
    )

/** Split an input target around a control that must keep its original view and touch priority. */
internal fun excluding(source: Box, blocker: Box?): List<Box> {
    val cut = blocker?.let(source::intersect) ?: return listOf(source)
    return listOf(
        Box(source.left, source.top, source.right, cut.top),
        Box(source.left, cut.bottom, source.right, source.bottom),
        Box(source.left, cut.top, cut.left, cut.bottom),
        Box(cut.right, cut.top, source.right, cut.bottom)
    ).filter { it.width > 0 && it.height > 0 }
}

internal fun isTapMovement(deltaX: Float, deltaY: Float, touchSlop: Int): Boolean =
    abs(deltaX) <= touchSlop && abs(deltaY) <= touchSlop

/** Classifies one touch stream inside a full-auto zoom image, committing only on UP. */
internal class ZoomImageGesture(private val touchSlop: Int) {
    enum class Action { NONE, TAP, SWIPE_UP, SWIPE_DOWN }

    private var downX = 0f
    private var downY = 0f
    private var maxHorizontal = 0f
    private var moved = false
    private var active = false

    fun down(x: Float, y: Float) {
        downX = x
        downY = y
        maxHorizontal = 0f
        moved = false
        active = true
    }

    fun move(x: Float, y: Float): Boolean {
        val horizontal = abs(x - downX)
        maxHorizontal = maxOf(maxHorizontal, horizontal)
        moved = moved || !isTapMovement(horizontal, y - downY, touchSlop)
        return active && !moved
    }

    fun cancel() { active = false }

    fun up(x: Float, y: Float, isCurrent: () -> Boolean): Action {
        if (!active) return Action.NONE
        move(x, y)
        active = false
        val vertical = y - downY
        val action = when {
            !moved -> Action.TAP
            abs(vertical) <= touchSlop || abs(vertical) < 1.5f * maxHorizontal -> Action.NONE
            vertical < 0 -> Action.SWIPE_UP
            else -> Action.SWIPE_DOWN
        }
        return if (action != Action.NONE && isCurrent()) action else Action.NONE
    }
}

internal class TapGestureGate(private val touchSlop: Int) {
    private var downX = 0f
    private var downY = 0f
    var active = false
        private set

    fun down(x: Float, y: Float) {
        downX = x
        downY = y
        active = true
    }

    fun move(x: Float, y: Float): Boolean {
        active = active && isTapMovement(x - downX, y - downY, touchSlop)
        return active
    }

    fun pointerChanged() {
        active = false
    }

    fun cancel() {
        active = false
    }

    fun up(x: Float, y: Float): Boolean {
        val click = move(x, y)
        active = false
        return click
    }
}

internal fun readingOrder(bubbles: List<Bubble>): List<Bubble> {
    val remaining = bubbles.sortedWith(compareBy({ it.bounds.top }, { -it.bounds.right })).toMutableList()
    val ordered = ArrayList<Bubble>(remaining.size)
    while (remaining.isNotEmpty()) {
        val anchor = remaining.first().bounds
        val row = remaining.filter {
            val box = it.bounds
            val overlap = minOf(box.bottom, anchor.bottom) - maxOf(box.top, anchor.top)
            overlap >= minOf(anchor.height, box.height) * 0.5f
        }
        ordered.addAll(row.sortedByDescending { it.bounds.centerX })
        remaining.removeAll(row.toSet())
    }
    return ordered
}

internal object ZoomLevels {
    const val COUNT = 9
    const val DEFAULT_INDEX = 3

    fun index(value: Int): Int = if (value in 0 until COUNT) value else DEFAULT_INDEX
    fun scale(value: Int): Float = 1f + index(value) * .25f
}

internal data class ImageRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun relativeTo(origin: Box) =
        ImageRect(left - origin.left, top - origin.top, right - origin.left, bottom - origin.top)

    fun enclosingBox() = Box(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt())

    fun coveredArea(source: Box): Float =
        (minOf(right, source.right.toFloat()) - maxOf(left, source.left.toFloat())).coerceAtLeast(0f) *
            (minOf(bottom, source.bottom.toFloat()) - maxOf(top, source.top.toFloat())).coerceAtLeast(0f)

    fun centerDistanceSquared(other: ImageRect): Float {
        val dx = (left + right - other.left - other.right) / 2
        val dy = (top + bottom - other.top - other.bottom) / 2
        return dx * dx + dy * dy
    }
}

internal data class ZoomPlacement(val image: ImageRect, val controls: Box, val scale: Float) {
    val imageBounds = image.enclosingBox()
    val window = imageBounds.union(controls)

    fun moved(dx: Int, dy: Int) = ZoomPlacement(
        ImageRect(image.left + dx, image.top + dy, image.right + dx, image.bottom + dy),
        Box(controls.left + dx, controls.top + dy, controls.right + dx, controls.bottom + dy),
        scale
    )
}

/** Keep the whole touch window clear of the release button and the image over the source. */
internal fun zoomPlacementAvoiding(
    source: Box, view: Box, footer: Int, minWidth: Int, requestedScale: Float, avoid: Box?
): ZoomPlacement? {
    val base = zoomPlacement(source, view, footer, minWidth, requestedScale)
    if (avoid == null || base.window.intersect(avoid) == null) return base

    val byCoverageAndMotion = compareByDescending<ZoomPlacement> { it.image.coveredArea(source) }
        .thenBy { it.image.centerDistanceSquared(base.image) }
        .thenByDescending { it.scale }
        .thenBy { abs(it.controls.left - base.controls.left) }
    val free = listOf(
        Box(view.left, view.top, avoid.left, view.bottom),
        Box(view.left, view.top, view.right, avoid.top),
        Box(avoid.right, view.top, view.right, view.bottom),
        Box(view.left, avoid.bottom, view.right, view.bottom)
    ).mapNotNull { it.intersect(view) }.filter { it.height > footer }

    val moved = free.mapNotNull { room ->
        if (room.width < maxOf(base.imageBounds.width, base.controls.width) || room.height < base.window.height)
            return@mapNotNull null
        val left = base.imageBounds.left.coerceIn(room.left, room.right - base.imageBounds.width)
        val top = base.window.top.coerceIn(room.top, room.bottom - base.window.height)
        val placement = base.moved(left - base.imageBounds.left, top - base.window.top)
        // A wide footer may share the window but can move sideways independently of the image.
        val controls = placement.controls
        val controlsLeft = controls.left.coerceIn(room.left, room.right - controls.width)
        placement.copy(controls = controls.copy(left = controlsLeft, right = controlsLeft + controls.width))
    }
    moved.minWithOrNull(byCoverageAndMotion)?.let { return it }

    // Fit only when the original zoom cannot simply be translated at the same scale.
    return free.map { zoomPlacement(source, it, footer, minWidth, requestedScale) }
        .minWithOrNull(byCoverageAndMotion)
}

internal fun zoomPlacement(
    source: Box, view: Box, footer: Int, minWidth: Int, requestedScale: Float = 1.75f
): ZoomPlacement {
    val imageAreaHeight = (view.height - footer).coerceAtLeast(1)
    // Keep fit arithmetic precise before rounding Android child bounds outward.
    val scale = minOf(requestedScale.toDouble(), view.width.toDouble() / source.width,
        imageAreaHeight.toDouble() / source.height)
    val imageWidth = source.width * scale
    val imageHeight = source.height * scale
    val centerX = (source.left + source.right) / 2.0
    val centerY = (source.top + source.bottom) / 2.0
    val imageBottom = view.top + imageAreaHeight
    val left = (centerX - imageWidth / 2).coerceIn(view.left.toDouble(),
        (view.right - imageWidth).coerceAtLeast(view.left.toDouble()))
    val top = (centerY - imageHeight / 2).coerceIn(view.top.toDouble(),
        (imageBottom - imageHeight).coerceAtLeast(view.top.toDouble()))
    val image = ImageRect(left.toFloat(), top.toFloat(),
        (left + imageWidth).coerceAtMost(view.right.toDouble()).toFloat(),
        (top + imageHeight).coerceAtMost(imageBottom.toDouble()).toFloat())

    // Round outward only for the Android child view; the image keeps its subpixel center.
    val bounds = image.enclosingBox()
    val controlsWidth = maxOf(minWidth, bounds.width).coerceAtMost(view.width)
    val controlsLeft = (bounds.centerX - controlsWidth / 2).coerceIn(view.left, view.right - controlsWidth)
    val controls = Box(controlsLeft, bounds.bottom, controlsLeft + controlsWidth, bounds.bottom + footer)
    return ZoomPlacement(image, controls, scale.toFloat())
}

internal class BubbleSelection(val bubbles: List<Bubble>) {
    private var index = 0
    val currentIndex: Int get() = index
    val current: Bubble get() = bubbles[index]
    val hasPrevious: Boolean get() = index > 0
    val hasNext: Boolean get() = index < bubbles.lastIndex
    fun previous() { if (hasPrevious) index-- }
    fun select(selected: Int): Boolean {
        if (selected !in bubbles.indices || selected == index) return false
        index = selected
        return true
    }
    fun next(): Boolean {
        if (index >= bubbles.lastIndex) return false
        index++
        return true
    }
}

/** Invalidates delayed recognition results when zoom mode is released or restarted. */
internal class ZoomModeRevision {
    @Volatile private var revision = 0
    @Volatile var active = false
        private set

    var mode = ReadingMode.FULL_AUTO
        private set

    fun enable(selected: ReadingMode = ReadingMode.FULL_AUTO): Int {
        mode = selected
        active = true
        return ++revision
    }

    val token: Int get() = revision

    fun refresh(): Int = ++revision

    fun disable() {
        active = false
        revision++
    }

    fun accepts(token: Int): Boolean = active && token == revision
}

internal class Letterbox(private val width: Int, private val height: Int, modelWidth: Int, modelHeight: Int) {
    private val scale = minOf(modelWidth.toFloat() / width, modelHeight.toFloat() / height)
    private val contentWidth = (width * scale).roundToInt().coerceIn(1, modelWidth)
    private val contentHeight = (height * scale).roundToInt().coerceIn(1, modelHeight)
    private val left = (modelWidth - contentWidth) / 2
    private val top = (modelHeight - contentHeight) / 2
    val content = Box(left, top, left + contentWidth, top + contentHeight)

    fun modelBounds(rect: Box): Box = Box(
        left + floor(rect.left * contentWidth.toDouble() / width).toInt(),
        top + floor(rect.top * contentHeight.toDouble() / height).toInt(),
        left + ceil(rect.right * contentWidth.toDouble() / width).toInt(),
        top + ceil(rect.bottom * contentHeight.toDouble() / height).toInt()
    )

    fun source(rect: Box): Box? = rect.intersect(content)?.let {
        Box(
            floor((it.left - left) * width.toDouble() / contentWidth).toInt(),
            floor((it.top - top) * height.toDouble() / contentHeight).toInt(),
            ceil((it.right - left) * width.toDouble() / contentWidth).toInt(),
            ceil((it.bottom - top) * height.toDouble() / contentHeight).toInt()
        )
    }
}

/** Absolute launcher bounds, also used to mask the overlay during page-change detection. */
internal fun launcherBounds(area: Box, width: Int, height: Int, margin: Int, minTarget: Int): Box {
    val insetX = margin.coerceAtMost((area.width - minTarget).coerceAtLeast(0) / 2)
    val insetY = margin.coerceAtMost((area.height - minTarget).coerceAtLeast(0) / 2)
    val right = area.right - insetX
    val bottom = area.bottom - insetY
    return Box(right - width.coerceAtMost(area.width - 2 * insetX),
        bottom - height.coerceAtMost(area.height - 2 * insetY), right, bottom)
}

internal class PageSignature private constructor(
    private val width: Int, private val height: Int, private val samples: IntArray,
    val modeButton: Box?, val status: StatusMask?
) {
    internal var traceFrame: TraceFrame? = null

    // Masked samples are never evidence that a protected or otherwise black frame is readable.
    val isBlack get() = samples.count { it > 12 } < samples.size / 25

    fun isBlackOutside(covered: List<Box>): Boolean {
        if (covered.isEmpty()) return isBlack
        var lit = 0
        for (index in samples.indices) {
            if (samples[index] <= 12) continue
            val x = coordinate(index % COLUMNS, width, COLUMNS, 2)
            val y = coordinate(index / COLUMNS, height, ROWS, 8)
            if (covered.none { it.contains(x, y) } && ++lit >= samples.size / 25) return false
        }
        return true
    }

    fun matches(current: PageSignature?, covered: List<Box> = emptyList()): Boolean =
        compare(current, covered) == PageMatch.SAME

    fun matches(current: PageSignature?, covered: Box?): Boolean =
        matches(current, covered?.let(::listOf).orEmpty())

    fun matchesForTurn(current: PageSignature?): Boolean =
        compare(current, strict = true) == PageMatch.SAME

    fun compare(
        current: PageSignature?, covered: List<Box> = emptyList(), strict: Boolean = false
    ): PageMatch {
        val trace = current?.traceFrame
        val mode = if (strict) "strict" else "normal"
        val blackFrame = current?.isBlack == true
        if (current == null || blackFrame || width != current.width || height != current.height) {
            trace?.event("compare", "mode=$mode result=UNAVAILABLE compared=0 changed=0 max_delta=0 reason=" +
                if (blackFrame) "black_frame" else "dimensions")
            return PageMatch.UNAVAILABLE
        }
        var compared = 0
        var changed = 0
        var previousLit = 0
        var currentLit = 0
        var maxDifference = 0
        val differences = if (trace == null) null else mutableListOf<String>()
        val masked = modeButton != null || current.modeButton != null || status?.active == true || current.status?.active == true
        val threshold = if (strict) 13 else 30
        for (index in samples.indices) {
            // Each signature omits its own button. Compare only positions visible in both frames.
            if (samples[index] < 0 || current.samples[index] < 0) continue
            val x = coordinate(index % COLUMNS, width, COLUMNS, 2)
            val y = coordinate(index / COLUMNS, height, ROWS, 8)
            if (covered.any { it.contains(x, y) }) continue
            compared++
            if (samples[index] > 12) previousLit++
            if (current.samples[index] > 12) currentLit++
            val difference = abs(samples[index] - current.samples[index])
            if (difference >= threshold) changed++
            if (differences != null && difference > 0 && differences.size < 4) differences.add("$x,$y:$difference")
            if (trace != null) maxDifference = maxOf(maxDifference, difference)
        }
        val blackLimit = samples.size / 25
        val minimum = if (strict || masked && covered.isEmpty()) samples.size / 2 else blackLimit
        val reason = when {
            compared < minimum -> "too_few_samples"
            masked && (previousLit < blackLimit || currentLit < blackLimit) -> "black_outside_mask"
            else -> null
        }
        val different = if (strict) changed > 0 else changed * 100 >= compared * 12
        val result = when {
            reason != null -> PageMatch.UNAVAILABLE
            different -> PageMatch.CHANGED
            else -> PageMatch.SAME
        }
        trace?.event("compare", "mode=$mode result=$result reason=$reason " +
            "compared=$compared changed=$changed max_delta=$maxDifference spots=$differences " +
            "baseline_request=${traceFrame?.requestId} " +
            "old_button=$modeButton new_button=${current.modeButton} covered=${covered.take(6)}")
        return result
    }

    companion object {
        private const val COLUMNS = 32
        private const val ROWS = 40
        private fun coordinate(index: Int, size: Int, count: Int, margin: Int): Int =
            ((margin + (index + .5f) * (100 - margin * 2) / count) * size / 100)
                .toInt().coerceIn(0, size - 1)

        fun sample(
            width: Int, height: Int, modeButton: Box? = null, status: StatusMask? = null,
            pixel: (Int, Int) -> Int
        ): PageSignature =
            PageSignature(width, height, IntArray(COLUMNS * ROWS) { index ->
                val x = coordinate(index % COLUMNS, width, COLUMNS, 2)
                val y = coordinate(index / COLUMNS, height, ROWS, 8)
                if (modeButton?.contains(x, y) == true || status?.covers(x, y) == true) -1 else luma(pixel(x, y))
            }, modeButton, status)
    }
}

internal fun luma(color: Int): Int =
    (77 * ((color ushr 16) and 255) + 150 * ((color ushr 8) and 255) + 29 * (color and 255)) ushr 8
