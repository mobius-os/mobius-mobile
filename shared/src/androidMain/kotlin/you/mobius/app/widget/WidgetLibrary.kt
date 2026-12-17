package you.mobius.app.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import java.io.File
import java.io.IOException
import java.util.Calendar
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Each placed copy's widget id, its script state, the view that gives and the local hour it was made
 * ([localHour]), or why the script failed.
 */
internal val SPEC = stringPreferencesKey("spec")
internal val STATE = stringPreferencesKey("state")
internal val VIEW = stringPreferencesKey("view")
internal val VIEW_HOUR = stringPreferencesKey("viewHour")
internal val ERROR = stringPreferencesKey("error")

/**
 * The version of the widget the copy last ran: saving a widget again changes it, so the copy redraws
 * with the new layouts even when the script gives the same view.
 */
internal val REVISION = intPreferencesKey("revision")
internal const val UNSUPPORTED = "unsupported"

/** How soon a failed fetch is tried again. */
internal const val RETRY_MILLIS = 15 * 60 * 1000L

/** How long one background refresh may take: alarm broadcasts get about a minute. */
private const val REFRESH_BUDGET_MILLIS = 45_000L

/**
 * The widgets workspaces made at runtime, one spec file each in the app's files (SPIKE: not yet
 * kept per account or wiped on sign-out), with its data key and latest live data where Android
 * backups don't copy them ([keyFile], [dataFile]). Any number of them; any placed copy can show any
 * of them.
 */
internal object WidgetLibrary {
    private val specs = mutableMapOf<String, WidgetSpec>()

    /** Work that outlives the page that asked for it, like a save's first fetch. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The refresh period each widget's data was last fetched in, so its copies share a fetch, and the
     * widgets whose last fetch failed ([retrying], tried again after [RETRY_MILLIS]); one fetch at a
     * time, so a copy drawn meanwhile waits for it.
     */
    private val fetched = mutableMapOf<String, String>()
    private val retrying = mutableSetOf<String>()
    private val fetching = Mutex()

    /** Changes to placed copies, one at a time, so a quick second tap doesn't undo the first. */
    private val changes = Mutex()

    private fun dir(context: Context) = File(context.filesDir, "widgets").apply { mkdirs() }

    private fun file(context: Context, id: String, extension: String) = File(dir(context), "$id.$extension")

    /** A widget's data key, where Android backups don't copy it (the app allows backup). */
    private fun keyFile(context: Context, id: String) =
        File(File(context.noBackupFilesDir, "widget-keys").apply { mkdirs() }, "$id.key")

    /** A widget's latest live data (`{ data, at }`), also out of backups. */
    private fun dataFile(context: Context, id: String) =
        File(File(context.noBackupFilesDir, "widget-data").apply { mkdirs() }, "$id.data")

    /** Whether a failed fetch is waiting to be tried again. */
    fun hasRetries(): Boolean = synchronized(retrying) { retrying.isNotEmpty() }

    fun all(context: Context): List<WidgetSpec> = dir(context).listFiles { file -> file.extension == "json" }.orEmpty()
        .mapNotNull { get(context, it.nameWithoutExtension) }
        .sortedBy { it.title.lowercase() }

    fun get(context: Context, id: String): WidgetSpec? {
        if (!isWidgetId(id)) return null
        return synchronized(specs) {
            specs[id] ?: file(context, id, "json").takeIf { it.exists() }
                ?.let { file ->
                    runCatching {
                        parseWidgetSpec(file.readText())
                    }.onFailure { Log.w(WIDGET_LOG, "$id unreadable", it) }.getOrNull()
                }
                ?.also { specs[id] = it }
        }
    }

    /** [spec]'s latest live data, if it names a source and has any. */
    private fun liveData(context: Context, spec: WidgetSpec): WidgetLiveData? {
        if (spec.data == null) return null
        return runCatching { dataFile(context, spec.id).takeIf { it.exists() }?.readText()?.let(::parseWidgetData) }
            .getOrNull()
    }

    /**
     * Saves [json] after checking it and running its script once, so a broken widget never reaches
     * the home screen. [dataKey], from the page of [origin], replaces the widget's key; without one it
     * keeps the one it has. Returns once it is saved: fetching its data and redrawing the copies
     * already showing it carry on in the background. Throws [InvalidWidgetSpec], [ScriptsUnsupported]
     * or the script's error.
     */
    suspend fun save(context: Context, json: String, dataKey: String?, origin: String): WidgetSpec {
        val spec = parseWidgetSpec(json)
        if (dataKey != null && !isWidgetDataKey(dataKey)) throw InvalidWidgetSpec("dataKey isn't a widget data key")
        // Data made for another source isn't this spec's data.
        val sameSource = get(context, spec.id)?.data == spec.data
        WidgetScripts.run(
            context,
            spec,
            null,
            null,
            if (sameSource) withContext(Dispatchers.IO) { liveData(context, spec) } else null,
        )
        fetching.withLock {
            withContext(Dispatchers.IO) {
                file(context, spec.id, "json").writeAtomically(json)
                if (!sameSource) dataFile(context, spec.id).delete()
                if (dataKey != null) {
                    val access =
                        WidgetJson.encodeToString(WidgetDataAccess.serializer(), WidgetDataAccess(origin, dataKey))
                    keyFile(context, spec.id).writeAtomically(access)
                }
            }
            synchronized(specs) { specs[spec.id] = spec }
        }
        val appContext = context.applicationContext
        scope.launch {
            fetchData(appContext, spec, force = true)
            refreshCopies(appContext) { id, _ -> id == spec.id }
            if (spec.refresh != null) WidgetAlarm.schedule(appContext)
        }
        return spec
    }

