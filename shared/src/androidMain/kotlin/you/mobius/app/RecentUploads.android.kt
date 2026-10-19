package you.mobius.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val THUMBNAIL_SIZE = 512

/**
 * The files uploaded through the document picker, for the Add files screen. Each keeps a
 * persisted read grant for its document URI, so the page can get it again after a restart.
 */
internal class RecentUploads(context: Context, private val store: KeyValueStore) {
    private val resolver = context.applicationContext.contentResolver

    var files by mutableStateOf(store.loadRecentFiles())
        private set

    /** Puts files just picked from the document picker first. */
    fun add(uris: Array<Uri>) {
        val added = uris.mapNotNull { uri ->
            // Only documents from the document picker can be kept; others are just not remembered.
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                .getOrNull() ?: return@mapNotNull null
            RecentFile(uri.toString(), displayName(uri) ?: "file", resolver.getType(uri) ?: "application/octet-stream")
        }
        update(addRecentFiles(files, added))
    }

    /** Puts [picked] recent files first again. */
    fun bump(picked: List<RecentFile>) = update(addRecentFiles(files, picked))

    /** Forgets files that were deleted, or whose grant was revoked, since they were uploaded. */
    suspend fun dropMissing() {
        val current = files
        val missing = withContext(Dispatchers.IO) {
            val granted = resolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
            current.filter { it.id !in granted || displayName(it.id.toUri()) == null }
        }
        if (missing.isNotEmpty()) update(files - missing.toSet())
    }

    suspend fun thumbnail(file: RecentFile): ImageBitmap? {
        if (!file.type.startsWith("image/") && !file.type.startsWith("video/")) return null
        return withContext(Dispatchers.IO) {
            runCatching { loadThumbnail(file.id.toUri(), file.type) }.getOrNull()?.asImageBitmap()
        }
    }

    private fun loadThumbnail(uri: Uri, type: String): Bitmap? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
            resolver.loadThumbnail(uri, Size(THUMBNAIL_SIZE, THUMBNAIL_SIZE), null)

        type.startsWith("image/") -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMBNAIL_SIZE) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }

        else -> null
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun update(new: List<RecentFile>) {
        (files - new.toSet()).forEach { gone ->
            runCatching {
                resolver.releasePersistableUriPermission(gone.id.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        files = new
        store.saveRecentFiles(new)
    }
}
