package com.xiaqui.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.annotation.TargetApi
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Window metadata for gesture dispatch. Only the explicit API23 trial inspects node metadata. */
class BookLivePageTurnService : AccessibilityService() {
    private var window: ReaderWindow? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()
        val activity = event.className?.toString()
        window = if (pkg in BOOKLIVE_PACKAGES && activity != null && event.windowId >= 0)
            ReaderWindow(checkNotNull(pkg), activity, event.windowId) else null
    }

    override fun onInterrupt() { window = null }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        window = null
        if (active === this) active = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        window = null
        if (active === this) active = null
        super.onDestroy()
    }

    private fun enabled(): Boolean =
        getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
            .any {
                val component = it.resolveInfo.serviceInfo
                component.packageName == packageName && component.name == javaClass.name
            }

    @Suppress("DEPRECATION")
    private fun isUnobstructed(expected: ReaderWindow, area: Box, point: PageTurnPoint): Boolean {
        val interactive = windows
        try {
            val bounds = Rect()
            val surfaces = interactive.map { window ->
                window.getBoundsInScreen(bounds)
                ReaderSurface(window.id, Box(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    window.type == AccessibilityWindowInfo.TYPE_APPLICATION && window.isActive && window.isFocused)
            }
            return canTapReader(expected.windowId, area, point, surfaces)
        } finally {
            interactive.forEach { it.recycle() }
        }
    }

    private fun probeWindowIsClear(expected: ReaderWindow, area: Box, interactive: List<AccessibilityWindowInfo>): Boolean {
        val rect = Rect()
        val surfaces = interactive.map { window ->
            window.getBoundsInScreen(rect)
            ReaderSurface(window.id, Box(rect.left, rect.top, rect.right, rect.bottom),
                window.type == AccessibilityWindowInfo.TYPE_APPLICATION && window.isActive && window.isFocused)
        }
        return isProbeWindowClear(expected.windowId, area, surfaces)
    }

    @Suppress("DEPRECATION")
    private fun probeWindowIsClear(expected: ReaderWindow, area: Box): Boolean {
        val interactive = windows
        return try {
            probeWindowIsClear(expected, area, interactive)
        } finally {
            interactive.forEach { it.recycle() }
        }
    }

    @Suppress("DEPRECATION")
    private fun inspectProbe(
        expected: ReaderWindow, area: Box, use: ((ReaderActionCandidate, AccessibilityNodeInfo) -> Unit)? = null
    ): ReaderActionProbeResult {
        if (probeWindow(expected.pkg, expected.activity) !== expected)
            return ReaderActionProbeResult(ProbeReason.WINDOW)
        val endedBy = SystemClock.elapsedRealtime() + 500
        val interactive = windows
        try {
            if (!probeWindowIsClear(expected, area, interactive)) return ReaderActionProbeResult(ProbeReason.WINDOW)
            val rect = Rect()
            val root = try {
                interactive.first { it.id == expected.windowId }.root
            } catch (_: RuntimeException) {
                null
            } ?: return ReaderActionProbeResult(ProbeReason.ROOT)
            var remaining = 256
            val summary = ReaderProbeSummary(area)
            var source: AccessibilityNodeInfo? = null
            fun visit(node: AccessibilityNodeInfo, depth: Int): Boolean {
                if (--remaining < 0 || depth > 32 || SystemClock.elapsedRealtime() > endedBy ||
                    node.windowId != expected.windowId ||
                    node.packageName?.toString() != expected.pkg) return false
                if (!node.isVisibleToUser) return true
                if (node.isEnabled) {
                    node.getBoundsInScreen(rect)
                    val ids = node.actionList.map { it.id }
                    val directions = ReaderDirection.entries.filter { it.actionId() in ids }.toSet()
                    val candidate = summary.record(expected.pkg, node.className?.toString(),
                        Box(rect.left, rect.top, rect.right, rect.bottom), ids, directions)
                    if (candidate != null && source == null && use != null) source = AccessibilityNodeInfo.obtain(node)
                }
                for (i in 0 until node.childCount) {
                    if (remaining == 0 || depth >= 32 || SystemClock.elapsedRealtime() > endedBy) return false
                    val child = node.getChild(i) ?: return false
                    try {
                        if (!visit(child, depth + 1)) return false
                    } finally {
                        child.recycle()
                    }
                }
                return true
            }
            try {
                val complete = try {
                    visit(root, 0) && SystemClock.elapsedRealtime() <= endedBy
                } catch (_: RuntimeException) {
                    false
                }
                val result = summary.result(complete)
                val candidate = result.candidate
                val node = source
                if (candidate != null && node != null) use?.invoke(candidate, node)
                return result
            } finally {
                root.recycle()
                source?.recycle()
            }
        } finally {
            interactive.forEach { it.recycle() }
        }
    }

    private fun ReaderDirection.actionId(): Int = when (this) {
        ReaderDirection.LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        ReaderDirection.RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
    }

    @TargetApi(24)
    private fun dispatchPageTap(point: PageTurnPoint): Boolean {
        val path = Path().apply { moveTo(point.x.toFloat(), point.y.toFloat()) }
        val tap = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 40L)).build()
        return dispatchGesture(tap, null, null)
    }

    internal companion object {
        // All entry points and accessibility callbacks run on the main thread.
        private var active: BookLivePageTurnService? = null

        fun readerWindow(pkg: String, activity: String?): ReaderWindow? {
            if (Build.VERSION.SDK_INT < 24) return null
            val service = active ?: return null
            val current = service.window ?: return null
            return current.takeIf { it.pkg == pkg && it.activity == activity && service.enabled() }
        }

        fun probeWindow(pkg: String, activity: String?): ReaderWindow? {
            if (Build.VERSION.SDK_INT != 23) return null
            val service = active ?: return null
            val current = service.window ?: return null
            return current.takeIf { it.pkg == pkg && it.activity == activity && service.enabled() }
        }

        fun probe(expected: ReaderWindow, area: Box): ReaderActionProbeResult {
            val service = active ?: return ReaderActionProbeResult(ProbeReason.WINDOW)
            return service.inspectProbe(expected, area)
        }

        fun runProbe(
            expected: ReaderWindow, area: Box, inspected: ReaderActionCandidate, direction: ReaderDirection,
            stillCurrent: () -> Boolean
        ): Boolean? {
            val service = active ?: return null
            var accepted: Boolean? = null
            service.inspectProbe(expected, area) { candidate, node ->
                if (inspected == candidate && direction in candidate.directions &&
                    service.probeWindowIsClear(expected, area) &&
                    probeWindow(expected.pkg, expected.activity) === expected && stillCurrent()) {
                    accepted = node.performAction(service.run { direction.actionId() })
                }
            }
            return accepted
        }

        fun send(expected: ReaderWindow, area: Box, point: PageTurnPoint): Boolean {
            if (Build.VERSION.SDK_INT < 24) return false
            val service = active ?: return false
            if (readerWindow(expected.pkg, expected.activity) !== expected ||
                !service.isUnobstructed(expected, area, point)) return false
            return service.dispatchPageTap(point)
        }
    }
}
