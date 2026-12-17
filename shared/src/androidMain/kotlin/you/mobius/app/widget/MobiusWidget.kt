package you.mobius.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.wrapContentHeight
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import you.mobius.app.shared.R

private val ACTION = ActionParameters.Key<String>("action")

/** Glance draws at most 10 children in a row or column. */
private const val MAX_CHILDREN = 10

/**
 * The one Möbius home-screen widget. Each placed copy shows a widget from [WidgetLibrary], chosen
 * when it's placed ([WidgetPickerActivity]) or pinned from a workspace ([WidgetPins]), drawn with
 * the layout for its current size.
 */
class MobiusWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    /** Composes for the copy's exact size, so resizing it picks the layout that fits. */
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val choose = actionStartActivity(
            Intent(context, WidgetPickerActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        WidgetLibrary.refreshIfStale(context, id)
        // The session may have read its state before that: draw whichever view is newer.
        val fresh = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        provideContent {
            val current = currentState<Preferences>()
            val prefs = if ((fresh[VIEW_HOUR] ?: "") > (current[VIEW_HOUR] ?: "")) fresh else current
            val spec = prefs[SPEC]?.let { WidgetLibrary.get(context, it) }
            val colors = WidgetColors(spec?.theme ?: WidgetTheme())
            val size = LocalSize.current.let { WidgetSize.of(it.width.value, it.height.value) }
            Box(GlanceModifier.fillMaxSize().background(colors.background).cornerRadius(16.dp)) {
                val view = prefs[VIEW]?.let { WidgetJson.parseToJsonElement(it).jsonObject }
                val error = prefs[ERROR]
                val layout = spec?.layoutFor(size)
                when {
                    prefs[SPEC] == null -> Message(
                        context.getString(R.string.widget_choose),
                        colors,
                        GlanceModifier.clickable(choose),
                    )

                    spec == null -> Message(
                        context.getString(R.string.widget_deleted),
                        colors,
                        GlanceModifier.clickable(choose),
                    )

                    error == UNSUPPORTED -> Message(context.getString(R.string.widget_unsupported), colors)

                    error != null -> Message(context.getString(R.string.widget_failed, error), colors)

                    layout == null -> Message(
                        context.getString(R.string.widget_too_small, spec.title, spec.sizes.first().key),
                        colors,
                    )

                    view != null && WidgetScope(view).shows(layout) -> Node(
                        layout,
                        WidgetScope(view),
                        colors,
                        GlanceModifier.fillMaxSize(),
                        bounded = true,
                    )
                }
            }
        }
    }
}

class MobiusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MobiusWidget()
}

class RunWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val action = parameters[ACTION]?.let { WidgetJson.parseToJsonElement(it).jsonObject } ?: return
        WidgetLibrary.act(context, glanceId, action)
    }
}

/** The color tokens of a spec ([WidgetSpec]), from its theme. */
private class WidgetColors(theme: WidgetTheme) {
    val background = hex(theme.background) ?: Color(0xFF1C1B22)
    val text = hex(theme.text) ?: Color.White
    val accent = hex(theme.accent) ?: Color(0xFF6B53D4)

    /** A token or `#RRGGBB`; null for none or one it doesn't know. */
    fun resolve(color: String?): Color? = when (color) {
        null, "" -> null
        "accent" -> accent
        "onAccent" -> if (accent.luminance() > 0.5f) Color.Black else Color.White
        "text" -> text
        "muted" -> text.copy(alpha = 0.6f)
        "surface" -> text.copy(alpha = 0.06f)
        "surfaceVariant" -> text.copy(alpha = 0.12f)
        "background" -> background
        else -> hex(color)
    }

    private fun hex(value: String?) = value?.takeIf { it.startsWith("#") }
        ?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
}

private fun textStyle(style: String, color: Color) = when (style) {
    "display" -> TextStyle(ColorProvider(color), fontSize = 34.sp, fontWeight = FontWeight.Bold)
    "title" -> TextStyle(ColorProvider(color), fontSize = 17.sp, fontWeight = FontWeight.Bold)
    "label" -> TextStyle(ColorProvider(color), fontSize = 13.sp, fontWeight = FontWeight.Medium)
    "caption" -> TextStyle(ColorProvider(color), fontSize = 12.sp)
    "mono" -> TextStyle(ColorProvider(color), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    else -> TextStyle(ColorProvider(color), fontSize = 14.sp)
}

@Composable
private fun Message(text: String, colors: WidgetColors, modifier: GlanceModifier = GlanceModifier) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = textStyle("body", colors.text).copy(textAlign = TextAlign.Center))
    }
}

private fun horizontal(value: String) = when (value) {
    "center" -> Alignment.CenterHorizontally
    "end" -> Alignment.End
    else -> Alignment.Start
}

