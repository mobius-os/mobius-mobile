package you.mobius.app

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToLong
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreMotion.CMAuthorizationStatusAuthorized
import platform.CoreMotion.CMAuthorizationStatusNotDetermined
import platform.CoreMotion.CMErrorDomain
import platform.CoreMotion.CMErrorMotionActivityNotAuthorized
import platform.CoreMotion.CMPedometer
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSError
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.HealthKit.HKAuthorizationRequestStatus
import platform.HealthKit.HKAuthorizationRequestStatusUnnecessary
import platform.HealthKit.HKErrorDatabaseInaccessible
import platform.HealthKit.HKErrorDomain
import platform.HealthKit.HKHealthStore
import platform.HealthKit.HKQuantityType
import platform.HealthKit.HKQuantityTypeIdentifierStepCount
import platform.HealthKit.HKQuery
import platform.HealthKit.HKStatisticsCollectionQuery
import platform.HealthKit.HKStatisticsOptionCumulativeSum
import platform.HealthKit.HKUnit
import platform.HealthKit.countUnit
import platform.HealthKit.predicateForSamplesWithStartDate

/** HealthKit has steps from up to 30 days back; Möbius never asks for more. */
private const val HEALTHKIT_HISTORY_DAYS = 30

/** Core Motion keeps about 7 days of steps. */
private const val CORE_MOTION_HISTORY_DAYS = 7
private const val CORE_MOTION_HISTORY_MILLIS = CORE_MOTION_HISTORY_DAYS * 24 * HOUR_MILLIS

private const val UNAVAILABLE = "This iPhone can't count steps"

/** In the message when health data can't be read because the phone is locked; Möbius retries later. */
private const val LOCKED = "Health data is locked while the phone is locked"

/**
 * The bridge's step functions (see StepsBridge.kt) on iOS. Steps come from HealthKit, which merges
 * the iPhone's and an Apple Watch's counts. Core Motion, the iPhone's own count for the last 7 days,
 * stands in where HealthKit isn't available, or when HealthKit has no steps for a week while Core
 * Motion has some: iOS never says whether Health access was refused, so that's the sign it was.
 * Used on the main thread only.
 */
internal object IosSteps {
    private val scope = MainScope()
    private val health: HKHealthStore? by lazy { if (HKHealthStore.isHealthDataAvailable()) HKHealthStore() else null }
    private val stepType by lazy { HKQuantityType.quantityTypeForIdentifier(HKQuantityTypeIdentifierStepCount)!! }
    private val pedometer by lazy { CMPedometer() }

    fun status(done: (StepsStatus) -> Unit) {
        scope.launch { done(currentStatus()) }
    }

    fun requestPermission(done: (StepsStatus) -> Unit) {
        scope.launch {
            val health = health
            if (health != null &&
                healthKitRequestStatus(health) != HKAuthorizationRequestStatusUnnecessary
            ) {
                requestHealthKit(health)
            }
            // Without steps in HealthKit, Core Motion may be the source; this is a tap, so it may ask too.
            if (CMPedometer.isStepCountingAvailable() &&
                CMPedometer.authorizationStatus() == CMAuthorizationStatusNotDetermined &&
                (health == null || !healthKitHasSteps(health))
            ) {
                requestCoreMotion()
            }
            done(currentStatus())
        }
    }

    fun read(from: Long, to: Long, done: (String) -> Unit, fail: (String) -> Unit) {
        scope.launch {
            try {
                val status = currentStatus()
                val source = status.source ?: return@launch fail(status.reason ?: UNAVAILABLE)
                val end = minOf(to, nowMillis())
                val buckets = when {
                    status.access != StepsAccess.Granted -> emptyList()
                    source == StepsSource.HealthKit -> readHealthKit(health!!, from, end)
                    else -> readCoreMotion(from, end)
                }
                done(stepsReadJs(source, buckets))
            } catch (e: CancellationException) {
                throw e
            } catch (e: StepsException) {
                fail(e.message.orEmpty())
            }
        }
    }

    /** Nothing counts in the background on iOS, so there's nothing to stop. */
    fun stop(done: (StepsStatus) -> Unit) = status(done)

    private suspend fun currentStatus(): StepsStatus {
        val health = health
        if (health != null) {
            val answered =
                healthKitRequestStatus(health) == HKAuthorizationRequestStatusUnnecessary
            val refused = answered && coreMotionAllowed() && !healthKitHasSteps(health) && coreMotionHasSteps()
            if (!refused) {
                val access = if (answered) StepsAccess.Granted else StepsAccess.NotGranted
                return StepsStatus(access, StepsSource.HealthKit, HEALTHKIT_HISTORY_DAYS)
            }
        }
        if (!CMPedometer.isStepCountingAvailable()) return StepsStatus(StepsAccess.Unavailable, null, null, UNAVAILABLE)
        val access = if (coreMotionAllowed()) StepsAccess.Granted else StepsAccess.NotGranted
        return StepsStatus(access, StepsSource.CoreMotion, CORE_MOTION_HISTORY_DAYS)
    }

    private fun coreMotionAllowed() = CMPedometer.isStepCountingAvailable() &&
        CMPedometer.authorizationStatus() == CMAuthorizationStatusAuthorized

