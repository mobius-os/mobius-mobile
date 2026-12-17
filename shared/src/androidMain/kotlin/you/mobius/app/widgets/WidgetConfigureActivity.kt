package you.mobius.app.widgets

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import you.mobius.app.MobiusTheme
import you.mobius.app.resources.Res
import you.mobius.app.resources.widget_configure_empty
import you.mobius.app.resources.widget_configure_shortcut
import you.mobius.app.resources.widget_configure_shortcut_description
import you.mobius.app.resources.widget_configure_title

/**
 * Opens when the user adds the Möbius widget from the launcher's widget list: picks which saved
 * spec it shows, or the Möbius shortcut. With no saved specs it says how to make one. Backing out
 * leaves the widget off the home screen. A widget placed from a workspace page already knows its
 * spec, so the screen closes at once for it.
 */
class WidgetConfigureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_CANCELED, result)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        val widgets = AndroidWidgets.get(this)
        val done = {
            setResult(RESULT_OK, result)
            finish()
        }
        setContent {
            MobiusTheme {
                val scope = rememberCoroutineScope()
                var specs by remember { mutableStateOf<List<SavedSpec>?>(null) }
                LaunchedEffect(Unit) {
                    if (widgets.host.claimPendingPin(appWidgetId)) {
                        widgets.placer.redraw(listOf(appWidgetId))
                        done()
                    } else {
                        specs = widgets.host.specs()
                    }
                }
                specs?.let { saved ->
                    WidgetPicker(saved) { specId ->
                        scope.launch {
                            widgets.host.bind(appWidgetId, specId)
                            widgets.placer.redraw(listOf(appWidgetId))
                            done()
                        }
                    }
                }
            }
        }
    }
}

/** The saved specs, and the Möbius shortcut (null) last; [onPick] gets the chosen spec's id. */
@Composable
private fun WidgetPicker(specs: List<SavedSpec>, onPick: (String?) -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Text(
                stringResource(Res.string.widget_configure_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
            )
            if (specs.isEmpty()) {
                Text(
                    stringResource(Res.string.widget_configure_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                items(specs, key = { it.id }) { spec ->
                    PickerRow(spec.title, null) { onPick(spec.id) }
                    HorizontalDivider()
                }
                item(key = "shortcut") {
                    PickerRow(
                        stringResource(Res.string.widget_configure_shortcut),
                        stringResource(Res.string.widget_configure_shortcut_description),
                    ) { onPick(null) }
                }
            }
        }
    }
}

@Composable
private fun PickerRow(title: String, description: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (description != null) {
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
