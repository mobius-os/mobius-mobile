package you.mobius.app

import android.os.Message
import android.os.SystemClock
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A form posted to production mobius.you, in a real WebView: Android doesn't call
 * shouldOverrideUrlLoading for a POST, which a host test can't show. Run with
 * `./gradlew :shared:connectedAndroidDeviceTest` on a device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class BlockedFormPostTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val blocked = LinkedBlockingQueue<String>()
    private lateinit var view: WebView

    @Before
    fun staging() {
        MobiusEnvironment.current = MobiusEnvironment.Staging
    }

    @After
    fun production() {
        instrumentation.runOnMainSync { view.destroy() }
        MobiusEnvironment.current = MobiusEnvironment.Production
    }

    @Test
    fun aFormPostedToProductionKeepsTheWebViewOnItsPage() {
        openPage(target = "_self")
        assertEquals(PRODUCTION, blocked.poll(TIMEOUT, SECONDS))
        assertStaysOnItsPage()
    }

    @Test
    fun aFormPostedToProductionInANewWindowOpensNothing() {
        openPage(target = "_blank")
        assertEquals(PRODUCTION, blocked.poll(TIMEOUT, SECONDS))
        assertStaysOnItsPage()
    }

    /** A workspace page that posts a form to production mobius.you, in [target], as it loads. */
    private fun openPage(target: String) = instrumentation.runOnMainSync {
        val newWindows = NewWindows { blocked.add(it) }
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
            val page = """
                <form method="post" action="$PRODUCTION" target="$target"><input name="a" value="b"></form>
                <script>document.forms[0].submit()</script>
            """.trimIndent()
            loadDataWithBaseURL(WORKSPACE, page, "text/html", "utf-8", null)
        }
    }

    private fun assertStaysOnItsPage() {
        // Time for a navigation that wasn't stopped to commit.
        SystemClock.sleep(SETTLE_MILLIS)
        var url: String? = null
        instrumentation.runOnMainSync { url = view.url }
        assertEquals(WORKSPACE, url)
        assertNull(blocked.poll(), "reported once")
    }

    private companion object {
        const val WORKSPACE = "https://example.mobius.you/chat"
        const val PRODUCTION = "https://www.mobius.you/"
        const val TIMEOUT = 10L
        const val SETTLE_MILLIS = 2_000L
    }
}
