package you.mobius.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.speech.SpeechRecognizer
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import you.mobius.app.widget.handleWidgetMessage

// Android's WebView doesn't keep the focused field above the keyboard on its own, so it shrinks
// for the keyboard, but straight to the final height rather than following the animation.
// At the bottom, the page draws behind the navigation bar, gesture handle or buttons alike, and
// keeps its controls above it with env(safe-area-inset-bottom), which WebView sets from the bar
// it overlaps. Frames in the page get 0 there, so the page must keep them above the bar itself.
// With the keyboard up, the web view ends above the keyboard.
@OptIn(ExperimentalLayoutApi::class)
internal actual val webViewInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        .union(WindowInsets.imeAnimationTarget)

private const val PLATFORM = "android"

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun PlatformWebView(
    url: String,
    firstPage: FirstPage,
    onWorkspaceLoaded: () -> Unit,
    onSignOut: () -> Unit,
    onPageColor: (Color?) -> Unit,
    onBlockedPage: (BlockedPage) -> Unit,
    modifier: Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageColor by remember { mutableStateOf<Color?>(null) }
    // A web view whose renderer is gone can't be used again, so it's replaced with a new one,
    // which reopens the page it was on.
    var webViewRestarts by remember { mutableIntStateOf(0) }
    var startPage by remember(firstPage) { mutableStateOf(firstPage) }
    val currentOnSignOut by rememberUpdatedState(onSignOut)
    val currentOnWorkspaceLoaded by rememberUpdatedState(onWorkspaceLoaded)
    val currentOnBlockedPage by rememberUpdatedState(onBlockedPage)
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
    val requestMicrophone = rememberMicrophonePermission()
    val dictation = remember(context, requestMicrophone) { Dictation(context, requestMicrophone) }
    val folderAccess = rememberFolderAccess()
    val store = rememberKeyValueStore()
    val sharedFolders = remember(folderAccess, store) { SharedFolders(folderAccess, store, Dispatchers.IO) }
    val scope = rememberCoroutineScope()
    // A new window leaves the page where it is.
    val newWindows = remember { NewWindows { currentOnBlockedPage(BlockedPage(it)) } }
    // The staging app loads nothing before production is kept off the network, and nothing at all
    // on a WebView that can't keep it off (see webViewNetwork).
    var network by remember { mutableStateOf(webViewNetwork()) }
    if (network == WebViewNetwork.Pending) {
        LaunchedEffect(Unit) { keepOffLimitsHostsOffTheNetwork { network = WebViewNetwork.Ready } }
    }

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

    // Speech recognition only while the app is on screen, as a browser stops it for a page in the background.
    DisposableEffect(lifecycle, dictation) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> dictation.resume()
                Lifecycle.Event.ON_STOP -> dictation.suspend()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            dictation.retire()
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

    // The system bars show the page's color behind them, so their icons must stand out against it.
    // The native screens are black, so the icons go back to light when the web view leaves.
    val window = activity?.window
    LaunchedEffect(pageColor) { onPageColor(pageColor) }
    DisposableEffect(window, pageColor) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val lightPage = pageColor?.isLight == true
        bars?.isAppearanceLightStatusBars = lightPage
        bars?.isAppearanceLightNavigationBars = lightPage
        onDispose {
            bars?.isAppearanceLightStatusBars = false
            bars?.isAppearanceLightNavigationBars = false
        }
    }

    // On the first workspace page, Back puts the app in the background, like leaving any app.
    BackHandler {
        val view = webView
        if (view != null && view.canGoBackWithinSite()) view.goBack() else activity?.moveTaskToBack(true)
    }

    when (network) {
        WebViewNetwork.Pending -> return Box(modifier)
        WebViewNetwork.Unsupported -> return UpdateWebViewScreen(modifier)
        WebViewNetwork.Ready -> Unit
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
                        // Links to a new window go to onCreateWindow rather than replacing this page.
                        settings.setSupportMultipleWindows(true)
                        // Sign-in hops between the workspace, its identity provider and Google.
                        val cookies = CookieManager.getInstance()
                        cookies.setAcceptCookie(true)
                        cookies.setAcceptThirdPartyCookies(this, true)
                        webViewClient = CookieFlushingClient(
                            onRendererGone = { view ->
                                // Without the first page's headers: a one-time code is used up.
                                startPage = FirstPage(view.url ?: startPage.url)
                                webViewRestarts++
                            },
                            // A new page replaces the one listening.
                            onPageStarted = {
                                dictation.retire()
                                // The next page reports its own color, if it has one.
                                pageColor = null
                            },
                            onPageFinished = { if (originOf(it) == origin) currentOnWorkspaceLoaded() },
                            onBlockedPage = { currentOnBlockedPage(it) },
                        )
                        webChromeClient =
                            WorkspaceChromeClient(origin, fileChooser::show, requestMicrophone, newWindows)
                        setDownloadListener { downloadUrl, userAgent, contentDisposition, mimeType, _ ->
                            startDownload(context, downloadUrl, userAgent, contentDisposition, mimeType)
                        }
                        if (origin != null) {
                            installNativeBridge(
                                origin,
                                startLocation = { options, done -> currentRequestLocationStart(options, done) },
                                signOut = { currentOnSignOut() },
                                sharedFolders = sharedFolders,
                                scope = scope,
                            )
                            installDictation(origin, dictation)
                            installPageColor(origin) { pageColor = it }
                        }
                        loadUrl(startPage.url, startPage.headers)
                        webView = this
                    }
                },
                onRelease = { view ->
                    // Also when a gone renderer's web view is replaced: its page can't stop listening.
                    dictation.retire()
                    newWindows.close()
                    CookieManager.getInstance().flush()
                    if (webView === view) webView = null
                    view.destroy()
                },
            )
        }
        fileChooser.Screen()
    }
}

