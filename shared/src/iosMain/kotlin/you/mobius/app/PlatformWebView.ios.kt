package you.mobius.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitView
import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSStringFromClass
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.setValue
import platform.UIKit.UIColor
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UIGestureRecognizerStateEnded
import platform.UIKit.UIRectEdgeLeft
import platform.UIKit.UIScreenEdgePanGestureRecognizer
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIView
import platform.WebKit.WKContentWorld
import platform.WebKit.WKDownload
import platform.WebKit.WKFrameInfo
import platform.WebKit.WKMediaCaptureType
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKNavigationTypeFormSubmitted
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKPermissionDecision
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKScriptMessageHandlerWithReplyProtocol
import platform.WebKit.WKSecurityOrigin
import platform.WebKit.WKUIDelegateProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWindowFeatures
import platform.darwin.NSObject
import platform.objc.class_replaceMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

// WKWebView handles the keyboard itself, like Safari: it stays full size under the keyboard
// and scrolls the focused field into view. At the bottom, the page draws behind the home
// indicator and keeps its controls above it with env(safe-area-inset-bottom), which WebKit sets
// from the safe area the web view overlaps. Frames in the page get 0 there, so the page must
// keep them above the home indicator itself.
internal actual val webViewInsets: WindowInsets
    @Composable get() = WindowInsets.screenInsetsWithoutIme.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformWebView(
    url: String,
    firstPage: FirstPage,
    onWorkspaceLoaded: () -> Unit,
    onSignOut: () -> Unit,
    onAiSharing: () -> Unit,
    onPageColor: (Color?) -> Unit,
    onBlockedPage: (BlockedPage) -> Unit,
    modifier: Modifier,
) {
    var webView by remember { mutableStateOf<WKWebView?>(null) }
    var pageColor by remember { mutableStateOf<Color?>(null) }
    val pageColorReporter =
        remember(url) { originOf(url)?.let { PageColorReporter(it) { color -> pageColor = color } } }
    val currentOnSignOut by rememberUpdatedState(onSignOut)
    val currentOnAiSharing by rememberUpdatedState(onAiSharing)
    val currentOnWorkspaceLoaded by rememberUpdatedState(onWorkspaceLoaded)
    val currentOnBlockedPage by rememberUpdatedState(onBlockedPage)
    // The web view holds its navigation delegate weakly, and a download its delegate.
    val downloads = remember { Downloads() }
    val workspaceLoads = remember(url) {
        WorkspaceLoads(
            originOf(url),
            firstPage.url,
            downloads,
            onBlockedPage = { currentOnBlockedPage(it) },
        ) { currentOnWorkspaceLoaded() }
    }
    // A new window leaves the page where it is.
    val workspaceUi = remember(url) { WorkspaceUi(originOf(url)) { currentOnBlockedPage(BlockedPage(it)) } }
    // Gesture recognizers hold their target and delegate weakly too.
    val edgeSwipeBack = remember { EdgeSwipeBack() }
    val nativeBridge = remember(url) {
        originOf(url)?.let {
            NativeBridge(it, onSignOut = { currentOnSignOut() }, onAiSharing = { currentOnAiSharing() })
        }
    }

    LaunchedEffect(nativeBridge) {
        nativeBridge?.let { LocationBridge.deliverTo(it.origin, it::evaluateInPage) }
    }

    LaunchedEffect(nativeBridge) {
        PushBridge.tokenRefreshes.collect { nativeBridge?.dispatchTokenRefresh(it) }
    }

    // The status bar shows the page's color behind it, so its text must stand out against it: the
    // window's light or dark style picks dark or light text. Elsewhere it follows the phone again.
    val window = webView?.window
    LaunchedEffect(pageColor) { onPageColor(pageColor) }
    DisposableEffect(window, pageColor) {
        val color = pageColor
        if (color != null) {
            window?.overrideUserInterfaceStyle = if (color.isLight) {
                UIUserInterfaceStyle.UIUserInterfaceStyleLight
            } else {
                UIUserInterfaceStyle.UIUserInterfaceStyleDark
            }
        }
        onDispose { window?.overrideUserInterfaceStyle = UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified }
    }

    UIKitView(
        modifier = modifier,
        factory = {
            val configuration = WKWebViewConfiguration().apply {
                allowsInlineMediaPlayback = true
            }
            WKWebView(frame = CGRectZero.readValue(), configuration = configuration).apply {
                // Match the app background so no white flash shows before the page paints.
                opaque = false
                backgroundColor = UIColor.blackColor
                scrollView.backgroundColor = UIColor.blackColor
                edgeSwipeBack.attachTo(this)
                navigationDelegate = workspaceLoads
                downloads.webView = this
                UIDelegate = workspaceUi
                hideKeyboardAccessoryBar()
                nativeBridge?.attachTo(this)
                pageColorReporter?.attachTo(this)
                webView = this
                NSURL.URLWithString(firstPage.url)?.let { address ->
                    val request = NSMutableURLRequest(uRL = address)
                    firstPage.headers.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
                    loadRequest(request)
                }
            }
        },
        // The content controller holds the bridge strongly, and the bridge holds the web view.
        onRelease = {
            if (downloads.webView === it) downloads.webView = null
            if (webView === it) webView = null
            it.configuration.userContentController.removeAllScriptMessageHandlers()
            nativeBridge?.close()
        },
    )
}

