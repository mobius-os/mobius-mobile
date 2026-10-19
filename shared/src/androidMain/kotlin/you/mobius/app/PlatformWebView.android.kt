package you.mobius.app

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlin.coroutines.resume
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject

// Android's WebView doesn't keep the focused field above the keyboard on its own, so it shrinks
// for the keyboard, but straight to the final height rather than following the animation.
@OptIn(ExperimentalLayoutApi::class)
internal actual val webViewInsets: WindowInsets
    @Composable get() = WindowInsets.safeContentWithoutIme.union(WindowInsets.imeAnimationTarget)

private const val PLATFORM = "android"

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun PlatformWebView(url: String, onLoaded: () -> Unit, onExit: () -> Unit, modifier: Modifier) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    val currentOnLoaded by rememberUpdatedState(onLoaded)
    val origin = originOf(url)

    val context = LocalContext.current
    // Start requests waiting for the permission prompt; any answer settles them all.
    val waitingLocationStarts = remember { mutableListOf<() -> Unit>() }
    val locationPermission = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        val waiting = waitingLocationStarts.toList()
        waitingLocationStarts.clear()
        waiting.forEach { it() }
    }
    val requestLocationStart = { options: LocationOptions, done: (LocationStart) -> Unit ->
        val start = { if (origin != null) done(startLocation(context, origin, options)) }
        if (hasLocationPermission(context)) {
            start()
        } else {
            waitingLocationStarts += start
            if (waitingLocationStarts.size == 1) locationPermission.launch(locationPermissions)
        }
    }
    val currentRequestLocationStart by rememberUpdatedState(requestLocationStart)
    val fileChooser = rememberFileChooser()
    val steps = rememberSteps()

    // Foreground tracking, while the app is on screen. LocationService does background tracking.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        val updates = LocationUpdates(context)
        combine(LocationBridge.session, lifecycle.currentStateFlow) { session, state ->
            session?.options?.takeIf { !it.background && state.isAtLeast(Lifecycle.State.STARTED) }
        }.distinctUntilChanged().collectLatest { options ->
            if (options == null) return@collectLatest
            updates.start(options)
            try {
                awaitCancellation()
            } finally {
                updates.stop()
            }
        }
    }

    LaunchedEffect(origin) {
        if (origin == null) return@LaunchedEffect
        LocationBridge.deliverTo(origin) { script ->
            val view = webView?.takeIf { originOf(it.url.orEmpty()) == origin } ?: return@deliverTo false
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(script) { continuation.resume(it == "true") }
            }
        }
    }

    LaunchedEffect(origin) {
        PushBridge.tokenRefreshes.collect { token ->
            val view = webView ?: return@collect
            if (origin != null && originOf(view.url.orEmpty()) == origin) {
                view.evaluateJavascript(tokenRefreshScript(token, PLATFORM), null)
            }
        }
    }

    BackHandler {
        val view = webView
        if (view != null && view.canGoBackWithinSite()) view.goBack() else onExit()
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    // Compose gives AndroidView children WRAP_CONTENT, which makes Chromium report 0 for
                    // CSS viewport units (vh/dvh). The web view always fills its Compose slot, so match it.
                    layoutParams =
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    // Match the app background so no white flash shows before the page paints.
                    setBackgroundColor(android.graphics.Color.BLACK)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    // Sign-in hops between the workspace, its identity provider and Google.
                    val cookies = CookieManager.getInstance()
                    cookies.setAcceptCookie(true)
                    cookies.setAcceptThirdPartyCookies(this, true)
                    webViewClient = LoadReportingClient { currentOnLoaded() }
                    webChromeClient = FileChooserClient(fileChooser::show)
                    if (origin !=
                        null
                    ) {
                        installNativeBridge(origin, steps) { options, done ->
                            currentRequestLocationStart(options, done)
                        }
                    }
                    loadUrl(url)
                    webView = this
                }
            },
            onRelease = { view ->
                CookieManager.getInstance().flush()
                webView = null
                view.destroy()
            },
        )
        fileChooser.Screen()
    }
}

