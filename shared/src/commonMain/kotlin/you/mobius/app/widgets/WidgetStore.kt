package you.mobius.app.widgets

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import you.mobius.app.KeyValueStore

/** A widget spec saved from a workspace page (`MobiusNative.widgets.save`). */
@Serializable
internal data class SavedSpec(
    val id: String,
    val title: String,
    /** The spec, as plain JSON. */
    val specJson: String,
    /** The workspace page it came from, such as `https://name.mobius.you`; `open` paths go there. */
    val origin: String,
    val savedAt: Long,
    /** 1 for the first save of this id on this phone, then one more for every save. */
    val revision: Int,
    /** `none`, `hourly` or `daily`: redraw without a tap when the hour or day changes. */
    val refresh: String = "none",
    /** The path a tap on the widget's background opens, if the spec has `open`. */
    val open: String? = null,
    /** The spec's `theme.accent`, as `#RRGGBB`. */
    val accent: String? = null,
)

/** One widget on the home screen ([appWidgetId] is the launcher's id for it). */
@Serializable
internal data class WidgetInstance(
    val appWidgetId: Int,
    /** The saved spec it shows; null for the Möbius shortcut, which opens the app. */
    val specId: String? = null,
    /** The script's state, as JSON; null until the first step runs init. */
    val stateJson: String? = null,
    /** The last good render tree for each size class ([WidgetSize.key]), as JSON. */
    val trees: Map<String, String> = emptyMap(),
    /** The last call's first problem for each size class, if it had one. */
    val errors: Map<String, WidgetProblem> = emptyMap(),
    /** When the trees were last made, and the phone's time zone then, for `refresh`. */
    val lastViewAt: Long = 0,
    val lastTzOffset: Int = 0,
    /** The spec was removed from the phone (`widgets.remove`): the widget says so. */
    val removed: Boolean = false,
)

/** A placement the page asked for ([WidgetHost.notePin]) that no widget took yet. */
@Serializable
internal data class PendingPin(val specId: String, val at: Long)

/**
 * Saved widget specs and the widgets placed on the home screen, in their own [KeyValueStore]
 * (SharedPreferences file `mobius_widgets` on Android). Unreadable entries count as missing.
 */
internal class WidgetStore(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _changes = MutableStateFlow(0)

    /** Goes up on every change, so a widget on screen can draw again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun specs(): List<SavedSpec> = ids(SPECS_KEY).mapNotNull(::spec)

    fun spec(id: String): SavedSpec? = read(SPEC_PREFIX + id, SavedSpec.serializer())

    fun putSpec(spec: SavedSpec) {
        store.putString(SPEC_PREFIX + spec.id, json.encodeToString(SavedSpec.serializer(), spec))
        addId(SPECS_KEY, spec.id)
        changed()
    }

    fun removeSpec(id: String) {
        store.remove(SPEC_PREFIX + id)
        removeId(SPECS_KEY, id)
        changed()
    }

    fun instances(): List<WidgetInstance> = ids(INSTANCES_KEY).mapNotNull { it.toIntOrNull()?.let(::instance) }

    fun instance(appWidgetId: Int): WidgetInstance? = read(INSTANCE_PREFIX + appWidgetId, WidgetInstance.serializer())

    fun putInstance(instance: WidgetInstance) {
        store.putString(
            INSTANCE_PREFIX + instance.appWidgetId,
            json.encodeToString(WidgetInstance.serializer(), instance),
        )
        addId(INSTANCES_KEY, instance.appWidgetId.toString())
        changed()
    }

    fun removeInstance(appWidgetId: Int) {
        store.remove(INSTANCE_PREFIX + appWidgetId)
        removeId(INSTANCES_KEY, appWidgetId.toString())
        changed()
    }

    /** The spec the page last asked the launcher to place, and when; see [WidgetHost.claimPendingPin]. */
    fun pendingPin(): PendingPin? = read(PENDING_PIN_KEY, PendingPin.serializer())

    fun putPendingPin(pin: PendingPin?) {
        if (pin == null) {
            store.remove(PENDING_PIN_KEY)
        } else {
            store.putString(PENDING_PIN_KEY, json.encodeToString(PendingPin.serializer(), pin))
        }
    }

    private fun <T> read(key: String, serializer: KSerializer<T>): T? = store.getString(key)?.let {
        try {
            json.decodeFromString(serializer, it)
        } catch (_: Exception) {
            null
        }
    }

    private fun ids(key: String): List<String> = store.getString(key)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()

    private fun addId(key: String, id: String) {
        val ids = ids(key)
        if (id !in ids) store.putString(key, (ids + id).joinToString(" "))
    }

    private fun removeId(key: String, id: String) {
        val ids = ids(key)
        if (id in ids) store.putString(key, (ids - id).joinToString(" "))
    }

    private fun changed() {
        _changes.update { it + 1 }
    }

    private companion object {
        // Spec ids are lowercase letters, digits and dashes (the runtime's ID), so never a space.
        const val SPECS_KEY = "widgets.specs"
        const val SPEC_PREFIX = "widgets.spec."
        const val INSTANCES_KEY = "widgets.instances"
        const val INSTANCE_PREFIX = "widgets.instance."
        const val PENDING_PIN_KEY = "widgets.pendingPin"
    }
}
