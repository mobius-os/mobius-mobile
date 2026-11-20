package you.mobius.app

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature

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

/**
 * Keeps every web view of the app off production mobius.you in the staging app on the network
 * itself ([offLimitsProxyConfig]): such a request fails before it leaves the device. This is what
 * stops what the web view clients never see: Android calls neither shouldOverrideUrlLoading nor
 * shouldInterceptRequest when a form's POST is redirected (307 or 308) there, and a frame's or a
 * page's own requests. Where WebView can't do it (before it supported reversed bypass lists),
 * the clients still go back from such a page once it has loaded ([offLimitsPageLoaded]).
 * [onReady] runs once it applies, or at once when there's nothing to do.
 */
internal fun keepOffLimitsHostsOffTheNetwork(onReady: () -> Unit = {}) {
    val config = offLimitsProxyConfig(MobiusEnvironment.current)
    if (config == null ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)
    ) {
        onReady()
        return
    }
    ProxyController.getInstance().setProxyOverride(config, Runnable::run, onReady)
}

/**
 * Whether [url], a page that has reached the web view's history or failed to load there, is one it
 * mustn't load ([MobiusEnvironment.webViewMayLoad]). A form's POST redirected to production gets
 * that far: with [keepOffLimitsHostsOffTheNetwork] as an error page, without it as production's own.
 */
internal fun offLimitsPageLoaded(url: String): Boolean = !MobiusEnvironment.current.webViewMayLoad(url)
