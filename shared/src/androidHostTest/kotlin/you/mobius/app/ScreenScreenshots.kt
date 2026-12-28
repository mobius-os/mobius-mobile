package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
    fun deleteAccount() = capture("delete_account") { DeleteAccount(DeleteAccountStep.Intro()) }

    @Test
    fun deleteAccountFailed() = capture("delete_account_failed") {
        DeleteAccount(DeleteAccountStep.Intro(AccountError.DeleteAccountFailed))
    }

    @Test
    fun accountDeleted() = capture("account_deleted") { DeleteAccount(DeleteAccountStep.Deleted) }

    @Test
    fun blockedPage() = capture("blocked_page") {
        BlockedPageDialog("https://www.mobius.you/", onDismiss = {})
    }

    @Test
    fun updateWebView() = capture("update_webview") { UpdateWebViewScreen(Modifier.background(Color.Black)) }

    @Test
    fun aiConsent() = capture("ai_consent") { AiConsent(agreed = false) }

    @Test
    fun aiConsentGiven() = capture("ai_consent_given") { AiConsent(agreed = true) }

    @Composable
    private fun AiConsent(agreed: Boolean) = AiConsentScreen(agreed, onAgree = {}, onRefuse = {}, onDone = {})

    @Composable
    private fun DeleteAccount(step: DeleteAccountStep) =
        DeleteAccountScreen(step, onContinue = {}, onCancel = {}, onDone = {})

    private fun capture(name: String, screen: @Composable () -> Unit) {
        captureRoboImage("build/screen-screenshots/$name.png") { MobiusTheme(screen) }
    }
}
