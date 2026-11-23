package you.mobius.app

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.update_webview_message
import you.mobius.app.resources.update_webview_title

/**
 * A proxy that isn't there: a port below 1024 on the device itself, which no app can listen on, so
 * a request sent to it is refused at once.
 */
private const val NOWHERE = "127.0.0.1:2"

/**
 * The proxy settings that keep the app's web views off [environment]'s
 * [MobiusEnvironment.offLimitsHosts]: only those hosts go to [NOWHERE] (a reversed bypass list),
 * everything else goes out as usual. Null when there's nothing to keep out (the production app).
 */
internal fun offLimitsProxyConfig(environment: MobiusEnvironment): ProxyConfig? {
    val hosts = environment.offLimitsHosts
    if (hosts.isEmpty()) return null
    return ProxyConfig.Builder()
        .addProxyRule(NOWHERE)
        .apply { hosts.forEach(::addBypassRule) }
        .setReverseBypassEnabled(true)
        .build()
}

/** Whether the app's web views may load pages yet ([webViewNetwork]). */
internal enum class WebViewNetwork {
    /** Production is being kept off the network ([keepOffLimitsHostsOffTheNetwork]): load nothing yet. */
    Pending,

    /** Nothing to keep out (the production app), or kept out. */
    Ready,

    /** This WebView can't keep production out: load nothing at all ([UpdateWebViewScreen]). */
    Unsupported,
}

/** Set once [keepOffLimitsHostsOffTheNetwork] has applied, which lasts as long as the app's process. */
@Volatile
private var keptOff = false

/**
 * Where the app's web views stand: the staging app loads no page before production mobius.you is
 * kept off the network, and none at all on a WebView that can't (before it supported reversed
 * bypass lists), rather than let a page reach production and go back from it afterwards.
 */
internal fun webViewNetwork(): WebViewNetwork = when {
    offLimitsProxyConfig(MobiusEnvironment.current) == null || keptOff -> WebViewNetwork.Ready

    !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS) -> WebViewNetwork.Unsupported

    else -> WebViewNetwork.Pending
}

/**
 * Keeps every web view of the app off production mobius.you in the staging app on the network
 * itself ([offLimitsProxyConfig]): such a request fails before it leaves the device. This is what
 * stops what the web view clients never see: Android calls neither shouldOverrideUrlLoading nor
 * shouldInterceptRequest when a form's POST is redirected (307 or 308) there, and a frame's or a
 * page's own requests. A connection can go on with the old settings until it applies, so
 * [onReady] runs, on the main thread, once it has: only then may a web view load a page. Only
 * for [WebViewNetwork.Pending] (or at once when it's [WebViewNetwork.Ready]).
 */
internal fun keepOffLimitsHostsOffTheNetwork(onReady: () -> Unit) {
    val network = webViewNetwork()
    if (network != WebViewNetwork.Pending) {
        if (network == WebViewNetwork.Ready) onReady()
        return
    }
    val config = offLimitsProxyConfig(MobiusEnvironment.current) ?: return
    val main = Handler(Looper.getMainLooper())
    ProxyController.getInstance().setProxyOverride(config, { main.post(it) }) {
        keptOff = true
        onReady()
    }
}

/**
 * In place of the workspace in the staging app on a WebView that can't keep production out
 * ([WebViewNetwork.Unsupported]): what to update.
 */
@Composable
internal fun UpdateWebViewScreen(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        Title(stringResource(Res.string.update_webview_title))
        Paragraph(stringResource(Res.string.update_webview_message))
    }
}

/**
 * Whether [url], a page that has reached the web view's history or failed to load there, is one it
 * mustn't load ([MobiusEnvironment.webViewMayLoad]). A form's POST redirected to production gets
 * that far as an error page, once [keepOffLimitsHostsOffTheNetwork] has failed it.
 */
internal fun offLimitsPageLoaded(url: String): Boolean = !MobiusEnvironment.current.webViewMayLoad(url)
