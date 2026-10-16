package you.mobius.app

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import you.mobius.app.shared.R

/** Starts [StepsService] if the step counter should be counting. */
internal fun startStepsService(context: Context) {
    if (!shouldCountSteps(context)) return
    try {
        ContextCompat.startForegroundService(context, Intent(context, StepsService::class.java))
    } catch (_: IllegalStateException) {
        // Android 12+ doesn't start foreground services for apps in the background; the page
        // restarts counting the next time it's open.
    }
}

private const val CHANNEL_ID = "steps"
private const val NOTIFICATION_ID = 2

/** Lets the sensor hold steps for this long before handing them over, which saves battery. */
private const val MAX_REPORT_LATENCY_US = 5 * 60 * 1_000_000

/**
 * Counts steps with the step counter sensor into [StepStore], on phones without Health Connect.
 * The sensor only counts while something listens, so this is a foreground service of type health
 * that keeps listening, from when the user turns steps on until they turn them off.
 */
class StepsService :
    Service(),
    SensorEventListener {
    private lateinit var store: StepStore
    private lateinit var sensors: SensorManager
    private var listening = false

    override fun onCreate() {
        super.onCreate()
        store = StepStore(this)
        sensors = getSystemService(SensorManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A started foreground service must call startForeground, even if it then stops at once.
        val started = try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                } else {
                    0
                },
            )
            true
        } catch (_: SecurityException) {
            // Activity recognition permission was revoked.
            false
        } catch (_: IllegalStateException) {
            // Android 12+ refused the start, e.g. a restart while the app is in the background.
            false
        }
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        if (!started || sensor == null || !shouldCountSteps(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!listening) {
            listening = sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, MAX_REPORT_LATENCY_US)
        }
        return START_STICKY
    }

    override fun onSensorChanged(event: SensorEvent) {
        // Batched readings arrive late, so place each at the time it was taken.
        val age = (SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000
        store.record(event.values[0].toLong(), System.currentTimeMillis() - age)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    override fun onDestroy() {
        sensors.unregisterListener(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.steps_channel_name))
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_steps)
            .setContentTitle(getString(R.string.steps_notification_title))
            .setContentText(getString(R.string.steps_notification_text))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(
                packageManager.getLaunchIntentForPackage(packageName)?.let {
                    PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
                },
            )
            .build()
    }
}

/** Starts counting again after the phone restarts or the app is updated, if it was on. */
class StepsRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            startStepsService(context)
        }
    }
}
