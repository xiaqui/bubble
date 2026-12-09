package com.xiaqui.bubble

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.LinearLayout

internal class BubbleWindows(private val context: Context, private val manager: WindowManager) {
    private enum class Role { CONTENT, MODE_LAUNCHER }
    private data class WindowView(val view: View, val rendered: Boolean, val role: Role)
    data class ModeLauncherPlacement(val bounds: Box, val revision: Int)

    private class ModeButton(context: Context) : ImageButton(context) {
        private var lastBounds: Box? = null
        private var placementRevision = 0

        fun placement(bounds: Box?): ModeLauncherPlacement? {
            if (bounds != lastBounds) {
                lastBounds = bounds
                placementRevision++
            }
            return bounds?.let { ModeLauncherPlacement(it, placementRevision) }
        }

        private var pulse: ValueAnimator? = null

        fun showPending(pending: Boolean) {
            if (pending == (pulse != null)) return
            if (pending) {
                pulse = ValueAnimator.ofInt(255, 150).apply {
                    duration = 600
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { imageAlpha = it.animatedValue as Int }
                    start()
                }
            } else {
                pulse?.cancel()
                pulse = null
                imageAlpha = 255
            }
        }

        override fun onDetachedFromWindow() {
            showPending(false)
            super.onDetachedFromWindow()
        }

