package you.mobius.app.widget

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The format a widget spec says it is in, its `spec` field. */
const val WIDGET_FORMAT = "mobius-widget/1"

/**
 * A home-screen widget described as data, made at runtime by a workspace's agent (SPIKE), in the
 * [WIDGET_FORMAT] format:
 *
 * - `layouts`: a layout for each size it supports (`small`, `medium`, `large`); a placed widget uses
 *   the largest one that fits.
 * - `script`: plain JS with `init(ctx)` → state (optional; else `state`, else `{}`),
 *   `reduce(state, action, ctx)` → state for a button's `action` (`{ name, args }`), and
 *   `view(state, ctx)` → the values layouts bind to with `{{path}}`. `ctx` is
 *   `{ today, now, data, dataAt }`: the local date as `YYYY-MM-DD`, the time in ms, and the
 *   widget's latest live data and when the workspace made it (ms), both null before the first.
 *   No network, timers or storage.
 * - `data`: `{ source, params }`, live data the workspace makes for the widget (e.g.
 *   `agent-usage`). The app fetches it when the widget is saved with a key and at each `refresh`,
 *   and keeps the last while offline.
 * - `refresh`: `daily` runs `view` again after midnight, `hourly` every hour; widgets with `data`
 *   fetch it first.
 * - Sizes (padding, gap): `xs`, `sm`, `md`, `lg`, `xl` or dp. Colors: `accent`, `onAccent`,
 *   `text`, `muted`, `surface`, `surfaceVariant`, `background`, or `#RRGGBB`.
 */
@Serializable
data class WidgetSpec(
    val spec: String,
    val id: String,
    val title: String,
    val description: String = "",
    val refresh: String? = null,
    val data: WidgetDataSource? = null,
    val theme: WidgetTheme = WidgetTheme(),
    val state: JsonObject? = null,
    val script: String = "",
    /** Keyed by [WidgetSize.key]. */
    val layouts: Map<String, WidgetNode>,
) {
    val sizes: List<WidgetSize> get() = WidgetSize.entries.filter { it.key in layouts }

    /** The layout for [size], or for the largest smaller size it has; null if it has none that fit. */
    fun layoutFor(size: WidgetSize): WidgetNode? =
        WidgetSize.entries.filter { it <= size }.asReversed().firstNotNullOfOrNull { layouts[it.key] }
}

/** Widget sizes, smallest first: small is about 2×2 cells, medium 4×2, large 4×4. */
enum class WidgetSize(val key: String) {
    Small("small"),
    Medium("medium"),
    Large("large"),
    ;

    companion object {
        /** The size class of a widget of [widthDp] × [heightDp]. */
        fun of(widthDp: Float, heightDp: Float): WidgetSize = when {
            widthDp >= 250 && heightDp >= 250 -> Large
            widthDp >= 250 -> Medium
            else -> Small
        }
    }
}

/** Where a widget's live data comes from: a [source] the workspace knows, with its [params]. */
@Serializable
data class WidgetDataSource(val source: String, val params: JsonObject? = null)

@Serializable
data class WidgetTheme(val accent: String? = null, val background: String? = null, val text: String? = null)

/**
 * A layout node; its `type` names the kind. Strings may hold `{{path}}` bindings; `fill` takes the
 * free room along the parent row or column; `if` ([condition]) leaves the node out unless its value
 * is truthy ([WidgetScope.shows]). Give `if` one `{{binding}}`: text around or between bindings
 * makes a string, which counts as true unless it is empty.
 */
@Serializable
sealed interface WidgetNode {
    val fill: Boolean
    val condition: String?