    /** Deletes the widget, its key and data; copies showing it say so and offer to choose another. */
    suspend fun remove(context: Context, id: String): Boolean {
        if (!isWidgetId(id)) return false
        // Under the fetch lock, so a fetch in flight can't write its data back afterwards.
        val deleted = fetching.withLock {
            fetched.remove(id)
            synchronized(retrying) { retrying.remove(id) }
            synchronized(specs) { specs.remove(id) }
            withContext(Dispatchers.IO) {
                keyFile(context, id).delete()
                dataFile(context, id).delete()
                file(context, id, "json").delete()
            }
        }
        refreshCopies(context) { specId, _ -> specId == id }
        return deleted
    }

    /** Makes the placed copy [glanceId] show the widget [specId], from its starting state. */
    suspend fun show(context: Context, glanceId: GlanceId, specId: String) {
        val spec = get(context, specId) ?: return
        changes.withLock { applyScript(context, glanceId, spec, null, null) }
        MobiusWidget().update(context, glanceId)
    }

    /** Runs [action] on the copy [glanceId]'s state. */
    suspend fun act(context: Context, glanceId: GlanceId, action: JsonObject) {
        changes.withLock {
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val spec = prefs[SPEC]?.let { get(context, it) } ?: return
            applyScript(context, glanceId, spec, prefs.state(), action)
        }
        MobiusWidget().update(context, glanceId)
    }

    /**
     * Before drawing: runs `view` again, with new data first, if the copy's view is from an earlier
     * refresh period ([isViewStale]).
     */
    suspend fun refreshIfStale(context: Context, glanceId: GlanceId) {
        val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
        val spec = prefs[SPEC]?.let { get(context, it) } ?: return
        if (spec.refresh != null) WidgetAlarm.schedule(context)
        if (!prefs.isStale(spec)) return
        fetchData(context, spec)
        changes.withLock {
            val current = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            if (current[SPEC] == spec.id && current.isStale(spec)) {
                applyScript(context, glanceId, spec, current.state(), null)
            }
        }
    }

    /**
     * At the alarm: redraws the copies of widgets with a `refresh` whose period ended or whose last
     * fetch failed, then sets the next alarm. Bounded, since the broadcast has about a minute; what
     * didn't fit is tried again soon.
     */
    suspend fun refreshDue(context: Context) {
        val done = withTimeoutOrNull(REFRESH_BUDGET_MILLIS) {
            refreshCopies(context) { id, prefs ->
                val spec = get(context, id)
                spec?.refresh != null && (prefs.isStale(spec) || synchronized(retrying) { id in retrying })
            }
        }
        WidgetAlarm.schedule(context, soon = done == null)
    }

    /** Whether the copy was drawn (or failed) in an earlier refresh period than now. */
    private fun Preferences.isStale(spec: WidgetSpec) =
        (this[VIEW] != null || this[ERROR] != null) && isViewStale(spec.refresh, this[VIEW_HOUR], localHour())

    /**
     * Redraws the copies whose widget [which] picks, keeping their state if the script still takes it;
     * widgets with data fetch it first.
     */
    private suspend fun refreshCopies(context: Context, which: (String, Preferences) -> Boolean) {
        val manager = GlanceAppWidgetManager(context)
        for (glanceId in manager.getGlanceIds(MobiusWidget::class.java)) {
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val specId = prefs[SPEC]?.takeIf { which(it, prefs) } ?: continue
            get(context, specId)?.let { spec ->
                fetchData(context, spec)
                changes.withLock {
                    // Read again: a tap or a new pick may have landed during the fetch.
                    val current = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
                    if (current[SPEC] == spec.id) {
                        val kept = current.state()?.let { applyScript(context, glanceId, spec, it, null) }
                        if (kept == null || kept[ERROR] != null) applyScript(context, glanceId, spec, null, null)
                    }
                }
            }
            MobiusWidget().update(context, glanceId)
        }
    }

