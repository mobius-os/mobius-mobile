package you.mobius.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedCommonTest {

    @Test
    fun example() {
        assertEquals(3, 1 + 2)
    }

    @Test
    fun normalizeUrlAddsHttpsWhenSchemeMissing() {
        assertEquals("https://example.com", normalizeUrl("  example.com "))
        assertEquals("http://x", normalizeUrl("http://x"))
    }

    @Test
    fun isValidUrlAcceptsWebUrls() {
        listOf("example.com", "https://app.example.io/path?x=1", "http://localhost:3000", "192.168.1.10:8080")
            .forEach { assertTrue(isValidUrl(it), it) }
    }

    @Test
    fun isValidUrlRejectsInvalidInput() {
        listOf("", "hello", "ftp://x.com", "exa mple.com", "999.1.1.1", "https://")
            .forEach { assertFalse(isValidUrl(it), it) }
    }

    @Test
    fun addRecentWorkspaceMovesUrlToFrontWithoutDuplicates() {
        assertEquals(listOf("b", "a", "c"), addRecentWorkspace(listOf("a", "b", "c"), "b"))
        assertEquals(listOf("d", "a"), addRecentWorkspace(listOf("a"), "d"))
    }

    @Test
    fun addRecentWorkspaceKeepsAtMostTen() {
        val urls = (1..10).map { "u$it" }
        assertEquals(listOf("new") + urls.take(9), addRecentWorkspace(urls, "new"))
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
}