/** Sends a message type to the app and resolves with its reply. */
private val AndroidPost =
    """
    (() => {
      let next = 0;
      const pending = new Map();
      return (type, data) => new Promise((resolve) => {
        const channel = window.$BRIDGE_NAME;
        channel.onmessage = (event) => {
          const reply = JSON.parse(event.data);
          pending.get(reply.id)?.(reply.result);
          pending.delete(reply.id);
        };
        const id = ++next;
        pending.set(id, resolve);
        channel.postMessage(JSON.stringify({ type, id, data }));
      });
    })()
    """.trimIndent()

/** Adds `window.MobiusNative` (see [bridgeScript]) to the workspace's pages, and only to those. */
private fun WebView.installNativeBridge(
    origin: String,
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
    // SPIKE: lets chrome://inspect run the bridge in debuggable builds (debug and staging), to try widgets.
    if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
        WebView.setWebContentsDebuggingEnabled(true)
    }
    val allowedOrigins = setOf(origin)
    WebViewCompat.addWebMessageListener(this, BRIDGE_NAME, allowedOrigins) { _, message, _, isMainFrame, reply ->
        val request = message.data?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (!isMainFrame || request == null) return@addWebMessageListener
        val id = request.optInt("id")
        val respond = { result: String -> reply.postMessage("""{"id":$id,"result":$result}""") }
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

            in WIDGET_MESSAGES -> {
                val appContext = context.applicationContext
                val data = request.optJSONObject("data")
                scope.launch {
                    respond(
                        handleWidgetMessage(
                            appContext,
                            origin,
                            type,
                            data?.optStringOrNull("id"),
                            data?.optStringOrNull("spec"),
                            dataKey = data?.optStringOrNull("dataKey"),
                            size = data?.optStringOrNull("size"),
                        ),
                    )
                }
            }
        }
    }
    WebViewCompat.addDocumentStartJavaScript(this, bridgeScript(origin, AndroidPost, widgets = true), allowedOrigins)
}

/**
 * Gives the page of [origin] speech recognition ([dictationScript]), with its own message channel
 * so its events don't go through the bridge's request-and-reply messages.
 */
private fun WebView.installDictation(origin: String, dictation: Dictation) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        return
    }
    val allowedOrigins = setOf(origin)
    WebViewCompat.addWebMessageListener(this, DICTATION_CHANNEL, allowedOrigins) { _, message, _, isMainFrame, reply ->
        val request = message.data?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (!isMainFrame || request == null) return@addWebMessageListener
        val id = request.optInt("id")
        when (request.optString("type")) {
            START_DICTATION -> dictation.start(
                id,
                DictationOptions(
                    language = request.optStringOrNull("lang")?.takeIf { it.isNotBlank() },
                    interimResults = request.optBoolean("interim"),
                    maxAlternatives = request.optInt("alternatives", 1).coerceIn(1, MAX_ALTERNATIVES),
                ),
                send = reply::postMessage,
            )

            STOP_DICTATION -> dictation.stop(id)

            ABORT_DICTATION -> dictation.abort(id)
        }
    }
    val available = SpeechRecognizer.isRecognitionAvailable(context)
    WebViewCompat.addDocumentStartJavaScript(this, dictationScript(origin, available), allowedOrigins)
}

