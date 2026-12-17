package you.mobius.app.widgets

import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What became of a spec the page asked to save. */
internal sealed interface SaveResult {
    /** Saved; [redraw] are the placed widgets showing it, which now show the new version. */
    data class Saved(val redraw: List<Int>) : SaveResult

    /** The runtime refused it; [problems] are its reasons. */
    data class Invalid(val problems: List<WidgetProblem>) : SaveResult

    /** It isn't a JSON object, or is too large to be a spec. */
    data object NotASpec : SaveResult
}

/**
 * Runs the widgets: saves specs, binds placed widgets to them, and runs one step of a widget's
 * script per tap. Every change goes through [turns], so taps are taken one turn at a time, in
 * order, and a save can't interleave with a tap.
 *
 * Each turn makes the tree for every size class (a launcher may show any of them, and on
 * Android 12 and later it picks one itself as the widget is resized): the tapped size runs the
 * action, then the other sizes only view the new state. A failed view keeps the size's last good
 * tree, as the runtime asks of hosts.
 */
internal class WidgetHost(
    private val store: WidgetStore,
    private val engine: WidgetEngine,
    private val platform: String,
    private val now: () -> Long,
    /** The phone's time zone at a time, in minutes east of UTC. */
    private val tzOffset: (Long) -> Int,
    private val seed: () -> Int = { Random.nextInt(Int.MAX_VALUE) },
) {
    private val turns = Mutex()

    /** Saves [specJson] from the page at [origin], replacing a spec with the same id. */
    suspend fun save(specJson: String, origin: String): SaveResult = turns.withLock {
        if (specJson.length > WidgetLimits.SPEC_BYTES * 2) return@withLock SaveResult.NotASpec
        val spec = try {
            Json.parseToJsonElement(specJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return@withLock SaveResult.NotASpec
        val plain = spec.toString()
        val problems = engine.check(plain)
        if (problems.isNotEmpty()) return@withLock SaveResult.Invalid(problems)
        // check passed, so these are there and well formed.
        val id = spec.text("id") ?: return@withLock SaveResult.NotASpec
        val saved = SavedSpec(
            id = id,
            title = spec.text("title").orEmpty(),
            specJson = plain,
            origin = origin,
            savedAt = now(),
            revision = (store.spec(id)?.revision ?: 0) + 1,
            refresh = spec.text("refresh") ?: "none",
            open = spec.text("open"),
            accent = (spec["theme"] as? JsonObject)?.text("accent"),
        )
        store.putSpec(saved)
        // Placed copies keep their state and draw with the new version.
        val placed = store.instances().filter { it.specId == id }
        placed.forEach { render(it.copy(removed = false), saved, null) }
        SaveResult.Saved(placed.map { it.appWidgetId })
    }

    /** The saved specs, for `widgets.list`. */
    fun specs(): List<SavedSpec> = store.specs()

    /** Forgets spec [id]; the returned placed widgets that showed it now say it was removed. */
    suspend fun remove(id: String): List<Int> = turns.withLock {
        store.removeSpec(id)
        store.instances().filter { it.specId == id && !it.removed }.map {
            store.putInstance(it.copy(removed = true))
            it.appWidgetId
        }
    }

    /**
     * Makes [appWidgetId] show spec [specId] from a fresh state, or the Möbius shortcut for null
     * (also when the spec isn't saved any more). With [keepIfSame], a widget already showing
     * [specId] keeps its state.
     */
    suspend fun bind(appWidgetId: Int, specId: String?, keepIfSame: Boolean = false) = turns.withLock {
        if (specId != null && store.pendingPin()?.specId == specId) store.putPendingPin(null)
        if (keepIfSame && specId != null && store.instance(appWidgetId)?.specId == specId) return@withLock
        bindLocked(appWidgetId, specId)
    }

    /** The page asked the launcher to place spec [specId]. */
    suspend fun notePin(specId: String) = turns.withLock { store.putPendingPin(PendingPin(specId, now())) }

    /**
     * For a widget whose configuration screen opened: true if it was placed from the page (it
     * already shows a spec, or the page asked to place one in the last minutes, which it now
     * shows), so the screen needn't ask. Some launchers open that screen for placed widgets too,
     * before or after the system says which spec it was placed for.
     */
    suspend fun claimPendingPin(appWidgetId: Int): Boolean = turns.withLock {
        if (store.instance(appWidgetId)?.specId != null) return@withLock true
        val pin = store.pendingPin() ?: return@withLock false
        store.putPendingPin(null)
        if (now() - pin.at !in 0..PENDING_PIN_MILLIS || store.spec(pin.specId) == null) return@withLock false
        bindLocked(appWidgetId, pin.specId)
        true
    }

    private suspend fun bindLocked(appWidgetId: Int, specId: String?) {
        val spec = specId?.let(store::spec)
        val instance = WidgetInstance(appWidgetId, spec?.id)
        if (spec == null) store.putInstance(instance) else render(instance, spec, null)
    }

    /** Runs [actionJson] (`{name, args}`), tapped on [appWidgetId] drawn at [size]. */
    suspend fun tap(appWidgetId: Int, size: WidgetSize, actionJson: String) = turns.withLock {
        val instance = store.instance(appWidgetId) ?: return@withLock
        if (instance.removed) return@withLock
        val spec = instance.specId?.let(store::spec) ?: return@withLock
        render(instance, spec, size to actionJson)
    }

    /**
     * Makes [appWidgetId]'s trees again if it has none yet, or if its spec's `refresh` hour or day
     * has passed since they were made. True if it made them.
     */
    suspend fun refreshIfStale(appWidgetId: Int): Boolean = turns.withLock {
        val instance = store.instance(appWidgetId) ?: return@withLock false
        if (instance.removed) return@withLock false
        val spec = instance.specId?.let(store::spec) ?: return@withLock false
        val time = now()
        val stale = instance.trees.isEmpty() && instance.errors.isEmpty() ||
            isStale(spec.refresh, instance.lastViewAt, instance.lastTzOffset, time, tzOffset(time))
        if (stale) render(instance, spec, null)
        stale
    }

    /** The widget was taken off the home screen. */
    suspend fun forget(appWidgetId: Int) = turns.withLock { store.removeInstance(appWidgetId) }

    private suspend fun render(instance: WidgetInstance, spec: SavedSpec, action: Pair<WidgetSize, String>?) {
        val time = now()
        val offset = tzOffset(time)
        var state = instance.stateJson
        val trees = instance.trees.toMutableMap()
        val errors = instance.errors.toMutableMap()
        val order = action?.let { (tapped, _) -> listOf(tapped) + (WidgetSize.entries - tapped) } ?: WidgetSize.entries
        order.forEach { size ->
            val ctx = StepContext(time, offset, size, seed(), platform)
            val actionJson = action?.takeIf { it.first == size }?.second
            val out = engine.step(spec.specJson, state, actionJson, ctx)
            // The first step of a new widget runs init; the other sizes view that same state.
            out.stateJson?.let { state = it }
            out.treeJson?.let { trees[size.key] = it }
            val problem = out.errors.firstOrNull()
            if (problem != null) errors[size.key] = problem else errors.remove(size.key)
        }
        store.putInstance(
            instance.copy(
                stateJson = state,
                trees = trees,
                errors = errors,
                lastViewAt = time,
                lastTzOffset = offset,
            ),
        )
    }
}

/**
 * Whether trees made at [last] (with the phone [lastOffset] minutes east of UTC then) are out of
 * date at [now] for a spec's [refresh]: `hourly` once the local hour changed, `daily` the day.
 */
internal fun isStale(refresh: String, last: Long, lastOffset: Int, now: Long, offset: Int): Boolean {
    val period = when (refresh) {
        "hourly" -> HOUR_MILLIS
        "daily" -> DAY_MILLIS
        else -> return false
    }
    val before = (last + lastOffset * MINUTE_MILLIS).floorDiv(period)
    val after = (now + offset * MINUTE_MILLIS).floorDiv(period)
    return before != after
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private const val MINUTE_MILLIS = 60_000L

/** How long a placement the page asked for may wait for the launcher. */
private const val PENDING_PIN_MILLIS = 2 * MINUTE_MILLIS
private const val HOUR_MILLIS = 60 * MINUTE_MILLIS
private const val DAY_MILLIS = 24 * HOUR_MILLIS
