package com.xiaqui.bubble

import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads one ImageReader RGBA row into opaque Android ARGB color ints. */
internal class RgbaRows(private val bytes: ByteBuffer, private val stride: Int, private val pixelStride: Int) {
    private val words = if (stride % 4 == 0 && pixelStride == 4) {
        bytes.duplicate().order(ByteOrder.BIG_ENDIAN).apply {
            (this as Buffer).position(0)
        }.asIntBuffer()
    } else null

    fun read(y: Int, colors: IntArray) {
        val offset = y * stride
        val source = words
        if (source != null) {
            // Use the Buffer method descriptor present on Android 6.
            (source as Buffer).position(offset / 4)
            source.get(colors)
            for (x in colors.indices) colors[x] = (255 shl 24) or (colors[x] ushr 8)
        } else {
            for (x in colors.indices) colors[x] = rgbaAt(bytes, offset + x * pixelStride)
        }
    }
}

internal fun rgbaAt(bytes: ByteBuffer, offset: Int): Int =
    (255 shl 24) or ((bytes.get(offset).toInt() and 255) shl 16) or
        ((bytes.get(offset + 1).toInt() and 255) shl 8) or (bytes.get(offset + 2).toInt() and 255)
