package you.mobius.app

import android.os.Message
import android.os.SystemClock
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A form posted to production mobius.you, in a real WebView: Android calls neither
 * shouldOverrideUrlLoading for a POST, nor anything for a POST redirected (307 or 308) there,
 * which a host test can't show. Run with `./gradlew :shared:connectedAndroidDeviceTest` on a
 * device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class BlockedFormPostTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val blocked = LinkedBlockingQueue<BlockedPage>()
    private lateinit var view: WebView
    private var redirector: Redirector? = null

    @Before
    fun staging() {
        MobiusEnvironment.current = MobiusEnvironment.Staging
        // As the app: no page before production is kept off the network, none on a WebView that can't.
        assumeTrue(webViewNetwork() != WebViewNetwork.Unsupported)
        val ready = CountDownLatch(1)
        instrumentation.runOnMainSync { keepOffLimitsHostsOffTheNetwork { ready.countDown() } }
        assertTrue(ready.await(TIMEOUT, SECONDS))
    }

    // The proxy override stays for the rest of the process, as it does in the app.
    @After
    fun production() {
        if (::view.isInitialized) instrumentation.runOnMainSync { view.destroy() }
        redirector?.close()
        MobiusEnvironment.current = MobiusEnvironment.Production
    }

    @Test
    fun aFormPostedToProductionKeepsTheWebViewOnItsPage() = assertBlocked(WORKSPACE, PRODUCTION, target = "_self")

    @Test
    fun aFormPostedToProductionInANewWindowOpensNothing() = assertBlocked(WORKSPACE, PRODUCTION, target = "_blank")

    @Test
    fun aFormRedirectedToProductionWith307ShowsOnlyAnErrorPage() = assertRedirectStranded(307)

    @Test
    fun aFormRedirectedToProductionWith308ShowsOnlyAnErrorPage() = assertRedirectStranded(308)

    @Test
    fun aFormRedirectedToProductionWith307InANewWindowOpensNothing() = assertRedirectBlocked(307, target = "_blank")

    @Test
    fun aFormRedirectedToProductionWith308InANewWindowOpensNothing() = assertRedirectBlocked(308, target = "_blank")

    /**
     * A form posted by its page's script, on an allowed site of its own whose form endpoint answers
     * [status] to production: the web view only gets as far as its own error page, never loading
     * production from the network. Without a tap, WebView won't go back to a page that left by
     * itself (Chromium's history manipulation intervention), so it's reported as stranded, for
     * the app to leave the workspace.
     */
    private fun assertRedirectStranded(status: Int) {
        val site = Redirector(status).also { redirector = it }
        openPage("${site.origin}/chat", "${site.origin}/post", target = "_self")
        assertEquals(BlockedPage(PRODUCTION, stranded = true), blocked.poll(TIMEOUT, SECONDS))
        SystemClock.sleep(SETTLE_MILLIS)
        val text = LinkedBlockingQueue<String>()
        instrumentation.runOnMainSync { view.evaluateJavascript("document.body.innerText") { text.add(it) } }
        val page = text.poll(TIMEOUT, SECONDS)
        assertTrue("ERR_PROXY_CONNECTION_FAILED" in page, "not the web view's error page: $page")
    }

    /** An allowed site of its own whose form endpoint answers [status] to production. */
    private fun assertRedirectBlocked(status: Int, target: String) {
        val site = Redirector(status).also { redirector = it }
        assertBlocked("${site.origin}/chat", "${site.origin}/post", target)
    }

    /**
     * Opens [page], which posts a form to [action] in [target] as it loads, and checks that
     * production was reported as blocked and that the web view is back on [page].
     */
    private fun assertBlocked(page: String, action: String, target: String) {
        openPage(page, action, target)
        assertEquals(PRODUCTION, blocked.poll(TIMEOUT, SECONDS)?.url)
        // Time for a navigation that wasn't stopped to commit, or for going back from one.
        SystemClock.sleep(SETTLE_MILLIS)
        var url: String? = null
        instrumentation.runOnMainSync { url = view.url }
        assertEquals(page, url)
        assertTrue(blocked.all { it.url == PRODUCTION }, "only production is reported: $blocked")
    }

    private fun openPage(page: String, action: String, target: String) = instrumentation.runOnMainSync {
        val newWindows = NewWindows { blocked.add(BlockedPage(it)) }
        view = WebView(instrumentation.targetContext).apply {
            settings.javaScriptEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)
            webViewClient = CookieFlushingClient(
                onRendererGone = {},
                onPageStarted = {},
                onPageFinished = {},
                onBlockedPage = { blocked.add(it) },
            )
            // As WorkspaceChromeClient, which also wants a tap; this page posts on its own.
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message,
                ): Boolean {
                    newWindows.open(view, resultMsg)
                    return true
                }
            }
            // Posts only once: going back to the page runs it again.
            val html = """
                <form method="post" action="$action" target="$target"><input name="a" value="b"></form>
                <script>
                  if (!history.state) {
                    history.replaceState({ posted: true }, "");
                    document.forms[0].submit();
                  }
                </script>
            """.trimIndent()
            // With [page] as its history entry too: WebView 157 reports a null one as about:blank.
            loadDataWithBaseURL(page, html, "text/html", "utf-8", page)
        }
    }

    /** A site on the device that answers every request with [status] and production as its Location. */
    private class Redirector(status: Int) : AutoCloseable {
        private val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"

        init {
            thread(isDaemon = true) {
                while (true) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    socket.use {
                        val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        var length = 0
                        while (true) {
                            val line = input.readLine()
                            if (line.isNullOrEmpty()) break
                            if (line.startsWith("content-length:", ignoreCase = true)) {
                                length = line.substringAfter(':').trim().toInt()
                            }
                        }
                        repeat(length) { input.read() }
                        val response = "HTTP/1.1 $status Redirect\r\nLocation: $PRODUCTION\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n"
                        it.getOutputStream().write(response.toByteArray(Charsets.ISO_8859_1))
                    }
                }
            }
        }

        override fun close() = server.close()
    }

    private companion object {
        const val WORKSPACE = "https://example.mobius.you/chat"
        const val PRODUCTION = "https://www.mobius.you/"
        const val TIMEOUT = 10L
        const val SETTLE_MILLIS = 2_000L
    }
}
