package you.mobius.app.widgets

import android.content.ComponentName
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider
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
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import you.mobius.app.shared.R

/*
 * Draws a widget's render tree with Glance, as the platform's chat preview (previewFrame.js) draws
 * it in a web page:
 * - rows and columns are flex boxes: `align` is the cross axis, `justify` the main axis, `gap`
 *   the space between children, `fill` an equal share of the main axis (defaultWeight);
 * - child rows, columns, boxes and grids span the parent's cross axis; text, buttons, timers and
 *   spacers follow `align`; a linear progress bar spans a column;
 * - in a grid (`grid: true`), every child stretches across the cross axis and fills.
 * Glance has no gap, so a child after the first sits in a box padded by the gap, which takes the
 * child's place in the row or column. A grid's first cell is therefore the gap (2 dp for `xs`)
 * wider than the others, where the web shares the space exactly.
 */

/** What a widget draws: its tree, a message, or the Möbius shortcut. */
@Composable
internal fun WidgetContent(
    instance: WidgetInstance?,
    spec: SavedSpec?,
    size: WidgetSize,
    texts: WidgetDrawTexts,
    app: ComponentName?,
) {
    val accent = parseHexColor(spec?.accent)
    val colors = WidgetColors(accent)
    val openApp = app?.let { actionStartActivity(it) }
    when {
        instance == null || instance.specId == null -> WidgetRoot(colors, openApp) {
            MessageContent(colors, texts.defaultTitle, texts.defaultText, big = true)
        }

        instance.removed || spec == null -> WidgetRoot(colors, openApp) {
            MessageContent(colors, spec?.title ?: texts.defaultTitle, texts.removed)
        }

        else -> {
            val openSpec = spec.open?.let { path -> app?.let { openPath(it, spec.origin, path) } }
            val tree = instance.trees[size.key]?.let { runCatching { parseWidgetTree(it) }.getOrNull() }
            WidgetRoot(colors, openSpec) {
                if (tree != null) {
                    WidgetTreeContent(tree, size, colors, texts, Workspace(app, spec.origin))
                } else {
                    val problem = instance.errors[size.key]?.let(texts::problem)
                        ?: if (instance.trees[size.key] != null) texts.cannotDraw else ""
                    MessageContent(colors, spec.title, problem)
                }
            }
        }
    }
}

/** Where `open` actions go: the app's launch activity, with a page of [origin]. */
internal data class Workspace(val app: ComponentName?, val origin: String)

/** Draws [tree], made for [size], filling the widget. */
@Composable
internal fun WidgetTreeContent(
    tree: WidgetNode,
    size: WidgetSize,
    colors: WidgetColors,
    texts: WidgetDrawTexts,
    workspace: Workspace,
) {
    val scope = RenderScope(size, colors, texts, workspace)
    Node(tree, Slot(GlanceModifier.fillMaxSize(), fillsWidth = true, fillsHeight = true), scope)
}

/** The widget's surface, with the launcher's corner radius; [onClick] is a tap on its background. */
@Composable
internal fun WidgetRoot(colors: WidgetColors, onClick: Action?, content: @Composable () -> Unit) {
    var modifier = GlanceModifier.fillMaxSize().appWidgetBackground().background(colors.provider(ColorToken.Surface))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        modifier = modifier.cornerRadius(android.R.dimen.system_app_widget_background_radius)
    }
    if (onClick != null) modifier = modifier.clickable(onClick)
    Box(modifier) { content() }
}

/** A title and a muted line, for the shortcut and for a widget with nothing to draw. */
@Composable
private fun MessageContent(colors: WidgetColors, title: String, message: String, big: Boolean = false) {
    Column(
        modifier = GlanceModifier.fillMaxSize().padding(Space.Lg.dp.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            style = textStyle(
                if (big) TextStyleToken.Title else TextStyleToken.Label,
                colors,
                ColorToken.Text,
                LineAlign.Center,
            ),
            maxLines = 2,
        )
        if (message.isNotEmpty()) {
            Text(
                message,
                style = textStyle(TextStyleToken.Caption, colors, ColorToken.Muted, LineAlign.Center),
                maxLines = 4,
            )
        }
    }
}

