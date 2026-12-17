package you.mobius.app.widget

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

internal const val WIDGET_LOG = "MobiusWidget"

/** The script's `ctx` now: today's local date, the time and the widget's [live] data. */
internal fun widgetContext(live: WidgetLiveData?): WidgetContext {
    val now = Calendar.getInstance()
    return WidgetContext(localHour(now).substringBefore('T'), now.timeInMillis, live?.data, live?.at)
}

/** The local hour of [time], `YYYY-MM-DDTHH`: when a view was made, for [isViewStale]. */
internal fun localHour(time: Calendar = Calendar.getInstance()): String = String.format(
    Locale.ROOT,
    "%04d-%02d-%02dT%02d",
    time.get(Calendar.YEAR),
    time.get(Calendar.MONTH) + 1,
    time.get(Calendar.DAY_OF_MONTH),
    time.get(Calendar.HOUR_OF_DAY),
)

/** A device without a JS sandbox (Android 8 and later, with a recent WebView, has one). */
class ScriptsUnsupported : Exception("JavaScriptSandbox unsupported")

/**
 * Runs widget scripts in androidx.javascriptengine: V8 in WebView's isolated process, with no
 * network, storage or DOM. The sandbox stays connected; each run gets a fresh isolate, so widgets
 * can't see each other's globals.
 */
internal object WidgetScripts {
    private const val TIMEOUT_MILLIS = 2_000L
    private const val MAX_HEAP_BYTES = 16L * 1024 * 1024

    private val lock = Mutex()
    private var sandbox: JavaScriptSandbox? = null

    suspend fun run(
        context: Context,
        spec: WidgetSpec,
        state: JsonObject?,
        action: JsonObject?,
        live: WidgetLiveData?,
    ): ReducerResult {
        val started = System.nanoTime()
        val json = evaluate(context, reducerProgram(spec, state, action, widgetContext(live)))
        Log.d(WIDGET_LOG, "${spec.id} ${action?.get("name")}: ${(System.nanoTime() - started) / 1_000_000} ms")
        return parseReducerResult(json)
    }

    private suspend fun evaluate(context: Context, code: String): String = lock.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !JavaScriptSandbox.isSupported()) {
            throw ScriptsUnsupported()
        }
        val connected = sandbox ?: JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).await()
            .also { sandbox = it }
        val parameters = IsolateStartupParameters().apply {
            if (connected.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) {
                maxHeapSizeBytes = MAX_HEAP_BYTES
            }
        }
        try {
            connected.createIsolate(parameters).use { isolate ->
                withTimeout(TIMEOUT_MILLIS) { isolate.evaluateJavaScriptAsync(code).await() }
            }
        } catch (e: IllegalStateException) {
            // The sandbox process died (or was closed): connect again next time.
            sandbox = null
            throw e
        }
    }
}
