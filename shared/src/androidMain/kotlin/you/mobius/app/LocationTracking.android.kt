package you.mobius.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import you.mobius.app.shared.R

/** Permissions to ask for before tracking; either location one is enough to track. */
internal val locationPermissions = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
)

internal fun hasLocationPermission(context: Context): Boolean =
    locationPermissions.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

/**
 * Starts tracking for the page of [origin], once location permission is granted. Background
 * tracking runs in [LocationService]; foreground tracking is up to the web view (see
 * [LocationUpdates]), which only tracks while it's on screen.
 */
internal fun startLocation(context: Context, origin: String, options: LocationOptions): LocationStart {
    if (!hasLocationPermission(context)) return LocationStart.Denied
    val manager = context.getSystemService(LocationManager::class.java)
    if (!LocationManagerCompat.isLocationEnabled(manager)) return LocationStart.Disabled
    LocationBridge.start(origin, options)
    if (options.background) {
        try {
            ContextCompat.startForegroundService(context, Intent(context, LocationService::class.java))
        } catch (_: IllegalStateException) {
            // Android 12+ doesn't start foreground services for apps in the background.
            LocationBridge.stop()
            return LocationStart.Unavailable
        }
    }
    return LocationStart.Started
}

/**
 * Location updates into [LocationBridge] while started. It's only started with permission (see
 * [startLocation]); if permission was revoked since, nothing comes.
 */
@SuppressLint("MissingPermission")
internal class LocationUpdates(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val listeners = mutableListOf<LocationListenerCompat>()

    fun start(options: LocationOptions) {
        stop()
        val request = LocationRequestCompat.Builder(options.intervalMillis)
            .setMinUpdateDistanceMeters(options.distanceMeters.toFloat())
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .build()
        val executor = ContextCompat.getMainExecutor(context)
        providers().forEach { provider ->
            val listener = LocationListenerCompat { LocationBridge.record(it.toPosition()) }
            try {
                LocationManagerCompat.requestLocationUpdates(manager, provider, request, executor, listener)
                listeners += listener
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
                // The provider went away.
            }
        }
    }

    fun stop() {
        listeners.forEach { LocationManagerCompat.removeUpdates(manager, it) }
        listeners.clear()
    }

    /**
     * The fused provider (Android 12+) combines GPS, Wi-Fi and cell positions. Older Android only
     * has them separately, and GPS alone gives nothing indoors, so both are used.
     */
    private fun providers(): List<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.hasProvider(LocationManager.FUSED_PROVIDER)) {
            return listOf(LocationManager.FUSED_PROVIDER)
        }
        val precise = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val wanted = if (precise) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        } else {
            listOf(LocationManager.NETWORK_PROVIDER)
        }
        return wanted.filter { it in manager.allProviders }
    }
}

private fun Location.toPosition() = Position(
    latitude = latitude,
    longitude = longitude,
    accuracy = if (hasAccuracy()) accuracy.toDouble() else Double.NaN,
    altitude = if (hasAltitude()) altitude else null,
    speed = if (hasSpeed()) speed.toDouble() else null,
    heading = if (hasBearing()) bearing.toDouble() else null,
    timestamp = time,
)

private const val CHANNEL_ID = "location"
private const val NOTIFICATION_ID = 1

/**
 * Background tracking. A foreground service of type location keeps getting positions with
 * only "while using the app" permission, as long as it was started while the app was on screen.
 * It stops when tracking stops or no longer asks for the background, and when the user closes the
 * app (swipes it away from recent apps), as iOS does.
 */
class LocationService : Service() {
    private val scope = MainScope()
    private lateinit var updates: LocationUpdates

    override fun onCreate() {
        super.onCreate()
        updates = LocationUpdates(this)
        scope.launch {
            LocationBridge.session.collect { session ->
                if (session?.options?.background == true) updates.start(session.options) else stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A started foreground service must call startForeground, even if it then stops at once.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
            )
        } catch (_: SecurityException) {
            // Location permission was revoked.
            LocationBridge.stop()
        }
        if (LocationBridge.session.value?.options?.background != true) stopSelf()
        // Tracking state is in memory only, so there's nothing to resume after the process dies.
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        LocationBridge.stop()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        updates.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.location_channel_name))
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
        val tracked = displayUrl(LocationBridge.trackedOrigin().orEmpty())
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_location)
            .setContentTitle(getString(R.string.location_notification_title))
            .setContentText(getString(R.string.location_notification_text, tracked))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(
                packageManager.getLaunchIntentForPackage(packageName)?.let {
                    PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
                },
            )
            .build()
    }
}
