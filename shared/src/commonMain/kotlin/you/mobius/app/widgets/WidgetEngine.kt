package you.mobius.app.widgets

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The runtime's file in the app's resources (`Res.readBytes`): a copy of the platform's. */
internal const val WIDGET_RUNTIME_FILE = "files/widgets/runtime.js"

/**
 * Runs the shared widget runtime (files/widgets/runtime.js) in a sandbox: a fresh script context
 * for every call, with no host objects, bounded in time and memory ([WidgetLimits]).
 */
internal interface WidgetEngine {
    /** `MobiusWidgetRuntime.check(spec)`: what's wrong with [specJson], or nothing. */
    suspend fun check(specJson: String): List<WidgetProblem>

    /** `MobiusWidgetRuntime.step(spec, state, action, ctx)`; null [stateJson] runs the script's init. */
    suspend fun step(specJson: String, stateJson: String?, actionJson: String?, ctx: StepContext): StepOutput
}

/** The runtime's `ctx`: the time, the phone's time zone (minutes east of UTC) and the widget size. */
internal data class StepContext(
    val now: Long,
    val tzOffset: Int,
    val size: WidgetSize,
    val seed: Int,
    val platform: String,
) {
    fun toJson(): String = buildJsonObject {
        put("now", now)
        put("tzOffset", tzOffset)
        put("size", size.key)
        put("seed", seed)
        put("platform", platform)
    }.toString()
}

/** Why a call went wrong: the runtime's own [message] about [path], or the host stopping it. */
@Serializable
internal data class WidgetProblem(val path: String = "", val message: String = "", val kind: Kind = Kind.Runtime) {
    enum class Kind {
        /** The runtime's message, about the spec or its script; shown as it is, like a server's. */
        Runtime,

        /** The call ran over its time and was stopped. */
        TimedOut,

        /** The script engine itself failed, e.g. out of memory. */
        EngineFailed,
    }
}

/** What `step` returned: the next state and the tree to draw (null when the view failed). */
internal data class StepOutput(
    val ok: Boolean,
    val stateJson: String?,
    val treeJson: String?,
    val errors: List<WidgetProblem>,
) {
    companion object {
        /** A call the host stopped or couldn't make: the state stays as it was. */
        fun failed(stateJson: String?, problem: WidgetProblem) = StepOutput(false, stateJson, null, listOf(problem))
    }
}

/** Reads `step`'s result, as `JSON.stringify` gave it; [stateJson] stands if it has none. */
internal fun parseStepOutput(json: String, stateJson: String?): StepOutput {
    val obj = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return StepOutput.failed(stateJson, WidgetProblem("script", kind = WidgetProblem.Kind.EngineFailed))
    val state = obj["state"]?.takeIf { it !is JsonNull }?.toString() ?: stateJson
    val tree = (obj["tree"] as? JsonObject)?.toString()
    val ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull == true
    return StepOutput(ok && tree != null, state, tree, problems(obj["errors"]))
}

/** Reads `check`'s result: its errors, or nothing if the spec is fine. */
internal fun parseCheckOutput(json: String): List<WidgetProblem> {
    val obj = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return listOf(WidgetProblem("spec", kind = WidgetProblem.Kind.EngineFailed))
    if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull == true) return emptyList()
    return problems(obj["errors"]).ifEmpty { listOf(WidgetProblem("spec", kind = WidgetProblem.Kind.EngineFailed)) }
}

private fun problems(element: JsonElement?): List<WidgetProblem> = (element as? JsonArray).orEmpty().mapNotNull {
    val error = it as? JsonObject ?: return@mapNotNull null
    WidgetProblem(
        path = (error["path"] as? JsonPrimitive)?.content.orEmpty(),
        message = (error["message"] as? JsonPrimitive)?.content.orEmpty(),
    )
}

/**
 * [json] as plain JSON text, or null if it isn't JSON. Everything the engine puts into a script
 * goes through it, so a value can only ever be a JSON literal there, never code.
 */
internal fun canonicalJson(json: String?): String? = json?.let {
    try {
        Json.parseToJsonElement(it).toString()
    } catch (_: Exception) {
        null
    }
}