private fun vertical(value: String) = when (value) {
    "center" -> Alignment.CenterVertically
    "end" -> Alignment.Bottom
    else -> Alignment.Top
}

/** A box's `align`: `topStart` … `bottomEnd`, or `center`. */
private fun boxAlignment(value: String): Alignment {
    val lower = value.lowercase()
    val horizontal = when {
        lower.endsWith("start") -> Alignment.Start
        lower.endsWith("end") -> Alignment.End
        else -> Alignment.CenterHorizontally
    }
    val vertical = when {
        lower.startsWith("top") -> Alignment.Top
        lower.startsWith("bottom") -> Alignment.Bottom
        else -> Alignment.CenterVertically
    }
    return Alignment(horizontal, vertical)
}

/**
 * A row's or column's children: its own, or its template once for each value of `each`; without
 * those whose `if` is falsy.
 */
private fun children(
    children: List<WidgetNode>,
    each: String?,
    template: WidgetNode?,
    scope: WidgetScope,
): List<Pair<WidgetNode, WidgetScope>> {
    val all = if (each == null || template == null) {
        children.map { it to scope }
    } else {
        val items = scope.value(each) as? JsonArray ?: return emptyList()
        items.mapIndexed { index, item -> template to scope.with(item, index, "item") }
    }
    return all.filter { (child, childScope) -> childScope.shows(child) }
}

/** Whether [node] stretches across its column: rows, grids and progress bars do, as do filling nodes. */
private fun stretches(node: WidgetNode) = node.fill || node is WidgetNode.Row || node is WidgetNode.Box ||
    node is WidgetNode.Grid || node is WidgetNode.Progress || node is WidgetNode.Timer

/**
 * Draws [node]. Gaps are padding, not spacers, so they don't count towards Glance's 10 children a
 * row or column.
 */
