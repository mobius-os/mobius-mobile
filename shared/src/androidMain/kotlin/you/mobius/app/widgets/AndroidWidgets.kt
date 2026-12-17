package you.mobius.app.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.glance.appwidget.GlanceAppWidgetManager
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import you.mobius.app.SharedPreferencesStore

/** What the app's widgets share: one store, one host (so taps are one turn at a time) and the bridge. */
internal class AndroidWidgets private constructor(context: Context) {
    val store = WidgetStore(SharedPreferencesStore(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)))
    val host = WidgetHost(
        store = store,
        engine = QuickJsWidgetEngine(),
        platform = "android",
        now = System::currentTimeMillis,
        tzOffset = { time -> TimeZone.getDefault().getOffset(time) / 60_000 },
    )
    val placer = AndroidWidgetPlacer(context)
    val bridge = WidgetBridge(host, placer)

    companion object {
        private const val PREFS_NAME = "mobius_widgets"

        @Volatile
        private var instance: AndroidWidgets? = null

        fun get(context: Context): AndroidWidgets = instance ?: synchronized(this) {
            instance ?: AndroidWidgets(context.applicationContext).also { instance = it }
        }
    }
}

/** Places widgets with the launcher and draws them again through Glance. */
internal class AndroidWidgetPlacer(private val context: Context) : WidgetPlacer {
    override suspend fun pin(specId: String, size: WidgetSize?): PinResult {
        // The launcher picks the size; the user resizes the widget, and it draws the layout for that.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return PinResult.Unsupported
        val manager = AppWidgetManager.getInstance(context)
        if (!manager.isRequestPinAppWidgetSupported) return PinResult.Unsupported
        val provider = ComponentName(context, MobiusWidgetReceiver::class.java)
        val requested = manager.requestPinAppWidget(provider, null, pinnedCallback(specId))
        return if (requested) PinResult.Requested else PinResult.Unsupported
    }

    override suspend fun redraw(appWidgetIds: Collection<Int>) {
        if (appWidgetIds.isEmpty()) return
        val glance = GlanceAppWidgetManager(context)
        appWidgetIds.forEach { id ->
            // A widget the launcher no longer has can't be drawn; it's forgotten when it's deleted.
            runCatching { MobiusWidget().update(context, glance.getGlanceIdBy(id)) }
        }
    }

    /**
     * Tells [WidgetPinnedReceiver] which spec a newly placed widget shows. The system adds the new
     * widget's id to it, so it must be mutable; it's explicit, so nothing else can receive it.
     */
    private fun pinnedCallback(specId: String): PendingIntent {
        val intent = Intent(context, WidgetPinnedReceiver::class.java)
            // A PendingIntent per spec: two placed at once must not share one.
            .setData(Uri.Builder().scheme("mobius-widget").authority("pin").appendPath(specId).build())
            .putExtra(EXTRA_SPEC_ID, specId)
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
    }
}

private const val EXTRA_SPEC_ID = "you.mobius.app.widgets.SPEC_ID"

/** The user accepted placing a widget: it shows the spec it was placed for. */
class WidgetPinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val specId = intent.getStringExtra(EXTRA_SPEC_ID)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || specId == null) return
        val widgets = AndroidWidgets.get(context)
        val pending = goAsync()
        widgetScope.launch {
            try {
                widgets.host.bind(appWidgetId, specId, keepIfSame = true)
                widgets.placer.redraw(listOf(appWidgetId))
            } finally {
                pending.finish()
            }
        }
    }
}

/** For widget work started by broadcasts, which outlives the receiver's onReceive. */
internal val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
