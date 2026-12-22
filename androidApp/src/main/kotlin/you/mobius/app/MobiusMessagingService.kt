package you.mobius.app

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Intent extra with the page to open. FCM also puts a message's data keys in the tap intent's extras. */
const val EXTRA_URL = "url"

// Also set as FCM's default channel in AndroidManifest.xml.
private const val CHANNEL_ID = "workspace"

class MobiusMessagingService : FirebaseMessagingService() {
    // Firebase 25 deprecates token/onNewToken for register()/onRegistered, which aren't documented
    // yet. Move over once they are; MainActivity.onNotificationPermission uses the token too.
    @Deprecated("See FirebaseMessagingService.onNewToken")
    override fun onNewToken(token: String) {
        Handler(Looper.getMainLooper()).post { PushBridge.updateToken(token) }
    }

    // In the background FCM shows notification messages itself; in the foreground they come here.
    override fun onMessageReceived(message: RemoteMessage) {
        // From a workspace of an account that signed out.
        if (PushBridge.tokenDeletionPending) return
        val notification = message.notification ?: return
        showNotification(this, notification.title, notification.body, message.data[EXTRA_URL])
    }
}

fun createNotificationChannel(context: Context) {
    val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
        .setName(context.getString(R.string.notification_channel_name))
        .build()
    NotificationManagerCompat.from(context).createNotificationChannel(channel)
}

private fun showNotification(context: Context, title: String?, body: String?, url: String?) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    createNotificationChannel(context)
    val id = System.currentTimeMillis().toInt()
    val tap = Intent(context, MainActivity::class.java).putExtra(EXTRA_URL, url)
    val notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(context, id, tap, PendingIntent.FLAG_IMMUTABLE))
        .build()
    NotificationManagerCompat.from(context).notify(id, notification)
}
