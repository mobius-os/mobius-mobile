package you.mobius.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val STEPS_READ = HealthPermission.getReadPermission(StepsRecord::class)

/** Health Connect has steps from up to 30 days before the grant without the history permission. */
private const val HEALTH_CONNECT_HISTORY_DAYS = 30

private const val HEALTH_CONNECT_PACKAGE = "com.google.android.apps.healthdata"

/**
 * The bridge's step functions (see StepsBridge.kt). Steps come from Health Connect where the phone
 * has it, which merges the phone's own count with watches and fitness apps. Without it, the step
 * counter sensor counts into [StepStore] while [StepsService] runs.
 */
@Composable
internal fun rememberSteps(): Steps {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val steps = remember { Steps(context, scope) }
    steps.healthConnectPermission =
        rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            steps.permissionAnswered()
        }
    steps.activityPermission = rememberLauncherForActivityResult(RequestPermission()) { steps.permissionAnswered() }
    return steps
}

internal class Steps(private val context: Context, private val scope: CoroutineScope) {
    lateinit var healthConnectPermission: ActivityResultLauncher<Set<String>>
    lateinit var activityPermission: ActivityResultLauncher<String>

    // Requests waiting for the permission prompt; any answer settles them all.
    private val waiting = mutableListOf<(StepsStatus) -> Unit>()
    private val store = StepStore(context)

    fun status(done: (StepsStatus) -> Unit) {
        scope.launch {
            val status = currentStatus()
            // Counting may have stopped with the app's process; the page is on screen, so it can restart.
            if (status.source == StepsSource.StepSensor && status.access == StepsAccess.Granted) {
                startStepsService(context)
            }
            done(status)
        }
    }

    fun requestPermission(done: (StepsStatus) -> Unit) {
        scope.launch {
            val status = currentStatus()
            when {
                status.access == StepsAccess.NeedsUpdate -> {
                    openHealthConnectInStore()
                    done(status)
                }

                status.access != StepsAccess.NotGranted -> done(status)

                status.source == StepsSource.HealthConnect -> prompt(done) {
                    healthConnectPermission.launch(setOf(STEPS_READ))
                }

                // Permission was granted earlier and counting was stopped since.
                hasActivityRecognition(context) -> {
                    startCounting()
                    done(currentStatus())
                }

                else -> prompt(done) { activityPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION) }
            }
        }
    }

    fun read(from: Long, to: Long, done: (String) -> Unit, fail: (String) -> Unit) {
        scope.launch {
            try {
                val status = currentStatus()
                val source = status.source ?: return@launch fail(status.reason ?: UNAVAILABLE)
                val granted = status.access == StepsAccess.Granted
                val end = minOf(to, System.currentTimeMillis())
                val buckets = when {
                    // The sensor's history stays readable after stopSteps, as long as permission does.
                    source == StepsSource.StepSensor && hasActivityRecognition(context) -> store.read(from, end)

                    granted -> readHealthConnect(from, end)

                    else -> emptyList()
                }
                done(stepsReadJs(source, buckets))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Couldn't read steps: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    fun stop(done: (StepsStatus) -> Unit) {
        store.setEnabled(false)
        context.stopService(Intent(context, StepsService::class.java))
        scope.launch { done(currentStatus()) }
    }

    fun permissionAnswered() {
        scope.launch {
            if (stepSource(context) == StepsSource.StepSensor && hasActivityRecognition(context)) startCounting()
            val status = currentStatus()
            val answered = waiting.toList()
            waiting.clear()
            answered.forEach { it(status) }
        }
    }

    private fun prompt(done: (StepsStatus) -> Unit, launch: () -> Unit) {
        waiting += done
        if (waiting.size > 1) return
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            permissionAnswered()
        }
    }

    private fun startCounting() {
        store.setEnabled(true)
        startStepsService(context)
    }

    private suspend fun currentStatus(): StepsStatus = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> {
            val granted = try {
                STEPS_READ in healthConnect().permissionController.getGrantedPermissions()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Health Connect couldn't be reached (it may be updating); ask again next time.
                false
            }
            StepsStatus(
                if (granted) StepsAccess.Granted else StepsAccess.NotGranted,
                StepsSource.HealthConnect,
                HEALTH_CONNECT_HISTORY_DAYS,
            )
        }

        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> StepsStatus(
            StepsAccess.NeedsUpdate,
            StepsSource.HealthConnect,
            HEALTH_CONNECT_HISTORY_DAYS,
            "Install or update Health Connect to count steps",
        )

        else -> if (hasStepCounter(context)) {
            val counting = hasActivityRecognition(context) && store.enabled
            StepsStatus(if (counting) StepsAccess.Granted else StepsAccess.NotGranted, StepsSource.StepSensor, 0)
        } else {
            StepsStatus(StepsAccess.Unavailable, null, null, UNAVAILABLE)
        }
    }

    /**
     * Health Connect's hourly totals; aggregating removes steps that the phone, a watch and fitness
     * apps all recorded. Slices are an hour long from a local hour, so they stay on local hours.
     */
    private suspend fun readHealthConnect(from: Long, to: Long): List<StepBucket> {
        val start = localHourStart(from)
        if (to <= start) return emptyList()
        val request = AggregateGroupByDurationRequest(
            metrics = setOf(StepsRecord.COUNT_TOTAL),
            timeRangeFilter = TimeRangeFilter.between(Instant.ofEpochMilli(start), Instant.ofEpochMilli(to)),
            timeRangeSlicer = Duration.ofHours(1),
        )
        return healthConnect().aggregateGroupByDuration(request).mapNotNull { group ->
            val steps = group.result[StepsRecord.COUNT_TOTAL]?.takeIf { it > 0 } ?: return@mapNotNull null
            val hour = group.startTime.toEpochMilli()
            StepBucket(hour, hour + HOUR_MILLIS, steps)
        }
    }

    private fun healthConnect() = HealthConnectClient.getOrCreate(context)

    private fun openHealthConnectInStore() {
        val uri = "market://details?id=$HEALTH_CONNECT_PACKAGE&url=healthconnect%3A%2F%2Fonboarding".toUri()
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // No Play Store; the page shows the reason instead.
        }
    }
}

