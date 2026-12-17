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
import java.util.Calendar
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Each placed copy's widget id, its script state, the view that gives and the day it was made
 * (`ctx.today`), or why the script failed.
 */
internal val SPEC = stringPreferencesKey("spec")
internal val STATE = stringPreferencesKey("state")
internal val VIEW = stringPreferencesKey("view")
internal val VIEW_DAY = stringPreferencesKey("viewDay")
internal val ERROR = stringPreferencesKey("error")

/**
 * The version of the widget the copy last ran: saving a widget again changes it, so the copy redraws
 * with the new layouts even when the script gives the same view.
 */
internal val REVISION = intPreferencesKey("revision")
internal const val UNSUPPORTED = "unsupported"

/**
 * The widgets workspaces made at runtime, one spec file each in the app's files (SPIKE: not yet
 * kept per account or wiped on sign-out). Any number of them; any placed copy can show any of them.
 */
internal object WidgetLibrary {
    private val specs = mutableMapOf<String, WidgetSpec>()

    /** Changes to placed copies, one at a time, so a quick second tap doesn't undo the first. */
    private val changes = Mutex()

    private fun dir(context: Context) = File(context.filesDir, "widgets").apply { mkdirs() }

    fun all(context: Context): List<WidgetSpec> = dir(context).listFiles { file -> file.extension == "json" }.orEmpty()
        .mapNotNull { get(context, it.nameWithoutExtension) }
        .sortedBy { it.title.lowercase() }

    fun get(context: Context, id: String): WidgetSpec? = synchronized(specs) {
        specs[id] ?: File(dir(context), "$id.json").takeIf { it.exists() }
            ?.let { file ->
                runCatching {
                    parseWidgetSpec(file.readText())
                }.onFailure { Log.w(WIDGET_LOG, "$id unreadable", it) }.getOrNull()
            }
            ?.also { specs[id] = it }
    }

    /**
     * Saves [json] after checking it and running its script once, so a broken widget never reaches
     * the home screen; copies already showing it redraw. Throws [InvalidWidgetSpec],
     * [ScriptsUnsupported] or the script's error.
     */
    suspend fun save(context: Context, json: String): WidgetSpec {
        val spec = parseWidgetSpec(json)
        WidgetScripts.run(context, spec, null, null)
        withContext(Dispatchers.IO) {
            val file = File(dir(context), "${spec.id}.json")
            val temp = File(file.path + ".tmp").apply { writeText(json) }
            temp.renameTo(file)
        }
        synchronized(specs) { specs[spec.id] = spec }
        refreshCopies(context) { it == spec.id }
        return spec
    }

    /** Deletes the widget; copies showing it say so and offer to choose another. */
    suspend fun remove(context: Context, id: String): Boolean {
        val deleted = withContext(Dispatchers.IO) { File(dir(context), "$id.json").delete() }
        synchronized(specs) { specs.remove(id) }
        refreshCopies(context) { it == id }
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

    /** Before drawing: runs `view` again if the copy's view is from another day (`ctx.today`). */
    suspend fun refreshIfStale(context: Context, glanceId: GlanceId) {
        changes.withLock {
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val spec = prefs[SPEC]?.let { get(context, it) } ?: return
            if (spec.refresh == DAILY) Midnight.schedule(context)
            if (prefs[VIEW] == null || prefs[VIEW_DAY] == widgetContext().today) return
            applyScript(context, glanceId, spec, prefs.state(), null)
        }
    }

    /** Redraws the copies of daily widgets for the new day. */
    suspend fun refreshDaily(context: Context) = refreshCopies(context) { id -> get(context, id)?.refresh == DAILY }

    /** Redraws the copies whose widget [which] picks, keeping their state if the script still takes it. */
    private suspend fun refreshCopies(context: Context, which: (String) -> Boolean) {
        val manager = GlanceAppWidgetManager(context)
        for (glanceId in manager.getGlanceIds(MobiusWidget::class.java)) {
            val prefs = getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
            val specId = prefs[SPEC]?.takeIf(which) ?: continue
            get(context, specId)?.let { spec ->
                changes.withLock {
                    val kept = prefs.state()?.let { applyScript(context, glanceId, spec, it, null) }
                    if (kept == null || kept[ERROR] != null) applyScript(context, glanceId, spec, null, null)
                }
            }
            MobiusWidget().update(context, glanceId)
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
            Result.success(WidgetScripts.run(context, spec, state, action))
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
                    this[VIEW_DAY] = widgetContext().today
                    remove(ERROR)
                }.onFailure {
                    this[ERROR] =
                        if (it is ScriptsUnsupported) UNSUPPORTED else it.message ?: it::class.simpleName.orEmpty()
                }
            }
        }
    }
}

private const val DAILY = "daily"

/** Wakes the daily widgets after midnight (inexact, so no exact-alarm permission is needed). */
internal object Midnight {
    fun schedule(context: Context) {
        val next = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 5)
        }
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, WidgetMidnightReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, next.timeInMillis, intent)
    }
}

class WidgetMidnightReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = finishAsync(context) { WidgetLibrary.refreshDaily(it) }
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
