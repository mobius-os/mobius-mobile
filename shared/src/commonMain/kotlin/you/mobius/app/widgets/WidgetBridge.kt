package you.mobius.app.widgets

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.getString
import you.mobius.app.jsString
import you.mobius.app.resources.Res
import you.mobius.app.resources.widget_error_failed
import you.mobius.app.resources.widget_error_not_a_spec
import you.mobius.app.resources.widget_error_not_found

/** The `saveWidget` message; its data has `spec`, the spec as JSON text. */
internal const val SAVE_WIDGET = "saveWidget"

/** The `pinWidget` message; its data has the spec's `id` and the `size` the page asked for. */
internal const val PIN_WIDGET = "pinWidget"

/** The `listWidgets` message. */
internal const val LIST_WIDGETS = "listWidgets"

/** The `removeWidget` message; its data has `id`. */
internal const val REMOVE_WIDGET = "removeWidget"

internal val WIDGET_MESSAGES = setOf(SAVE_WIDGET, PIN_WIDGET, LIST_WIDGETS, REMOVE_WIDGET)

/** The data of a widget message from the page; what a message doesn't use is null. */
internal data class WidgetMessage(val spec: String? = null, val id: String? = null, val size: String? = null)

/** What the platform does with widgets on the home screen. */
internal interface WidgetPlacer {
    /** Asks the launcher to place a widget showing saved spec [specId]. */
    suspend fun pin(specId: String, size: WidgetSize?): PinResult

    /** Draws [appWidgetIds] again, after their trees changed. */
    suspend fun redraw(appWidgetIds: Collection<Int>)
}

internal enum class PinResult(val js: String) {
    /** The system asked the user to place it. */
    Requested("requested"),

    /** The launcher can't place widgets for an app; the user adds it from the widget list. */
    Unsupported("unsupported"),
}

/** Error codes in the page's `{ error: { code, message } }`. */
internal enum class WidgetErrorCode(val code: String) {
    InvalidSpec("invalid_spec"),
    NotFound("not_found"),
    DeviceError("device_error"),
}

/** The messages the page gets with an error, apart from the runtime's own. */
internal interface WidgetTexts {
    suspend fun notASpec(): String

    suspend fun notFound(id: String): String

    suspend fun failed(): String
}

internal object ResourceWidgetTexts : WidgetTexts {
    override suspend fun notASpec() = getString(Res.string.widget_error_not_a_spec)

    override suspend fun notFound(id: String) = getString(Res.string.widget_error_not_found, id)

    override suspend fun failed() = getString(Res.string.widget_error_failed)
}

/**
 * The page side of home-screen widgets (`MobiusNative.widgets`, see [you.mobius.app.bridgeScript]):
 * saves specs from the workspace page at [origin], asks the launcher to place them, lists and
 * removes them.
 */
internal class WidgetBridge(
    private val host: WidgetHost,
    private val placer: WidgetPlacer,
    private val texts: WidgetTexts = ResourceWidgetTexts,
) {
    /** Handles one of [WIDGET_MESSAGES] and returns the reply, as a JSON expression. */
    suspend fun handle(type: String, data: WidgetMessage, origin: String): String = try {
        when (type) {
            SAVE_WIDGET -> save(data, origin)

            PIN_WIDGET -> pin(data)

            LIST_WIDGETS -> list()

            REMOVE_WIDGET -> {
                data.id?.let { placer.redraw(host.remove(it)) }
                "null"
            }

            else -> errorJs(WidgetErrorCode.DeviceError, texts.failed())
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        errorJs(WidgetErrorCode.DeviceError, texts.failed())
    }

    private suspend fun save(data: WidgetMessage, origin: String): String {
        val spec = data.spec ?: return errorJs(WidgetErrorCode.InvalidSpec, texts.notASpec())
        return when (val result = host.save(spec, origin)) {
            is SaveResult.Saved -> {
                placer.redraw(result.redraw)
                """{"saved":true}"""
            }

            // The runtime's messages, about the spec, shown as they are.
            is SaveResult.Invalid -> errorJs(
                WidgetErrorCode.InvalidSpec,
                result.problems.joinToString("; ") { problem ->
                    if (problem.path.isEmpty()) problem.message else "${problem.path}: ${problem.message}"
                },
            )

            SaveResult.NotASpec -> errorJs(WidgetErrorCode.InvalidSpec, texts.notASpec())
        }
    }

    private suspend fun pin(data: WidgetMessage): String {
        val id = data.id.orEmpty()
        if (host.specs().none { it.id == id }) return errorJs(WidgetErrorCode.NotFound, texts.notFound(id))
        host.notePin(id)
        return jsString(placer.pin(id, WidgetSize.fromKey(data.size)).js)
    }

    private fun list(): String = buildJsonArray {
        host.specs().forEach { spec ->
            add(
                buildJsonObject {
                    put("id", spec.id)
                    put("title", spec.title)
                    put("revision", spec.revision)
                },
            )
        }
    }.toString()
}

private fun errorJs(code: WidgetErrorCode, message: String): String = buildJsonObject {
    put(
        "error",
        buildJsonObject {
            put("code", code.code)
            put("message", message)
        },
    )
}.toString()
