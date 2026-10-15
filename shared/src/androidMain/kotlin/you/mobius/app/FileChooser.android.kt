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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.FileProvider
import java.io.File
import mobius.shared.generated.resources.Res
import mobius.shared.generated.resources.ic_camera
import mobius.shared.generated.resources.ic_files
import mobius.shared.generated.resources.ic_photos
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.vectorResource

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
 * Shows a Camera / Photos / Files menu for a page's file input at the bottom of the screen, like
 * the menu WebKit shows on iOS. It lists only the sources that fit the input's `accept` types; when
 * only one fits, that opens straight away, and the HTML `capture` attribute opens the camera directly.
 */
@Composable
internal fun rememberFileChooser(): FileChooser {
    val context = LocalContext.current
    val pending = remember { PendingChoice() }
    val launcher = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        pending.finish(if (result.resultCode == Activity.RESULT_OK) result.data else null)
    }
    val chooser = remember { FileChooser(context, launcher, pending) }
    chooser.Menu()
    return chooser
}

internal class FileChooser(
    private val context: Context,
    private val launcher: ActivityResultLauncher<Intent>,
    private val pending: PendingChoice,
) {
    private var menu by mutableStateOf<FileRequest?>(null)

    fun show(callback: ValueCallback<Array<Uri>>, params: FileChooserParams) {
        // WebView ignores every later file input until the callback is called, so always call it.
        pending.finish(null)
        pending.callback = callback
        val request = FileRequest(params)
        val direct = if (params.isCaptureEnabled && FileSource.Camera in request.sources) {
            FileSource.Camera
        } else {
            request.sources.singleOrNull()
        }
        if (direct != null) open(request, direct) else menu = request
    }

    private fun open(request: FileRequest, source: FileSource) {
        val intent = when (source) {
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

    @Composable
    fun Menu() {
        val request = menu ?: return
        val density = LocalDensity.current
        val position = remember(density) { BottomStart(with(density) { MENU_MARGIN.roundToPx() }) }
        Popup(
            popupPositionProvider = position,
            onDismissRequest = {
                menu = null
                pending.finish(null)
            },
            properties = PopupProperties(focusable = true),
        ) {
            val appear = remember { MutableTransitionState(false).apply { targetState = true } }
            AnimatedVisibility(
                appear,
                enter =
                    fadeIn() + scaleIn(initialScale = 0.92f, transformOrigin = TransformOrigin(0f, 1f)),
            ) {
                FileSourceMenu(request) { source ->
                    menu = null
                    open(request, source)
                }
            }
        }
    }
}

private val MENU_MARGIN = 16.dp

/**
 * Pins the menu to the bottom start corner of the window. Popup windows get the window's visible
 * area, so this is above the navigation bar and the keyboard.
 */
private class BottomStart(private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = if (layoutDirection ==
            LayoutDirection.Ltr
        ) {
            margin
        } else {
            windowSize.width - popupContentSize.width - margin
        }
        return IntOffset(x, windowSize.height - popupContentSize.height - margin)
    }
}

private enum class FileSource(val icon: DrawableResource) {
    Camera(Res.drawable.ic_camera),
    Photos(Res.drawable.ic_photos),
    Files(Res.drawable.ic_files),
}

private val MenuBackground = Color(0xFF1C1C1C)
private val MenuBorder = Color.White.copy(alpha = 0.08f)

@Composable
private fun FileSourceMenu(request: FileRequest, onPick: (FileSource) -> Unit) {
    Column(
        modifier = Modifier
            .width(200.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MenuBackground)
            .border(1.dp, MenuBorder, RoundedCornerShape(16.dp))
            .padding(6.dp),
    ) {
        request.sources.forEach { source ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onPick(source) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    vectorResource(source.icon),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(request.title(source), color = Color.White, fontSize = 14.sp)
            }
        }
    }
}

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

    val sources = buildList {
        if (images || videos) {
            add(FileSource.Camera)
            add(FileSource.Photos)
        }
        add(FileSource.Files)
    }

    fun title(source: FileSource) = when (source) {
        FileSource.Camera -> if (video) "Record video" else "Camera"
        FileSource.Photos -> "Photos"
        FileSource.Files -> "Files"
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