    /** `Unnecessary` once the prompt was answered either way; iOS doesn't say which way. */
    private suspend fun healthKitRequestStatus(health: HKHealthStore): HKAuthorizationRequestStatus =
        suspendCancellableCoroutine { continuation ->
            health.getRequestStatusForAuthorizationToShareTypes(emptySet<Any>(), setOf(stepType)) { status, _ ->
                continuation.resume(status)
            }
        }

    private suspend fun requestHealthKit(health: HKHealthStore) {
        suspendCancellableCoroutine { continuation ->
            health.requestAuthorizationToShareTypes(emptySet<Any>(), setOf(stepType)) { _, _ ->
                continuation.resume(Unit)
            }
        }
    }

    /** Core Motion asks for permission on its first query. */
    private suspend fun requestCoreMotion() {
        val now = nowMillis()
        try {
            coreMotionSteps(now - HOUR_MILLIS, now)
        } catch (_: StepsException) {
        }
    }

    private suspend fun healthKitHasSteps(health: HKHealthStore): Boolean {
        val now = nowMillis()
        return try {
            readHealthKit(health, now - CORE_MOTION_HISTORY_MILLIS, now).isNotEmpty()
        } catch (_: StepsException) {
            // Locked, most likely; HealthKit stays the source.
            true
        }
    }

    private suspend fun coreMotionHasSteps(): Boolean {
        val now = nowMillis()
        return try {
            coreMotionSteps(now - CORE_MOTION_HISTORY_MILLIS, now) > 0
        } catch (_: StepsException) {
            false
        }
    }

    /** HealthKit's hourly sums, from an anchor on a local hour, so the hours are local ones. */
    @OptIn(ExperimentalForeignApi::class)
    private suspend fun readHealthKit(health: HKHealthStore, from: Long, to: Long): List<StepBucket> {
        val start = localHourStart(from)
        if (to <= start) return emptyList()
        val startDate = date(start)
        val endDate = date(to)
        val query = HKStatisticsCollectionQuery(
            quantityType = stepType,
            quantitySamplePredicate = HKQuery.predicateForSamplesWithStartDate(startDate, endDate, 0u),
            options = HKStatisticsOptionCumulativeSum,
            anchorDate = startDate,
            intervalComponents = NSDateComponents().apply { hour = 1 },
        )
        return suspendCancellableCoroutine { continuation ->
            query.initialResultsHandler = { _, results, error ->
                if (results == null) {
                    continuation.resumeWithException(healthKitError(error))
                } else {
                    val buckets = mutableListOf<StepBucket>()
                    results.enumerateStatisticsFromDate(startDate, endDate) { statistics, _ ->
                        val steps = statistics?.sumQuantity()?.doubleValueForUnit(HKUnit.countUnit())?.roundToLong()
                        if (statistics != null && steps != null && steps > 0) {
                            val hour = millis(statistics.startDate)
                            buckets += StepBucket(hour, hour + HOUR_MILLIS, steps)
                        }
                    }
                    continuation.resume(buckets)
                }
            }
            health.executeQuery(query)
            continuation.invokeOnCancellation { health.stopQuery(query) }
        }
    }

    /** Core Motion has no hourly totals, so each hour is its own query. */
    private suspend fun readCoreMotion(from: Long, to: Long): List<StepBucket> {
        val buckets = mutableListOf<StepBucket>()
        var hour = localHourStart(maxOf(from, to - CORE_MOTION_HISTORY_MILLIS))
        while (hour < to) {
            val steps = coreMotionSteps(hour, minOf(hour + HOUR_MILLIS, to))
            if (steps > 0) buckets += StepBucket(hour, hour + HOUR_MILLIS, steps)
            hour += HOUR_MILLIS
        }
        return buckets
    }

    private suspend fun coreMotionSteps(from: Long, to: Long): Long = suspendCancellableCoroutine { continuation ->
        pedometer.queryPedometerDataFromDate(date(from), date(to)) { data, error ->
            when {
                data != null -> continuation.resume(data.numberOfSteps.longValue.coerceAtLeast(0))

                // Permission problems show in the status, not here.
                error?.domain == CMErrorDomain && error.code == CMErrorMotionActivityNotAuthorized.toLong() ->
                    continuation.resume(0)

                else -> continuation.resumeWithException(
                    StepsException("Couldn't read steps: ${error?.localizedDescription}"),
                )
            }
        }
    }

    private fun healthKitError(error: NSError?) = StepsException(
        if (error?.domain == HKErrorDomain && error.code == HKErrorDatabaseInaccessible) {
            LOCKED
        } else {
            "Couldn't read steps: ${error?.localizedDescription}"
        },
    )
}

private class StepsException(message: String) : Exception(message)

private fun nowMillis(): Long = millis(NSDate())

private fun millis(date: NSDate): Long = (date.timeIntervalSince1970 * 1000).toLong()

private fun date(millis: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(millis / 1000.0)

/** The start of the local hour [millis] is in; local hours in +5:30 zones start at :30 UTC. */
private fun localHourStart(millis: Long): Long {
    val offset = NSTimeZone.localTimeZone.secondsFromGMTForDate(date(millis)) * 1000
    return millis - (millis + offset).mod(HOUR_MILLIS)
}
