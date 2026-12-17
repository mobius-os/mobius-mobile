package you.mobius.app.widgets

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/*
 * The render tree of a home-screen widget, as the shared runtime's `step` returns it
 * (files/widgets/runtime.js, the `expand` function). The runtime has already resolved bindings,
 * `each`, `if` and `grid` (a grid is a column of rows marked `grid: true`), and filled in every
 * default, so a renderer only draws it. The web renderer of the same tree is the platform's
 * frontend/src/lib/widgets/previewFrame.js; the phone's must look the same.
 */

/** A color token of the runtime's PALETTE; [WidgetPalette] has its colors. */
internal enum class ColorToken(val key: String) {
    Text("text"),
    Muted("muted"),
    Accent("accent"),
    OnAccent("onAccent"),
    Surface("surface"),
    SurfaceVariant("surfaceVariant"),
    Outline("outline"),
    Danger("danger"),
    Success("success"),
    Warning("warning"),
    Transparent("transparent"),
}

/** A spacing token of the runtime's SPACING, in dp. */
internal enum class Space(val key: String, val dp: Int) {
    None("none", 0),
    Xs("xs", 2),
    Sm("sm", 4),
    Md("md", 8),
    Lg("lg", 12),
}

/** A text style of the runtime's TEXT: size in sp, weight, monospace. */
internal enum class TextStyleToken(val key: String, val sp: Int, val weight: Int, val mono: Boolean) {
    Display("display", 34, 700, false),
    Title("title", 18, 600, false),
    Body("body", 14, 400, false),
    Label("label", 13, 500, false),
    Caption("caption", 12, 400, false),
    Mono("mono", 14, 400, true),
}

/** Where a row's or column's children go along an axis, and how text lines up. */
internal enum class LineAlign(val key: String) {
    Start("start"),
    Center("center"),
    End("end"),
}

/** Where a box's children go: one of nine places, as [vertical] and [horizontal]. */
internal enum class BoxAlign(val key: String, val vertical: LineAlign, val horizontal: LineAlign) {
    TopStart("topStart", LineAlign.Start, LineAlign.Start),
    Top("top", LineAlign.Start, LineAlign.Center),
    TopEnd("topEnd", LineAlign.Start, LineAlign.End),
    Start("start", LineAlign.Center, LineAlign.Start),
    Center("center", LineAlign.Center, LineAlign.Center),
    End("end", LineAlign.Center, LineAlign.End),
    BottomStart("bottomStart", LineAlign.End, LineAlign.Start),
    Bottom("bottom", LineAlign.End, LineAlign.Center),
    BottomEnd("bottomEnd", LineAlign.End, LineAlign.End),
}

internal enum class NodeShape(val key: String) {
    Square("square"),
    Rounded("rounded"),
    Circle("circle"),
}

internal enum class ButtonStyle(val key: String) {
    Filled("filled"),
    Tonal("tonal"),
    Outline("outline"),
    Plain("plain"),
    Cell("cell"),
}

internal enum class ProgressKind(val key: String) {
    Linear("linear"),
    Circular("circular"),
}

internal enum class TimerDirection(val key: String) {
    Down("down"),
    Up("up"),
}

/** What a tap on an enabled button does. */
internal sealed interface WidgetAction {
    /** Runs the widget script's `reduce` with this action: `{name, args}`. */
    data class Step(val name: String, val args: JsonObject) : WidgetAction {
        /** The action as the runtime takes it. */
        fun toJson(): String = JsonObject(mapOf("name" to JsonPrimitive(name), "args" to args)).toString()
    }

    /** Opens [path] (starting with `/`) in the workspace the widget was saved from. */
    data class Open(val path: String) : WidgetAction
}

/** What every node may have: `padding`, `background`, `shape` and `fill`. */
internal data class NodeLook(
    val padding: Space? = null,
    val background: ColorToken? = null,
    /** Null when the node doesn't say: square, or a button's own shape. */
    val shape: NodeShape? = null,
    /** Takes an equal share of the parent row's or column's main axis (or all of a box). */
    val fill: Boolean = false,
)

internal sealed interface WidgetNode {
    val look: NodeLook

    /**
     * A column ([vertical]) or row. [align] is the cross axis, [justify] the main axis. In a
     * [grid] (a grid column and its rows), children stretch across the cross axis and share the
     * main axis equally.
     */
    data class Line(
        override val look: NodeLook,
        val vertical: Boolean,
        val children: List<WidgetNode>,
        val gap: Space? = null,
        val align: LineAlign = LineAlign.Start,
        val justify: LineAlign = LineAlign.Start,
        val grid: Boolean = false,
    ) : WidgetNode

    /** Children drawn on top of each other, all at [align]. */
    data class Box(
        override val look: NodeLook,
        val children: List<WidgetNode>,
        val align: BoxAlign = BoxAlign.Center,
    ) : WidgetNode

