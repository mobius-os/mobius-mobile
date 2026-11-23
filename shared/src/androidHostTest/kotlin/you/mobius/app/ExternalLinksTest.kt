package you.mobius.app

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalLinksTest {
    private val context = RuntimeEnvironment.getApplication()
    private val app get() = shadowOf(context)

    // What the workspace links to for installing a mini app from a real browser.
    private val installLink = "intent://example.mobius.you/apps/motion-lab?install=1" +
        "#Intent;scheme=https;S.browser_fallback_url=" +
        Uri.encode("https://example.mobius.you/apps/motion-lab?install=1") + ";end"

    @Test
    fun `web pages stay in the web view`() {
        assertNull(externalIntent("https://example.mobius.you/apps"))
        assertNull(externalIntent("about:blank"))
        assertFalse(openExternally(context, "https://example.mobius.you/apps"))
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `an intent link opens its web address in the browser`() {
        assertTrue(openExternally(context, installLink))
        val started = assertNotNull(app.nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://example.mobius.you/apps/motion-lab?install=1", started.dataString)
        assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Test
    fun `an intent link can't name a component or grant permissions`() {
        val intent = assertNotNull(
            externalIntent("intent://x#Intent;scheme=https;component=you.mobius.app/.MainActivity;launchFlags=0x3;end"),
        )
        assertNull(intent.component)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
    }

    @Test
    fun `other app links open in their app`() {
        assertTrue(openExternally(context, "mailto:hi@mobius.you"))
        assertEquals("mailto:hi@mobius.you", app.nextStartedActivity?.dataString)
    }

    @Test
    fun `an intent link to a file on the device is dropped`() {
        val fileLink = "intent:///sdcard/test.txt#Intent;scheme=file;end"
        assertNull(externalIntent(fileLink))
        assertTrue(openExternally(context, fileLink))
        assertNull(externalIntent("intent://media/external/1#Intent;scheme=content;end"))
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `an intent link with a malformed number is dropped`() {
        listOf(
            "i.count=x",
            "l.count=x",
            "f.count=x",
            "d.count=x",
            "s.count=x",
            "b.flag=x",
            "launchFlags=x",
            "extendedLaunchFlags=x",
        ).forEach { field ->
            val link = "intent://x#Intent;scheme=https;$field;end"
            assertTrue(openExternally(context, link), field)
        }
    }

    private val notBlocked: (String) -> Unit = { error("blocked $it") }

    private fun workspacePage() = WebView(context).apply { loadUrl("https://example.mobius.you/chat") }

    @Test
    fun `a new window of the same site opens in the web view`() {
        val view = workspacePage()
        openNewWindowLink(view, "https://example.mobius.you/apps", notBlocked)
        assertEquals("https://example.mobius.you/apps", shadowOf(view).lastLoadedUrl)
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `a new window of another site opens in the browser`() {
        val view = workspacePage()
        openNewWindowLink(view, "https://docs.example.com/", notBlocked)
        assertEquals("https://example.mobius.you/chat", shadowOf(view).lastLoadedUrl)
        val started = assertNotNull(app.nextStartedActivity)
        assertEquals("https://docs.example.com/", started.dataString)
        assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Test
    fun `the staging app reports a new window to production mobius_you as blocked and opens nothing`() {
        val view = workspacePage()
        val blocked = mutableListOf<String>()
        MobiusEnvironment.current = MobiusEnvironment.Staging
        try {
            openNewWindowLink(view, "https://www.mobius.you/", blocked::add)
        } finally {
            MobiusEnvironment.current = MobiusEnvironment.Production
        }
        assertEquals(listOf("https://www.mobius.you/"), blocked)
        assertEquals("https://example.mobius.you/chat", shadowOf(view).lastLoadedUrl)
        assertNull(app.nextStartedActivity)
    }

    /**
     * A form's POST, which WebView gives to shouldInterceptRequest and not shouldOverrideUrlLoading;
     * as a GET, a navigation for shouldOverrideUrlLoading. [gesture]: the user tapped something.
     */
    private fun formPost(url: String, mainFrame: Boolean = true, gesture: Boolean = true, method: String = "POST") =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)

            override fun isForMainFrame() = mainFrame

            override fun isRedirect() = false

            override fun hasGesture() = gesture

            override fun getMethod() = method

            override fun getRequestHeaders() = emptyMap<String, String>()
        }

    private fun <T> inStaging(block: () -> T): T {
        MobiusEnvironment.current = MobiusEnvironment.Staging
        try {
            return block()
        } finally {
            MobiusEnvironment.current = MobiusEnvironment.Production
        }
    }

    private fun workspaceClient(onBlockedPage: (BlockedPage) -> Unit) = CookieFlushingClient(onRendererGone = {
    }, onPageStarted = {}, onPageFinished = {}, onBlockedPage = onBlockedPage)

    @Test
    fun `the staging app answers a form posted to production mobius_you with no content and says why`() {
        val view = workspacePage()
        val blocked = mutableListOf<BlockedPage>()
        val response =
            inStaging {
                workspaceClient(blocked::add).shouldInterceptRequest(view, formPost("https://www.mobius.you/"))
            }
        assertEquals(204, assertNotNull(response).statusCode)
        shadowOf(Looper.getMainLooper()).idle()
        // Sent by the user: the workspace is still there to stay on.
        assertEquals(listOf(BlockedPage("https://www.mobius.you/")), blocked)
        assertEquals("https://example.mobius.you/chat", shadowOf(view).lastLoadedUrl)
    }

    @Test
    fun `a form posted elsewhere or by the production app loads as usual`() {
        val view = workspacePage()
        val client = workspaceClient { error("blocked ${it.url}") }
        assertNull(client.shouldInterceptRequest(view, formPost("https://www.mobius.you/")))
        inStaging {
            assertNull(client.shouldInterceptRequest(view, formPost("https://example.mobius.you/apps")))
            assertNull(client.shouldInterceptRequest(view, formPost("https://www.mobius.you/", mainFrame = false)))
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the staging app reports a form posted to production mobius_you in a new window and opens nothing`() {
        val opener = workspacePage()
        val transport = opener.WebViewTransport()
        val blocked = mutableListOf<String>()
        NewWindows(blocked::add).open(opener, Message.obtain(Handler(Looper.getMainLooper())).apply { obj = transport })
        shadowOf(Looper.getMainLooper()).idle()
        val window = assertNotNull(transport.webView)
        val response =
            inStaging { window.webViewClient.shouldInterceptRequest(window, formPost("https://www.mobius.you/")) }
        assertEquals(204, assertNotNull(response).statusCode)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("https://www.mobius.you/"), blocked)
        assertEquals("https://example.mobius.you/chat", shadowOf(opener).lastLoadedUrl)
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `the staging app sends only production mobius_you to a proxy that isn't there`() {
        assertNull(offLimitsProxyConfig(MobiusEnvironment.Production))
        val config = assertNotNull(offLimitsProxyConfig(MobiusEnvironment.Staging))
        assertTrue(config.isReverseBypassEnabled)
        assertEquals(setOf("mobius.you", "www.mobius.you"), config.bypassRules.toSet())
        assertEquals(listOf("127.0.0.1:2"), config.proxyRules.map { it.url })
    }

    @Test
    fun `the production app's web views load at once`() {
        assertEquals(WebViewNetwork.Ready, webViewNetwork())
        var ready = false
        keepOffLimitsHostsOffTheNetwork { ready = true }
        assertTrue(ready)
    }

    // Robolectric's WebView supports no proxy override, as an old Android System WebView.
    @Test
    fun `the staging app loads nothing on a WebView that can't keep production off the network`() {
        var ready = false
        inStaging {
            assertEquals(WebViewNetwork.Unsupported, webViewNetwork())
            keepOffLimitsHostsOffTheNetwork { ready = true }
        }
        assertFalse(ready)
    }

    @Test
    fun `production mobius_you the workspace goes to by itself leaves nothing to stay on, a tapped link does`() {
        val view = workspacePage()
        val blocked = mutableListOf<BlockedPage>()
        val client = workspaceClient(blocked::add)
        inStaging {
            // A workspace that wants its user to sign in there: a script or redirect, no tap.
            assertTrue(
                client.shouldOverrideUrlLoading(
                    view,
                    formPost("https://www.mobius.you/", gesture = false, method = "GET"),
                ),
            )
            assertTrue(
                client.shouldOverrideUrlLoading(view, formPost("https://www.mobius.you/account", method = "GET")),
            )
            assertNull(
                client.shouldInterceptRequest(view, formPost("https://example.mobius.you/apps", gesture = false)),
            )
            client.shouldInterceptRequest(view, formPost("https://www.mobius.you/login", gesture = false))
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            listOf(
                BlockedPage("https://www.mobius.you/", stranded = true),
                BlockedPage("https://www.mobius.you/account"),
                BlockedPage("https://www.mobius.you/login", stranded = true),
            ),
            blocked,
        )
    }

    @Test
    fun `production mobius_you in the history with no page before it leaves nothing to stay on`() {
        val view = workspacePage()
        val blocked = mutableListOf<BlockedPage>()
        inStaging { workspaceClient(blocked::add).doUpdateVisitedHistory(view, "https://www.mobius.you/", false) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(BlockedPage("https://www.mobius.you/", stranded = true)), blocked)
        assertEquals(0, shadowOf(view).goBackInvocations)
    }

    @Test
    fun `the staging app goes back from production mobius_you that got into its history and says why`() {
        val view = workspacePage()
        shadowOf(view).setCanGoBack(true)
        val blocked = mutableListOf<BlockedPage>()
        val client = workspaceClient(blocked::add)
        inStaging {
            client.doUpdateVisitedHistory(view, "https://example.mobius.you/apps", false)
            client.doUpdateVisitedHistory(view, "https://www.mobius.you/", false)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(BlockedPage("https://www.mobius.you/")), blocked)
        assertEquals(1, shadowOf(view).goBackInvocations)
    }

    @Test
    fun `the staging app says why production mobius_you failed to load after a redirect`() {
        val view = workspacePage()
        val blocked = mutableListOf<BlockedPage>()
        val client = workspaceClient(blocked::add)
        inStaging {
            client.onReceivedError(view, formPost("https://www.mobius.you/"), null)
            client.onReceivedError(view, formPost("https://www.mobius.you/", mainFrame = false), null)
            client.onReceivedError(view, formPost("https://example.mobius.you/apps"), null)
        }
        // No page to go back to: only the error page is left.
        assertEquals(listOf(BlockedPage("https://www.mobius.you/", stranded = true)), blocked)
        assertEquals(0, shadowOf(view).goBackInvocations)
    }

    @Test
    fun `the staging app reports a new window redirected to production mobius_you once and drops it`() {
        val opener = workspacePage()
        val transport = opener.WebViewTransport()
        val blocked = mutableListOf<String>()
        NewWindows(blocked::add).open(opener, Message.obtain(Handler(Looper.getMainLooper())).apply { obj = transport })
        shadowOf(Looper.getMainLooper()).idle()
        val window = assertNotNull(transport.webView)
        inStaging {
            window.webViewClient.onReceivedError(window, formPost("https://www.mobius.you/"), null)
            window.webViewClient.doUpdateVisitedHistory(window, "https://www.mobius.you/", false)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("https://www.mobius.you/"), blocked)
        assertTrue(shadowOf(window).wasDestroyCalled())
        assertEquals("https://example.mobius.you/chat", shadowOf(opener).lastLoadedUrl)
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `a new window for another app opens that app`() {
        openNewWindowLink(workspacePage(), "mailto:hi@mobius.you", notBlocked)
        assertEquals("mailto:hi@mobius.you", app.nextStartedActivity?.dataString)
    }

    @Test
    fun `a new window without a web address opens nothing`() {
        val view = workspacePage()
        openNewWindowLink(view, "about:blank", notBlocked)
        assertEquals("https://example.mobius.you/chat", shadowOf(view).lastLoadedUrl)
        assertNull(app.nextStartedActivity)
    }

    @Test
    fun `an empty new window whose renderer is gone is dropped without ending the app`() {
        val opener = workspacePage()
        val transport = opener.WebViewTransport()
        val newWindows = NewWindows(notBlocked)
        newWindows.open(opener, Message.obtain(Handler(Looper.getMainLooper())).apply { obj = transport })
        val window = assertNotNull(transport.webView)
        val gone = object : RenderProcessGoneDetail() {
            override fun didCrash() = true

            override fun rendererPriorityAtExit() = 0
        }

        assertTrue(shadowOf(window).webViewClient.onRenderProcessGone(window, gone))
        assertTrue(shadowOf(window).wasDestroyCalled())
        newWindows.close()
    }
}