/** The colors of [ColorToken]s for one widget, following the phone's light or dark mode. */
internal class WidgetColors(private val accent: Long?) {
    fun provider(token: ColorToken, alpha: Float = 1f): ColorProvider =
        ColorProvider(day = color(token, dark = false, alpha), night = color(token, dark = true, alpha))

    fun argb(token: ColorToken, dark: Boolean): Int = WidgetPalette.argb(token, dark, accent).toInt()

    private fun color(token: ColorToken, dark: Boolean, alpha: Float): Color {
        val color = Color(WidgetPalette.argb(token, dark, accent))
        return if (alpha < 1f) color.copy(alpha = color.alpha * alpha) else color
    }
}

/** What every node of one tree shares. */
private data class RenderScope(
    val size: WidgetSize,
    val colors: WidgetColors,
    val texts: WidgetDrawTexts,
    val workspace: Workspace,
)

/** How a node sits in its parent: [modifier] sizes it, and says which axes it fills. */
private data class Slot(
    val modifier: GlanceModifier = GlanceModifier,
    val fillsWidth: Boolean = false,
    val fillsHeight: Boolean = false,
)

@Composable
private fun Node(node: WidgetNode, slot: Slot, scope: RenderScope) {
    when (node) {
        is WidgetNode.Line -> LineNode(node, slot, scope)

        is WidgetNode.Box -> BoxNode(node, slot, scope)

        is WidgetNode.Text -> Text(
            text = node.text,
            modifier = slot.modifier.look(node.look, scope),
            style = textStyle(node.style, scope.colors, node.color, node.align),
            maxLines = node.maxLines ?: Int.MAX_VALUE,
        )

        is WidgetNode.Button -> ButtonNode(node, slot, scope)

        is WidgetNode.Progress -> ProgressNode(node, slot, scope)

        is WidgetNode.Timer -> TimerNode(node, slot, scope)

        is WidgetNode.Spacer -> {
            val size = (node.size ?: Space.None).dp.dp
            var modifier = slot.modifier
            if (!slot.fillsWidth) modifier = modifier.width(size)
            if (!slot.fillsHeight) modifier = modifier.height(size)
            Spacer(modifier.look(node.look, scope))
        }
    }
}

@Composable
private fun LineNode(node: WidgetNode.Line, slot: Slot, scope: RenderScope) {
    val modifier = slot.modifier.look(node.look, scope)
    if (node.vertical) {
        Column(
            modifier = modifier,
            verticalAlignment = node.justify.vertical(),
            horizontalAlignment = node.align.horizontal(),
        ) {
            val weight = GlanceModifier.defaultWeight()
            node.children.forEachIndexed { index, child -> Placed(child, index, node, weight, scope) }
        }
    } else {
        Row(
            modifier = modifier,
            horizontalAlignment = node.justify.horizontal(),
            verticalAlignment = node.align.vertical(),
        ) {
            val weight = GlanceModifier.defaultWeight()
            node.children.forEachIndexed { index, child -> Placed(child, index, node, weight, scope) }
        }
    }
}

/** [child] in row or column [parent], with [weight] (the parent's defaultWeight) if it fills. */
@Composable
private fun Placed(
    child: WidgetNode,
    index: Int,
    parent: WidgetNode.Line,
    weight: GlanceModifier,
    scope: RenderScope,
) {
    val vertical = parent.vertical
    val fillsMain = child.look.fill
    val spansCross = parent.grid || child is WidgetNode.Line || child is WidgetNode.Box ||
        (vertical && child is WidgetNode.Progress && child.kind == ProgressKind.Linear && !fillsMain)
    var modifier: GlanceModifier = GlanceModifier
    if (fillsMain) modifier = modifier.then(weight)
    if (spansCross) modifier = if (vertical) modifier.fillMaxWidth() else modifier.fillMaxHeight()
    val fillsWidth = if (vertical) spansCross else fillsMain
    val fillsHeight = if (vertical) fillsMain else spansCross
    val gap = (parent.gap ?: Space.None).dp
    if (index == 0 || gap == 0) {
        Node(child, Slot(modifier, fillsWidth, fillsHeight), scope)
        return
    }
    val padding = if (vertical) GlanceModifier.padding(top = gap.dp) else GlanceModifier.padding(start = gap.dp)
    Box(modifier.then(padding)) {
        var inner: GlanceModifier = GlanceModifier
        if (fillsWidth) inner = inner.fillMaxWidth()
        if (fillsHeight) inner = inner.fillMaxHeight()
        Node(child, Slot(inner, fillsWidth, fillsHeight), scope)
    }
}

