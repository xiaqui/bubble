package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderAppTest {
    private data class Launch(val pkg: String, val activity: String = "Launcher")

    private val booklive = Launch("jp.booklive.reader")
    private val domestic = Launch("jp.co.rakuten.kobo")
    private val legacy = Launch("com.kobobooks.android")

    @Test fun defaultsToBookLiveAndResolvesOnlyTheSelectedReader() {
        assertEquals(ReaderApp.BOOKLIVE, ReaderApp.fromPreference(null))
        assertEquals(ReaderApp.BOOKLIVE, ReaderApp.fromPreference("unknown"))
        assertEquals(ReaderApp.KOBO, ReaderApp.fromPreference("kobo"))
        assertNull(ReaderApp.parse("unknown"))
        val all = listOf(booklive, domestic, legacy).associateBy { it.pkg }
        assertEquals(booklive, ReaderApp.BOOKLIVE.findLaunch(all::get, Launch::pkg))
        assertEquals(domestic, ReaderApp.KOBO.findLaunch(all::get, Launch::pkg))
        assertEquals(legacy, ReaderApp.KOBO.findLaunch((all - domestic.pkg)::get, Launch::pkg))
        assertNull(ReaderApp.KOBO.findLaunch({ booklive }, Launch::pkg))
        assertNull(ReaderApp.BOOKLIVE.findLaunch({ null }, Launch::pkg))
    }

    @Test fun serviceRequiresTheSelectedPackageAndExactPlatformLaunchComponent() {
        val installed = listOf(booklive, domestic, legacy).associateBy { it.pkg }
        assertTrue(ReaderApp.KOBO.acceptsLaunch(domestic.pkg, domestic, installed::get))
        assertTrue(ReaderApp.KOBO.acceptsLaunch(legacy.pkg, legacy, installed::get))
        assertFalse(ReaderApp.KOBO.acceptsLaunch(booklive.pkg, booklive, installed::get))
        assertFalse(ReaderApp.BOOKLIVE.acceptsLaunch(domestic.pkg, domestic, installed::get))
        assertFalse(ReaderApp.KOBO.acceptsLaunch(domestic.pkg, domestic.copy(activity = "Reader"), installed::get))
        assertFalse(ReaderApp.KOBO.acceptsLaunch(domestic.pkg, domestic, (installed - domestic.pkg)::get))
    }

    @Test fun confirmsAndResumesOnlyTheSelectedReaderAndKeepsRememberedActivitiesSeparate() {
        val kobo = ReaderContinuity(domestic.pkg, setOf(domestic.activity), null)
        val book = ReaderContinuity(booklive.pkg, setOf(booklive.activity), "Reader")
        assertTrue(kobo.canOfferConfirmation(domestic.pkg, "Reader"))
        assertFalse(kobo.canOfferConfirmation(booklive.pkg, "Reader", userRequested = true))
        kobo.confirmManually("Reader")
        kobo.enter()
        assertTrue(kobo.verifiedManualActivity("Reader"))
        kobo.pause()
        assertFalse(kobo.isReader(domestic.pkg, domestic.activity))
        assertFalse(kobo.isReader(booklive.pkg, "Reader"))
        assertFalse(kobo.isReader(legacy.pkg, "Reader"))
        assertTrue(kobo.isReader(domestic.pkg, "Reader"))
        assertTrue(book.isReader(booklive.pkg, "Reader"))
        assertFalse(book.isReader(domestic.pkg, "Reader"))
    }

    @Test fun koboSelectionDoesNotOpenTheLegacyBookLiveDiagnosticCapture() {
        assertTrue(ReaderApp.KOBO.supportsCaptureMode(fixed = false, diagnostics = false))
        assertFalse(ReaderApp.KOBO.supportsCaptureMode(fixed = true, diagnostics = false))
        assertFalse(ReaderApp.KOBO.supportsCaptureMode(fixed = false, diagnostics = true))
        assertTrue(ReaderApp.BOOKLIVE.supportsCaptureMode(fixed = true, diagnostics = true))
    }

    @Test fun onlyBookLiveOnAndroidSevenOrNewerCanTurnPagesAutomatically() {
        assertFalse(ReaderApp.BOOKLIVE.allowsPageTurn(23))
        assertTrue(ReaderApp.BOOKLIVE.allowsPageTurn(24))
        assertFalse(ReaderApp.KOBO.allowsPageTurn(23))
        assertFalse(ReaderApp.KOBO.allowsPageTurn(35))
    }
}