private const val PLATFORM = "ios"

/**
 * Runs [onLoaded] each time a page of [origin] has loaded, and keeps navigation inside the web
 * view, except links for other apps (such as `mailto:`), which iOS opens ([linkHandling]), and
 * files, which go to [downloads]. When WebKit's process for the page is killed or crashes, which
 * leaves the web view blank, it reopens the page it was on.
 */
private class WorkspaceLoads(
    private val origin: String?,
    private val firstUrl: String,
    private val downloads: Downloads,
    private val onBlockedPage: (BlockedPage) -> Unit,
    private val onLoaded: () -> Unit,
) : NSObject(),
    WKNavigationDelegateProtocol {
    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val url = decidePolicyForNavigationAction.request.URL?.absoluteString.orEmpty()
        val handling = linkHandling(url)
        if (handling == LinkHandling.InWebView) {
            // A link with the `download` attribute.
            val policy = if (decidePolicyForNavigationAction.shouldPerformDownload) {
                WKNavigationActionPolicy.WKNavigationActionPolicyDownload
            } else {
                WKNavigationActionPolicy.WKNavigationActionPolicyAllow
            }
            return decisionHandler(policy)
        }
        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
        // As on Android, only the page itself (or a link to a new window) opens another app, not a frame in it.
        val frame = decidePolicyForNavigationAction.targetFrame
        if (frame == null || frame.mainFrame) {
            when (handling) {
                is LinkHandling.Outside -> openOutside(handling.url)

                // Not a tap on a link or a form: the page (or a redirect) went there by itself.
                is LinkHandling.Blocked -> onBlockedPage(
                    BlockedPage(handling.url, stranded = !decidePolicyForNavigationAction.byUser()),
                )

                else -> Unit
            }
        }
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationResponse: WKNavigationResponse,
        decisionHandler: (WKNavigationResponsePolicy) -> Unit,
    ) {
        decisionHandler(
            if (isDownload(decidePolicyForNavigationResponse)) {
                WKNavigationResponsePolicy.WKNavigationResponsePolicyDownload
            } else {
                WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow
            },
        )
    }

    override fun webView(webView: WKWebView, navigationAction: WKNavigationAction, didBecomeDownload: WKDownload) {
        downloads.start(didBecomeDownload)
    }

    override fun webView(webView: WKWebView, navigationResponse: WKNavigationResponse, didBecomeDownload: WKDownload) {
        downloads.start(didBecomeDownload)
    }

    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        if (origin != null && originOf(webView.URL?.absoluteString.orEmpty()) == origin) onLoaded()
    }

    override fun webViewWebContentProcessDidTerminate(webView: WKWebView) {
        // Without the first page's headers: a one-time code is used up.
        val address = webView.URL ?: NSURL.URLWithString(firstUrl) ?: return
        webView.loadRequest(NSURLRequest(uRL = address))
    }
}

