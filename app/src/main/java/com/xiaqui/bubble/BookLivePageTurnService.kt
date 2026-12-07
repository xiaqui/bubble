package com.xiaqui.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.annotation.TargetApi
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityWindowInfo

/** Uses window identity metadata only. It never retrieves window contents or reads nodes. */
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

        fun isEnabled(context: Context): Boolean = Build.VERSION.SDK_INT >= 24 &&
            context.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_GENERIC)
                .any {
                    val component = it.resolveInfo.serviceInfo
                    component.packageName == context.packageName &&
                        component.name == BookLivePageTurnService::class.java.name
                }

        fun readerWindow(pkg: String, activity: String?): ReaderWindow? {
            if (Build.VERSION.SDK_INT < 24) return null
            val service = active ?: return null
            val current = service.window ?: return null
            return current.takeIf { it.pkg == pkg && it.activity == activity && isEnabled(service) }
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
