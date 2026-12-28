package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.resources.Res
import you.mobius.app.resources.blocked_page_message
import you.mobius.app.resources.blocked_page_ok
import you.mobius.app.resources.blocked_page_open_in_browser
import you.mobius.app.resources.blocked_page_title
import you.mobius.app.resources.workspace_refused_no_issuer
import you.mobius.app.resources.workspace_refused_other_issuer
import you.mobius.app.resources.workspace_refused_title
import you.mobius.app.resources.workspace_refused_try_again
import you.mobius.app.resources.workspace_refused_unreachable

/**
 * A page the web view didn't open ([MobiusEnvironment.webViewMayLoad]). [stranded]: the page sent
 * the web view there by itself (a redirect or a script, not a tap), as a workspace that wants its
 * user to sign in there does, so there's no workspace to stay on.
 */
data class BlockedPage(val url: String, val stranded: Boolean = false)

/**
 * Shows [url], a workspace page, starting on [firstPage] (see [Account.webSessionPage]). [onLeave]
 * closes the workspace, for the workspaces: once a blocked page has left it with nothing to show.
 */
@Composable
fun WebContainer(
    url: String,
    firstPage: FirstPage,
    onWorkspaceLoaded: () -> Unit,
    onSignOut: () -> Unit,
    onAiSharing: () -> Unit,
    onLeave: () -> Unit,
) {
    // Behind the system bars, so they take the page's color (its theme-color) rather than black.
    var pageColor by remember { mutableStateOf<Color?>(null) }
    var blockedPage by remember { mutableStateOf<BlockedPage?>(null) }
    PlatformWebView(
        url = url,
        firstPage = firstPage,
        onWorkspaceLoaded = onWorkspaceLoaded,
        onSignOut = onSignOut,
        onAiSharing = onAiSharing,
        onPageColor = { pageColor = it },
        onBlockedPage = { blockedPage = it },
        modifier = Modifier
            .fillMaxSize()
            .background(pageColor ?: Color.Black)
            .windowInsetsPadding(webViewInsets),
    )
    blockedPage?.let { blocked ->
        BlockedPageDialog(
            blocked.url,
            onDismiss = {
                blockedPage = null
                // Not the workspace's own splash, waiting for a sign-in it won't get, with no way back.
                if (blocked.stranded) onLeave()
            },
        )
    }
}

/**
 * Says that the web view didn't open [url], a page this build of the app mustn't load
 * ([MobiusEnvironment.webViewMayLoad]: production mobius.you in the staging app), and why. The
 * person can still open it in the browser, outside the app.
 */
@Composable
internal fun BlockedPageDialog(url: String, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.blocked_page_title)) },
        text = { Text(stringResource(Res.string.blocked_page_message, hostOf(url) ?: url)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.blocked_page_ok)) } },
        dismissButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    // No app or browser to take it: there's nothing more to do than close.
                    runCatching { uriHandler.openUri(url) }
                },
            ) { Text(stringResource(Res.string.blocked_page_open_in_browser)) }
        },
    )
}

/**
 * Says why the app didn't open [workspace] ([WorkspaceChecker]): its Möbius isn't on this app's
 * mobius.you, or couldn't say. [onTryAgain] asks again, as after an environment switch has finished.
 */
@Composable
internal fun WorkspaceRefusedDialog(
    workspace: String,
    refusal: WorkspaceRefusal,
    onDismiss: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val site = hostOf(workspace) ?: workspace
    val message = when (refusal) {
        is WorkspaceRefusal.OtherIssuer ->
            stringResource(Res.string.workspace_refused_other_issuer, site, hostOf(refusal.issuer) ?: refusal.issuer)

        WorkspaceRefusal.NoIssuer -> stringResource(Res.string.workspace_refused_no_issuer, site)

        WorkspaceRefusal.Unreachable -> stringResource(Res.string.workspace_refused_unreachable, site)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.workspace_refused_title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.blocked_page_ok)) } },
        dismissButton = {
            TextButton(onClick = onTryAgain) { Text(stringResource(Res.string.workspace_refused_try_again)) }
        },
    )
}

/**
 * Back goes back a page within the workspace; there's no way back from it to the workspaces.
 * [onSignOut] runs when the page calls `MobiusNative.signOut()`, and [onAiSharing] when it calls
 * `MobiusNative.openAiSharing()` (iOS only, see [ASKS_AI_CONSENT]). [url]'s site gets the bridge; the
 * web view loads [firstPage], which may be a sign-in step on another site that ends on [url].
 * [onWorkspaceLoaded] runs each time a page of [url]'s site has loaded. [onPageColor] gets the
 * page's `theme-color` (see [parseCssColor]) whenever it changes, or null when it has none.
 * [onBlockedPage] gets a page the web view stayed off ([MobiusEnvironment.webViewMayLoad]) when it
 * would have replaced the page or opened a new window; in a frame, it's just not loaded.
 */
