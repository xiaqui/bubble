package com.xiaqui.bubble

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler

internal class CaptureFrames(
    private val handler: Handler,
    private val display: VirtualDisplay,
    private val width: Int,
    private val height: Int
) {
    private var reader: ImageReader? = null
    private var timeout: Runnable? = null
    private var closed = false

    // Called on the capture handler. Each request uses a fresh queue and detaches it immediately.
    fun request(consume: (Image?) -> Unit) {
        if (closed) return
        clear()
        try {
            val current = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader = current
            current.setOnImageAvailableListener({ source ->
                if (reader !== source) return@setOnImageAvailableListener
                val image = try {
                    source.acquireLatestImage()
                } catch (_: RuntimeException) {
                    clear()
                    consume(null)
                    return@setOnImageAvailableListener
                } ?: return@setOnImageAvailableListener
                try {
                    // Access the plane before closing its reader.
                    consume(image)
                } finally {
                    image.close()
                    clear()
                }
            }, handler)
            display.surface = current.surface
            timeout = Runnable {
                clear()
                consume(null)
            }.also { handler.postDelayed(it, 1800) }
        } catch (_: RuntimeException) {
            clear()
            consume(null)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        clear()
        display.release()
    }

    private fun clear() {
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val active = reader ?: return
        reader = null
        runCatching { display.surface = null }
        active.setOnImageAvailableListener(null, null)
        active.close()
    }
}

internal fun Image.toBitmap(): Bitmap {
    val plane = planes.single()
    val bytes = plane.buffer
    val row = IntArray(width)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val offset = y * plane.rowStride + x * plane.pixelStride
            row[x] = rgbaAt(bytes, offset)
        }
        bitmap.setPixels(row, 0, width, 0, y, width, 1)
    }
    return bitmap
}

private fun rgbaAt(bytes: java.nio.ByteBuffer, offset: Int): Int =
    (255 shl 24) or ((bytes.get(offset).toInt() and 255) shl 16) or
        ((bytes.get(offset + 1).toInt() and 255) shl 8) or (bytes.get(offset + 2).toInt() and 255)

internal fun Image.signature(): PageSignature {
    val plane = planes.single()
    val bytes = plane.buffer
    return PageSignature.sample(width, height) { x, y ->
        rgbaAt(bytes, y * plane.rowStride + x * plane.pixelStride)
    }
}
