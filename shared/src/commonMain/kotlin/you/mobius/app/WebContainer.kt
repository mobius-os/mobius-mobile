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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Shows [url], a workspace page, starting on [firstPage] (see [Account.webSessionPage]). */
@Composable
fun WebContainer(url: String, firstPage: FirstPage, onWorkspaceLoaded: () -> Unit, onSignOut: () -> Unit) {
    PlatformWebView(
        url = url,
        firstPage = firstPage,
        onWorkspaceLoaded = onWorkspaceLoaded,
        onSignOut = onSignOut,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(webViewInsets),
    )
}

/**
 * Back goes back a page within the workspace; there's no way back from it to the workspaces.
 * [onSignOut] runs when the page calls `MobiusNative.signOut()`. [url]'s site gets the bridge; the
 * web view loads [firstPage], which may be a sign-in step on another site that ends on [url].
 * [onWorkspaceLoaded] runs each time a page of [url]'s site has loaded.
 */
@Composable
expect fun PlatformWebView(
    url: String,
    firstPage: FirstPage,
    onWorkspaceLoaded: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier,
)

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
