package com.xiaqui.bubble

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class Detection(
    val bubbles: List<Bubble>, val inferenceMs: Long = 0, val preprocessMs: Long = 0,
    val maskMs: Long = 0, val modelInitMs: Long = 0
)

internal class Detector(assets: AssetManager) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        environment.createSession(assets.open("bubblepop.onnx").use { it.readBytes() }, options)
    }
    private val input = ByteBuffer.allocateDirect(WIDTH * HEIGHT * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val pixels = IntArray(WIDTH * HEIGHT)

    fun detect(page: Bitmap, modelInitMs: Long): Detection {
        val begin = SystemClock.elapsedRealtime()
        val mapping = Letterbox(page.width, page.height, WIDTH, HEIGHT)
        val target = mapping.content
        val scaled = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(scaled)
            canvas.drawColor(Color.WHITE)
            val dest = Rect(target.left, target.top, target.right, target.bottom)
            canvas.drawBitmap(page, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
            scaled.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        } finally {
            scaled.recycle()
        }
        input.clear()
        for (color in pixels) input.put((luma(color) / 255f - .449f) / .226f)
        input.rewind()
        OnnxTensor.createTensor(environment, input, longArrayOf(1, HEIGHT.toLong(), WIDTH.toLong(), 1))
            .use { tensor ->
                val start = SystemClock.elapsedRealtime()
                session.run(mapOf("image" to tensor)).use { result ->
                    val afterInference = SystemClock.elapsedRealtime()
                    val logits = (result.get(0) as OnnxTensor).floatBuffer
                    val bubbles = extractMasks(WIDTH, HEIGHT, mapping) { x, y, channel ->
                        logits.get((y * WIDTH + x) * 3 + channel)
                    }
                    return Detection(bubbles, afterInference - start, start - begin,
                        SystemClock.elapsedRealtime() - afterInference, modelInitMs)
                }
            }
    }

    override fun close() = session.close()

    private companion object {
        const val WIDTH = 768
        const val HEIGHT = 1024
    }
}
