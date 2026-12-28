package you.mobius.app

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedCommonTest {

    @Test
    fun example() {
        assertEquals(3, 1 + 2)
    }

    @Test
    fun parseCssColorReadsOpaqueHexAndRgb() {
        assertEquals(Color(0xFFF0EEEB), parseCssColor("#F0EEEB"))
        assertEquals(Color(0xFFFFAA00), parseCssColor(" #fa0 "))
        assertEquals(Color(240, 238, 235), parseCssColor("rgb(240, 238, 235)"))
        assertEquals(Color(1, 2, 3), parseCssColor("rgba(1, 2, 3, 1)"))
        assertNull(parseCssColor("rgba(1, 2, 3, 0.5)"))
        assertNull(parseCssColor("#f0eeeb80"))
        assertNull(parseCssColor("white"))
    }

    @Test
    fun displayUrlHidesSchemeAndTrailingSlash() {
        assertEquals("app.example.com/team", displayUrl("https://app.example.com/team/"))
    }

    @Test
    fun isSameSiteComparesHostsOnly() {
        assertTrue(isSameSite("https://app.example.com/a", "https://APP.example.com/b?x=1"))
        assertFalse(isSameSite("https://app.example.com/", "https://accounts.google.com/signin"))
        assertFalse(isSameSite("about:blank", "about:blank"))
    }

    @Test
    fun originOfKeepsSchemeHostAndNonDefaultPort() {
        assertEquals("https://app.example.com", originOf("https://APP.example.com/a/b?x=1"))
        assertEquals("https://app.example.com", originOf("https://app.example.com:443/"))
        assertEquals("http://localhost:3000", originOf("http://localhost:3000/x"))
        assertEquals(null, originOf("about:blank"))
    }

    @Test
    fun jsStringEscapesQuotesBackslashesAndControlCharacters() {
        assertEquals(""""a\"b\\c\u000a\u2028"""", jsString("a\"b\\c\n\u2028"))
    }

    @Test
    fun pushRegistrationAnswersEveryWaitingPageOnce() {
        var asked = 0
        PushBridge.registrationHandler = { asked++ }
        val results = mutableListOf<String?>()
        PushBridge.requestRegistration { results += it }
        PushBridge.requestRegistration { results += it }
        PushBridge.registrationFinished("token")
        assertEquals(1, asked)
        assertEquals(listOf<String?>("token", "token"), results)
        assertEquals("token", PushBridge.token.value)
        PushBridge.registrationHandler = null
    }

    @Test
    fun failedPushRegistrationAnswersEveryWaitingPageAndCanBeTriedAgain() {
        var asked = 0
        PushBridge.registrationHandler = { asked++ }
        val results = mutableListOf<String?>()
        PushBridge.requestRegistration { results += it }
        PushBridge.requestRegistration { results += it }
        PushBridge.registrationFinished(null)
        assertEquals(listOf<String?>(null, null), results)

        PushBridge.requestRegistration { results += it }
        assertEquals(2, asked)
        PushBridge.registrationFinished("token")
        assertEquals("token", results.last())
        PushBridge.registrationHandler = null
    }

    @Test
    fun pagesCanOpenAiSharingOnlyWhereTheAppAsksForConsent() {
        val origin = "https://acme.example"
        assertTrue("openAiSharing: () =>" in bridgeScript(origin, "post", aiSharing = true))
        assertFalse("openAiSharing" in bridgeScript(origin, "post", aiSharing = false))
    }

    @Test
    fun locationOptionsFallBackToDefaultsAndLimits() {
        assertEquals(LocationOptions(), locationOptions(null, null, null))
        assertEquals(LocationOptions(true, 1_000, 0.0), locationOptions(true, 5.0, -3.0))
        assertEquals(LocationOptions(false, 10_000, 25.0), locationOptions(false, Double.NaN, 25.0))
    }

    @Test
    fun locationDeliveryScriptPassesPositionsAsJson() {
        val position = Position(45.5, 18.25, 12.0, null, 1.5, Double.NaN, 1_700_000_000_000)
        assertEquals(
            "window.__mobiusDeliverLocation?.([{\"latitude\":45.5,\"longitude\":18.25,\"accuracy\":12.0," +
                "\"altitude\":null,\"speed\":1.5,\"heading\":null,\"timestamp\":1700000000000}]) === true",
            locationDeliveryScript(listOf(position)),
        )
    }

    @Test
    fun locationIsOnlyRecordedWhileTrackingAndClearedForAnotherWorkspace() {
        val position = Position(1.0, 2.0, 3.0, null, null, null, 4)
        LocationBridge.start("https://a.example.com", LocationOptions())
        LocationBridge.record(position)
        LocationBridge.stop()
        LocationBridge.record(position)
        assertEquals(listOf(position), LocationBridge.pending.value)
        LocationBridge.start("https://b.example.com", LocationOptions())
        assertEquals(emptyList(), LocationBridge.pending.value)
        LocationBridge.stop()
    }

    @Test
    fun recentFilesSurviveSavingWithOddNames() {
        val store = object : KeyValueStore {
            val values = mutableMapOf<String, String>()
            override fun getString(key: String) = values[key]
            override fun putString(key: String, value: String) {
                values[key] = value
            }

            override fun remove(key: String) {
                values.remove(key)
            }
        }
        store.saveRecentFiles(listOf(RecentFile("content://a", "tab\there\nnewline.pdf", "application/pdf")))
        assertEquals(
            listOf(RecentFile("content://a", "tab here newline.pdf", "application/pdf")),
            store.loadRecentFiles(),
        )
    }

    @Test
    fun addRecentFilesPutsNewestFirstWithoutDuplicates() {
        val a = RecentFile("a", "a", "text/plain")
        val b = RecentFile("b", "b", "text/plain")
        assertEquals(listOf(b, a), addRecentFiles(listOf(a, b), listOf(b)))
        val many = List(MAX_RECENT_FILES + 5) { RecentFile("$it", "$it", "text/plain") }
        assertEquals(MAX_RECENT_FILES, addRecentFiles(many, emptyList()).size)
    }

    @Test
    fun acceptsTypeMatchesWildcards() {
        assertTrue(acceptsType(emptyList(), "application/pdf"))
        assertTrue(acceptsType(listOf("image/*"), "image/png"))
        assertTrue(acceptsType(listOf("*/*"), "video/mp4"))
        assertFalse(acceptsType(listOf("image/*", "application/pdf"), "video/mp4"))
    }

    @Test
    fun schemeOfIsLowercaseAndNullWithoutOne() {
        assertEquals("mailto", schemeOf("MAILTO:hi@mobius.you"))
        assertEquals("itms-apps", schemeOf("itms-apps://apps.apple.com"))
        assertEquals(null, schemeOf("/apps/motion-lab"))
    }

    @Test
    fun isHttpUrlOnlyForWebAddresses() {
        assertTrue(isHttpUrl("https://example.mobius.you/apps"))
        assertTrue(isHttpUrl("HTTP://example.com"))
        assertFalse(isHttpUrl("about:blank"))
        assertFalse(isHttpUrl("blob:https://example.mobius.you/1234"))
        assertFalse(isHttpUrl("javascript:alert(1)"))
    }

    @Test
    fun newWindowLinksStayOnTheSiteAndSendOtherSitesToTheBrowser() {
        val page = "https://example.mobius.you/chat"
        assertEquals(NewWindowLink.WebView, newWindowLink("https://example.mobius.you/apps", page))
        assertEquals(NewWindowLink.WebView, newWindowLink("https://example.mobius.you/apps", null))
        assertEquals(NewWindowLink.Browser, newWindowLink("https://docs.example.com/", page))
        assertEquals(NewWindowLink.Ignored, newWindowLink("about:blank", page))
        assertEquals(NewWindowLink.Ignored, newWindowLink("blob:https://example.mobius.you/1234", page))
    }

    @Test
    fun stagingWebViewKeepsOutOfProductionMobiusYou() {
        val staging = MobiusEnvironment.Staging
        assertFalse(staging.webViewMayLoad("https://mobius.you/"))
        assertFalse(staging.webViewMayLoad("https://www.mobius.you/app/v1/web-session/consume"))
        assertFalse(staging.webViewMayLoad("http://WWW.Mobius.You./"))
        assertFalse(staging.webViewMayLoad("https://mobius.you:443/"))
        assertFalse(staging.webViewMayLoad("https://someone:secret@www.mobius.you/"))

        assertTrue(staging.webViewMayLoad("https://staging.mobius.you/"))
        assertTrue(staging.webViewMayLoad("https://example.mobius.you/apps"))
        assertTrue(staging.webViewMayLoad("https://mobius.you.example.com/"))
        assertTrue(staging.webViewMayLoad("https://docs.example.com/?next=https://mobius.you/"))
        assertTrue(staging.webViewMayLoad("about:blank"))
    }

    @Test
    fun productionWebViewMayStillOpenStaging() {
        val production = MobiusEnvironment.Production
        assertTrue(production.webViewMayLoad("https://staging.mobius.you/"))
        assertTrue(production.webViewMayLoad("https://www.mobius.you/"))
        assertTrue(production.webViewMayLoad("https://mobius.you/"))
    }

    @Test
    fun stagingNewWindowToProductionIsBlockedEvenFromTheSameSite() {
        MobiusEnvironment.current = MobiusEnvironment.Staging
        try {
            assertEquals(NewWindowLink.Blocked, newWindowLink("https://www.mobius.you/", "https://www.mobius.you/x"))
            assertEquals(NewWindowLink.Blocked, newWindowLink("https://mobius.you/", "https://example.mobius.you/chat"))
            assertEquals(
                NewWindowLink.WebView,
                newWindowLink("https://example.mobius.you/apps", "https://example.mobius.you/chat"),
            )
        } finally {
            MobiusEnvironment.current = MobiusEnvironment.Production
        }
    }
}