        var outside: (() -> Unit)? = null

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) outside?.invoke()
            return super.onTouchEvent(event)
        }
    }

    private val current = mutableListOf<WindowView>()
    private var selectorTimeout: Runnable? = null

    fun clear(keepModeLauncher: Boolean = false) {
        cancelSelectorWait()
        val views = current.filter { !keepModeLauncher || it.role != Role.MODE_LAUNCHER }
        remove(views)
    }

    private fun bounds(view: View): Box? {
        if (!view.isAttachedToWindow || !view.isLaidOut || view.width == 0 || view.height == 0) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Box(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    fun contentBounds(): List<Box> = renderedOverlayBounds(current.mapNotNull { entry ->
        if (entry.role == Role.MODE_LAUNCHER) null
        else bounds(entry.view)?.let { it to entry.rendered }
    })

    fun modeLauncherBounds(): Box? = modeLauncherPlacement()?.bounds

    fun modeLauncherPlacement(): ModeLauncherPlacement? {
        val button = current.firstOrNull { it.role == Role.MODE_LAUNCHER }?.view as? ModeButton ?: return null
        return button.placement(bounds(button))
    }

    fun afterModeLauncherLayout(action: () -> Unit) {
        val view = current.firstOrNull { it.role == Role.MODE_LAUNCHER }?.view ?: return
        afterLayout(view, action)
    }

    private fun afterLayout(view: View, action: () -> Unit) {
        if (view.isLaidOut) {
            view.post(action)
            return
        }
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                changed: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                changed.removeOnLayoutChangeListener(this)
                changed.post(action)
            }
        })
    }

    fun launcher(
        area: Box, message: Int?, anchorToScreenEdge: Boolean, active: Boolean, action: () -> Unit
    ) {
        val size = context.dp(56)
        if (active) {
            val buttonBounds = launcherBounds(area, size, size, context.dp(8), context.dp(48))
            if (current.none { it.role == Role.MODE_LAUNCHER }) {
                val launch = launcherButton(active = true, action)
                addAnchored(launch, area, buttonBounds, anchorToScreenEdge, Role.MODE_LAUNCHER)
                // Record movement on traversals too, including a move away and back during a capture.
                launch.viewTreeObserver.addOnPreDrawListener {
                    modeLauncherPlacement()
                    true
                }
            }
            if (message != null) {
                val panelBounds = launcherBounds(area, context.dp(224), context.dp(144),
                    context.dp(8), context.dp(48)).let {
                    Box(it.left, it.top, it.right, minOf(it.bottom, buttonBounds.top))
                }
                if (panelBounds.width > 0 && panelBounds.height > 0) {
                    val panel = ScrollView(context).apply {
                        setBackgroundColor(0xff263545.toInt())
                        addView(TextView(context).apply {
                            setText(message)
                            setTextColor(Color.WHITE)
                            setPadding(context.dp(8), context.dp(6), context.dp(12), context.dp(6))
                        }, FrameLayout.LayoutParams(-1, -2))
                    }
                    addAnchored(panel, area, panelBounds, anchorToScreenEdge)
                }
            }
            return
        }
        val bounds = launcherBounds(area, if (message == null) size else context.dp(224),
            if (message == null) size else context.dp(144), context.dp(8), context.dp(48))
        val launch = launcherButton(active = false, action)
        val content = if (message == null || bounds.height <= context.dp(48)) launch
        else LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(context).apply {
                setBackgroundColor(0xff263545.toInt())
                addView(TextView(context).apply {
                    setText(message)
                    setTextColor(Color.WHITE)
                    setPadding(context.dp(8), context.dp(6), context.dp(12), context.dp(6))
                }, FrameLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            val buttonSize = size.coerceAtMost(bounds.height - 1).coerceAtMost(bounds.width)
            addView(launch, LinearLayout.LayoutParams(buttonSize, buttonSize).apply {
                gravity = Gravity.END
            })
        }
        addAnchored(content, area, bounds, anchorToScreenEdge)
    }

    private fun launcherButton(active: Boolean, action: () -> Unit): ImageButton {
        val button = if (active) ModeButton(context) else ImageButton(context)
        return button.apply {
            contentDescription = context.getText(if (active) R.string.close_zoom else R.string.zoom)
            val feedback = android.util.TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, feedback, true)) {
                setBackgroundResource(feedback.resourceId)
            }
            val padding = context.dp(4)
            setPadding(padding, padding, padding, padding)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(if (active) R.drawable.ic_close_bubble else R.drawable.ic_zoom_bubble)
            setOnClickListener { action() }
        }
    }

    private fun modeButton(): ModeButton? =
        current.firstOrNull { it.role == Role.MODE_LAUNCHER }?.view as? ModeButton

    fun modeLauncherPending(pending: Boolean) {
        modeButton()?.showPending(pending)
    }

    private fun cancelSelectorWait() {
        selectorTimeout?.let { modeButton()?.removeCallbacks(it) }
        selectorTimeout = null
    }

    fun modeOutsideWatcher(dismiss: (() -> Unit)?) {
        (current.firstOrNull { it.role == Role.MODE_LAUNCHER }?.view as? ModeButton)?.outside = dismiss
    }

    private fun addAnchored(
        view: View, area: Box, bounds: Box, anchorToScreenEdge: Boolean, role: Role = Role.CONTENT
    ) {
        if (anchorToScreenEdge) {
            // Let the window manager account for visible bars without reserving space for hidden bars.
            add(view, bounds, edgeOffset = (area.right - bounds.right) to (area.bottom - bounds.bottom),
                role = role)
        } else add(view, bounds, role = role)
    }

    private fun remove(entries: List<WindowView>) {
        current.removeAll(entries.toSet())
        for (entry in entries.asReversed()) {
            (entry.view as? ModeButton)?.showPending(false)
            runCatching { manager.removeViewImmediate(entry.view) }
        }
    }

    fun zoom(
        area: Box, image: Bitmap, bubble: Bubble, canGoBack: Boolean, requestedScale: Float,
        showControls: Boolean, avoid: Box?, previous: () -> Unit, next: () -> Unit, dismiss: () -> Unit,
        canGoNext: Boolean, closeImage: (() -> Unit)?,
        canFinishImageGesture: (() -> Boolean)? = null, onImageSwipe: (ZoomImageGesture.Action) -> Unit = {}
    ) {
        val footer = if (showControls) context.dp(48).coerceAtMost(area.height / 2) else 0
        val placement = zoomPlacementAvoiding(bubble.bounds, area, footer,
            if (showControls) context.dp(156) else 0, requestedScale, avoid) ?: return
        val crop = BubbleImage(context, image, bubble, placement.image.relativeTo(placement.imageBounds),
            placement.scale).apply {
            contentDescription = context.getString(if (closeImage == null) R.string.next else R.string.original_size)
            setOnClickListener { (closeImage ?: next)() }
            if (canFinishImageGesture != null) handleImageSwipe(this, canFinishImageGesture, onImageSwipe)
        }
        val controls = if (!showControls) null else LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(button(R.string.next, next).apply { isEnabled = canGoNext },
                LinearLayout.LayoutParams(0, -1, 1f))
            addView(button(R.string.previous, previous).apply { isEnabled = canGoBack },
                LinearLayout.LayoutParams(0, -1, 1f))
            addView(button(R.string.close_zoom, dismiss), LinearLayout.LayoutParams(0, -1, 1f))
        }
        fun layout(bounds: Box) = FrameLayout.LayoutParams(
            bounds.width, bounds.height, Gravity.TOP or Gravity.START
        ).apply {
            leftMargin = bounds.left - placement.window.left
            topMargin = bounds.top - placement.window.top
        }
        val panel = FrameLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(crop, layout(placement.imageBounds))
            controls?.let { addView(it, layout(placement.controls)) }
        }
        add(panel, placement.window)
    }

    private fun handleImageSwipe(
        image: View, isCurrent: () -> Boolean, onSwipe: (ZoomImageGesture.Action) -> Unit
    ) {
        val gesture = ZoomImageGesture(ViewConfiguration.get(context).scaledTouchSlop)
        image.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gesture.down(event.x, event.y)
                    view.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    for (index in 0 until event.historySize) {
                        gesture.move(event.getHistoricalX(index), event.getHistoricalY(index))
                    }
                    view.isPressed = gesture.move(event.x, event.y)
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    gesture.cancel()
                    view.isPressed = false
                }
                MotionEvent.ACTION_UP -> {
                    val action = gesture.up(event.x, event.y) { view.isAttachedToWindow && isCurrent() }
                    view.isPressed = false
                    when (action) {
                        ZoomImageGesture.Action.TAP -> view.performClick()
                        ZoomImageGesture.Action.SWIPE_UP, ZoomImageGesture.Action.SWIPE_DOWN -> onSwipe(action)
                        ZoomImageGesture.Action.NONE -> Unit
                    }
                }
            }
            true
        }
    }

    /** Sits below Bubble's interactive windows and above BookLive to observe only reader taps. */
    fun outsideWatcher(area: Box, dismiss: () -> Unit) {
        val watcher = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) dismiss()
                return false
            }
        }
        add(watcher, Box(area.left, area.top, area.left + 1, area.top + 1),
            touchable = false, watchOutside = true, rendered = false)
    }

    fun selectors(
        area: Box, bubbles: List<Bubble>, avoid: Box?, onReady: ((Boolean) -> Unit)?,
        touchTrace: ((Int, String) -> Unit)? = null, selected: (Int) -> Unit
    ) {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val targets = mutableListOf<View>()
        for (index in bubbleTouchOrder(bubbles)) {
            val bounds = bubbles[index].bounds.intersect(area) ?: continue
            for (region in excluding(bounds, avoid)) {
                val target = selectorTarget(index, touchSlop, touchTrace, selected)
                add(target, region, rendered = false)
                targets.add(target)
            }
        }
        if (onReady != null) awaitSelectorWindows(targets, onReady)
    }

    private fun awaitSelectorWindows(targets: List<View>, onReady: (Boolean) -> Unit) {
        val host = modeButton() ?: return
        var pending = targets.size
        lateinit var timeout: Runnable
        fun complete(ready: Boolean) {
            if (selectorTimeout !== timeout) return
            cancelSelectorWait()
            if (!ready) remove(current.filter { it.view in targets })
            onReady(ready)
        }

        timeout = Runnable { complete(false) }
        selectorTimeout = timeout
        host.postDelayed(timeout, if (targets.isEmpty()) 0 else 1_200)
        for (target in targets) {
            // Each selector has an independent root. Report after every root's first draw traversal.
            target.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    target.viewTreeObserver.removeOnPreDrawListener(this)
                    host.postOnAnimation {
                        if (selectorTimeout === timeout && --pending == 0) {
                            complete(targets.all { view -> bounds(view) != null && current.any { it.view === view } })
                        }
                    }
                    return true
                }
            })
        }
    }

    private fun selectorTarget(
        index: Int, touchSlop: Int, touchTrace: ((Int, String) -> Unit)?, selected: (Int) -> Unit
    ) =
        object : View(context) {
            private val gesture = TapGestureGate(touchSlop)

            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        touchTrace?.invoke(index, "down")
                        gesture.down(event.x, event.y)
                        isPressed = true
                    }
                    MotionEvent.ACTION_MOVE -> isPressed = gesture.move(event.x, event.y)
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                        gesture.pointerChanged()
                        isPressed = false
                    }
                    MotionEvent.ACTION_UP -> {
                        val click = gesture.up(event.x, event.y)
                        isPressed = false
                        touchTrace?.invoke(index, if (click) "up_tap" else "up_rejected")
                        if (click) performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        touchTrace?.invoke(index, "cancel")
                        gesture.cancel()
                        isPressed = false
                    }
                }
                return true
            }

            override fun performClick(): Boolean {
                super.performClick()
                selected(index)
                return true
            }
        }.apply {
            contentDescription = context.getString(R.string.select_bubble, index + 1)
            setBackgroundColor(Color.TRANSPARENT)
        }

    fun outlines(area: Box, bubbles: List<Bubble>, trial: ExperimentalPanelResult?): TextView {
        val drawing = object : View(context) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xff00897b.toInt()
                style = Paint.Style.STROKE
                strokeWidth = context.dp(4).toFloat()
            }

            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xff00897b.toInt()
                textSize = context.dp(20).toFloat()
                isFakeBoldText = true
            }

            private val panelPaint = Paint(paint).apply { color = 0xffd34e00.toInt() }
            private val panelLabel = Paint(label).apply { color = panelPaint.color }
            private val roiPaint = Paint(paint).apply {
                color = 0xff4169e1.toInt()
                strokeWidth = context.dp(2).toFloat()
            }

            override fun onDraw(canvas: Canvas) {
                if (trial != null) {
                    trial.roi?.let { box ->
                        canvas.drawRect((box.left - area.left).toFloat(), (box.top - area.top).toFloat(),
                            (box.right - area.left).toFloat(), (box.bottom - area.top).toFloat(), roiPaint)
                    }
                    val uncertain = trial.fallback != null &&
                        trial.fallback != PanelOrderFallback.AMBIGUOUS_ASSIGNMENT &&
                        trial.fallback != PanelOrderFallback.CONFLICTING_ORDERS
                    for ((index, box) in trial.panels.withIndex()) {
                        val x = (box.left - area.left).toFloat()
                        val y = (box.top - area.top).toFloat()
                        canvas.drawRect(x, y, (box.right - area.left).toFloat(),
                            (box.bottom - area.top).toFloat(), panelPaint)
                        canvas.drawText(if (uncertain) "P?" else "P${index + 1}",
                            x + context.dp(4), y + context.dp(20), panelLabel)
                    }
                }
                for ((index, bubble) in bubbles.withIndex()) {
                    val box = bubble.bounds
                    canvas.drawRect((box.left - area.left).toFloat(), (box.top - area.top).toFloat(),
                        (box.right - area.left).toFloat(), (box.bottom - area.top).toFloat(), paint)
                    canvas.drawText((index + 1).toString(), (box.left - area.left).toFloat(),
                        (box.top - area.top + context.dp(20)).toFloat(), label)
                }
            }
        }
        val details = TextView(context).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xff263545.toInt())
            setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
        }
        val panel = FrameLayout(context).apply {
            addView(drawing, FrameLayout.LayoutParams(-1, -1))
            addView(details, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        add(panel, area, touchable = false)
        return details
    }

    // The captured display coordinates are absolute and independent of the locale.
    @SuppressLint("RtlHardcoded")
    private fun add(
        view: View, box: Box, touchable: Boolean = true, watchOutside: Boolean = false,
        rendered: Boolean = true,
        edgeOffset: Pair<Int, Int>? = null,
        role: Role = Role.CONTENT
    ) {
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        val layoutFlags = if (edgeOffset == null) WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN else 0
        val touchFlags = (if (!touchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0) or
            (if (watchOutside || role == Role.MODE_LAUNCHER)
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0)
        val params = WindowManager.LayoutParams(
            box.width, box.height, type,
            flags or layoutFlags or touchFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (edgeOffset == null) {
                gravity = Gravity.TOP or Gravity.LEFT
                x = box.left
                y = box.top
                if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            } else {
                gravity = Gravity.BOTTOM or Gravity.RIGHT
                x = edgeOffset.first
                y = edgeOffset.second
                if (Build.VERSION.SDK_INT >= 30) {
                    setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    setFitInsetsIgnoringVisibility(false)
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = if (edgeOffset != null)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                else if (Build.VERSION.SDK_INT >= 30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (!touchable) alpha = .65f
        }
        manager.addView(view, params)
        current.add(WindowView(view, rendered, role))
    }

    private fun button(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        textSize = 14f
        setPadding(0, 0, 0, 0)
        setTextColor(Color.WHITE)
        setBackgroundColor(0xff263545.toInt())
        setOnClickListener { action() }
    }

    private class BubbleImage(
        context: Context, private val page: Bitmap, bubble: Bubble, image: ImageRect, scale: Float
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val source = bubble.bounds.let { Rect(it.left, it.top, it.right, it.bottom) }
        private val destination = RectF(image.left, image.top, image.right, image.bottom)
        private val mask = Path().apply {
            for (strip in bubble.mask) {
                addRect(image.left + (strip.left - source.left) * scale,
                    image.top + (strip.top - source.top) * scale,
                    image.left + (strip.right - source.left) * scale,
                    image.top + (strip.bottom - source.top) * scale,
                    Path.Direction.CW)
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.clipPath(mask)
            canvas.drawBitmap(page, source, destination, paint)
            canvas.restore()
        }
    }
}