@Composable
private fun Node(
    node: WidgetNode,
    scope: WidgetScope,
    colors: WidgetColors,
    modifier: GlanceModifier = GlanceModifier,
    bounded: Boolean = false,
) {
    when (node) {
        is WidgetNode.Column -> {
            val gap = widgetDp(node.gap)
            Column(
                modifier.padding(widgetDp(node.padding).dp),
                horizontalAlignment = horizontal(node.align),
                verticalAlignment = vertical(node.justify),
            ) {
                val items = children(node.children, node.each, node.template, scope).take(MAX_CHILDREN)
                items.forEachIndexed { index, (child, childScope) ->
                    var childModifier = if (child.fill) GlanceModifier.defaultWeight() else GlanceModifier
                    if (stretches(child)) childModifier = childModifier.fillMaxWidth()
                    if (index > 0) childModifier = childModifier.padding(top = gap.dp)
                    // A filling child gets its height from the column: a height of its own.
                    Node(child, childScope, colors, childModifier, bounded = child.fill)
                }
            }
        }

        is WidgetNode.Row -> {
            val gap = widgetDp(node.gap)
            Row(
                modifier.padding(widgetDp(node.padding).dp),
                horizontalAlignment = horizontal(node.justify),
                verticalAlignment = vertical(node.align),
            ) {
                val items = children(node.children, node.each, node.template, scope).take(MAX_CHILDREN)
                items.forEachIndexed { index, (child, childScope) ->
                    var childModifier = if (child.fill) GlanceModifier.defaultWeight() else GlanceModifier
                    // Only in a row with a height of its own ([bounded]): in one that wraps, a child
                    // filling the height would stretch the row to all the room there is.
                    val tall = child.fill && bounded && child !is WidgetNode.Spacer
                    if (tall) childModifier = childModifier.fillMaxHeight()
                    if (index > 0) childModifier = childModifier.padding(start = gap.dp)
                    Node(child, childScope, colors, childModifier, bounded = tall)
                }
            }
        }

        is WidgetNode.Box -> Box(
            modifier.padding(widgetDp(node.padding).dp),
            contentAlignment = boxAlignment(node.align),
        ) {
            node.children.filter(scope::shows).take(MAX_CHILDREN).forEach { child ->
                val childModifier = when {
                    child.fill -> GlanceModifier.fillMaxSize()
                    stretches(child) -> GlanceModifier.fillMaxWidth()
                    else -> GlanceModifier
                }
                Node(child, scope, colors, childModifier, bounded = child.fill && bounded)
            }
        }

        is WidgetNode.Timer -> Timer(node, scope, colors, modifier)

        is WidgetNode.Spacer -> Spacer(if (node.size != null) modifier.size(widgetDp(node.size).dp) else modifier)

        is WidgetNode.Text -> Text(
            scope.text(node.text),
            modifier,
            style = textStyle(node.style, colors.resolve(node.color?.let(scope::text)) ?: colors.text),
            maxLines = node.maxLines,
        )

        is WidgetNode.Button -> {
            val background = colors.resolve(node.color?.let(scope::text))
                ?: if (node.style == "plain") null else colors.text.copy(alpha = 0.12f)
            val foreground = colors.resolve(node.textColor?.let(scope::text)) ?: colors.text
            val radius = when (node.shape) {
                "pill" -> 999.dp
                "square" -> 4.dp
                else -> 12.dp
            }
            val clickable = node.action?.let { action ->
                val parameters = actionParametersOf(ACTION to scope.action(action).toString())
                GlanceModifier.clickable(actionRunCallback<RunWidgetAction>(parameters))
            } ?: GlanceModifier
            Box(
                modifier.then(background?.let { GlanceModifier.background(it).cornerRadius(radius) } ?: GlanceModifier)
                    .then(clickable)
                    .then(buttonPadding(node.style)),
                contentAlignment = Alignment.Center,
            ) {
                val style = textStyle(if (node.style == "cell") "title" else "body", foreground)
                Text(
                    scope.text(node.label),
                    style = style.copy(
                        fontSize = if (node.style == "cell") 20.sp else style.fontSize,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }
        }

        is WidgetNode.Grid -> {
            val values = scope.value(node.cells) as? JsonArray ?: JsonArray(emptyList())
            val rows: List<List<JsonElement>> =
                if (values.isNotEmpty() && values.all { it is JsonArray }) {
                    values.map { it as JsonArray }
                } else {
                    values.chunked(node.columns.coerceAtLeast(1))
                }
            val half = (widgetDp(node.gap) / 2f).dp
            var index = 0
            Column(modifier) {
                rows.take(MAX_CHILDREN).forEach { cells ->
                    Row(GlanceModifier.defaultWeight().fillMaxWidth()) {
                        cells.take(MAX_CHILDREN).forEach { item ->
                            val cellScope = scope.with(item, index++, "cell", "item")
                            // A cell left out by its `if` keeps its place, so the others stay in line.
                            Box(GlanceModifier.defaultWeight().fillMaxHeight().padding(half)) {
                                if (cellScope.shows(node.cell)) {
                                    Node(node.cell, cellScope, colors, GlanceModifier.fillMaxSize(), bounded = true)
                                }
                            }
                        }
                    }
                }
            }
        }

        is WidgetNode.Progress -> {
            // Glance has no determinate circular indicator: a bar either way (SPIKE).
            val color = colors.resolve(node.color?.let(scope::text)) ?: colors.accent
            // In a box: Glance puts padding (a gap) inside a view's height, which would hide a thin bar.
            Box(modifier) {
                LinearProgressIndicator(
                    progress = (scope.number(node.value) ?: 0.0).toFloat().coerceIn(0f, 1f),
                    modifier = GlanceModifier.fillMaxWidth().height(6.dp),
                    color = ColorProvider(color),
                    backgroundColor = ColorProvider(colors.text.copy(alpha = 0.12f)),
                )
            }
        }
    }
}

/** Grid cells are small: their labels get the room. */
private fun buttonPadding(style: String) =
    if (style == "cell") GlanceModifier.padding(2.dp) else GlanceModifier.padding(horizontal = 10.dp, vertical = 6.dp)

/**
 * A Chronometer, which counts by itself between the widget's updates. Counting down past the target
 * it shows negative time; the widget's next update (a tap, or its daily refresh) draws the view after.
 */
@Composable
private fun Timer(node: WidgetNode.Timer, scope: WidgetScope, colors: WidgetColors, modifier: GlanceModifier) {
    val context = LocalContext.current
    val target = node.target.doubleOrNull ?: scope.number(node.target.content) ?: return
    val color = colors.resolve(node.color?.let(scope::text)) ?: colors.text
    val id = R.id.mobius_widget_timer
    val views = RemoteViews(context.packageName, R.layout.mobius_widget_timer).apply {
        // The target on the clock Chronometer counts with.
        setChronometer(id, SystemClock.elapsedRealtime() + (target.toLong() - System.currentTimeMillis()), null, true)
        setChronometerCountDown(id, node.direction != "up")
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, textStyle(node.style, color).fontSize?.value ?: 17f)
        setTextColor(id, color.toArgb())
        val gravity = when (node.align) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end" -> Gravity.END
            else -> Gravity.START
        }
        setInt(id, "setGravity", gravity or Gravity.CENTER_VERTICAL)
    }
    // Its own height: left to Glance, the views' container fills the column and pushes later
    // children out.
    AndroidRemoteViews(views, modifier.wrapContentHeight())
}
