package you.mobius.app

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One store screenshot: the file name it's saved as, its caption, and the screen it shows. */
private class StoreShot(
    val name: String,
    val caption: String,
    val subcaption: String,
    val screen: @Composable () -> Unit,
)

private val Shots = listOf(
    StoreShot("1_start", "Your apps and AI agents", "One workspace, now on your phone") {
        StartScreen {
            SignInSection(signingIn = false, message = null, error = null, onSignIn = {}, onUseDifferentAccount = {})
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
        )
    },
    StoreShot("3_files", "Bring your files along", "Upload new ones or pick a recent file") {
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

    /** 1290×2796, the 6.9" iPhone size App Store Connect requires. */
    @Test
    @Config(qualifiers = "w430dp-h932dp-xxhdpi")
    fun ios() = captureAll("ios")

    /** 1024×500. */
    @Test
    @Config(qualifiers = "w512dp-h250dp-xhdpi")
    fun featureGraphic() {
        captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/android_featureGraphic.png") {
            MobiusTheme { FeatureGraphic() }
        }
    }

    private fun captureAll(store: String) {
        for (shot in Shots) {
            captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/${store}_${shot.name}.png") {
                MobiusTheme { StoreFrame(shot.caption, shot.subcaption, shot.screen) }
            }
        }
    }
}