    /**
     * Children stacked; with [each] (a binding to an array) instead, [template] once per value, with
     * `item` and `index` bound. [align] places them across (`start`, `center`, `end`), [justify] along.
     */
    @Serializable
    @SerialName("column")
    data class Column(
        val children: List<WidgetNode> = emptyList(),
        val each: String? = null,
        val template: WidgetNode? = null,
        val padding: JsonPrimitive? = null,
        val gap: JsonPrimitive? = null,
        val align: String = "start",
        val justify: String = "start",
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    @Serializable
    @SerialName("row")
    data class Row(
        val children: List<WidgetNode> = emptyList(),
        val each: String? = null,
        val template: WidgetNode? = null,
        val padding: JsonPrimitive? = null,
        val gap: JsonPrimitive? = null,
        val align: String = "start",
        val justify: String = "start",
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /**
     * [children] drawn on top of each other, all at [align]: `topStart`, `top`, `topEnd`, `start`,
     * `center`, `end`, `bottomStart`, `bottom` or `bottomEnd`.
     */
    @Serializable
    @SerialName("box")
    data class Box(
        val children: List<WidgetNode> = emptyList(),
        val padding: JsonPrimitive? = null,
        val align: String = "center",
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /**
     * The time to ([direction] `down`) or since (`up`) [target], in ms since 1970 or a binding to it,
     * counting by itself between updates. [align]: `start`, `center` or `end`.
     */
    @Serializable
    @SerialName("timer")
    data class Timer(
        val target: JsonPrimitive,
        val direction: String = "down",
        val style: String = "title",
        val color: String? = null,
        val align: String = "start",
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    @Serializable
    @SerialName("spacer")
    data class Spacer(
        val size: JsonPrimitive? = null,
        override val fill: Boolean = size == null,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /** [style]: `display`, `title`, `label`, `body`, `caption` or `mono`. */
    @Serializable
    @SerialName("text")
    data class Text(
        val text: String,
        val style: String = "body",
        val color: String? = null,
        val maxLines: Int = 2,
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /** [style]: `filled` (default), `cell` (a big centered label, for grid cells) or `plain`. */
    @Serializable
    @SerialName("button")
    data class Button(
        val label: String,
        val style: String = "filled",
        val color: String? = null,
        val textColor: String? = null,
        val shape: String = "rounded",
        val action: WidgetAction? = null,
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /**
     * [cell] once for each value of [cells], with `cell` (also `item`) and `index` bound. [cells] is
     * an array of rows (arrays), or a flat array laid out [columns] to a row.
     */
    @Serializable
    @SerialName("grid")
    data class Grid(
        val cells: String,
        val cell: WidgetNode,
        val columns: Int = 2,
        val gap: JsonPrimitive? = null,
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode

    /** [value] from 0 to 1. [kind]: `linear` or `circular`. */
    @Serializable
    @SerialName("progress")
    data class Progress(
        val value: String,
        val kind: String = "linear",
        val color: String? = null,
        override val fill: Boolean = false,
        @SerialName("if") override val condition: String? = null,
    ) : WidgetNode
}

/** Runs `reduce(state, { name, args }, ctx)`; [args] values may be bindings. */
@Serializable
data class WidgetAction(val name: String, val args: Map<String, String> = emptyMap())

internal val WidgetJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** Why a spec was refused; the workspace shows it, so its agent can fix the spec. */
class InvalidWidgetSpec(message: String) : Exception(message)

private val ID = Regex("[a-z0-9][a-z0-9-]{0,63}")
private const val MAX_SPEC_CHARS = 256 * 1024

/** Whether [id] can be a widget's id, and so a file name. */
fun isWidgetId(id: String): Boolean = ID.matches(id)

/** Parses and checks a spec from a workspace; throws [InvalidWidgetSpec]. */
fun parseWidgetSpec(json: String): WidgetSpec {
    if (json.length > MAX_SPEC_CHARS) throw InvalidWidgetSpec("The spec is larger than 256 KB")
    val spec = try {
        WidgetJson.decodeFromString<WidgetSpec>(json)
    } catch (e: IllegalArgumentException) {
        // Also SerializationException, for JSON that isn't a spec.
        throw InvalidWidgetSpec(e.message?.lineSequence()?.firstOrNull() ?: "Not a widget spec")
    }
    if (spec.spec != WIDGET_FORMAT) throw InvalidWidgetSpec("spec must be \"$WIDGET_FORMAT\", not \"${spec.spec}\"")
    if (!isWidgetId(spec.id)) throw InvalidWidgetSpec("id must be 1-64 of a-z, 0-9 and -")
    if (spec.title.isBlank()) throw InvalidWidgetSpec("title is empty")
    if (spec.sizes.isEmpty()) throw InvalidWidgetSpec("layouts needs small, medium or large")
    return spec
}

/** [value] in dp: a size token (`xs`…`xl`) or a number. */
fun widgetDp(value: JsonPrimitive?): Int = when (value?.contentOrNull) {
    null -> 0
    "xs" -> 4
    "sm" -> 8
    "md" -> 12
    "lg" -> 16
    "xl" -> 24
    else -> value.intOrNull ?: value.doubleOrNull?.toInt() ?: 0
}

private val BINDING = Regex("""\{\{\s*([A-Za-z0-9_.]+)\s*\}\}""")

/** The values bindings are resolved against: the view, plus the current item in a repeat or grid. */
class WidgetScope(private val values: JsonObject) {
    /** [names] (`item`, or `cell` and `item`) bound to [item], and `index` to [index]. */
    fun with(item: JsonElement, index: Int, vararg names: String): WidgetScope =
        WidgetScope(JsonObject(values + names.associateWith { item } + ("index" to JsonPrimitive(index))))

    /** [template] with each binding replaced by its value's text. */
    fun text(template: String): String = BINDING.replace(template) { match -> lookup(match.groupValues[1]).asText() }

    /** The value of [template] when it is a single binding, so arrays and numbers keep their type. */
    fun value(template: String): JsonElement {
        val whole = BINDING.matchEntire(template.trim()) ?: return JsonPrimitive(template)
        return lookup(whole.groupValues[1])
    }

    fun number(template: String): Double? = (value(template) as? JsonPrimitive)?.let {
        it.doubleOrNull
            ?: it.contentOrNull?.toDoubleOrNull()
    }

    fun flag(template: String): Boolean = (value(template) as? JsonPrimitive)?.booleanOrNull == true

    /** Whether [node] is drawn: it has no `if`, or its value isn't false, null, missing, 0, "" or NaN. */
    fun shows(node: WidgetNode): Boolean {
        val template = node.condition ?: return true
        val value = if (BINDING.matchEntire(template.trim()) != null) value(template) else JsonPrimitive(text(template))
        return when {
            value is JsonNull -> false
            value !is JsonPrimitive -> true
            value.isString -> value.content.isNotEmpty()
            else -> value.booleanOrNull ?: value.doubleOrNull?.let { it != 0.0 && !it.isNaN() } ?: true
        }
    }

    fun action(action: WidgetAction): JsonObject = buildJsonObject {
        put("name", action.name)
        put("args", JsonObject(action.args.mapValues { (_, template) -> value(template) }))
    }

    private fun lookup(path: String): JsonElement = path.split('.').fold<String, JsonElement>(values) { at, key ->
        when (at) {
            is JsonObject -> at[key] ?: JsonNull
            is JsonArray -> key.toIntOrNull()?.let { at.getOrNull(it) } ?: JsonNull
            else -> JsonNull
        }
    }

    private fun JsonElement.asText(): String = when (this) {
        is JsonNull -> ""
        is JsonPrimitive -> contentOrNull.orEmpty()
        else -> toString()
    }
}

/** What a run of the script gives: the new state and the values the layout binds to. */
@Serializable
data class ReducerResult(val state: JsonObject, val view: JsonObject)

/**
 * What the script gets as `ctx`: the local date (`YYYY-MM-DD`), the time in ms, and the widget's
 * latest live [data] and when it was made ([dataAt], ms), or null for none yet.
 */
data class WidgetContext(
    val today: String,
    val now: Long,
    val data: JsonElement? = null,
    val dataAt: Long? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("today", today)
        put("now", now)
        put("data", data ?: JsonNull)
        put("dataAt", dataAt)
    }
}

/** A widget's live data, as the workspace gives it and the app keeps it: [data] and when it was made, in ms. */
data class WidgetLiveData(val data: JsonElement, val at: Long) {
    fun toJson(): JsonObject = buildJsonObject {
        put("data", data)
        put("at", at)
    }
}

/** The most bytes of JSON a widget's live data may have; more is ignored. */
const val MAX_WIDGET_DATA_BYTES = 16 * 1024

/** `{ "data": …, "at": ms }`, or null if [json] isn't that or its data is too large. */
fun parseWidgetData(json: String): WidgetLiveData? {
    val response = runCatching { WidgetJson.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
    val data = response["data"] ?: return null
    val at = (response["at"] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() } ?: return null
    if (data.toString().encodeToByteArray().size > MAX_WIDGET_DATA_BYTES) return null
    return WidgetLiveData(data, at)
}

const val DAILY = "daily"
const val HOURLY = "hourly"

/** The refresh period a widget refreshed [refresh] is in at the local [hour] (`YYYY-MM-DDTHH`). */
fun refreshPeriod(refresh: String?, hour: String): String = if (refresh == HOURLY) hour else hour.substringBefore('T')

/**
 * Whether a view made at the local hour [viewHour] (`YYYY-MM-DDTHH`, null for none) is out of date
 * at [nowHour]: for `hourly` widgets when the hour changed, for the others when the day did.
 */
fun isViewStale(refresh: String?, viewHour: String?, nowHour: String): Boolean =
    viewHour == null || refreshPeriod(refresh, viewHour) != refreshPeriod(refresh, nowHour)

/**
 * A JS program that runs [script] and evaluates to the [ReducerResult] as JSON: from [state], or
 * from `init(ctx)` (else the spec's `state`, else `{}`) when it's null; then `reduce` with [action],
 * if any; then `view`. A script without `view` shows its state.
 */
fun reducerProgram(spec: WidgetSpec, state: JsonObject?, action: JsonObject?, context: WidgetContext): String =
    """
    ${spec.script}
    ;JSON.stringify((() => {
      const ctx = ${context.toJson()};
      let state = ${state ?: "null"};
      if (state === null) state = typeof init === "function" ? init(ctx) : ${spec.state ?: "{}"};
      ${if (action == null) "" else "if (typeof reduce === \"function\") state = reduce(state, $action, ctx);"}
      return { state, view: typeof view === "function" ? view(state, ctx) : state };
    })())
    """.trimIndent()

fun parseReducerResult(json: String): ReducerResult = WidgetJson.decodeFromString(json)
