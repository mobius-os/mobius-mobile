package you.mobius.app

import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.stringByRemovingPercentEncoding
import platform.UIKit.UIApplication

/** What happens to a link the web view is about to load. */
internal sealed interface LinkHandling {
    /** A web page, which the web view loads. */
    data object InWebView : LinkHandling

    /** A link no app on iOS can open, which is dropped rather than shown as an error. */
    data object Drop : LinkHandling

    /** Opened by iOS in the app for its scheme (Mail, Phone, Safari, …), outside the web view. */
    data class Outside(val url: String) : LinkHandling

    /** A page this build mustn't open ([MobiusEnvironment.webViewMayLoad]): not loaded, and the app says why. */
    data class Blocked(val url: String) : LinkHandling
}

private const val FALLBACK_URL = "S.browser_fallback_url="

/**
 * How [url] is opened, as on Android ([webSchemes] in the web view, anything else in another app).
 * An `intent://` link is Android's way to open another app (the workspace uses one to install a
 * mini app from a real browser); iOS has no app for it, so its fallback web address opens in
 * Safari instead, or, without one, the link is dropped. A page the web view mustn't load
 * ([MobiusEnvironment.webViewMayLoad]) is [LinkHandling.Blocked].
 */
internal fun linkHandling(url: String): LinkHandling = when (val scheme = schemeOf(url)) {
    null, in webSchemes ->
        if (MobiusEnvironment.current.webViewMayLoad(url)) LinkHandling.InWebView else LinkHandling.Blocked(url)

    "intent" -> intentFallback(url)?.let(LinkHandling::Outside) ?: LinkHandling.Drop

    else -> LinkHandling.Outside(url)
}

/** The http(s) `browser_fallback_url` of an `intent://…#Intent;…;end` link. */
@Suppress("CAST_NEVER_SUCCEEDS")
private fun intentFallback(url: String): String? = url.substringAfter("#Intent;", "")
    .split(';')
    .firstOrNull { it.startsWith(FALLBACK_URL) }
    ?.removePrefix(FALLBACK_URL)
    ?.let { (it as NSString).stringByRemovingPercentEncoding }
    ?.takeIf(::isHttpUrl)

/** Hands [url] to iOS, which opens it in its app; nothing happens if no app takes it. */
internal fun openOutside(url: String) {
    val address = NSURL.URLWithString(url) ?: return
    UIApplication.sharedApplication.openURL(address, options = emptyMap<Any?, Any?>(), completionHandler = null)
}
