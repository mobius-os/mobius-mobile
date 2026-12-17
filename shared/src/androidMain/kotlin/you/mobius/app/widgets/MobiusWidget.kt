package you.mobius.app.widgets

import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.state.GlanceStateDefinition
import org.jetbrains.compose.resources.getString
import you.mobius.app.resources.Res
import you.mobius.app.resources.widget_cannot_draw
import you.mobius.app.resources.widget_default_text
import you.mobius.app.resources.widget_default_title
import you.mobius.app.resources.widget_empty_cell
import you.mobius.app.resources.widget_engine_failed
import you.mobius.app.resources.widget_removed
import you.mobius.app.resources.widget_timed_out

/**
 * The app's one home-screen widget. Each placed copy shows a saved spec (see [WidgetHost]) with
 * the generic renderer ([WidgetTreeContent]), so a new widget never needs an app update. A copy
 * with no spec is the Möbius shortcut, which opens the app.
 *
 * Trees are made ahead for all three size classes, and Glance draws the one for each of
 * [sizeMode]'s sizes; the launcher shows the one that fits.
 */
internal class MobiusWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL_SIZE, MEDIUM_SIZE, LARGE_SIZE))

    // The widget's data is in WidgetStore, not in Glance's per-widget state.
    override val stateDefinition: GlanceStateDefinition<*>? = null

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgets = AndroidWidgets.get(context)
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // A new hour or day for a widget with `refresh`, or a widget with no trees yet.
        widgets.host.refreshIfStale(appWidgetId)
        val texts = WidgetDrawTexts.load()
        val app = launchComponent(context)
        provideContent {
            // A running session doesn't call provideGlance again, so the store's changes redraw it.
            val version by widgets.store.changes.collectAsState()
            val instance = remember(version) { widgets.store.instance(appWidgetId) }
            val spec = remember(version) { instance?.specId?.let(widgets.store::spec) }
            val size = LocalSize.current.let { WidgetSize.of(it.width.value, it.height.value) }
            WidgetContent(instance, spec, size, texts, app)
        }
    }

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        AndroidWidgets.get(context).host.forget(GlanceAppWidgetManager(context).getAppWidgetId(glanceId))
    }

    companion object {
        // About 2×2, 4×2 and 4×4 launcher cells; WidgetSize.of maps them to small, medium and large.
        val SMALL_SIZE = DpSize(150.dp, 150.dp)
        val MEDIUM_SIZE = DpSize(320.dp, 150.dp)
        val LARGE_SIZE = DpSize(320.dp, 320.dp)
    }
}

/** Declared in the manifest with xml/mobius_widget_info. */
class MobiusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MobiusWidget()
}

/** A tap on a widget's button: one turn of its script, then the widget draws the new trees. */
class WidgetTapCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val action = parameters[ACTION_KEY] ?: return
        val size = WidgetSize.fromKey(parameters[SIZE_KEY]) ?: return
        val widgets = AndroidWidgets.get(context)
        widgets.host.tap(GlanceAppWidgetManager(context).getAppWidgetId(glanceId), size, action)
        MobiusWidget().update(context, glanceId)
    }

    companion object {
        /** The tapped action, `{name, args}` as JSON. */
        val ACTION_KEY = ActionParameters.Key<String>("action")

        /** The size class the tapped tree was made for. */
        val SIZE_KEY = ActionParameters.Key<String>("size")
    }
}

/**
 * The app's launch activity: :shared can't name MainActivity, which is in :androidApp. It opens a
 * workspace page given as the [OPEN_URL_KEY] extra, as for a tapped notification.
 */
internal fun launchComponent(context: Context): ComponentName? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.component

/** The extra the app's MainActivity opens (EXTRA_URL in :androidApp). */
internal val OPEN_URL_KEY = ActionParameters.Key<String>("url")

/** The texts a widget draws, read ahead because Glance draws outside the app's Compose UI. */
internal data class WidgetDrawTexts(
    val defaultTitle: String,
    val defaultText: String,
    val removed: String,
    val timedOut: String,
    val engineFailed: String,
    val cannotDraw: String,
    val emptyCell: String,
) {
    /** What to show for [problem]: the runtime's own message, or the host's. */
    fun problem(problem: WidgetProblem): String = when (problem.kind) {
        WidgetProblem.Kind.Runtime -> problem.message.ifEmpty { engineFailed }
        WidgetProblem.Kind.TimedOut -> timedOut
        WidgetProblem.Kind.EngineFailed -> engineFailed
    }

    companion object {
        suspend fun load() = WidgetDrawTexts(
            defaultTitle = getString(Res.string.widget_default_title),
            defaultText = getString(Res.string.widget_default_text),
            removed = getString(Res.string.widget_removed),
            timedOut = getString(Res.string.widget_timed_out),
            engineFailed = getString(Res.string.widget_engine_failed),
            cannotDraw = getString(Res.string.widget_cannot_draw),
            emptyCell = getString(Res.string.widget_empty_cell),
        )
    }
}
