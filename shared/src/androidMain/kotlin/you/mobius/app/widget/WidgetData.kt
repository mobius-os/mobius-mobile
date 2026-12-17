package you.mobius.app.widget

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * The read-only key a workspace page gave for a widget's live data, and the workspace ([origin]) it
 * came from: the only place it is sent.
 */
@Serializable
internal data class WidgetDataAccess(val origin: String, val key: String)

/** What a workspace's data keys look like; anything else is refused before it is kept or sent. */
private val DATA_KEY = Regex("[A-Za-z0-9_-]{16,256}")

internal fun isWidgetDataKey(key: String): Boolean = DATA_KEY.matches(key)

/** How fetching a widget's data went. */
internal sealed interface DataFetch {
    /** New data. */
    data class Got(val live: WidgetLiveData) : DataFetch

    /** The workspace said no: the key was refused (401) or the widget is gone or has none (404). */
    data object Refused : DataFetch

    /** Offline, timed out or an unusable answer: worth trying again soon. */
    data object Failed : DataFetch
}

// Short, so several widgets fit in one background broadcast (see WidgetLibrary.refreshDue).
private const val TIMEOUT_MILLIS = 5_000
private const val MAX_RESPONSE_BYTES = 64 * 1024

/** The widget [specId]'s latest live data from its workspace ([DataFetch]). */
internal suspend fun fetchWidgetData(access: WidgetDataAccess, specId: String): DataFetch =
    withContext(Dispatchers.IO) {
        try {
            val url = URI("${access.origin}/api/widget-data/$specId").toURL()
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MILLIS
                connection.readTimeout = TIMEOUT_MILLIS
                // A redirect could take the key to another site.
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("X-Widget-Key", access.key)
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    Log.w(WIDGET_LOG, "$specId data: HTTP $status")
                    return@withContext when (status) {
                        HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_NOT_FOUND -> DataFetch.Refused
                        else -> DataFetch.Failed
                    }
                }
                val body = connection.inputStream.use { it.readAtMost(MAX_RESPONSE_BYTES) }
                val live = body?.decodeToString()?.let(::parseWidgetData)
                if (live == null) Log.w(WIDGET_LOG, "$specId data: unusable answer")
                if (live != null) DataFetch.Got(live) else DataFetch.Failed
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the kind: a message could quote the request, key included.
            Log.w(WIDGET_LOG, "$specId data: ${e.javaClass.simpleName}")
            DataFetch.Failed
        }
    }

/** The rest of the stream, or null if it has more than [limit] bytes. */
private fun InputStream.readAtMost(limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) return out.toByteArray()
        out.write(buffer, 0, read)
        if (out.size() > limit) return null
    }
}
