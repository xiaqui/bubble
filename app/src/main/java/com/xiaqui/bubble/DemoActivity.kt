package com.xiaqui.bubble

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

class DemoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val comic = SampleComic(this)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(comic, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(Button(this@DemoActivity).apply {
                setText(R.string.demo_next)
                setOnClickListener { comic.advance() }
            })
        })
    }

    private class SampleComic(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val balloon = RectF()
        private var page = 0

        fun advance() {
            page = 1 - page
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.WHITE)
            canvas.save()
            canvas.scale(width / 480f, height / 640f)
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
                balloon.set(left, top, left + 138f, top + 90f)
                paint.color = Color.BLACK
                canvas.drawOval(balloon, paint)
                balloon.inset(3f, 3f)
                paint.color = Color.WHITE
                canvas.drawOval(balloon, paint)
                paint.color = Color.BLACK
                paint.textSize = 19f
                val number = (index / 2) * 2 + (2 - index % 2)
                canvas.drawText("第 " + (page + 1) + " 頁", left + 38, top + 40, paint)
                canvas.drawText("吹き出し " + number, left + 20, top + 64, paint)
            }
            canvas.restore()
        }
    }
}