    data class Text(
        override val look: NodeLook,
        val text: String,
        val style: TextStyleToken = TextStyleToken.Body,
        val color: ColorToken = ColorToken.Text,
        val align: LineAlign = LineAlign.Start,
        val maxLines: Int? = null,
    ) : WidgetNode

    /** A button; [action] is null when it's disabled, and then it takes no taps. */
    data class Button(
        override val look: NodeLook,
        val label: String,
        val style: ButtonStyle = ButtonStyle.Filled,
        val color: ColorToken = ColorToken.Accent,
        val textColor: ColorToken = ColorToken.OnAccent,
        val action: WidgetAction? = null,
    ) : WidgetNode

    data class Progress(
        override val look: NodeLook,
        /** From 0 to 1. */
        val value: Float,
        val kind: ProgressKind = ProgressKind.Linear,
        val color: ColorToken = ColorToken.Accent,
    ) : WidgetNode

    /** Time to or since [target] (epoch ms), ticking by itself. */
    data class Timer(
        override val look: NodeLook,
        val target: Long,
        val direction: TimerDirection = TimerDirection.Down,
        val style: TextStyleToken = TextStyleToken.Display,
        val color: ColorToken = ColorToken.Text,
        val align: LineAlign = LineAlign.Start,
    ) : WidgetNode

    /** Empty space of [size], or with `fill` the free space of its row or column. */
    data class Spacer(override val look: NodeLook, val size: Space? = null) : WidgetNode
}

/** A tree the runtime can't have made: the renderer shows the widget's error message instead. */
internal class WidgetTreeException(message: String) : Exception(message)

/** Children of one row, column or box; the runtime allows as many, and Glance draws no more. */
internal const val MAX_TREE_CHILDREN = 10

/** Bounds a tree from storage: the runtime allows 200 nodes and 8 levels, plus a grid's rows. */
internal const val MAX_TREE_NODES = 300
internal const val MAX_TREE_DEPTH = 16

/** The action paths `{open}` takes: the runtime's PATH. */
private val OPEN_PATH = Regex("^/\\S{0,199}$")
private val ACTION_NAME = Regex("^[A-Za-z][A-Za-z0-9_]{0,31}$")

/** Reads a render tree from its JSON, or throws [WidgetTreeException]. */
internal fun parseWidgetTree(json: String): WidgetNode {
    val element = try {
        Json.parseToJsonElement(json)
    } catch (_: Exception) {
        throw WidgetTreeException("The tree is not JSON.")
    }
    return parseWidgetTree(element)
}

/** Reads a render tree, or throws [WidgetTreeException]. */
internal fun parseWidgetTree(element: JsonElement): WidgetNode = TreeReader().node(element, "tree", 1)

private class TreeReader {
    private var nodes = 0

    fun node(element: JsonElement, path: String, depth: Int): WidgetNode {
        val obj = element as? JsonObject ?: fail(path, "a node is an object")
        if (depth > MAX_TREE_DEPTH) fail(path, "nested too deep")
        if (++nodes > MAX_TREE_NODES) fail(path, "too many nodes")
        val look = NodeLook(
            padding = obj.oneOf(path, "padding", Space.entries, Space::key),
            background = obj.oneOf(path, "background", ColorToken.entries, ColorToken::key),
            shape = obj.oneOf(path, "shape", NodeShape.entries, NodeShape::key),
            fill = obj.flag(path, "fill") ?: false,
        )
        return when (val type = obj.string(path, "type")) {
            "column", "row" -> WidgetNode.Line(
                look = look,
                vertical = type == "column",
                children = children(obj, path, depth),
                gap = obj.oneOf(path, "gap", Space.entries, Space::key),
                align = obj.oneOf(path, "align", LineAlign.entries, LineAlign::key) ?: LineAlign.Start,
                justify = obj.oneOf(path, "justify", LineAlign.entries, LineAlign::key) ?: LineAlign.Start,
                grid = obj.flag(path, "grid") ?: false,
            )

            "box" -> WidgetNode.Box(
                look = look,
                children = children(obj, path, depth),
                align = obj.oneOf(path, "align", BoxAlign.entries, BoxAlign::key) ?: BoxAlign.Center,
            )

            "text" -> WidgetNode.Text(
                look = look,
                text = obj.string(path, "text"),
                style = obj.oneOf(path, "style", TextStyleToken.entries, TextStyleToken::key) ?: TextStyleToken.Body,
                color = obj.oneOf(path, "color", ColorToken.entries, ColorToken::key) ?: ColorToken.Text,
                align = obj.oneOf(path, "align", LineAlign.entries, LineAlign::key) ?: LineAlign.Start,
                maxLines = obj.int(path, "maxLines")?.also { if (it !in 1..6) fail(path, "maxLines is 1 to 6") },
            )

            "button" -> button(obj, path, look)

            "progress" -> WidgetNode.Progress(
                look = look,
                value = (obj.number(path, "value") ?: 0.0).coerceIn(0.0, 1.0).toFloat(),
                kind = obj.oneOf(path, "kind", ProgressKind.entries, ProgressKind::key) ?: ProgressKind.Linear,
                color = obj.oneOf(path, "color", ColorToken.entries, ColorToken::key) ?: ColorToken.Accent,
            )

            "timer" -> WidgetNode.Timer(
                look = look,
                target = (obj.number(path, "target") ?: 0.0).toLong(),
                direction = obj.oneOf(path, "direction", TimerDirection.entries, TimerDirection::key)
                    ?: TimerDirection.Down,
                style = obj.oneOf(path, "style", TextStyleToken.entries, TextStyleToken::key)
                    ?: TextStyleToken.Display,
                color = obj.oneOf(path, "color", ColorToken.entries, ColorToken::key) ?: ColorToken.Text,
                align = obj.oneOf(path, "align", LineAlign.entries, LineAlign::key) ?: LineAlign.Start,
            )

            "spacer" -> WidgetNode.Spacer(look, obj.oneOf(path, "size", Space.entries, Space::key))

            else -> fail(path, "unknown type \"$type\"")
        }
    }

