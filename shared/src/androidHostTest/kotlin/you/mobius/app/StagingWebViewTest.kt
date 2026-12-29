package you.mobius.app

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The staging app's workspace on a WebView that can't keep production off the network
 * (Robolectric's supports no proxy override, as an old Android System WebView).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StagingWebViewTest {
    @Before
    fun staging() {
        MobiusEnvironment.current = MobiusEnvironment.Staging
    }

    @After
    fun production() {
        MobiusEnvironment.current = MobiusEnvironment.Production
    }

    @Test
    fun `the staging app creates no web view where it can't keep production out, and says what to update`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            PlatformWebView(
                url = "https://example.mobius.you/",
                firstPage = FirstPage("https://example.mobius.you/"),
                onWorkspaceLoaded = {},
                onSignOut = {},
                onAiSharing = {},
                onPageColor = {},
                onBlockedPage = {},
                modifier = Modifier,
            )
        }
        shadowOf(Looper.getMainLooper()).idle()
        val screen = activity.window.decorView
        assertEquals(emptyList(), screen.webViews())
        assertTrue("Update Android System WebView" in screen.texts(), "shown: ${screen.texts()}")
    }

    private fun View.webViews(): List<WebView> = when (this) {
        is WebView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).webViews() }
        else -> emptyList()
    }

    /** The text Compose shows in this view tree. */
    private fun View.texts(): List<String> = when (this) {
        is ViewRootForTest -> semanticsOwner.rootSemanticsNode.texts()
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }

    private fun SemanticsNode.texts(): List<String> =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + children.flatMap { it.texts() }
}