/** Reports the `theme-color` of [origin]'s pages ([pageColorScript]) to [onColor]. */
private fun WebView.installPageColor(origin: String, onColor: (Color?) -> Unit) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        return
    }
    val allowedOrigins = setOf(origin)
    WebViewCompat.addWebMessageListener(this, PAGE_COLOR_CHANNEL, allowedOrigins) { _, message, _, isMainFrame, _ ->
        if (isMainFrame) onColor(message.data?.let(::parseCssColor))
    }
    val post = "window.$PAGE_COLOR_CHANNEL && ((color) => window.$PAGE_COLOR_CHANNEL.postMessage(color))"
    WebViewCompat.addDocumentStartJavaScript(this, pageColorScript(origin, post), allowedOrigins)
}

private const val MAX_ALTERNATIVES = 10

private fun JSONObject.optNumber(name: String): Double? = if (isNull(name)) null else optDouble(name)

private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else optString(name)

private fun WebView.canGoBackWithinSite(): Boolean {
    val history = copyBackForwardList()
    if (history.currentIndex <= 0) return false
    val previous = history.getItemAtIndex(history.currentIndex - 1)?.url ?: return false
    return isSameSite(previous, url ?: return false)
}

/**
 * Opens the file chooser for `<input type="file">`, which Android's WebView does nothing for until
 * a WebChromeClient handles it, and lets the workspace page use the microphone, which WebView
 * otherwise refuses without asking. Anything else a page asks for, such as the camera through
 * getUserMedia, stays refused. Links to a new window go to [newWindows], only when the user
 * tapped something.
 */
private class WorkspaceChromeClient(
    private val origin: String?,
    private val showFileChooser: ShowFileChooser,
    private val requestMicrophone: RequestMicrophone,
    private val newWindows: NewWindows,
) : WebChromeClient() {
    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        if (!isUserGesture) return false
        newWindows.open(view, resultMsg)
        return true
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        showFileChooser(filePathCallback, fileChooserParams)
        return true
    }

    override fun onPermissionRequest(request: PermissionRequest) {
        val microphoneOnly = request.resources.isNotEmpty() &&
            request.resources.all { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
        if (origin == null || originOf(request.origin.toString()) != origin || !microphoneOnly) {
            request.deny()
            return
        }
        requestMicrophone { granted -> if (granted) request.grant(request.resources) else request.deny() }
    }
}

/**
 * Keeps navigation inside the web view, except links for other apps (such as `intent://`, which
 * WebView can't load) and pages it mustn't load ([MobiusEnvironment.webViewMayLoad], reported to
 * [onBlockedPage], stranded unless a tap went there or there's a page to go back to; a form
 * posted there too, see [blockedPageResponse], and one redirected there, see
 * [keepOffLimitsHostsOffTheNetwork]), saves cookies once each page has loaded, and reports
 * when a page starts loading and when the page's renderer was killed or crashed instead of letting
 * it take the app down with it.
 *
 * Lint's MissingOnRenderProcessGone flags Kotlin's superclass call to the WebViewClient constructor
 * even though onRenderProcessGone is implemented here, hence the suppression.
 */
@SuppressLint("MissingOnRenderProcessGone")
internal class CookieFlushingClient(
    private val onRendererGone: (WebView) -> Unit,
    private val onPageStarted: () -> Unit,
    private val onPageFinished: (String) -> Unit,
    private val onBlockedPage: (BlockedPage) -> Unit,
) : WebViewClient() {
    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onPageStarted()

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url.toString()
        if (!MobiusEnvironment.current.webViewMayLoad(url)) {
            if (request.isForMainFrame) onBlockedPage(BlockedPage(url, stranded = !request.hasGesture()))
            return true
        }
        return request.isForMainFrame && openExternally(view.context, url)
    }

    // A form's POST skips shouldOverrideUrlLoading.
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        blockedPageResponse(request) { onBlockedPage(BlockedPage(it, stranded = !request.hasGesture())) }

    // A page that got past both, such as a form's POST redirected to production (an error page once
    // keepOffLimitsHostsOffTheNetwork has failed it): say why, and go back to the page it left.
    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (url == null || !offLimitsPageLoaded(url)) return
        onBlockedPage(BlockedPage(url, stranded = !view.canGoBack()))
        // Not from inside its own callback.
        Handler(Looper.getMainLooper()).post { if (view.canGoBack()) view.goBack() }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
        val url = request.url.toString()
        if (request.isForMainFrame && offLimitsPageLoaded(url)) {
            onBlockedPage(BlockedPage(url, stranded = !view.canGoBack()))
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone(view)
        return true
    }

    override fun onPageFinished(view: WebView, url: String?) {
        // Save sign-in cookies to disk now rather than on Android's periodic timer,
        // so they survive the app being closed right after logging in.
        CookieManager.getInstance().flush()
        onPageFinished(url.orEmpty())
    }
}