private const val UNAVAILABLE = "This phone can't count steps"

/** The source the app uses on this phone, or null if it has none. */
internal fun stepSource(context: Context): StepsSource? = when (HealthConnectClient.getSdkStatus(context)) {
    HealthConnectClient.SDK_AVAILABLE, HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
        StepsSource.HealthConnect

    else -> if (hasStepCounter(context)) StepsSource.StepSensor else null
}

internal fun hasStepCounter(context: Context): Boolean =
    context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

/** The step counter needs no permission before Android 10. */
internal fun hasActivityRecognition(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
    PackageManager.PERMISSION_GRANTED

/** Whether the step counter sensor should be counting: it's the source, it's allowed and it's on. */
internal fun shouldCountSteps(context: Context): Boolean = StepStore(context).enabled &&
    stepSource(context) == StepsSource.StepSensor && hasActivityRecognition(context)

/** The start of the local hour [millis] is in; local hours in +5:30 zones start at :30 UTC. */
internal fun localHourStart(millis: Long): Long =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()

private const val HOUR_KEY_PREFIX = "hour:"
private const val LAST_RAW_KEY = "lastRaw"
private const val ENABLED_KEY = "enabled"
private const val NO_READING = -1L

/**
 * Hourly step counts from the step counter sensor, for the last [MAX_READ_DAYS] days. That's at
 * most a few hundred numbers, so they're kept as preferences keyed by hour.
 */
internal class StepStore(context: Context) {
    private val prefs = context.getSharedPreferences("steps", Context.MODE_PRIVATE)

    /** Whether the user turned counting on (and hasn't turned it off). */
    val enabled: Boolean get() = prefs.getBoolean(ENABLED_KEY, false)

    fun setEnabled(enabled: Boolean) {
        prefs.edit {
            putBoolean(ENABLED_KEY, enabled)
            // Counting starts afresh from the next reading, so nothing from in between is counted.
            remove(LAST_RAW_KEY)
        }
    }

    /**
     * Adds a step counter reading. The sensor counts up from boot, so the steps are the difference
     * from the last reading, or all of [raw] if it went down because the phone restarted.
     */
    fun record(raw: Long, time: Long) {
        val last = prefs.getLong(LAST_RAW_KEY, NO_READING)
        val steps = when {
            last == NO_READING -> 0
            raw < last -> raw
            else -> raw - last
        }
        prefs.edit {
            putLong(LAST_RAW_KEY, raw)
            if (steps > 0) {
                val key = HOUR_KEY_PREFIX + localHourStart(time)
                if (!prefs.contains(key)) prune(this, time)
                putLong(key, prefs.getLong(key, 0) + steps)
            }
        }
    }

    /** The hours that start before [to] and on or after [from]'s hour. */
    fun read(from: Long, to: Long): List<StepBucket> {
        val start = localHourStart(from)
        return hours()
            .filter { (hour, steps) -> hour in start until to && steps > 0 }
            .sortedBy { it.first }
            .map { (hour, steps) -> StepBucket(hour, hour + HOUR_MILLIS, steps) }
    }

    private fun hours(): List<Pair<Long, Long>> = prefs.all.mapNotNull { (key, value) ->
        val hour = key.removePrefix(HOUR_KEY_PREFIX).takeIf { it != key }?.toLongOrNull()
        if (hour != null && value is Long) hour to value else null
    }

    private fun prune(editor: SharedPreferences.Editor, now: Long) {
        hours().filter { it.first < now - MAX_READ_MILLIS }.forEach { editor.remove(HOUR_KEY_PREFIX + it.first) }
    }
}
