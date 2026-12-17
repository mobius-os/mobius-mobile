package you.mobius.app.widget

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.MobiusTheme
import you.mobius.app.resources.Res
import you.mobius.app.resources.widget_picker_cancel
import you.mobius.app.resources.widget_picker_empty
import you.mobius.app.resources.widget_picker_sizes
import you.mobius.app.resources.widget_picker_title

/**
 * Picks which of the runtime-made widgets a placed copy shows: when it's placed, when it's tapped
 * with nothing chosen, and from the launcher's "Reconfigure".
 */
class WidgetPickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        // Backing out of the picker when placing a copy takes it off the home screen again.
        setResult(Activity.RESULT_CANCELED)
        val widgets = WidgetLibrary.all(this)
        setContent {
            MobiusTheme {
                Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Text(
                        stringResource(Res.string.widget_picker_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        modifier = Modifier.padding(24.dp),
                    )
                    if (widgets.isEmpty()) {
                        Text(
                            stringResource(Res.string.widget_picker_empty),
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        items(widgets, key = { it.id }) { spec ->
                            Column(
                                Modifier.fillMaxWidth().clickable {
                                    choose(appWidgetId, spec.id)
                                }.padding(horizontal = 24.dp, vertical = 16.dp),
                            ) {
                                Text(spec.title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(Res.string.widget_picker_sizes, spec.sizes.joinToString { it.key }),
                                    color = Color.White.copy(alpha = 0.6f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                        }
                    }
                    TextButton(onClick = ::finish, modifier = Modifier.padding(16.dp)) {
                        Text(stringResource(Res.string.widget_picker_cancel))
                    }
                }
            }
        }
    }

    private fun choose(appWidgetId: Int, specId: String) {
        lifecycleScope.launch {
            WidgetLibrary.show(
                applicationContext,
                GlanceAppWidgetManager(applicationContext).getGlanceIdBy(appWidgetId),
                specId,
            )
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }
}

private const val EXTRA_SPEC = "you.mobius.app.widget.SPEC"

/** Asks the launcher to add a copy showing a widget, for `MobiusNative.widgets.pin`. */
internal object WidgetPins {
    /** False when the launcher can't (Android 7, or a launcher without pinning); the user adds it by hand then. */
    fun request(context: Context, specId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val manager = AppWidgetManager.getInstance(context)
        if (!manager.isRequestPinAppWidgetSupported) return false
        // Mutable: the system adds the new copy's id to it.
        val callback = PendingIntent.getBroadcast(
            context,
            specId.hashCode(),
            Intent(context, WidgetPinnedReceiver::class.java).putExtra(EXTRA_SPEC, specId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return manager.requestPinAppWidget(ComponentName(context, MobiusWidgetReceiver::class.java), null, callback)
    }
}

/** The launcher added the copy [WidgetPins] asked for: it shows the widget it was asked for. */
class WidgetPinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val specId = intent.getStringExtra(EXTRA_SPEC)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || specId == null) return
        finishAsync(context) { appContext ->
            WidgetLibrary.show(appContext, GlanceAppWidgetManager(appContext).getGlanceIdBy(appWidgetId), specId)
        }
    }
}
