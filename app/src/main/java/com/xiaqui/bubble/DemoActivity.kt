package com.xiaqui.bubble

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

class DemoActivity : Activity() {
    private lateinit var comic: SampleComic
    private val revision = DemoPageRevision()

    override fun onResume() {
        super.onResume()
        revision.invalidate()
        activeDemo = this
    }

    override fun onPause() {
        if (activeDemo === this) activeDemo = null
        super.onPause()
    }

    internal companion object {
        private var activeDemo: DemoActivity? = null

        // The revision changes on manual turns, automatic turns, and re-entry.
        fun currentPageToken(): Any? = activeDemo?.revision?.token

        fun turnPage(expected: Any) {
            val activity = activeDemo ?: return
            if (activity.revision.consume(expected)) activity.comic.advance()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        comic = SampleComic(this)
        if (Build.VERSION.SDK_INT == 23) {
            comic.setOnClickListener {
                revision.invalidate()
                comic.advance()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(comic, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(Button(this@DemoActivity).apply {
                setText(R.string.demo_next)
                setOnClickListener {
                    revision.invalidate()
                    comic.advance()
                }
            })
        })
    }

    private class SampleComic(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val balloon = RectF()
        private var page = 0

        fun advance() {
            page = (page + 1) % 4
            invalidate()
        }

        private val leftTap = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = event.x in 0f..(width / 4f)

            override fun onSingleTapUp(event: MotionEvent): Boolean =
                event.x in 0f..(width / 4f) && performClick()
        })

        override fun onTouchEvent(event: MotionEvent): Boolean =
            if (Build.VERSION.SDK_INT == 23) leftTap.onTouchEvent(event) else super.onTouchEvent(event)

        override fun performClick(): Boolean = super.performClick()

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.WHITE)
            if (page == 3) return
            canvas.save()
            canvas.scale(width / 480f, height / 640f)
            if (page == 2) {
                drawSplitPage(canvas)
                canvas.restore()
                return
            }
            for (index in 0..3) {
                val x = if (index % 2 == 0) 12f else 246f
                val y = 12f + 310 * (index / 2)
                paint.color = if (page == 0) 0xffb9b9c0.toInt() else 0xff535362.toInt()
                canvas.drawRect(x, y, x + 222, y + 298, paint)
                paint.color = 0xff353544.toInt()
                for (stripe in 0..8) {
                    canvas.drawLine(x, y + stripe * 26, x + 222, y + 60 + stripe * 26, paint)
                }
                val left = x + if (page == 0) 50f else 18f
                val top = y + if (page == 0) 28f else 137f
                val number = (index / 2) * 2 + (2 - index % 2)
                drawBalloon(canvas, left, top, number)
            }
            canvas.restore()
        }

        private fun drawSplitPage(canvas: Canvas) {
            paint.color = 0xff626270.toInt()
            canvas.drawRect(12f, 12f, 224f, 626f, paint)
            canvas.drawRect(242f, 12f, 468f, 306f, paint)
            canvas.drawRect(242f, 326f, 468f, 626f, paint)
            drawBalloon(canvas, 292f, 38f, 1)
            drawBalloon(canvas, 270f, 166f, 2)
            drawBalloon(canvas, 292f, 349f, 3)
            drawBalloon(canvas, 270f, 485f, 4)
            drawBalloon(canvas, 60f, 62f, 5)
            drawBalloon(canvas, 40f, 389f, 6)
        }

        private fun drawBalloon(canvas: Canvas, left: Float, top: Float, number: Int) {
            balloon.set(left, top, left + 138f, top + 90f)
            paint.color = Color.BLACK
            canvas.drawOval(balloon, paint)
            balloon.inset(3f, 3f)
            paint.color = Color.WHITE
            canvas.drawOval(balloon, paint)
            paint.color = Color.BLACK
            paint.textSize = 19f
            canvas.drawText("第 " + (page + 1) + " 頁", left + 38, top + 40, paint)
            canvas.drawText("吹き出し " + number, left + 20, top + 64, paint)
        }
    }
}
