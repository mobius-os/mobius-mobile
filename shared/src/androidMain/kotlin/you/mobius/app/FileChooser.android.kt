package you.mobius.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File

internal typealias ShowFileChooser = (ValueCallback<Array<Uri>>, FileChooserParams) -> Unit

/** Android's WebView does nothing for `<input type="file">` until a WebChromeClient handles it. */
internal class FileChooserClient(private val show: ShowFileChooser) : WebChromeClient() {
    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        show(filePathCallback, fileChooserParams)
        return true
    }
}

/**
 * Shows the system picker for a page's file input, with the camera offered beside it when the
 * input takes photos or videos, like the menu WebKit shows on iOS. The HTML `capture` attribute
 * opens the camera directly.
 */
@Composable
internal fun rememberFileChooser(): ShowFileChooser {
    val context = LocalContext.current
    val pending = remember { PendingChoice() }
    val launcher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        pending.finish(if (result.resultCode == Activity.RESULT_OK) result.data else null)
    }
    return { callback, params ->
        // WebView ignores every later file input until the callback is called, so always call it.
        pending.finish(null)
        val request = chooserRequest(context, params)
        pending.callback = callback
        pending.captures = request.captures
        try {
            launcher.launch(request.intent)
        } catch (_: ActivityNotFoundException) {
            pending.finish(null)
        }
    }
}

private class Capture(val file: File, val uri: Uri)

private class PendingChoice {
    var callback: ValueCallback<Array<Uri>>? = null
    var captures: List<Capture> = emptyList()

    /** Hands the page what was picked or captured; `null` [data] means cancelled. */
    fun finish(data: Intent?) {
        val callback = callback ?: return
        this.callback = null
        callback.onReceiveValue(data?.let { picked(it) ?: captured() })
        captures = emptyList()
    }

    private fun picked(data: Intent): Array<Uri>? {
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) return Array(clip.itemCount) { clip.getItemAt(it).uri }
        return data.data?.let { arrayOf(it) }
    }

    // Camera apps may return no data at all, so look at which output file was written.
    private fun captured(): Array<Uri>? = captures.firstOrNull { it.file.length() > 0 }?.let { arrayOf(it.uri) }
}

private class ChooserRequest(val intent: Intent, val captures: List<Capture>)

private fun chooserRequest(context: Context, params: FileChooserParams): ChooserRequest {
    val types = mimeTypes(params.acceptTypes)
    val anyType = types.isEmpty()
    val cameraIntents = buildList {
        if (anyType || types.any { it.startsWith("image/") }) {
            add(captureIntent(context, MediaStore.ACTION_IMAGE_CAPTURE, "jpg"))
        }
        if (anyType || types.any { it.startsWith("video/") }) {
            add(captureIntent(context, MediaStore.ACTION_VIDEO_CAPTURE, "mp4"))
        }
    }
    if (params.isCaptureEnabled && cameraIntents.isNotEmpty()) {
        val (intent, capture) = cameraIntents.first()
        return ChooserRequest(intent, listOf(capture))
    }
    val getContent = Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = types.singleOrNull() ?: "*/*"
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
    }
    val chooser = Intent.createChooser(getContent, null).apply {
        putExtra(Intent.EXTRA_INITIAL_INTENTS, cameraIntents.map { it.first }.toTypedArray())
    }
    return ChooserRequest(chooser, cameraIntents.map { it.second })
}

/** The input's `accept` list as MIME types, with extensions like `.pdf` looked up. Empty means any. */
private fun mimeTypes(accept: Array<String>?): List<String> = accept.orEmpty()
    .flatMap { it.split(',') }
    .map { it.trim().lowercase() }
    .filter { it.isNotEmpty() }
    .mapNotNull { if (it.startsWith('.')) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1)) else it }
    .distinct()

private const val UPLOADS_DIR = "uploads"
private const val STALE_CAPTURE_MS = 24 * 60 * 60 * 1000L

/** A camera intent that saves into a new file of ours (see `res/xml/upload_paths.xml`). */
private fun captureIntent(context: Context, action: String, extension: String): Pair<Intent, Capture> {
    val dir = File(context.cacheDir, UPLOADS_DIR).apply { mkdirs() }
    // Earlier captures may still be on their way up, so only clear out old ones.
    val now = System.currentTimeMillis()
    dir.listFiles()?.filter { now - it.lastModified() > STALE_CAPTURE_MS }?.forEach { it.delete() }
    val file = File.createTempFile("capture", ".$extension", dir)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.uploads", file)
    val intent = Intent(action).apply {
        putExtra(MediaStore.EXTRA_OUTPUT, uri)
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    return intent to Capture(file, uri)
}
