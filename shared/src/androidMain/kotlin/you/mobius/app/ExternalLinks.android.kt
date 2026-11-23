package you.mobius.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.net.URISyntaxException

/**
 * Schemes for the device's own files, which a page mustn't hand to another app. Launching a
 * `file:` address also throws FileUriExposedException.
 */
private val localSchemes = setOf("file", "content")

private const val INTENT_SCHEME = "intent"

private const val FALLBACK_URL = "browser_fallback_url"

private val Uri.lowercaseScheme get() = scheme?.lowercase()

/**
 * The intent that opens [url] in another app, or null when the web view loads it itself (or it's
 * a malformed `intent://` link). A page opens Chrome or another app with an `intent://` link (the
 * workspace does to install a mini app as a PWA), which WebView can't load and shows an error page
 * for instead.
 */
internal fun externalIntent(url: String): Intent? {
    val uri = Uri.parse(url)
    val scheme = uri.lowercaseScheme ?: return null
    return when (scheme) {
        in webSchemes -> null
        INTENT_SCHEME -> parseIntentLink(url)
        else -> viewIntent(uri)
    }
}

/**
 * Opens [url] in another app when the web view can't load it, and says whether the web view
 * should stay on its page. When no app takes an `intent://` link, its fallback web address opens
 * in the browser. A malformed `intent://` link is dropped rather than shown as an error page.
 */
internal fun openExternally(context: Context, url: String): Boolean {
    val intent = externalIntent(url) ?: return Uri.parse(url).lowercaseScheme == INTENT_SCHEME
    if (!tryStart(context, intent)) {
        intent.getStringExtra(FALLBACK_URL)
            ?.let(Uri::parse)
            ?.takeIf { it.lowercaseScheme == "http" || it.lowercaseScheme == "https" }
            ?.let { tryStart(context, viewIntent(it)) }
    }
    return true
}

/**
 * As a browser does: only activities that open links, never a named component, no flags or
 * permissions from the page, and never one of the device's files ([localSchemes]). A link that
 * doesn't parse is null: `Intent.parseUri` also throws NumberFormatException (an
 * IllegalArgumentException) for a malformed number in an extra or in the flags.
 */
private fun parseIntentLink(url: String): Intent? {
    val intent = try {
        Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
    } catch (_: URISyntaxException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (intent.data?.lowercaseScheme in localSchemes) return null
    return intent.apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        component = null
        selector = null
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }
}

private fun viewIntent(uri: Uri) = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun tryStart(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    // The activity isn't exported or needs a permission this app doesn't have.
    false
}

/**
 * Opens a link to a new window (`target="_blank"`, `window.open`) from the page in [view]: a link
 * for another app in that app ([openExternally]), anything else where [newWindowLink] says; a
 * page this build mustn't open goes to [onBlockedPage].
 */
internal fun openNewWindowLink(view: WebView, url: String, onBlockedPage: (String) -> Unit) {
    if (openExternally(view.context, url)) return
    when (newWindowLink(url, view.url)) {
        NewWindowLink.WebView -> view.loadUrl(url)

        NewWindowLink.Browser -> tryStart(
            view.context,
            viewIntent(Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE),
        )

        NewWindowLink.Ignored -> Unit

        NewWindowLink.Blocked -> onBlockedPage(url)
    }
}

/**
 * Keeps a web view off a page [MobiusEnvironment.webViewMayLoad] rules out, from
 * `shouldInterceptRequest`, where shouldOverrideUrlLoading can't: Android doesn't call that for a
 * POST, such as a form's, but every request passes here (on a background thread). The page's own
 * request is answered with no content (204), which ends the navigation, so the web view stays on
 * its page; the page goes to [onBlocked] on the main thread. Anything else is null, loaded as
 * usual: allowed pages, and requests that aren't for the main frame (a frame, a page's fetch).
 */
internal fun blockedPageResponse(request: WebResourceRequest, onBlocked: (String) -> Unit): WebResourceResponse? {
    val url = request.url.toString()
    if (!request.isForMainFrame || MobiusEnvironment.current.webViewMayLoad(url)) return null
    Handler(Looper.getMainLooper()).post { onBlocked(url) }
    return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
}

/**
 * Opens links to a new window with [openNewWindowLink]. WebView only tells the web view it opens
 * the window in where the window goes, so a hidden web view takes each window, passes on the
 * first address it loads, and is destroyed. A window that loads nothing (`window.open()`) is
 * destroyed when the next one opens, on [close], or when its renderer is gone: left unhandled,
 * that ends the whole app. A form posted to a new window skips shouldOverrideUrlLoading, so a
 * page it mustn't open is kept out by [blockedPageResponse], or, redirected there, by
 * [keepOffLimitsHostsOffTheNetwork].
 */
internal class NewWindows(private val onBlockedPage: (String) -> Unit) {
    private var pending: WebView? = null

    /** Opens the window [resultMsg] asks for, from the page in [opener]. */
    fun open(opener: WebView, resultMsg: Message) {
        close()
        val window = WebView(opener.context)
        window.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (pending === view && request.isForMainFrame) {
                    pending = null
                    openNewWindowLink(opener, request.url.toString(), onBlockedPage)
                    // Not from inside its own callback.
                    Handler(Looper.getMainLooper()).post { view.destroy() }
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                blockedPageResponse(request) { blocked(view, it) }

            // A form's POST redirected there, see keepOffLimitsHostsOffTheNetwork.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (url != null && offLimitsPageLoaded(url)) Handler(Looper.getMainLooper()).post { blocked(view, url) }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
                val url = request.url.toString()
                if (!request.isForMainFrame || !offLimitsPageLoaded(url)) return
                Handler(Looper.getMainLooper()).post { blocked(view, url) }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (pending === view) pending = null
                view.destroy()
                return true
            }
        }
        pending = window
        (resultMsg.obj as WebView.WebViewTransport).webView = window
        resultMsg.sendToTarget()
    }

    /** [window] went to [url], a page it mustn't open: reported once, and the window is dropped. */
    private fun blocked(window: WebView, url: String) {
        if (pending !== window) return
        pending = null
        onBlockedPage(url)
        window.destroy()
    }

    fun close() {
        pending?.destroy()
        pending = null
    }
}
