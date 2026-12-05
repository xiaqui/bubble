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
import android.widget.LinearLayout
import kotlin.math.roundToInt

internal class BubbleWindows(private val context: Context, private val manager: WindowManager) {
    private var current: View? = null

    fun clear() {
        val view = current ?: return
        current = null
        manager.removeViewImmediate(view)
    }

    fun launcher(area: Box, action: () -> Unit) {
        val width = context.dp(64).coerceAtMost(area.width)
        val height = context.dp(52).coerceAtMost(area.height)
        val top = area.centerY - height / 2
        add(button(R.string.zoom, action), Box(area.right - width, top, area.right, top + height))
    }

    fun zoom(
        area: Box, image: Bitmap, bubble: Bubble, canGoBack: Boolean,
        previous: () -> Unit, next: () -> Unit, dismiss: () -> Unit
    ): Box {
        val footer = context.dp(48).coerceAtMost(area.height / 2)
        val position = zoomPlacement(bubble.bounds, area, footer, context.dp(156))
        val crop = BubbleImage(context, image, bubble).apply {
            contentDescription = context.getString(R.string.next)
            setOnClickListener { next() }
        }
        val controls = LinearLayout(context).apply {
            addView(button(R.string.previous, previous).apply { isEnabled = canGoBack },
                LinearLayout.LayoutParams(0, -1, 1f))
            addView(button(R.string.next, next), LinearLayout.LayoutParams(0, -1, 1f))
            addView(button(R.string.close_zoom, dismiss), LinearLayout.LayoutParams(0, -1, 1f))
        }
        val panel = object : LinearLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    dismiss()
                    return false
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(crop, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(controls, LinearLayout.LayoutParams(-1, footer))
        }
        add(panel, position, watchOutside = true)
        return position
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
        current = view
    }

    private fun button(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        textSize = 14f
        setPadding(0, 0, 0, 0)
        setTextColor(Color.WHITE)
        setBackgroundColor(0xff263545.toInt())
        setOnClickListener { action() }
    }

    private class BubbleImage(context: Context, private val page: Bitmap, private val bubble: Bubble) :
        View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val source = bubble.bounds.let { Rect(it.left, it.top, it.right, it.bottom) }
        private val destination = RectF()
        private val mask = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val scale = minOf(w.toFloat() / source.width(), h.toFloat() / source.height())
            val imageWidth = (source.width() * scale).roundToInt().coerceAtMost(w)
            val imageHeight = (source.height() * scale).roundToInt().coerceAtMost(h)
            val left = (w - imageWidth) / 2f
            val top = (h - imageHeight) / 2f
            destination.set(left, top, left + imageWidth, top + imageHeight)
            val scaleX = imageWidth.toFloat() / source.width()
            val scaleY = imageHeight.toFloat() / source.height()
            mask.reset()
            for (strip in bubble.mask) {
                mask.addRect(left + (strip.left - source.left) * scaleX, top + (strip.top - source.top) * scaleY,
                    left + (strip.right - source.left) * scaleX, top + (strip.bottom - source.top) * scaleY,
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