    private fun children(obj: JsonObject, path: String, depth: Int): List<WidgetNode> {
        val list = obj["children"] as? JsonArray ?: fail(path, "children is an array")
        if (list.size > MAX_TREE_CHILDREN) fail(path, "more than $MAX_TREE_CHILDREN children")
        return list.mapIndexed { i, child -> node(child, "$path.children.$i", depth + 1) }
    }

    private fun button(obj: JsonObject, path: String, look: NodeLook): WidgetNode.Button {
        val style = obj.oneOf(path, "style", ButtonStyle.entries, ButtonStyle::key) ?: ButtonStyle.Filled
        // The runtime's defaults per style, for a tree that leaves the colors out.
        val (color, textColor) = when (style) {
            ButtonStyle.Filled -> ColorToken.Accent to ColorToken.OnAccent
            ButtonStyle.Cell -> ColorToken.SurfaceVariant to ColorToken.Text
            ButtonStyle.Tonal -> ColorToken.SurfaceVariant to ColorToken.Accent
            ButtonStyle.Outline, ButtonStyle.Plain -> ColorToken.Transparent to ColorToken.Accent
        }
        val enabled = obj.flag(path, "enabled") ?: true
        return WidgetNode.Button(
            look = look,
            label = obj.string(path, "label"),
            style = style,
            color = obj.oneOf(path, "color", ColorToken.entries, ColorToken::key) ?: color,
            textColor = obj.oneOf(path, "textColor", ColorToken.entries, ColorToken::key) ?: textColor,
            action = if (enabled) obj["action"]?.let { action(it, "$path.action") } else null,
        )
    }

    private fun action(element: JsonElement, path: String): WidgetAction {
        val obj = element as? JsonObject ?: fail(path, "an action is an object")
        obj["open"]?.let { open ->
            val target = (open as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (target == null || !OPEN_PATH.matches(target)) fail(path, "open is a path starting with /")
            return WidgetAction.Open(target)
        }
        val name = obj.string(path, "name")
        if (!ACTION_NAME.matches(name)) fail(path, "not an action name")
        val args = when (val value = obj["args"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> value
            else -> fail(path, "args is an object")
        }
        return WidgetAction.Step(name, args)
    }

    private fun JsonObject.string(path: String, key: String): String {
        val value = this[key] as? JsonPrimitive
        if (value == null || !value.isString) fail(path, "$key is text")
        return value.content
    }

    private fun JsonObject.flag(path: String, key: String): Boolean? = when (val value = this[key]) {
        null -> null
        is JsonPrimitive -> value.takeIf { !it.isString }?.booleanOrNull ?: fail(path, "$key is true or false")
        else -> fail(path, "$key is true or false")
    }

    private fun JsonObject.number(path: String, key: String): Double? = when (val value = this[key]) {
        null -> null
        is JsonPrimitive -> value.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
            ?: fail(path, "$key is a number")
        else -> fail(path, "$key is a number")
    }

    private fun JsonObject.int(path: String, key: String): Int? = when (val value = this[key]) {
        null -> null
        is JsonPrimitive -> value.takeIf { !it.isString }?.intOrNull ?: fail(path, "$key is a whole number")
        else -> fail(path, "$key is a whole number")
    }

    private fun <T> JsonObject.oneOf(path: String, key: String, values: List<T>, keyOf: (T) -> String): T? {
        val value = this[key] ?: return null
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        return values.firstOrNull { keyOf(it) == text } ?: fail(path, "unknown $key")
    }

    private fun fail(path: String, message: String): Nothing = throw WidgetTreeException("$path: $message")
}
