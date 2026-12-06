package com.xiaqui.bubble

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
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.LinearLayout

internal class BubbleWindows(private val context: Context, private val manager: WindowManager) {
    private var current: View? = null
    private var guideView: View? = null

    fun clear() {
        val view = current
        current = null
        try {
            clearPageGuide()
        } finally {
            if (view != null) manager.removeViewImmediate(view)
        }
    }

    fun clearPageGuide() {
        val guide = guideView ?: return
        guideView = null
        manager.removeViewImmediate(guide)
    }

    fun pageGuide(bounds: Box): Boolean {
        val label = TextView(context).apply {
            setText(R.string.legacy_next_guide)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0xff263545.toInt())
        }
        return runCatching {
            attach(label, bounds, touchable = false, watchOutside = false)
            guideView = label
        }.isSuccess
    }

    fun launcher(area: Box, message: Int?, probe: (() -> Unit)? = null, action: () -> Unit): Box {
        if (probe != null) {
            val actions = listOf(R.string.zoom to action, R.string.probe_check to probe)
            return readerControls(area, message?.let { context.getText(it) }, actions)
        }
        val width = context.dp(if (message == null) 64 else 200).coerceAtMost(area.width)
        val height = context.dp(if (message == null) 52 else 112).coerceAtMost(area.height)
        val top = area.centerY - height / 2
        val bounds = Box(area.right - width, top, area.right, top + height)
        val launch = button(R.string.zoom, action)
        val content = if (message == null) launch else LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(message)
                setTextColor(Color.WHITE)
                setBackgroundColor(0xff263545.toInt())
                setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(launch, LinearLayout.LayoutParams(-1, context.dp(48).coerceAtMost(height / 2)))
        }
        add(content, bounds)
        return bounds
    }

    fun readerControls(
        area: Box, detail: CharSequence?, actions: List<Pair<Int, () -> Unit>>, cancel: (() -> Unit)? = null
    ): Box {
        val width = context.dp(if (detail == null) 208 else 272).coerceAtMost(area.width)
        val height = context.dp(if (detail == null) 54 * actions.size else 300).coerceAtMost(area.height)
        val top = area.centerY - height / 2
        val bounds = Box(area.right - width, top, area.right, top + height)
        val panel = object : ScrollView(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && cancel != null) {
                    cancel()
                    return false
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            setBackgroundColor(0xff263545.toInt())
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                if (detail != null) addView(TextView(context).apply {
                    text = detail
                    setTextColor(Color.WHITE)
                    setPadding(context.dp(12), context.dp(8), context.dp(16), context.dp(8))
                }, LinearLayout.LayoutParams(-1, -2))
                for ((label, action) in actions) {
                    addView(button(label, action).apply {
                        filterTouchesWhenObscured = true
                        minimumHeight = context.dp(54)
                    }, LinearLayout.LayoutParams(-1, -2))
                }
            }, FrameLayout.LayoutParams(-1, -2))
        }
        add(panel, bounds, watchOutside = cancel != null)
        return bounds
    }

    fun zoom(
        area: Box, image: Bitmap, bubble: Bubble, canGoBack: Boolean, requestedScale: Float,
        previous: () -> Unit, next: () -> Unit, dismiss: () -> Unit, dismissOutside: () -> Unit
    ): Box {
        val footer = context.dp(48).coerceAtMost(area.height / 2)
        val placement = zoomPlacement(bubble.bounds, area, footer, context.dp(156), requestedScale)
        val crop = BubbleImage(context, image, bubble, placement.image.relativeTo(placement.imageBounds),
            placement.scale).apply {
            contentDescription = context.getString(R.string.next)
            setOnClickListener { next() }
        }
        val controls = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(button(R.string.next, next), LinearLayout.LayoutParams(0, -1, 1f))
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
        val panel = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismissOutside()
                    return false
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(crop, layout(placement.imageBounds))
            addView(controls, layout(placement.controls))
        }
        add(panel, placement.window, watchOutside = true)
        return placement.window
    }

    fun outlines(area: Box, bubbles: List<Bubble>): TextView {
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

            override fun onDraw(canvas: Canvas) {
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
    private fun add(view: View, box: Box, touchable: Boolean = true, watchOutside: Boolean = false) {
        clear()
        attach(view, box, touchable, watchOutside)
        current = view
    }

    @SuppressLint("RtlHardcoded")
    private fun attach(view: View, box: Box, touchable: Boolean, watchOutside: Boolean) {
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val touchFlags = when {
            !touchable -> WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            watchOutside -> WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            else -> 0
        }
        val params = WindowManager.LayoutParams(
            box.width, box.height, type,
            flags or touchFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = box.left
            y = box.top
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (!touchable) alpha = .65f
        }
        manager.addView(view, params)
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
