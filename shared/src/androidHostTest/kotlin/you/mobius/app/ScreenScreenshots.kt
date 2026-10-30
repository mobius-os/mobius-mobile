package you.mobius.app

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Native screens that aren't in the store listing, at phone size, for reviews.
 * `./gradlew :shared:recordRoborazziAndroidHostTest` saves them in `shared/build/screen-screenshots/`
 * (not the store folder, which goes to fastlane); a normal test run only checks that they render.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenScreenshots {
    @Test
    fun accountMenu() = capture("account_menu") {
        WorkspacesScreen(
            profile = AccountProfile(email = "alex@example.com", name = "Alex Morgan"),
            loadWorkspaces = {
                WorkspacesResult.Loaded(listOf(Workspace("mob_1", "Personal", "https://alex.mobius.you")))
            },
            onOpen = {},
            onSignOut = {},
            onDeleteAccount = {},
            menuExpanded = true,
        )
    }

    @Test
    fun deleteAccount() = capture("delete_account") { DeleteAccount(DeleteAccountStep.Intro()) }

    @Test
    fun deleteAccountFailed() = capture("delete_account_failed") {
        DeleteAccount(DeleteAccountStep.Intro(AccountError.DeleteAccountFailed))
    }

    @Test
    fun accountDeleted() = capture("account_deleted") { DeleteAccount(DeleteAccountStep.Deleted) }

    @Composable
    private fun DeleteAccount(step: DeleteAccountStep) =
        DeleteAccountScreen(step, onContinue = {}, onCancel = {}, onDone = {})

    private fun capture(name: String, screen: @Composable () -> Unit) {
        captureRoboImage("build/screen-screenshots/$name.png") { MobiusTheme(screen) }
    }
}
