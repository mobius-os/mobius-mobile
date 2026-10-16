package you.mobius.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSNumber
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSStringFromClass
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.UIKit.UIColor
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UIGestureRecognizerStateEnded
import platform.UIKit.UIRectEdgeLeft
import platform.UIKit.UIScreenEdgePanGestureRecognizer
import platform.UIKit.UIView
import platform.WebKit.WKContentWorld
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerWithReplyProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject
import platform.objc.class_replaceMethod
import platform.objc.object_getClass
import platform.objc.sel_registerName

// WKWebView handles the keyboard itself, like Safari: it stays full size under the keyboard
// and scrolls the focused field into view.
internal actual val webViewInsets: WindowInsets
    @Composable get() = WindowInsets.safeContentWithoutIme

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformWebView(url: String, onLoaded: () -> Unit, onExit: () -> Unit, modifier: Modifier) {
    val currentOnLoaded by rememberUpdatedState(onLoaded)
    // WKWebView holds its navigation delegate weakly, so keep it alive here.
    val navigationDelegate = remember { LoadReportingDelegate { currentOnLoaded() } }
    val currentOnExit by rememberUpdatedState(onExit)
    // Gesture recognizers hold their target and delegate weakly too.
    val edgeSwipeBack = remember { EdgeSwipeBack { currentOnExit() } }
    val nativeBridge = remember(url) { originOf(url)?.let(::NativeBridge) }

    LaunchedEffect(nativeBridge) {
        nativeBridge?.let { LocationBridge.deliverTo(it.origin, it::evaluateInPage) }
    }

    LaunchedEffect(nativeBridge) {
        PushBridge.tokenRefreshes.collect { nativeBridge?.dispatchTokenRefresh(it) }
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
                this.navigationDelegate = navigationDelegate
                edgeSwipeBack.attachTo(this)
                hideKeyboardAccessoryBar()
                nativeBridge?.attachTo(this)
                NSURL.URLWithString(url)?.let { loadRequest(NSURLRequest.requestWithURL(it)) }
            }
        },
        // The content controller holds the bridge strongly, and the bridge holds the web view.
        onRelease = { it.configuration.userContentController.removeAllScriptMessageHandlers() },
    )
}

private const val PLATFORM = "ios"

/** Adds `window.MobiusNative` (see [bridgeScript]) to the pages of [origin], and only to those. */
private class NativeBridge(val origin: String) :
    NSObject(),
    WKScriptMessageHandlerWithReplyProtocol {
    private var webView: WKWebView? = null
    private val filePicker = FilePicker()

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
        val sender = frame.securityOrigin.run { "$protocol://$host" + if (port != 0L) ":$port" else "" }
        val body = didReceiveScriptMessage.body as? Map<*, *>
        if (!frame.mainFrame || originOf(sender) != origin || body == null) {
            replyHandler(null, "Not allowed")
            return
        }
        val respond = { result: String -> replyHandler(result, null) }
        when (body["type"]) {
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

            GET_STEPS_STATUS -> IosSteps.status { respond(stepsStatusJs(it)) }

            REQUEST_STEPS_PERMISSION -> IosSteps.requestPermission { respond(stepsStatusJs(it)) }

            READ_STEPS -> {
                val data = body["data"] as? Map<*, *>
                val from = data?.get("from").asDouble()
                val to = data?.get("to").asDouble()
                val error = stepsRangeError(from, to)
                if (error != null || from == null || to == null) {
                    replyHandler(null, error.orEmpty())
                } else {
                    IosSteps.read(from.toLong(), to.toLong(), respond) { replyHandler(null, it) }
                }
            }

            STOP_STEPS -> IosSteps.stop { respond(stepsStatusJs(it)) }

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

private class LoadReportingDelegate(private val onLoaded: () -> Unit) :
    NSObject(),
    WKNavigationDelegateProtocol {
    private var failed = false
    private var reported = false

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationResponse: WKNavigationResponse,
        decisionHandler: (WKNavigationResponsePolicy) -> Unit,
    ) {
        val status = (decidePolicyForNavigationResponse.response as? NSHTTPURLResponse)?.statusCode ?: 0L
        if (decidePolicyForNavigationResponse.forMainFrame && status >= 400) failed = true
        decisionHandler(WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow)
    }

    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        if (!failed && !reported) {
            reported = true
            onLoaded()
        }
    }
}

private const val MIN_SWIPE_DISTANCE = 80.0

/**
 * Swiping in from the left edge goes back a page within the workspace, like Android's Back.
 * When there is no earlier workspace page (only sign-in steps on other sites, or nothing),
 * it leaves the workspace instead.
 */
@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
private class EdgeSwipeBack(private val onExit: () -> Unit) :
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
        if (view != null && view.canGoBackWithinSite()) view.goBack() else onExit()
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
