package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineBookLiveAttemptTest {
    private fun attemptWithConsent(): OfflineBookLiveAttempt = OfflineBookLiveAttempt(23).apply {
        assertTrue(requestConsent(allowed = true, bookLiveAvailable = true))
        assertTrue(acceptConsent(granted = true, now = 0))
    }

    @Test fun acceptsNativeIconDimensionsOnlyWhenTheyFitTheLauncherResult() {
        assertTrue(offlineShortcutIconFits(96, 96))
        assertTrue(offlineShortcutIconFits(256, 192))
        assertFalse(offlineShortcutIconFits(0, 96))
        assertFalse(offlineShortcutIconFits(96, -1))
        assertFalse(offlineShortcutIconFits(257, 192))
        assertFalse(offlineShortcutIconFits(192, 257))
    }

    @Test fun ignoresUnapprovedUnsupportedAndDuplicateRequests() {
        val otherApi = OfflineBookLiveAttempt(24)
        assertFalse(otherApi.requestConsent(allowed = true, bookLiveAvailable = true))
        val attempt = OfflineBookLiveAttempt(23)
        assertFalse(attempt.acceptConsent(granted = true, now = 0))
        assertFalse(attempt.requestConsent(allowed = false, bookLiveAvailable = true))
        assertFalse(attempt.requestConsent(allowed = true, bookLiveAvailable = false))
        assertTrue(attempt.requestConsent(allowed = true, bookLiveAvailable = true))
        assertFalse(attempt.requestConsent(allowed = true, bookLiveAvailable = true))
        assertFalse(attempt.acceptConsent(granted = false, now = 0))
        assertFalse(attempt.acceptConsent(granted = true, now = 1))
        assertEquals(OfflineLaunchStep.CANCELLED,
            attempt.check(1, { error("must not read Wi-Fi") }, { error("must not change Wi-Fi") }))
    }

    @Test fun disabledWifiLaunchesOnceWithoutRequestingAChange() {
        val attempt = attemptWithConsent()
        assertEquals(OfflineLaunchStep.READY, attempt.check(0, { WifiPower.DISABLED }, { error("already off") }))
        assertFalse(attempt.disableRequested)
        assertEquals(OfflineLaunchStep.CANCELLED,
            attempt.check(1, { error("attempt already completed") }, { error("attempt already completed") }))
    }

    @Test fun requestsDisableOnceAndWaitsForTheActualDisabledState() {
        val attempt = attemptWithConsent()
        assertEquals(OfflineLaunchStep.WAIT, attempt.check(0, { WifiPower.CHANGING }, { error("still changing") }))
        assertEquals(OfflineLaunchStep.WAIT, attempt.check(100, { WifiPower.ENABLED }, { true }))
        assertTrue(attempt.disableRequested)
        assertEquals(OfflineLaunchStep.WAIT, attempt.check(200, { WifiPower.ENABLED }, { error("duplicate") }))
        assertEquals(OfflineLaunchStep.WAIT, attempt.check(300, { WifiPower.CHANGING }, { error("duplicate") }))
        assertEquals(OfflineLaunchStep.READY, attempt.check(400, { WifiPower.DISABLED }, { error("duplicate") }))
    }

    @Test fun falseExceptionsUnknownStateAndTimeoutNeverLaunch() {
        assertEquals(OfflineLaunchStep.FAILED, attemptWithConsent().check(0, { WifiPower.ENABLED }, { false }))
        assertEquals(OfflineLaunchStep.FAILED, attemptWithConsent().check(0, { WifiPower.ENABLED },
            { throw SecurityException() }))
        assertEquals(OfflineLaunchStep.FAILED, attemptWithConsent().check(0,
            { throw SecurityException() }, { error("state unknown") }))
        assertEquals(OfflineLaunchStep.FAILED,
            attemptWithConsent().check(0, { WifiPower.UNAVAILABLE }, { error("state unknown") }))
        val timeout = attemptWithConsent()
        assertEquals(OfflineLaunchStep.WAIT, timeout.check(7_999, { WifiPower.CHANGING }, { false }))
        assertEquals(OfflineLaunchStep.FAILED,
            timeout.check(8_000, { error("deadline reached") }, { error("deadline reached") }))
    }

    @Test fun cancellationAndRecreationCannotUseAnOldConsentOrPoll() {
        val attempt = attemptWithConsent()
        assertEquals(OfflineLaunchStep.WAIT, attempt.check(0, { WifiPower.ENABLED }, { true }))
        attempt.cancel()
        assertFalse(attempt.acceptConsent(granted = true, now = 1))
        assertEquals(OfflineLaunchStep.CANCELLED,
            attempt.check(1, { error("cancelled") }, { error("cancelled") }))
        assertFalse(OfflineBookLiveAttempt(23).acceptConsent(granted = true, now = 1))
    }
}
