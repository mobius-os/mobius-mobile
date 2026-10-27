package you.mobius.app

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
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
actual fun PlatformWebView(url: String, onSignOut: () -> Unit, modifier: Modifier) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    // A web view whose renderer is gone can't be used again, so it's replaced with a new one,
    // which reopens the page it was on.
    var webViewRestarts by remember { mutableIntStateOf(0) }
    var startUrl by remember(url) { mutableStateOf(url) }
    val currentOnSignOut by rememberUpdatedState(onSignOut)
    val activity = LocalActivity.current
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
    val folderAccess = rememberFolderAccess()
    val store = rememberKeyValueStore()
    val sharedFolders = remember(folderAccess, store) { SharedFolders(folderAccess, store, Dispatchers.IO) }
    val scope = rememberCoroutineScope()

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

    // On the first workspace page, Back puts the app in the background, like leaving any app.
    BackHandler {
        val view = webView
        if (view != null && view.canGoBackWithinSite()) view.goBack() else activity?.moveTaskToBack(true)
    }

    Box(Modifier.fillMaxSize()) {
        key(webViewRestarts) {
            AndroidView(
                modifier = modifier,
                factory = { context ->
                    WebView(context).apply {
                        // Compose gives AndroidView children WRAP_CONTENT, which makes Chromium report 0 for
                        // CSS viewport units (vh/dvh). The web view always fills its Compose slot, so match it.
                        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                        // Match the app background so no white flash shows before the page paints.
                        setBackgroundColor(android.graphics.Color.BLACK)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        // Sign-in hops between the workspace, its identity provider and Google.
                        val cookies = CookieManager.getInstance()
                        cookies.setAcceptCookie(true)
                        cookies.setAcceptThirdPartyCookies(this, true)
                        webViewClient = CookieFlushingClient(
                            onRendererGone = { view ->
                                startUrl = view.url ?: startUrl
                                webViewRestarts++
                            },
                        )
                        webChromeClient = FileChooserClient(fileChooser::show)
                        if (origin != null) {
                            installNativeBridge(
                                origin,
                                steps,
                                startLocation = { options, done -> currentRequestLocationStart(options, done) },
                                signOut = { currentOnSignOut() },
                                sharedFolders = sharedFolders,
                                scope = scope,
                            )
                        }
                        loadUrl(startUrl)
                        webView = this
                    }
                },
                onRelease = { view ->
                    CookieManager.getInstance().flush()
                    if (webView === view) webView = null
                    view.destroy()
                },
            )
        }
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
    signOut: () -> Unit,
    sharedFolders: SharedFolders,
    scope: CoroutineScope,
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
        when (val type = request.optString("type")) {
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

            SIGN_OUT -> {
                respond("null")
                signOut()
            }

            in SHARED_FOLDER_MESSAGES -> {
                val data = request.optJSONObject("data")
                val message = FolderMessage(
                    id = data?.optStringOrNull("id"),
                    path = data?.optStringOrNull("path"),
                    offset = data?.optNumber("offset"),
                    length = data?.optNumber("length"),
                    mode = data?.optStringOrNull("mode"),
                    to = data?.optStringOrNull("to"),
                    data = data?.optStringOrNull("data"),
                    overwrite = data?.optBoolean("overwrite"),
                    ifUnchanged = data?.optBoolean("ifUnchanged"),
                    size = data?.optNumber("size"),
                    modified = data?.optNumber("modified"),
                )
                scope.launch { respond(sharedFolders.handle(type, message)) }
            }
        }
    }
    WebViewCompat.addDocumentStartJavaScript(this, bridgeScript(origin, AndroidPost), allowedOrigins)
}

private fun JSONObject.optNumber(name: String): Double? = if (isNull(name)) null else optDouble(name)

private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else optString(name)

private fun WebView.canGoBackWithinSite(): Boolean {
    val history = copyBackForwardList()
    if (history.currentIndex <= 0) return false
    val previous = history.getItemAtIndex(history.currentIndex - 1)?.url ?: return false
    return isSameSite(previous, url ?: return false)
}

/**
 * Keeps navigation inside the web view, saves cookies once each page has loaded, and reports when
 * the page's renderer was killed or crashed instead of letting it take the app down with it.
 *
 * Lint's MissingOnRenderProcessGone flags Kotlin's superclass call to the WebViewClient constructor
 * even though onRenderProcessGone is implemented here, hence the suppression.
 */
@SuppressLint("MissingOnRenderProcessGone")
private class CookieFlushingClient(private val onRendererGone: (WebView) -> Unit) : WebViewClient() {
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone(view)
        return true
    }

    override fun onPageFinished(view: WebView, url: String?) {
        // Save sign-in cookies to disk now rather than on Android's periodic timer,
        // so they survive the app being closed right after logging in.
        CookieManager.getInstance().flush()
    }
}
