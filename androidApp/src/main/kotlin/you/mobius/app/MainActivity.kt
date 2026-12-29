package you.mobius.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onNotificationPermission)
    private val pushRegistrationHandler = ::registerForPush

    override fun onCreate(savedInstanceState: Bundle?) {
        // The app is always black, so system bar icons are always light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Before the sign-in redirect is handled and App runs: both depend on it.
        MobiusEnvironment.current = if (BuildConfig.STAGING) MobiusEnvironment.Staging else MobiusEnvironment.Production

        createNotificationChannel(this)
        PushBridge.registrationHandler = pushRegistrationHandler
        val appContext = applicationContext
        PushBridge.tokenDeletionHandler = { deletePushToken(appContext) }
        // On recreation (e.g. rotation) the notification or sign-in redirect was already handled.
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            App()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        // Don't keep this activity alive through the handler; the next one installs its own.
        if (PushBridge.registrationHandler === pushRegistrationHandler) PushBridge.registrationHandler = null
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent) {
        if (AuthRedirects.handle(intent)) return
        intent.getStringExtra(EXTRA_URL)?.let(PushBridge::openFromNotification)
        // Coming back from the recent apps repeats the link that once started the activity.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            intent.dataString?.let(SharedApp::open)
        }
    }

    private fun registerForPush() {
        // No google-services.json in this build: Firebase isn't set up.
        if (FirebaseApp.getApps(this).isEmpty()) return PushBridge.registrationFinished(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onNotificationPermission(NotificationManagerCompat.from(this).areNotificationsEnabled())
        }
    }

    private fun onNotificationPermission(granted: Boolean) {
        if (!granted) return PushBridge.registrationFinished(null)
        @Suppress("DEPRECATION") // See MobiusMessagingService.onNewToken.
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            PushBridge.registrationFinished(if (task.isSuccessful) task.result else null)
        }
    }
}

/** Deletes the Firebase push token, when the user signs out or the account is deleted. */
private fun deletePushToken(context: Context) {
    // No google-services.json in this build: Firebase isn't set up, so there's no token.
    if (FirebaseApp.getApps(context).isEmpty()) return PushBridge.tokenDeletionFinished(true)
    FirebaseMessaging.getInstance().deleteToken().addOnCompleteListener { task ->
        PushBridge.tokenDeletionFinished(task.isSuccessful)
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}
