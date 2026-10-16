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
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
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
 * Opens the source a page's file input asks for: the page lists Camera, Photos and Files itself,
 * each as its own file input. The HTML `capture` attribute opens the camera, an input that takes
 * only images or videos opens the photo picker, and anything else opens the document picker.
 */
@Composable
internal fun rememberFileChooser(): FileChooser {
    val context = LocalContext.current
    val pending = remember { PendingChoice() }
    val launcher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        pending.finish(if (result.resultCode == Activity.RESULT_OK) result.data else null)
    }
    return remember { FileChooser(context, launcher, pending) }
}

internal class FileChooser(
    private val context: Context,
    private val launcher: ActivityResultLauncher<Intent>,
    private val pending: PendingChoice,
) {
    fun show(callback: ValueCallback<Array<Uri>>, params: FileChooserParams) {
        // WebView ignores every later file input until the callback is called, so always call it.
        pending.finish(null)
        pending.callback = callback
        val request = FileRequest(params)
        val intent = when (request.source(params.isCaptureEnabled)) {
            FileSource.Camera -> captureIntent(context, request.video).also { pending.capture = it.second }.first
            FileSource.Photos -> request.photosIntent(context)
            FileSource.Files -> request.filesIntent()
        }
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pending.finish(null)
        }
    }
}

private enum class FileSource { Camera, Photos, Files }

internal class Capture(val file: File, val uri: Uri)

internal class PendingChoice {
    var callback: ValueCallback<Array<Uri>>? = null
    var capture: Capture? = null

    /** Hands the page what was picked or captured; `null` [data] means cancelled. */
    fun finish(data: Intent?) {
        val callback = callback ?: return
        this.callback = null
        callback.onReceiveValue(data?.let { picked(it) ?: captured() })
        capture = null
    }

    private fun picked(data: Intent): Array<Uri>? {
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) return Array(clip.itemCount) { clip.getItemAt(it).uri }
        return data.data?.let { arrayOf(it) }
    }

    // Camera apps may return no data at all, so look at whether the output file was written.
    private fun captured(): Array<Uri>? = capture?.takeIf { it.file.length() > 0 }?.let { arrayOf(it.uri) }
}

/** What a file input accepts, and which sources can provide it. */
private class FileRequest(params: FileChooserParams) {
    private val types = mimeTypes(params.acceptTypes)
    private val multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
    private val images = types.isEmpty() || types.any { it.startsWith("image/") }
    private val videos = types.isEmpty() || types.any { it.startsWith("video/") }

    /** Android's camera intents take either photos or videos, so videos only when photos aren't wanted. */
    val video = videos && !images

    /** Only images or videos: an empty `accept` takes any file, so that's the document picker. */
    private val media = types.isNotEmpty() && types.all { it.startsWith("image/") || it.startsWith("video/") }

    fun source(capture: Boolean) = when {
        capture && (images || videos) -> FileSource.Camera
        media -> FileSource.Photos
        else -> FileSource.Files
    }

    /** The system photo picker. */
    fun photosIntent(context: Context): Intent {
        val type = types.singleOrNull()
        val mediaType = when {
            type != null && !type.endsWith("/*") -> PickVisualMedia.SingleMimeType(type)
            images && videos -> PickVisualMedia.ImageAndVideo
            images -> PickVisualMedia.ImageOnly
            else -> PickVisualMedia.VideoOnly
        }
        val request = PickVisualMediaRequest(mediaType)
        return if (multiple) {
            PickMultipleVisualMedia().createIntent(context, request)
        } else {
            PickVisualMedia().createIntent(context, request)
        }
    }

    /** The system document picker. */
    fun filesIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = types.singleOrNull() ?: "*/*"
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    }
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
private fun captureIntent(context: Context, video: Boolean): Pair<Intent, Capture> {
    val dir = File(context.cacheDir, UPLOADS_DIR).apply { mkdirs() }
    // Earlier captures may still be on their way up, so only clear out old ones.
    val now = System.currentTimeMillis()
    dir.listFiles()?.filter { now - it.lastModified() > STALE_CAPTURE_MS }?.forEach { it.delete() }
    val file = File.createTempFile("capture", if (video) ".mp4" else ".jpg", dir)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.uploads", file)
    val action = if (video) MediaStore.ACTION_VIDEO_CAPTURE else MediaStore.ACTION_IMAGE_CAPTURE
    val intent = Intent(action).apply {
        putExtra(MediaStore.EXTRA_OUTPUT, uri)
        clipData = ClipData.newRawUri(null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    return intent to Capture(file, uri)
}
