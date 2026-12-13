package com.xiaqui.bubble

internal const val OFFLINE_BOOKLIVE_API = 23

// Bound the bitmap sent in the legacy launcher result, without rescaling the icon.
internal fun offlineShortcutIconFits(width: Int, height: Int): Boolean = width in 1..256 && height in 1..256

internal enum class WifiPower { DISABLED, ENABLED, CHANGING, UNAVAILABLE }
internal enum class OfflineLaunchStep { WAIT, READY, FAILED, CANCELLED }

/** A single explicit attempt. Proof of consent is never restored after recreation. */
internal class OfflineBookLiveAttempt(private val api: Int) {
    private enum class Phase { INITIAL, CONSENT, CHECKING, DONE }

    private var phase = Phase.INITIAL
    private var deadline = 0L
    var disableRequested = false
        private set

    fun requestConsent(allowed: Boolean, bookLiveAvailable: Boolean): Boolean {
        if (phase != Phase.INITIAL || api != OFFLINE_BOOKLIVE_API || !allowed || !bookLiveAvailable) return false
        phase = Phase.CONSENT
        return true
    }

    fun acceptConsent(granted: Boolean, now: Long): Boolean {
        if (phase != Phase.CONSENT) return false
        phase = if (granted) Phase.CHECKING else Phase.DONE
        deadline = now + 8_000
        return granted
    }

    fun check(now: Long, readState: () -> WifiPower, requestDisable: () -> Boolean): OfflineLaunchStep {
        if (phase != Phase.CHECKING) return OfflineLaunchStep.CANCELLED
        if (now >= deadline) return complete(OfflineLaunchStep.FAILED)
        return try {
            when (readState()) {
                WifiPower.DISABLED -> complete(OfflineLaunchStep.READY)
                WifiPower.UNAVAILABLE -> complete(OfflineLaunchStep.FAILED)
                WifiPower.CHANGING -> OfflineLaunchStep.WAIT
                WifiPower.ENABLED -> {
                    if (disableRequested) OfflineLaunchStep.WAIT
                    else {
                        disableRequested = true
                        if (requestDisable()) OfflineLaunchStep.WAIT else complete(OfflineLaunchStep.FAILED)
                    }
                }
            }
        } catch (_: RuntimeException) {
            complete(OfflineLaunchStep.FAILED)
        }
    }

    fun cancel() {
        phase = Phase.DONE
    }

    private fun complete(step: OfflineLaunchStep): OfflineLaunchStep {
        cancel()
        return step
    }
}
