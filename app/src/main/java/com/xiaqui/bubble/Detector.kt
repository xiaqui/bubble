package com.xiaqui.bubble

import android.content.res.AssetManager
import android.graphics.Bitmap

internal data class Detection(val bubbles: List<Bubble>, val inferenceMs: Long)

internal class Detector(@Suppress("UNUSED_PARAMETER") assets: AssetManager) : AutoCloseable {
    fun detect(@Suppress("UNUSED_PARAMETER") page: Bitmap): Detection = Detection(emptyList(), 0)
    override fun close() = Unit
}
