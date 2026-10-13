package you.mobius.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

/** How the page asked to be tracked. */
internal data class LocationOptions(
    /** Keep tracking while the app is in the background. */
    val background: Boolean = false,
    /** The shortest time between positions. */
    val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS,
    /** The shortest distance between positions; 0 for any movement. */
    val distanceMeters: Double = 0.0,
)

private const val DEFAULT_INTERVAL_MILLIS = 10_000L
private const val MIN_INTERVAL_MILLIS = 1_000L

/** [LocationOptions] from the page's `startLocation` options, with defaults for missing or odd values. */
internal fun locationOptions(background: Boolean?, interval: Double?, distance: Double?) = LocationOptions(
    background = background ?: false,
    intervalMillis = interval?.takeIf { it.isFinite() }?.toLong()?.coerceAtLeast(MIN_INTERVAL_MILLIS)
        ?: DEFAULT_INTERVAL_MILLIS,
    distanceMeters = distance?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
)

internal data class Position(
    val latitude: Double,
    val longitude: Double,
    /** Horizontal accuracy in meters. */
    val accuracy: Double,
    val altitude: Double?,
    /** Meters per second. */
    val speed: Double?,
    /** Degrees clockwise from true north. */
    val heading: Double?,
    /** Milliseconds since the epoch. */
    val timestamp: Long,
)

/** What `startLocation` resolves with. */
internal enum class LocationStart(val js: String) {
    Started("started"),

    /** The user didn't allow location. */
    Denied("denied"),

    /** Location is turned off in the device settings. */
    Disabled("disabled"),

    /** Tracking can't start right now, e.g. a background start while the app isn't on screen. */
    Unavailable("unavailable"),
}

/** The workspace page that asked for tracking, and how. */
internal class LocationSession(val origin: String, val options: LocationOptions)

/** Most positions kept for a page that isn't there to take them; older ones are dropped. */
private const val MAX_PENDING = 5_000

/**
 * Location tracking for the workspace page. The platforms record positions here; the web view
 * hands them to the page, which may be away (suspended in the background, reloading, or closed),
 * so they wait here until the page has taken them.
 */
object LocationBridge {
    private val _session = MutableStateFlow<LocationSession?>(null)
    private val _pending = MutableStateFlow<List<Position>>(emptyList())
    private val deliveryRequests = MutableStateFlow(0)

    /** The origin [_pending] positions are for. Stays after tracking stops, until they're delivered. */
    private var pendingOrigin: String? = null

    /** The tracking the page asked for, or null when not tracking. */
    internal val session: StateFlow<LocationSession?> = _session.asStateFlow()

    internal val pending: StateFlow<List<Position>> = _pending.asStateFlow()

    internal fun start(origin: String, options: LocationOptions) {
        if (pendingOrigin != origin) _pending.value = emptyList()
        pendingOrigin = origin
        _session.value = LocationSession(origin, options)
    }

    /** Stops tracking. Positions the page hasn't taken yet still go to it. */
    fun stop() {
        _session.value = null
    }

    /** The origin being tracked for, if any. */
    fun trackedOrigin(): String? = _session.value?.origin

    internal fun record(position: Position) {
        if (_session.value == null) return
        _pending.value = (_pending.value + position).takeLast(MAX_PENDING)
    }

    /** The page is listening now (it called `startLocation`), so try handing it positions again. */
    internal fun requestDelivery() {
        deliveryRequests.value++
    }

    /**
     * Hands pending positions to the page of [origin] for as long as it's called. [evaluate] runs a
     * script in the page and returns whether it returned `true`; it should return false if the web
     * view is showing another site.
     */
    internal suspend fun deliverTo(origin: String, evaluate: suspend (String) -> Boolean) {
        combine(_pending, deliveryRequests) { positions, _ -> positions }.collect { positions ->
            if (positions.isEmpty() || pendingOrigin != origin) return@collect
            // Positions recorded meanwhile stay pending; the collector sees them next. (Old ones
            // may also have been dropped meanwhile, so find where the delivered ones end.)
            if (evaluate(locationDeliveryScript(positions))) {
                val current = _pending.value
                _pending.value = current.drop(current.lastIndexOf(positions.last()) + 1)
            }
        }
    }
}