/** Sends a message type to the app and resolves with its reply, or rejects with its error. */
private val AndroidPost =
    """
    (() => {
      let next = 0;
      const pending = new Map();
      return (type, data) => new Promise((resolve, reject) => {
        const channel = window.$BRIDGE_NAME;
        channel.onmessage = (event) => {
          const reply = JSON.parse(event.data);
          const settle = pending.get(reply.id);
          pending.delete(reply.id);
          if (!settle) return;
          if ("error" in reply) settle.reject(new Error(reply.error));
          else settle.resolve(reply.result);
        };
        const id = ++next;
        pending.set(id, { resolve, reject });
        channel.postMessage(JSON.stringify({ type, id, data }));
      });
    })()
    """.trimIndent()

/** Adds `window.MobiusNative` (see [bridgeScript]) to the workspace's pages, and only to those. */
private fun WebView.installNativeBridge(
    origin: String,
    steps: Steps,
    startLocation: (LocationOptions, (LocationStart) -> Unit) -> Unit,
) {
    // Both are in every WebView from the last several years; without them there's no bridge.
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        return
    }
    val allowedOrigins = setOf(origin)
    WebViewCompat.addWebMessageListener(this, BRIDGE_NAME, allowedOrigins) { _, message, _, isMainFrame, reply ->
        val request = message.data?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (!isMainFrame || request == null) return@addWebMessageListener
        val id = request.optInt("id")
        val respond = { result: String -> reply.postMessage("""{"id":$id,"result":$result}""") }
        val fail = { error: String -> reply.postMessage("""{"id":$id,"error":${jsString(error)}}""") }
        when (request.optString("type")) {
            REGISTER_PUSH -> PushBridge.requestRegistration { token -> respond(pushRegistrationJs(token, PLATFORM)) }

            START_LOCATION -> {
                val data = request.optJSONObject("data")
                val options = locationOptions(
                    background = data?.optBoolean("background"),
                    interval = data?.optNumber("interval"),
                    distance = data?.optNumber("distance"),
                )
                startLocation(options) { result ->
                    respond(jsString(result.js))
                    LocationBridge.requestDelivery()
                }
            }

            STOP_LOCATION -> {
                LocationBridge.stop()
                respond(jsString("stopped"))
            }

            GET_STEPS_STATUS -> steps.status { respond(stepsStatusJs(it)) }

            REQUEST_STEPS_PERMISSION -> steps.requestPermission { respond(stepsStatusJs(it)) }

            READ_STEPS -> {
                val data = request.optJSONObject("data")
                val from = data?.optNumber("from")
                val to = data?.optNumber("to")
                val error = stepsRangeError(from, to)
                if (error != null || from == null || to == null) {
                    fail(error.orEmpty())
                } else {
                    steps.read(from.toLong(), to.toLong(), respond, fail)
                }
            }

            STOP_STEPS -> steps.stop { respond(stepsStatusJs(it)) }
        }
    }
    WebViewCompat.addDocumentStartJavaScript(this, bridgeScript(origin, AndroidPost), allowedOrigins)
}

private fun JSONObject.optNumber(name: String): Double? = if (isNull(name)) null else optDouble(name)

private fun WebView.canGoBackWithinSite(): Boolean {
    val history = copyBackForwardList()
    if (history.currentIndex <= 0) return false
    val previous = history.getItemAtIndex(history.currentIndex - 1)?.url ?: return false
    return isSameSite(previous, url ?: return false)
}

private class LoadReportingClient(private val onLoaded: () -> Unit) : WebViewClient() {
    private var failed = false
    private var reported = false

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) failed = true
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
        if (request.isForMainFrame) failed = true
    }

    override fun onPageFinished(view: WebView, url: String?) {
        // Save sign-in cookies to disk now rather than on Android's periodic timer,
        // so they survive the app being closed right after logging in.
        CookieManager.getInstance().flush()
        if (!failed && !reported) {
            reported = true
            onLoaded()
        }
    }
}