/** Whether the user started this navigation, with a tap on a link or by sending a form. */
private fun WKNavigationAction.byUser(): Boolean = navigationType == WKNavigationTypeLinkActivated ||
    navigationType == WKNavigationTypeFormSubmitted

/**
 * Opens links to a new window (`target="_blank"`, `window.open`), which WKWebView ignores without
 * a UI delegate, where [newWindowLink] says: other sites in Safari. Links for other apps never get
 * here: [WorkspaceLoads] already handed them to iOS. WebKit only lets a page open a window when
 * the user tapped something.
 *
 * Also lets the workspace page of [origin] use the microphone (for recording and its own speech
 * recognition) without WebKit's own prompt each time, as on Android. iOS still asks once for the
 * app's microphone permission. The camera keeps WebKit's prompt, and other sites, such as the
 * sign-in pages, and frames get neither.
 */
private class WorkspaceUi(private val origin: String?, private val onBlockedPage: (String) -> Unit) :
    NSObject(),
    WKUIDelegateProtocol {
    override fun webView(
        webView: WKWebView,
        createWebViewWithConfiguration: WKWebViewConfiguration,
        forNavigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures,
    ): WKWebView? {
        val request = forNavigationAction.request
        val url = request.URL?.absoluteString ?: return null
        when (newWindowLink(url, webView.URL?.absoluteString)) {
            NewWindowLink.WebView -> webView.loadRequest(request)
            NewWindowLink.Browser -> openOutside(url)
            NewWindowLink.Ignored -> Unit
            NewWindowLink.Blocked -> onBlockedPage(url)
        }
        // No second web view: the page gets null back from window.open.
        return null
    }

    override fun webView(
        webView: WKWebView,
        requestMediaCapturePermissionForOrigin: WKSecurityOrigin,
        initiatedByFrame: WKFrameInfo,
        type: WKMediaCaptureType,
        decisionHandler: (WKPermissionDecision) -> Unit,
    ) {
        val requester = requestMediaCapturePermissionForOrigin.asOrigin()
        val decision = when {
            origin == null || !initiatedByFrame.mainFrame || originOf(requester) != origin ->
                WKPermissionDecision.WKPermissionDecisionDeny

            type == WKMediaCaptureType.WKMediaCaptureTypeMicrophone -> WKPermissionDecision.WKPermissionDecisionGrant

            else -> WKPermissionDecision.WKPermissionDecisionPrompt
        }
        decisionHandler(decision)
    }
}

/** Reports the `theme-color` of [origin]'s pages ([pageColorScript]) to [onColor]. */
private class PageColorReporter(private val origin: String, private val onColor: (Color?) -> Unit) :
    NSObject(),
    WKScriptMessageHandlerProtocol {
    fun attachTo(webView: WKWebView) {
        val handlers = "window.webkit?.messageHandlers?.$PAGE_COLOR_CHANNEL"
        val post = "$handlers && ((color) => $handlers.postMessage(color))"
        val controller = webView.configuration.userContentController
        controller.addUserScript(
            WKUserScript(
                source = pageColorScript(origin, post),
                injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                forMainFrameOnly = true,
            ),
        )
        controller.addScriptMessageHandler(this, name = PAGE_COLOR_CHANNEL)
    }

    override fun userContentController(
        userContentController: WKUserContentController,
        didReceiveScriptMessage: WKScriptMessage,
    ) {
        val frame = didReceiveScriptMessage.frameInfo
        if (!frame.mainFrame || originOf(frame.securityOrigin.asOrigin()) != origin) return
        onColor((didReceiveScriptMessage.body as? String)?.let(::parseCssColor))
    }
}