@Composable
private fun BoxNode(node: WidgetNode.Box, slot: Slot, scope: RenderScope) {
    Box(slot.modifier.look(node.look, scope), contentAlignment = node.align.alignment()) {
        node.children.forEach { child ->
            val fill = child.look.fill
            Node(child, if (fill) Slot(GlanceModifier.fillMaxSize(), true, true) else Slot(), scope)
        }
    }
}

@Composable
private fun ButtonNode(node: WidgetNode.Button, slot: Slot, scope: RenderScope) {
    val cell = node.style == ButtonStyle.Cell
    val action = node.action?.let { scope.clickAction(it) }
    // A disabled button takes no taps, and is faded unless it's a board cell.
    val alpha = if (action == null && !cell) DISABLED_ALPHA else 1f
    val colors = scope.colors
    var modifier = slot.modifier
    modifier = if (node.style == ButtonStyle.Outline) {
        // Glance has no border: a ring drawable, tinted with the outline color.
        modifier.background(
            ImageProvider(R.drawable.mobius_widget_outline),
            colorFilter = ColorFilter.tint(colors.provider(ColorToken.Outline, alpha)),
        )
    } else {
        modifier.background(colors.provider(node.look.background ?: node.color, alpha))
    }
    val radius = when (node.look.shape) {
        NodeShape.Rounded -> ROUNDED_RADIUS
        NodeShape.Circle -> ROUND_RADIUS
        NodeShape.Square -> 0.dp
        null -> if (cell) CELL_RADIUS else ROUND_RADIUS
    }
    if (radius > 0.dp) modifier = modifier.cornerRadius(radius)
    if (action != null) modifier = modifier.clickable(action)
    modifier = when {
        node.look.padding != null -> modifier.padding(node.look.padding.dp.dp)
        cell -> modifier
        node.style == ButtonStyle.Plain -> modifier.padding(horizontal = 8.dp, vertical = 8.dp)
        else -> modifier.padding(horizontal = 12.dp, vertical = 8.dp)
    }
    if (cell && node.label.isEmpty()) modifier = modifier.semantics { contentDescription = scope.texts.emptyCell }
    Box(modifier, contentAlignment = Alignment.Center) {
        Text(
            text = node.label,
            style = TextStyle(
                color = colors.provider(node.textColor, alpha),
                fontSize = (if (cell) CELL_TEXT_SP else BUTTON_TEXT_SP).sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun ProgressNode(node: WidgetNode.Progress, slot: Slot, scope: RenderScope) {
    // Glance has no determinate circular indicator, so a circular one is drawn as a bar too.
    var modifier = slot.modifier
    if (!slot.fillsWidth) modifier = modifier.width(PROGRESS_MIN_WIDTH)
    if (!slot.fillsHeight) modifier = modifier.height(PROGRESS_HEIGHT)
    LinearProgressIndicator(
        progress = node.value,
        modifier = modifier.cornerRadius(PROGRESS_HEIGHT / 2).look(node.look, scope),
        color = scope.colors.provider(node.color),
        backgroundColor = scope.colors.provider(ColorToken.SurfaceVariant),
    )
}

/**
 * A Chronometer, which counts by itself, so the widget needs no update every second. Counting down
 * past the target it shows negative time, where the web stops at 00:00; the widget's next update
 * (a tap, or its refresh) draws the view after the target.
 */
@Composable
private fun TimerNode(node: WidgetNode.Timer, slot: Slot, scope: RenderScope) {
    val context = LocalContext.current
    val layout = when (node.align) {
        LineAlign.Start -> R.layout.mobius_widget_timer_start
        LineAlign.Center -> R.layout.mobius_widget_timer_center
        LineAlign.End -> R.layout.mobius_widget_timer_end
    }
    val id = R.id.mobius_widget_timer
    val views = RemoteViews(context.packageName, layout).apply {
        // The target on the clock Chronometer counts with.
        val base = SystemClock.elapsedRealtime() + (node.target - System.currentTimeMillis())
        setChronometer(id, base, null, true)
        setChronometerCountDown(id, node.direction == TimerDirection.Down)
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, node.style.sp.toFloat())
        val day = scope.colors.argb(node.color, dark = false)
        val night = scope.colors.argb(node.color, dark = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorInt(id, "setTextColor", day, night)
        } else {
            val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            setTextColor(id, if (mode == Configuration.UI_MODE_NIGHT_YES) night else day)
        }
    }
    AndroidRemoteViews(views, slot.modifier.look(node.look, scope))
}

/** A node's `background`, `shape` and `padding`, in that order, as the web draws them. */
private fun GlanceModifier.look(look: NodeLook, scope: RenderScope): GlanceModifier {
    var modifier = this
    look.background?.let { modifier = modifier.background(scope.colors.provider(it)) }
    when (look.shape) {
        NodeShape.Rounded -> modifier = modifier.cornerRadius(ROUNDED_RADIUS)
        NodeShape.Circle -> modifier = modifier.cornerRadius(ROUND_RADIUS)
        NodeShape.Square, null -> Unit
    }
    look.padding?.let { modifier = modifier.padding(it.dp.dp) }
    return modifier
}

private fun RenderScope.clickAction(action: WidgetAction): Action? = when (action) {
    is WidgetAction.Step -> actionRunCallback<WidgetTapCallback>(
        actionParametersOf(
            WidgetTapCallback.ACTION_KEY to action.toJson(),
            WidgetTapCallback.SIZE_KEY to size.key,
        ),
    )

    is WidgetAction.Open -> workspace.app?.let { openPath(it, workspace.origin, action.path) }
}

/** Opens [path] of the workspace at [origin] in the app, as a tapped notification does. */
private fun openPath(app: ComponentName, origin: String, path: String): Action =
    actionStartActivity(app, actionParametersOf(OPEN_URL_KEY to origin + path))

private fun textStyle(style: TextStyleToken, colors: WidgetColors, color: ColorToken, align: LineAlign) = TextStyle(
    color = colors.provider(color),
    fontSize = style.sp.sp,
    // Glance has three weights: 600 (title) is drawn bold.
    fontWeight = when {
        style.weight >= 600 -> FontWeight.Bold
        style.weight >= 500 -> FontWeight.Medium
        else -> FontWeight.Normal
    },
    textAlign = when (align) {
        LineAlign.Start -> TextAlign.Start
        LineAlign.Center -> TextAlign.Center
        LineAlign.End -> TextAlign.End
    },
    fontFamily = if (style.mono) FontFamily.Monospace else null,
)

private fun LineAlign.horizontal(): Alignment.Horizontal = when (this) {
    LineAlign.Start -> Alignment.Start
    LineAlign.Center -> Alignment.CenterHorizontally
    LineAlign.End -> Alignment.End
}

private fun LineAlign.vertical(): Alignment.Vertical = when (this) {
    LineAlign.Start -> Alignment.Top
    LineAlign.Center -> Alignment.CenterVertically
    LineAlign.End -> Alignment.Bottom
}

private fun BoxAlign.alignment(): Alignment = Alignment(horizontal.horizontal(), vertical.vertical())

private const val DISABLED_ALPHA = 0.5f
private const val BUTTON_TEXT_SP = 13
private const val CELL_TEXT_SP = 15
private val ROUNDED_RADIUS: Dp = 12.dp
private val CELL_RADIUS: Dp = 6.dp

/** Larger than any widget: the corners meet, as CSS's 50% and 999px do. */
private val ROUND_RADIUS: Dp = 1000.dp
private val PROGRESS_HEIGHT: Dp = 6.dp
private val PROGRESS_MIN_WIDTH: Dp = 40.dp
