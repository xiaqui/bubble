package com.xiaqui.bubble.status

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.*
import android.text.format.DateFormat
import android.view.*
import android.view.WindowManager.LayoutParams
import com.xiaqui.bubble.Box
import com.xiaqui.bubble.ScreenWatch
import com.xiaqui.bubble.hasUsageAccess
import java.util.Date
import android.provider.Settings as SystemSettings

/** Small non-interactive windows. No full-screen surface, detector or projection. */
@Suppress("DEPRECATION")
internal class StatusDisplay(private val app: Context) : ComponentCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val settings = Settings(app)
    private val type = Policy.windowType(Build.VERSION.SDK_INT)
    private val context = if (Build.VERSION.SDK_INT >= 30) {
        val display = app.getSystemService(WindowManager::class.java).defaultDisplay
        app.createDisplayContext(display).createWindowContext(type, null)
    } else app
    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics get() = context.resources.displayMetrics
    private val windows = mutableListOf<View>()
    private var bars: BarObservation? = null
    private var closed = false
    private var awake = false
    private var battery = -1
    private var charging = false
    private var rules = false
    private val standalone = StandaloneForeground()
    private var pkg: String? = null
    private var layout: Layout? = null
    private data class Layout(val elements: Int, val corners: Int, val offsets: List<CornerOffset>,
                              val width: Int, val height: Int, val rotation: Int)

    private val preferences = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != "enabled" && awake) {
            handler.removeCallbacks(rebuild)
            handler.post(rebuild)
        }
    }
    private val rebuild = Runnable { guarded { setup() } }
    private val render = Runnable { guarded { drawWindows() } }
    private val poll = Runnable { guarded { refreshApp() } }
    private val clock = Runnable { guarded {
        windows.filterIsInstance<StatusView>().forEach { it.requestLayout(); it.invalidate() }
        repositionBattery?.invoke()
        scheduleClock()
    } }
    private var repositionBattery: (() -> Unit)? = null
    private val broadcasts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed || !awake) return
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                battery = Policy.batteryPercent(intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                    intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0))
                charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                windows.filterIsInstance<StatusView>().forEach {
                    it.percent = battery
                    it.charging = charging
                    it.invalidate()
                }
            } else clock.run()
        }
    }

    private fun guarded(action: () -> Unit) {
        if (closed || !awake) return
        try {
            check(SystemSettings.canDrawOverlays(app))
            action()
        } catch (_: RuntimeException) {
            StatusRuntime.failed(app)
        }
    }

    fun start() {
        settings.prefs.registerOnSharedPreferenceChangeListener(preferences)
        app.registerComponentCallbacks(this)
        ScreenWatch.add(app, this, ::screen)
        screen(app.getSystemService(PowerManager::class.java).isInteractive)
    }

    private fun screen(on: Boolean) {
        if (closed || awake == on) return
        awake = on
        if (!on) {
            clear()
            return
        }
        guarded {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(broadcasts, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(broadcasts, filter)
            setup()
        }
    }

    private fun setup() {
        layout = null
        rules = settings.hasRules()
        if (settings.needsBars() && bars == null) {
            val observer = BarObservation(context) {
                if (awake && !closed) {
                    handler.removeCallbacks(render)
                    handler.post(render)
                }
            }
            bars = observer
            observer.views.forEachIndexed { index, view ->
                wm.addView(view, BarObservation.params(index == 0))
            }
        } else if (!settings.needsBars()) removeBars()
        refreshApp()
    }

    // Consume the reader's existing foreground observation whenever it is running.
    fun feedChanged() {
        handler.removeCallbacks(poll)
        if (awake && !closed && rules) handler.post(poll)
    }

    private fun refreshApp() {
        handler.removeCallbacks(poll)
        if (!rules || StatusRuntime.shared) {
            pkg = if (rules) StatusRuntime.foreground else null
            standalone.reset()
        } else {
            val events = runCatching {
                if (!app.hasUsageAccess()) return@runCatching null
                val now = System.currentTimeMillis()
                app.getSystemService(UsageStatsManager::class.java)
                    .queryEvents(standalone.beginQuery(now), now)
            }.getOrNull()
            if (events == null) {
                standalone.reset()
            } else {
                val event = UsageEvents.Event()
                while (events.getNextEvent(event)) {
                    when (event.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND ->
                            standalone.foreground(event.packageName, event.className, event.timeStamp)
                        UsageEvents.Event.MOVE_TO_BACKGROUND ->
                            standalone.background(event.packageName, event.className, event.timeStamp)
                    }
                }
            }
            pkg = standalone.pkg
            handler.postDelayed(poll, 1000)
        }
        drawWindows()
    }

    private fun scheduleClock() {
        handler.removeCallbacks(clock)
        if (layout?.elements?.and(Policy.STATUS_CLOCK) == Policy.STATUS_CLOCK)
            handler.postDelayed(clock, Policy.nextMinute(System.currentTimeMillis()))
    }

    private fun drawWindows() {
        val state = bars?.read() ?: BarState()
        val display = wm.defaultDisplay
        val size = Point().also(display::getRealSize)
        val enabled = (if (settings.bool("clock", true)) Policy.STATUS_CLOCK else 0) or
            (if (settings.bool("battery", true)) Policy.STATUS_BATTERY else 0)
        val elements = Policy.statusElements(settings.fullscreenOnly(),
            pkg?.let(settings::displayRule) ?: Policy.DISPLAY_AUTO, state, enabled)
        val mode = pkg?.let(settings::rule) ?: Policy.NORMAL
        val corners = Policy.cornerMask(settings.defaultMask(), mode)
        val offsets = (0..3).map { Policy.cornerOffset(it, mode, state) }
        val next = Layout(elements, corners, offsets, size.x, size.y, display.rotation)
        if (next == layout) return
        layout = next
        if (windows.isNotEmpty() || elements != 0 || corners != 0) awaitingBounds()
        removeContent()
        if (elements != 0) addStatus(elements)
        val r = (settings.number("radius", 18).coerceIn(0, 64) * metrics.density).toInt()
            .coerceAtMost(minOf(size.x, size.y) / 2)
        if (r > 0) for (i in 0..3) {
            if (corners and (if (i < 2) 1 else 2) == 0) continue
            val x = if (i % 2 == 0) offsets[i].x else size.x - r - offsets[i].x
            val y = if (i < 2) offsets[i].y else size.y - r - offsets[i].y
            add(CornerView(context, i), params(r, r, Gravity.LEFT, x, y), align = true)
        }
        publishBounds()
        scheduleClock()
    }

    private fun params(w: Int, h: Int, side: Int, left: Int, top: Int) =
        LayoutParams(w, h, type, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or side
            x = left
            y = top
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            // Android 12 blocks pass-through above the combined obscuring threshold.
            if (Build.VERSION.SDK_INT >= 31) {
                val count = checkNotNull(layout).let { Integer.bitCount(it.elements) + 2 * Integer.bitCount(it.corners) }
                alpha = Policy.touchAlpha(count)
            }
        }

    private fun addStatus(elements: Int) {
        val d = metrics.density
        fun attach(mask: Int, side: Int, separateBattery: Boolean = false) {
            val view = StatusView(context, settings, mask).also {
                it.percent = battery
                it.charging = charging
            }
            val p = params(-2, -2, side, (settings.offset("x", 4) * d).toInt(), (settings.offset("y", 0) * d).toInt())
            if (separateBattery) {
                fun batteryX(): Int {
                    val anchor = if (!settings.clockOnLeft() && elements and Policy.STATUS_CLOCK != 0)
                        StatusView.batteryAnchor(DateFormat.getTimeFormat(context).format(Date()),
                            14 * metrics.scaledDensity, d) else 0f
                    return ((4 + settings.offset("battery_x", 0)) * d + anchor).toInt()
                }
                p.x = batteryX()
                p.y = (settings.offset("battery_y", 0) * d).toInt()
                repositionBattery = {
                    val target = batteryX()
                    if (target != p.x) {
                        awaitingBounds()
                        p.x = target
                        wm.updateViewLayout(view, p)
                    }
                }
            }
            add(view, p)
        }
        if (settings.clockOnLeft() || settings.independentBattery()) {
            if (elements and Policy.STATUS_CLOCK != 0)
                attach(Policy.STATUS_CLOCK, if (settings.clockOnLeft()) Gravity.LEFT else Gravity.RIGHT)
            if (elements and Policy.STATUS_BATTERY != 0) attach(Policy.STATUS_BATTERY, Gravity.RIGHT, true)
        } else attach(elements, Gravity.RIGHT)
    }

    private fun add(view: View, p: LayoutParams, align: Boolean = false) {
        val targetX = p.x
        val targetY = p.y
        var corrected = false
        wm.addView(view, p)
        windows.add(view)
        view.viewTreeObserver.addOnGlobalLayoutListener {
            if (view in windows) guarded {
                if (align && !corrected) {
                    val pos = IntArray(2).also(view::getLocationOnScreen)
                    corrected = true
                    if (pos[0] != targetX || pos[1] != targetY) {
                        p.x += targetX - pos[0]
                        p.y += targetY - pos[1]
                        wm.updateViewLayout(view, p)
                    }
                }
                publishBounds()
            }
        }
    }

    // Do not strand a reading session if an OEM never lays out an accepted window.
    private val layoutDeadline = Runnable {
        if (awake && !closed && StatusRuntime.masks == null) {
            publishBounds()
            if (StatusRuntime.masks == null) StatusRuntime.failed(app)
        }
    }

    private fun awaitingBounds() {
        if (StatusRuntime.masks != null) {
            StatusRuntime.update(null)
            handler.postDelayed(layoutDeadline, 2000)
        }
    }

    private fun publishBounds() {
        if (windows.any { !it.isAttachedToWindow || it.width <= 0 || it.height <= 0 || it.isLayoutRequested }) {
            awaitingBounds()
            return
        }
        handler.removeCallbacks(layoutDeadline)
        val position = IntArray(2)
        StatusRuntime.update(windows.map {
            it.getLocationOnScreen(position)
            Box(position[0], position[1], position[0] + it.width, position[1] + it.height)
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        if (awake) rebuild.run()
    }
    override fun onLowMemory() = Unit

    private fun removeBars() {
        bars?.views?.forEach { runCatching { wm.removeViewImmediate(it) } }
        bars = null
    }

    private fun removeContent() {
        repositionBattery = null
        windows.forEach { runCatching { wm.removeViewImmediate(it) } }
        windows.clear()
    }

    private fun clear() {
        handler.removeCallbacksAndMessages(null)
        runCatching { app.unregisterReceiver(broadcasts) }
        removeBars()
        removeContent()
        layout = null
        StatusRuntime.update(emptyList())
    }

    fun close() {
        closed = true
        settings.prefs.unregisterOnSharedPreferenceChangeListener(preferences)
        app.unregisterComponentCallbacks(this)
        ScreenWatch.remove(app, this)
        clear()
    }
}
