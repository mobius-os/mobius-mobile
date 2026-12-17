package you.mobius.app.widget

import android.content.Context
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import you.mobius.app.LIST_WIDGETS
import you.mobius.app.PIN_WIDGET
import you.mobius.app.REMOVE_WIDGET
import you.mobius.app.SAVE_WIDGET
import you.mobius.app.jsString

/**
 * Answers a `MobiusNative.widgets` message (see bridgeScript) from a page of [origin] with its reply
 * as JSON; [dataKey] is the key to a saved widget's live data, kept to fetch it from [origin] only.
 */
internal suspend fun handleWidgetMessage(
    context: Context,
    origin: String,
    type: String,
    id: String?,
    spec: String?,
    dataKey: String? = null,
    size: String? = null,
): String = when (type) {
    SAVE_WIDGET -> try {
        buildJsonObject { put("id", WidgetLibrary.save(context, spec.orEmpty(), dataKey, origin).id) }.toString()
    } catch (e: CancellationException) {
        throw e
    } catch (e: InvalidWidgetSpec) {
        widgetError("invalid_spec", e.message)
    } catch (e: ScriptsUnsupported) {
        widgetError("unsupported", e.message)
    } catch (e: Exception) {
        widgetError("script_failed", e.message)
    }

    LIST_WIDGETS -> buildJsonArray {
        WidgetLibrary.all(context).forEach { widget ->
            add(
                buildJsonObject {
                    put("id", widget.id)
                    put("title", widget.title)
                    putJsonArray("sizes") { widget.sizes.forEach { add(it.key) } }
                },
            )
        }
    }.toString()

    REMOVE_WIDGET -> WidgetLibrary.remove(context, id.orEmpty()).toString()

    PIN_WIDGET -> {
        val widget = id?.let { WidgetLibrary.get(context, it) }
        when {
            widget == null -> widgetError("not_found", "No widget $id")

            size != null && widget.sizes.none { it.key == size } ->
                widgetError(
                    "invalid_size",
                    "${widget.id} has no $size layout; it has ${widget.sizes.joinToString {
                        it.key
                    }}",
                )

            WidgetPins.request(context, widget.id) -> jsString("requested")

            else -> jsString("unsupported")
        }
    }

    else -> "null"
}

private fun widgetError(code: String, message: String?) = buildJsonObject {
    putJsonObject("error") {
        put("code", code)
        put("message", message.orEmpty())
    }
}.toString()