private fun WKSecurityOrigin.asOrigin(): String = "$protocol://$host" + if (port != 0L) ":$port" else ""

/** Adds `window.MobiusNative` (see [bridgeScript]) to the pages of [origin], and only to those. */
private class NativeBridge(
    val origin: String,
    private val onSignOut: () -> Unit,
    private val onAiSharing: () -> Unit,
) : NSObject(),
    WKScriptMessageHandlerWithReplyProtocol {
    private var webView: WKWebView? = null
    private val filePicker = FilePicker()
    private val scope = MainScope()
    private val sharedFolders = SharedFolders(
        IosFolderAccess { webView?.window?.rootViewController?.topmost() },
        UserDefaultsStore,
        Dispatchers.IO,
    )

    fun attachTo(webView: WKWebView) {
        this.webView = webView
        val post =
            "(type, data) => window.webkit.messageHandlers.$BRIDGE_NAME.postMessage({ type, data }).then(JSON.parse)"
        val controller = webView.configuration.userContentController
        listOf(bridgeScript(origin, post), filePickerScript(origin, post)).forEach { script ->
            controller.addUserScript(
                WKUserScript(
                    source = script,
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                    forMainFrameOnly = true,
                ),
            )
        }
        controller.addScriptMessageHandlerWithReply(this, contentWorld = WKContentWorld.pageWorld, name = BRIDGE_NAME)
    }

    /** Stops replying to the page's messages that are still running. */
    fun close() {
        scope.cancel()
    }

    fun dispatchTokenRefresh(token: String) {
        val view = webView ?: return
        if (originOf(view.URL?.absoluteString.orEmpty()) == origin) {
            view.evaluateJavaScript(tokenRefreshScript(token, PLATFORM), completionHandler = null)
        }
    }

    /** Runs [script] in the page if it's from [origin]; whether it returned `true`. */
    suspend fun evaluateInPage(script: String): Boolean {
        val view = webView?.takeIf { originOf(it.URL?.absoluteString.orEmpty()) == origin } ?: return false
        // In the background WebKit suspends the page, and this waits until it's back.
        return suspendCancellableCoroutine { continuation ->
            view.evaluateJavaScript(script) { result, _ -> continuation.resume(result.asBoolean() == true) }
        }
    }

    override fun userContentController(
        userContentController: WKUserContentController,
        didReceiveScriptMessage: WKScriptMessage,
        replyHandler: (Any?, String?) -> Unit,
    ) {
        // WebKit lets every page post to the handler, so check who's asking.
        val frame = didReceiveScriptMessage.frameInfo
        val sender = frame.securityOrigin.asOrigin()
        val body = didReceiveScriptMessage.body as? Map<*, *>
        if (!frame.mainFrame || originOf(sender) != origin || body == null) {
            replyHandler(null, "Not allowed")
            return
        }
        val respond = { result: String -> replyHandler(result, null) }
        val type = body["type"] as? String ?: return replyHandler(null, "Unknown message")
        when (type) {
            REGISTER_PUSH -> PushBridge.requestRegistration { token -> respond(pushRegistrationJs(token, PLATFORM)) }

            START_LOCATION -> {
                val data = body["data"] as? Map<*, *>
                val options = locationOptions(
                    background = data?.get("background").asBoolean(),
                    interval = data?.get("interval").asDouble(),
                    distance = data?.get("distance").asDouble(),
                )
                IosLocation.start(origin, options) { result ->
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
                onSignOut()
            }

            OPEN_AI_SHARING -> {
                respond("null")
                onAiSharing()
            }

            PICK_FILES -> {
                val data = body["data"] as? Map<*, *>
                val request = FileRequest(
                    accept = data?.get("accept") as? String ?: "",
                    multiple = data?.get("multiple").asBoolean() == true,
                    capture = data?.get("capture").asBoolean() == true,
                )
                val view = webView ?: return respond("null")
                filePicker.pick(view, request, respond)
            }

            in SHARED_FOLDER_MESSAGES -> {
                val data = body["data"] as? Map<*, *>
                val message = FolderMessage(
                    id = data?.get("id") as? String,
                    path = data?.get("path") as? String,
                    offset = data?.get("offset").asDouble(),
                    length = data?.get("length").asDouble(),
                    mode = data?.get("mode") as? String,
                    to = data?.get("to") as? String,
                    data = data?.get("data") as? String,
                    overwrite = data?.get("overwrite").asBoolean(),
                    ifUnchanged = data?.get("ifUnchanged").asBoolean(),
                    size = data?.get("size").asDouble(),
                    modified = data?.get("modified").asDouble(),
                )
                // WebKit raises an exception, crashing the app, if a reply handler is dropped
                // unanswered, as when close() cancels the request.
                var replied = false
                val reply = { result: String? ->
                    if (!replied) {
                        replied = true
                        replyHandler(result, if (result == null) "Cancelled" else null)
                    }
                }
                scope.launch { reply(sharedFolders.handle(type, message)) }.invokeOnCompletion { reply(null) }
            }

            else -> replyHandler(null, "Unknown message")
        }
    }
}

/** A JS number or boolean from WebKit, which may come as an NSNumber. */
private fun Any?.asDouble(): Double? = when (this) {
    is Number -> toDouble()
    is NSNumber -> doubleValue
    else -> null
}

private fun Any?.asBoolean(): Boolean? = when (this) {
    is Boolean -> this
    is NSNumber -> boolValue
    else -> null
}

private const val MIN_SWIPE_DISTANCE = 80.0

/**
 * Swiping in from the left edge goes back a page within the workspace, like Android's Back.
 * When there is no earlier workspace page (only sign-in steps on other sites, or nothing),
 * it does nothing.
 */
@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
private class EdgeSwipeBack :
    NSObject(),
    UIGestureRecognizerDelegateProtocol {
    private var webView: WKWebView? = null

    fun attachTo(webView: WKWebView) {
        this.webView = webView
        val recognizer = UIScreenEdgePanGestureRecognizer(target = this, action = NSSelectorFromString("handleSwipe:"))
        recognizer.edges = UIRectEdgeLeft
        recognizer.delegate = this
        webView.addGestureRecognizer(recognizer)
    }

    @ObjCAction
    fun handleSwipe(recognizer: UIScreenEdgePanGestureRecognizer) {
        if (recognizer.state != UIGestureRecognizerStateEnded) return
        val distance = recognizer.translationInView(recognizer.view).useContents { x }
        if (distance <= MIN_SWIPE_DISTANCE) return
        val view = webView
        if (view != null && view.canGoBackWithinSite()) view.goBack()
    }

    override fun gestureRecognizer(
        gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWithGestureRecognizer: UIGestureRecognizer,
    ): Boolean = true
}

private fun WKWebView.canGoBackWithinSite(): Boolean {
    val previous = backForwardList.backItem?.URL?.absoluteString ?: return false
    return isSameSite(previous, URL?.absoluteString ?: return false)
}

/**
 * Removes the ⌃ ⌄ ✓ bar WebKit puts above the keyboard for web page inputs.
 * WebKit has no public setting for it: the bar is the `inputAccessoryView` of WebKit's private
 * content view, so that method is replaced to return nil. This only affects web views in this app.
 * If WebKit's internals change and the view isn't found, nothing happens and the bar stays.
 */
@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
private fun WKWebView.hideKeyboardAccessoryBar() {
    val contentView = scrollView.subviews
        .filterIsInstance<UIView>()
        .firstOrNull { NSStringFromClass(it.`class`()!!).startsWith("WKContentView") }
        ?: return
    val contentViewClass = object_getClass(contentView) ?: return
    val returnNil = staticCFunction { _: COpaquePointer?, _: COpaquePointer? -> null as COpaquePointer? }
    class_replaceMethod(contentViewClass, sel_registerName("inputAccessoryView"), returnNil.reinterpret(), "@@:")
}
