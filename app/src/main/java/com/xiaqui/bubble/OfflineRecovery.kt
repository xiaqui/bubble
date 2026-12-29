package com.xiaqui.bubble

internal enum class ShelfFrame { SPLASH, CONTENT, CONTENT_WITH_BANNER, UNKNOWN }

// Sample inside the system bars. No bitmap, text or sample history.
internal inline fun shelfFrame(width: Int, height: Int, pixel: (Int, Int) -> Int): ShelfFrame {
    var white = 0
    var logo = 0
    var banner = false
    var detailedBands = 0
    var edges = 0
    for (y in 0 until 60) {
        var orange = 0
        var last = -1
        for (x in 0 until 40) {
            val color = pixel((x * 2 + 1) * width / 80, (y + 4) * height / 68)
            val r = color shr 16 and 255
            val g = color shr 8 and 255
            val b = color and 255
            val light = (r + 2 * g + b) / 4
            if (minOf(r, g, b) >= 235) white++
            if (r >= 215 && g in 75..190 && b < 105 && r - g >= 45 && g - b >= 35) {
                if (x in 6..33 && y in 18..41) logo++
                orange++
            }
            if (last >= 0 && kotlin.math.abs(last - light) > 50) edges++
            last = light
        }
        if (y >= 45 && orange >= 22) banner = true
        if (y % 10 == 9) {
            if (edges >= 15) detailedBands++
            edges = 0
        }
    }
    return when {
        white >= 2200 && logo >= 4 && !banner -> ShelfFrame.SPLASH
        white > 2050 || detailedBands < 4 -> ShelfFrame.UNKNOWN
        banner -> ShelfFrame.CONTENT_WITH_BANNER
        else -> ShelfFrame.CONTENT
    }
}

internal class ShelfEvidence {
    private var splash = false
    private var banner = false
    private var content = 0

    fun observe(frame: ShelfFrame): String? {
        if (frame == ShelfFrame.SPLASH) splash = true
        if (frame == ShelfFrame.UNKNOWN || frame == ShelfFrame.SPLASH) {
            content = 0
            banner = false
            return null
        }
        banner = banner || frame == ShelfFrame.CONTENT_WITH_BANNER
        if (++content < 2) return null
        return when {
            splash && banner -> "splash_content_banner"
            splash -> "splash_content"
            else -> null
        }
    }
}

internal enum class Radio { ON, OFF, RISING, FALLING, UNKNOWN }
internal enum class RecoveryStep { WAIT, ENABLE, CONFIRMED, MANUAL }

// One instance per accepted disable. No ownership can be reconstructed from OFF alone.
internal class OfflineRecovery(private val start: Long) {
    private var offAt: Long? = null
    private var requestedAt: Long? = null
    private var done = false
    var reason: String? = null
        private set

    fun check(now: Long, state: Radio, trigger: String? = null): RecoveryStep {
        if (done) return RecoveryStep.WAIT
        if (reason == null) reason = trigger
        val sent = requestedAt
        val off = offAt
        return when {
            sent != null && state == Radio.ON -> finish(RecoveryStep.CONFIRMED)
            sent != null && (now - sent >= 8000 || state == Radio.FALLING || state == Radio.UNKNOWN) ->
                finish(RecoveryStep.MANUAL)
            sent != null -> RecoveryStep.WAIT
            state == Radio.UNKNOWN || state == Radio.RISING || (off != null && state != Radio.OFF) ->
                finish(RecoveryStep.MANUAL)
            now - start > 32_000 -> finish(RecoveryStep.MANUAL)
            state != Radio.OFF -> if (now - start >= 8000) finish(RecoveryStep.MANUAL) else RecoveryStep.WAIT
            else -> {
                if (off == null) offAt = now
                if (reason == null && now - (off ?: now) >= 20_000) reason = "timeout"
                if (reason == null) RecoveryStep.WAIT else {
                    requestedAt = now
                    RecoveryStep.ENABLE
                }
            }
        }
    }

    private fun finish(step: RecoveryStep): RecoveryStep {
        done = true
        return step
    }
}
