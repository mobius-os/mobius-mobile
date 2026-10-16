package you.mobius.app

/** Where the phone's step counts come from. */
internal enum class StepsSource(val js: String) {
    HealthConnect("health-connect"),
    StepSensor("step-sensor"),
    HealthKit("healthkit"),
    CoreMotion("core-motion"),
}

/** What `getStepsStatus` reports. */
internal enum class StepsAccess(val js: String) {
    Granted("granted"),
    NotGranted("not-granted"),

    /** The phone has no source of step counts. */
    Unavailable("unavailable"),

    /** The source has to be installed or updated first (Health Connect on Android 9–13). */
    NeedsUpdate("needs-update"),
}

internal data class StepsStatus(
    val access: StepsAccess,
    /** The source the app uses on this phone. */
    val source: StepsSource?,
    /** How many days before permission was granted the source has steps for, or null if unknown. */
    val historyDays: Int?,
    /** Short text for the user when [access] is unavailable or needs-update. */
    val reason: String? = null,
)

/** The steps taken from [start] to [end] (ms since the epoch), one local hour. */
internal data class StepBucket(val start: Long, val end: Long, val steps: Long)

internal const val HOUR_MILLIS = 60 * 60 * 1000L
internal const val MAX_READ_DAYS = 31
internal const val MAX_READ_MILLIS = MAX_READ_DAYS * 24 * HOUR_MILLIS

/** What's wrong with a `readSteps` range, or null if it's fine. */
internal fun stepsRangeError(from: Double?, to: Double?): String? = when {
    from == null || to == null || !from.isFinite() || !to.isFinite() -> "readSteps needs from and to as numbers"
    to < from -> "readSteps: to is before from"
    to - from > MAX_READ_MILLIS -> "readSteps covers at most $MAX_READ_DAYS days per call"
    else -> null
}

/** The reply to `getStepsStatus`, `requestStepsPermission` and `stopSteps`, as a JS/JSON expression. */
internal fun stepsStatusJs(status: StepsStatus): String = with(status) {
    """{"status":${jsString(access.js)},"source":${source?.let { jsString(it.js) } ?: "null"},""" +
        """"historyDays":${historyDays ?: "null"}""" +
        (reason?.let { ""","reason":${jsString(it)}""" } ?: "") + "}"
}

/** The reply to `readSteps`, as a JS/JSON expression. */
internal fun stepsReadJs(source: StepsSource, buckets: List<StepBucket>): String =
    """{"source":${jsString(source.js)},"buckets":[""" +
        buckets.joinToString(",") { """{"start":${it.start},"end":${it.end},"steps":${it.steps}}""" } + "]}"
