package you.mobius.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URISyntaxException

/** Schemes the web view loads itself; any other link is for another app. */
private val webSchemes = setOf("http", "https", "about", "data", "blob", "javascript", "file")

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

/** As a browser does: only activities that open links, never a named component, and no flags or permissions from the page. */
private fun parseIntentLink(url: String): Intent? = try {
    Intent.parseUri(url, Intent.URI_INTENT_SCHEME).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        component = null
        selector = null
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }
} catch (_: URISyntaxException) {
    null
}

private fun viewIntent(uri: Uri) = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun tryStart(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
}
