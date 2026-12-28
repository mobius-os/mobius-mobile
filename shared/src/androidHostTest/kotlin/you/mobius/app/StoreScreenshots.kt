package you.mobius.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The store being rendered, "android" or "ios", for [WebCapture]. */
private val LocalStore = staticCompositionLocalOf { "android" }

/**
 * One store screenshot: the file name it's saved as, its caption, and the screen it shows. [ios] is false
 * for one the App Store listing leaves out.
 */
private class StoreShot(
    val name: String,
    val caption: String,
    val subcaption: String,
    val ios: Boolean = true,
    val screen: @Composable () -> Unit,
)

private val Shots = listOf(
    StoreShot("1_start", "Your apps and AI agents", "One workspace, now on your phone") {
        StartScreen {
            SignInSection(signingIn = false, signedOutReason = null, error = null, onSignIn = {
            }, onUseDifferentAccount = {})
        }
    },
    StoreShot("2_workspaces", "All your workspaces", "Open any of them in a tap") {
        WorkspacesScreen(
            profile = AccountProfile(email = "alex@example.com", name = "Alex Morgan"),
            loadWorkspaces = {
                WorkspacesResult.Loaded(
                    listOf(
                        Workspace("mob_1", "Personal", "https://alex.mobius.you"),
                        Workspace("mob_2", "Acme Studio", "https://acme.mobius.you"),
                        Workspace("mob_3", "Research", "https://research.mobius.you"),
                        Workspace("mob_4", "Side project", "https://side.mobius.you", "starting"),
                    ),
                )
            },
            onOpen = {},
            onSignOut = {},
            onDeleteAccount = {},
        )
    },
    StoreShot("3_workspace", "Chat with your AI", "Your workspace, right on your phone") {
        WebCapture("workspace_chat.png")
    },
    StoreShot("4_menu", "All in one place", "Chats, apps and projects, a tap away") {
        WebCapture("workspace_menu.png")
    },
    // Not for iOS until the workspace's App Store has another name.
    StoreShot("5_store", "Discover new apps", "Give your agent new abilities in a tap", ios = false) {
        WebCapture("workspace_store.png")
    },
    StoreShot("6_files", "Bring your files along", "Upload new ones or pick a recent file") {
        AddFilesScreen(
            recent = listOf(
                RecentFile("1", "Quarterly report.pdf", "application/pdf"),
                RecentFile("2", "Whiteboard.jpg", "image/jpeg"),
                RecentFile("3", "Interview notes.txt", "text/plain"),
                RecentFile("4", "Budget 2026.xlsx", "application/vnd.ms-excel"),
                RecentFile("5", "Site visit.mp4", "video/mp4"),
                RecentFile("6", "Logo.png", "image/png"),
            ),
            multiple = true,
            thumbnail = { null },
            onUpload = {},
            onAdd = {},
            onClose = {},
        )
    },
)

/**
 * A capture of the workspace's web content, which can't be rendered here: `resources/store/<store>_<name>`,
 * or the Android one when there's none for the store. Take it on an emulator (`adb exec-out screencap -p`)
 * or simulator (`xcrun simctl io booted screenshot`) and crop off the status bar and the navigation bar
 * or home indicator.
 */
@Composable
private fun WebCapture(name: String) {
    val store = LocalStore.current
    val bitmap = remember(store, name) {
        val resource = StoreShot::class.java.getResourceAsStream("/store/${store}_$name")
            ?: StoreShot::class.java.getResourceAsStream("/store/android_$name")!!
        resource.use(BitmapFactory::decodeStream).asImageBitmap()
    }
    // Full width. The iOS capture is shorter than the screen, because the home indicator is cropped off, so it
    // starts right under the status bar and leaves black at the bottom. The Android one fills the screen.
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.FillWidth,
        alignment = if (store == "ios") Alignment.TopCenter else Alignment.BottomCenter,
        modifier = Modifier.fillMaxSize().background(Color.Black),
    )
}

/**
 * Renders the store screenshots. `./gradlew storeScreenshots` records them and copies them to the
 * fastlane folders; a normal test run only checks that they render. File names start with the store
 * they're for, which the copy task uses to sort them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
@OptIn(ExperimentalRoborazziApi::class)
class StoreScreenshots {
    /** 1080×1920, a size Play accepts for phones. */
    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    fun android() = captureAll("android")

    /** 1290×2796, the large iPhone size (6.9"). */
    @Test
    @Config(qualifiers = "w430dp-h932dp-xxhdpi")
    fun ios() = captureAll("ios")

    /** 1206×2622, the medium iPhone size (6.3"), which App Store Connect lists as the required one. */
    @Test
    @Config(qualifiers = "w402dp-h874dp-xxhdpi")
    fun iosMedium() = captureAll("ios", suffix = "_medium")

    /** 1024×500. */
    @Test
    @Config(qualifiers = "w512dp-h250dp-xhdpi")
    fun featureGraphic() {
        captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/android_featureGraphic.png") {
            MobiusTheme { FeatureGraphic() }
        }
    }

    private fun captureAll(store: String, suffix: String = "") {
        for (shot in Shots.filter { store != "ios" || it.ios }) {
            captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/${store}_${shot.name}$suffix.png") {
                CompositionLocalProvider(LocalStore provides store) {
                    MobiusTheme { StoreFrame(shot.caption, shot.subcaption, aluminum = store == "ios", shot.screen) }
                }
            }
        }
    }
}
