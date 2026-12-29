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
    private var width: Int,
    private var height: Int
) {
    private var reader: ImageReader? = null
    private var timeout: Runnable? = null
    private var pending: ((Image?) -> Unit)? = null
    private var closed = false

    // Called on the capture handler. Each request uses a fresh queue and detaches it immediately.
    fun request(consume: (Image?) -> Unit) {
        if (closed) {
            consume(null)
            return
        }
        interrupt()
        pending = consume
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

    // Keep the consent and its one virtual display. No old reader survives a resize.
    fun resize(screen: Screen) {
        check(!closed)
        interrupt()
        display.resize(screen.width, screen.height, screen.dpi)
        width = screen.width
        height = screen.height
    }

    fun sampleShelf(mask: StatusMask?, consume: (ShelfFrame) -> Unit) {
        if (pending != null || closed) return consume(ShelfFrame.UNKNOWN)
        request { image ->
            consume(runCatching {
                val plane = checkNotNull(image).planes.single()
                val bytes = plane.buffer
                shelfFrame(image.width, image.height) { x, y ->
                    if (mask?.covers(x, y) == true) -1 else rgbaAt(bytes, y * plane.rowStride + x * plane.pixelStride)
                }
            }.getOrDefault(ShelfFrame.UNKNOWN))
        }
    }

    fun close() {
        if (closed) return
        closed = true
        interrupt()
        display.release()
    }

    fun interrupt() {
        val consume = pending
        clear()
        consume?.invoke(null)
    }

    private fun clear() {
        pending = null
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val active = reader ?: return
        reader = null
        runCatching { display.surface = null }
        active.setOnImageAvailableListener(null, null)
        active.close()
    }
}

internal fun Image.toBitmap(modeButton: Box?, status: StatusMask?): Bitmap {
    val plane = planes.single()
    val bytes = plane.buffer
    val row = IntArray(width)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val rows = RgbaRows(bytes, plane.rowStride, plane.pixelStride)
    for (y in 0 until height) {
        rows.read(y, row)
        if (modeButton != null && y in modeButton.top until modeButton.bottom) {
            row.fill(0xffffffff.toInt(), modeButton.left, modeButton.right)
        }
        status?.erase(y, row)
        bitmap.setPixels(row, 0, width, 0, y, width, 1)
    }
    return bitmap
}

internal fun Image.signature(modeButton: Box?, status: StatusMask?): PageSignature {
    val plane = planes.single()
    val bytes = plane.buffer
    return PageSignature.sample(width, height, modeButton, status) { x, y ->
        rgbaAt(bytes, y * plane.rowStride + x * plane.pixelStride)
    }
}
