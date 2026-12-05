package com.xiaqui.bubble

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RgbaRowsTest {
    @Test fun bulkPathPreservesColorsAcrossPaddedRowsAndIgnoresAlpha() = verify(12, 4)

    @Test fun irregularLayoutUsesTheSameConversion() = verify(11, 5)

    private fun verify(stride: Int, step: Int) {
        // Some ImageReader planes omit the unused padding at the end of the final row.
        val pixels = ByteBuffer.allocateDirect(stride + step + 4)
        for (row in 0..1) {
            for (column in 0..1) {
                val offset = row * stride + column * step
                pixels.put(offset, (1 + row).toByte())
                pixels.put(offset + 1, 0x88.toByte())
                pixels.put(offset + 2, (0x30 + column).toByte())
                pixels.put(offset + 3, 0)
            }
        }
        pixels.position(1)
        val rows = RgbaRows(pixels, stride, step)
        val values = IntArray(2)
        rows.read(0, values)
        assertArrayEquals(intArrayOf(0xff018830.toInt(), 0xff018831.toInt()), values)
        rows.read(1, values)
        assertArrayEquals(intArrayOf(0xff028830.toInt(), 0xff028831.toInt()), values)
        assertEquals(1, pixels.position())
    }
}