@Composable
expect fun PlatformWebView(
    url: String,
    firstPage: FirstPage,
    onWorkspaceLoaded: () -> Unit,
    onSignOut: () -> Unit,
    onAiSharing: () -> Unit,
    onPageColor: (Color?) -> Unit,
    onBlockedPage: (BlockedPage) -> Unit,
    modifier: Modifier,
)

/** The message channel [pageColorScript] reports the page's `theme-color` on. */
internal const val PAGE_COLOR_CHANNEL = "mobiusPageColor"

/**
 * Sends the `content` of the page's `<meta name="theme-color">` whenever it changes (the page
 * changes it with its light or dark theme), or "" when there's none, in pages from [origin] only.
 * [post] is a JS expression for the function that sends it, or undefined when there's no channel.
 */
internal fun pageColorScript(origin: String, post: String): String =
    """
    (() => {
      if (location.origin !== ${jsString(origin)}) return;
      const post = $post;
      if (!post) return;
      let last = null;
      const report = () => {
        const color = document.querySelector('meta[name="theme-color"]')?.content ?? "";
        if (color !== last) post(last = color);
      };
      const watchHead = () => {
        new MutationObserver(report).observe(document.head,
          { childList: true, subtree: true, attributes: true, attributeFilter: ["content", "name"] });
        report();
      };
      if (document.head) {
        watchHead();
      } else {
        const waiting = new MutationObserver(() => {
          if (!document.head) return;
          waiting.disconnect();
          watchHead();
        });
        waiting.observe(document.documentElement, { childList: true });
      }
    })()
    """.trimIndent()

/** Whether text on this color should be dark, as on a light page; system bar icons follow it. */
internal val Color.isLight: Boolean get() = luminance() > 0.5f

/** An opaque CSS color in `#rgb`, `#rrggbb` or `rgb()`/`rgba()` form; null for anything else. */
internal fun parseCssColor(css: String): Color? {
    val value = css.trim().lowercase()
    if (value.startsWith("#")) {
        val hex = value.drop(1)
        if (hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        val rgb = when (hex.length) {
            3 -> hex.map { "$it$it" }.joinToString("")
            6 -> hex
            else -> return null
        }
        return Color(0xFF000000 or rgb.toLong(16))
    }
    val match = Regex("""rgba?\(\s*(\d+)[\s,]+(\d+)[\s,]+(\d+)\s*(?:[,/]\s*([\d.]+)\s*)?\)""")
        .matchEntire(value) ?: return null
    val (r, g, b, alpha) = match.destructured
    if (alpha.isNotEmpty() && alpha.toDoubleOrNull() != 1.0) return null
    val channels = listOf(r, g, b).map { it.toInt() }
    if (channels.any { it > 255 }) return null
    return Color(channels[0], channels[1], channels[2])
}

/**
 * The web view's padding. Unlike `safeContent`, it must not follow the keyboard frame by frame:
 * resizing the native web view on every frame of the keyboard animation makes the page flicker.
 */
internal expect val webViewInsets: WindowInsets
    @Composable get

/**
 * What every screen keeps clear: the system bars, cutout and the gesture areas that always win
 * (the home indicator), without the keyboard. Not `safeGestures` (as in `safeContent`): with
 * gesture navigation, its back-swipe strips along the left and right edges would leave the
 * screens with bars on both sides.
 */
internal val WindowInsets.Companion.screenInsetsWithoutIme: WindowInsets
    @Composable get() = systemBars.union(displayCutout).union(mandatorySystemGestures)

/** [screenInsetsWithoutIme] and the keyboard, for the native screens. */
internal val WindowInsets.Companion.screenInsets: WindowInsets
    @Composable get() = screenInsetsWithoutIme.union(ime)

internal val CloseIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Close",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(19f, 6.41f)
            lineTo(17.59f, 5f)
            lineTo(12f, 10.59f)
            lineTo(6.41f, 5f)
            lineTo(5f, 6.41f)
            lineTo(10.59f, 12f)
            lineTo(5f, 17.59f)
            lineTo(6.41f, 19f)
            lineTo(12f, 13.41f)
            lineTo(17.59f, 19f)
            lineTo(19f, 17.59f)
            lineTo(13.41f, 12f)
            close()
        }
    }.build()
}