    /**
     * Fetches [spec]'s live data and keeps it, at most once a refresh period unless [force]d. Without
     * a key, or when the fetch fails, its copies keep the last data; a failed fetch is tried again
     * after [RETRY_MILLIS], a refused one next period.
     */
    private suspend fun fetchData(context: Context, spec: WidgetSpec, force: Boolean = false) {
        if (spec.data == null) return
        fetching.withLock {
            // Removed meanwhile.
            if (get(context, spec.id) == null) return
            val period = refreshPeriod(spec.refresh, localHour())
            if (!force && fetched[spec.id] == period) return
            val access = withContext(Dispatchers.IO) {
                runCatching {
                    keyFile(context, spec.id).takeIf { it.exists() }
                        ?.let { WidgetJson.decodeFromString(WidgetDataAccess.serializer(), it.readText()) }
                }.getOrNull()
            }
            val result = access?.let { fetchWidgetData(it, spec.id) } ?: DataFetch.Refused
            if (result is DataFetch.Got) {
                val text = result.live.toJson().toString()
                withContext(Dispatchers.IO) { dataFile(context, spec.id).writeAtomically(text) }
            }
            if (result is DataFetch.Failed) {
                synchronized(retrying) { retrying.add(spec.id) }
            } else {
                fetched[spec.id] = period
                synchronized(retrying) { retrying.remove(spec.id) }
            }
        }
    }

    private fun Preferences.state(): JsonObject? = this[STATE]?.let { WidgetJson.parseToJsonElement(it).jsonObject }

    /** Runs the script and keeps what it gave, or why it failed, for the copy to draw; returns that. */
    private suspend fun applyScript(
        context: Context,
        glanceId: GlanceId,
        spec: WidgetSpec,
        state: JsonObject?,
        action: JsonObject?,
    ): Preferences {
        val outcome = try {
            val live = withContext(Dispatchers.IO) { liveData(context, spec) }
            Result.success(WidgetScripts.run(context, spec, state, action, live))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(WIDGET_LOG, "${spec.id} script failed", e)
            Result.failure(e)
        }
        return updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
            prefs.toMutablePreferences().apply {
                this[SPEC] = spec.id
                this[REVISION] = spec.hashCode()
                outcome.onSuccess {
                    this[STATE] = it.state.toString()
                    this[VIEW] = it.view.toString()
                    this[VIEW_HOUR] = localHour()
                    remove(ERROR)
                }.onFailure {
                    // Tried again next period, as a stale view is.
                    this[VIEW_HOUR] = localHour()
                    this[ERROR] =
                        if (it is ScriptsUnsupported) UNSUPPORTED else it.message ?: it::class.simpleName.orEmpty()
                }
            }
        }
    }
}

/** Writes [text] whole or not at all. */
private fun File.writeAtomically(text: String) {
    val temp = File("$path.tmp").apply { writeText(text) }
    if (!temp.renameTo(this)) throw IOException("Couldn't write $name")
}

/**
 * Refreshes the copies of widgets with a `refresh` when the soonest period ends: the next hour if
 * one is `hourly`, else the next day; sooner ([RETRY_MILLIS]) when a fetch failed or [soon]. It is
 * inexact and doesn't wake the phone (no exact-alarm permission is needed): it fires the next time
 * the phone is awake.
 */
internal object WidgetAlarm {
    suspend fun schedule(context: Context, soon: Boolean = false) {
        val refreshes = mutableSetOf<String>()
        for (glanceId in GlanceAppWidgetManager(context).getGlanceIds(MobiusWidget::class.java)) {
            val specId = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)[SPEC] ?: continue
            WidgetLibrary.get(context, specId)?.refresh?.let(refreshes::add)
        }
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, WidgetRefreshReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarms = context.getSystemService(AlarmManager::class.java)
        val next = Calendar.getInstance()
        when {
            HOURLY in refreshes -> next.add(Calendar.HOUR_OF_DAY, 1)

            DAILY in refreshes -> {
                next.add(Calendar.DAY_OF_YEAR, 1)
                next.set(Calendar.HOUR_OF_DAY, 0)
            }

            else -> {
                alarms.cancel(intent)
                return
            }
        }
        next.set(Calendar.MINUTE, 0)
        next.set(Calendar.SECOND, 5)
        val retry = System.currentTimeMillis() + RETRY_MILLIS
        val at = if (soon || WidgetLibrary.hasRetries()) minOf(next.timeInMillis, retry) else next.timeInMillis
        alarms.set(AlarmManager.RTC, at, intent)
    }
}

class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = finishAsync(context) { WidgetLibrary.refreshDue(it) }
}

/** Runs [work] with the app's context after [BroadcastReceiver.onReceive] returns, keeping the broadcast open. */
internal fun BroadcastReceiver.finishAsync(context: Context, work: suspend (Context) -> Unit) {
    val pending = goAsync()
    val appContext = context.applicationContext
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
        try {
            work(appContext)
        } finally {
            pending.finish()
        }
    }
}
