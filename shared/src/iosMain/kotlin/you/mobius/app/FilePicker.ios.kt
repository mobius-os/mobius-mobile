package you.mobius.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.dataWithContentsOfURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCompatible
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerMediaURL
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UIModalPresentationFullScreen
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UniformTypeIdentifiers.UTTypeMovie
import platform.UniformTypeIdentifiers.conformsToType
import platform.WebKit.WKWebView
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** The `pickFiles` message; its data has the file input's `accept`, `multiple` and `capture`. */
internal const val PICK_FILES = "pickFiles"

/**
 * Opens the app's own pickers for the file inputs of pages from [origin], instead of WebKit's
 * Take Photo / Photo Library / Choose File menu: the page lists Camera, Photos and Files itself,
 * each as its own file input. Files shows the Add files screen first, which opens the document
 * picker from Upload files. Clicks on file inputs are cancelled and sent to the app as
 * [PICK_FILES]; the picked files go into the input, which then fires `input` and `change` like
 * any file input, or `cancel` if nothing was picked.
 *
 * [post] is as for [bridgeScript].
 */
internal fun filePickerScript(origin: String, post: String): String =
    """
    (() => {
      if (location.origin !== ${jsString(origin)} || window.__mobiusFilePicker) return;
      Object.defineProperty(window, "__mobiusFilePicker", { value: true });
      const post = $post;
      const bytes = (base64) => Uint8Array.fromBase64
        ? Uint8Array.fromBase64(base64)
        : Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
      window.addEventListener("click", (event) => {
        const input = event.composedPath()[0];
        if (!(input instanceof HTMLInputElement) || input.type !== "file" || input.disabled) return;
        event.preventDefault();
        post(${jsString(PICK_FILES)}, {
          accept: input.accept,
          multiple: input.multiple,
          capture: input.hasAttribute("capture"),
        }).then((picked) => {
          if (!picked) {
            input.dispatchEvent(new Event("cancel", { bubbles: true }));
            return;
          }
          const transfer = new DataTransfer();
          picked.forEach(({ name, type, data }) => transfer.items.add(new File([bytes(data)], name, { type })));
          input.files = transfer.files;
          input.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
          input.dispatchEvent(new Event("change", { bubbles: true }));
        });
      }, true);
    })();
    """.trimIndent()

internal class PickedFile(val name: String, val type: String, val data: NSData)

/** The reply to [PICK_FILES], as a JSON expression; `null` means nothing was picked. */
private fun pickedFilesJs(files: List<PickedFile>?): String = files?.takeIf { it.isNotEmpty() }?.joinToString(
    ",",
    "[",
    "]",
) {
    """{"name":${jsString(
        it.name,
    )},"type":${jsString(it.type)},"data":"${it.data.base64EncodedStringWithOptions(0u)}"}"""
} ?: "null"

/** What a file input accepts, and which picker provides it. */
internal class FileRequest(accept: String, private val multiple: Boolean, private val capture: Boolean) {
    /** The `accept` list as types, with extensions like `.pdf` looked up. Empty means any. */
    private val types = accept.split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .mapNotNull { utType(it) }
        .distinct()
    private val images = types.isEmpty() || types.any { it.conformsToType(UTTypeImage) }
    private val videos = types.isEmpty() || types.any { it.conformsToType(UTTypeMovie) }

    /** Only images or videos: an empty `accept` takes any file, so that's the document picker. */
    private val media =
        types.isNotEmpty() && types.all { it.conformsToType(UTTypeImage) || it.conformsToType(UTTypeMovie) }

    /** The camera takes either photos or videos, so videos only when photos aren't wanted. */
    private val video = videos && !images

    /** Opens the picker from [presenter], and calls [done] with the files, or `null` if cancelled. */
    fun open(presenter: UIViewController, done: (List<PickedFile>?) -> Unit): NSObject {
        val camera = capture && (images || videos) &&
            UIImagePickerController.isSourceTypeAvailable(CAMERA)
        val (controller, delegate) = when {
            camera -> cameraPicker(done)
            media || (capture && (images || videos)) -> photoPicker(done)
            else -> addFilesScreen(presenter, done)
        }
        presenter.presentViewController(controller, animated = true, completion = null)
        return delegate
    }

    private fun cameraPicker(done: (List<PickedFile>?) -> Unit): Pair<UIViewController, NSObject> {
        val delegate = CameraDelegate(done)
        val picker = UIImagePickerController().apply {
            sourceType = CAMERA
            mediaTypes = listOf((if (video) UTTypeMovie else UTTypeImage).identifier)
            this.delegate = delegate
        }
        return picker to delegate
    }

    private fun photoPicker(done: (List<PickedFile>?) -> Unit): Pair<UIViewController, NSObject> {
        val configuration = PHPickerConfiguration().apply {
            filter = when {
                images && videos -> PHPickerFilter.anyFilterMatchingSubfilters(
                    listOf(PHPickerFilter.imagesFilter, PHPickerFilter.videosFilter),
                )

                images -> PHPickerFilter.imagesFilter

                else -> PHPickerFilter.videosFilter
            }
            selectionLimit = if (multiple) 0 else 1
            // JPEG and H.264 rather than HEIC and HEVC, which other browsers and servers may not take.
            preferredAssetRepresentationMode =
                PHPickerConfigurationAssetRepresentationModeCompatible
        }
        val delegate = PhotosDelegate(done)
        val picker = PHPickerViewController(configuration).apply { this.delegate = delegate }
        return picker to delegate
    }

    /**
     * The Add files screen, offering the files uploaded before; Upload files opens the document
     * picker over it, and cancelling that goes back to the screen.
     */
    private fun addFilesScreen(
        presenter: UIViewController,
        done: (List<PickedFile>?) -> Unit,
    ): Pair<UIViewController, NSObject> {
        // Keeps the document picker's delegate, which UIKit holds only weakly.
        val delegates = AddFilesDelegates()
        lateinit var screen: UIViewController
        val finish = { files: List<PickedFile>? ->
            presenter.dismissViewControllerAnimated(true, completion = null)
            done(files)
        }
        val upload = {
            val (picker, delegate) = documentPicker { files ->
                if (files != null) {
                    RecentUploads.add(files)
                    finish(files)
                }
            }
            delegates.documents = delegate
            screen.presentViewController(picker, animated = true, completion = null)
        }
        screen = ComposeUIViewController {
            LaunchedEffect(Unit) { RecentUploads.dropMissing() }
            AddFilesScreen(
                recent = RecentUploads.files.filter(::accepts),
                multiple = multiple,
                thumbnail = RecentUploads::thumbnail,
                onUpload = upload,
                onAdd = { finish(RecentUploads.read(it)) },
                onClose = { finish(null) },
            )
        }.apply { modalPresentationStyle = UIModalPresentationFullScreen }
        return screen to delegates
    }

    private fun accepts(file: RecentFile): Boolean {
        val type = UTType.typeWithMIMEType(file.type) ?: return types.isEmpty()
        return types.isEmpty() || types.any { type.conformsToType(it) }
    }

    private fun documentPicker(done: (List<PickedFile>?) -> Unit): Pair<UIViewController, NSObject> {
        val delegate = DocumentsDelegate(done)
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = types.ifEmpty {
                listOf(UTTypeItem)
            },
            asCopy = true,
        ).apply {
            allowsMultipleSelection = multiple
            this.delegate = delegate
        }
        return picker to delegate
    }
}

private class AddFilesDelegates : NSObject() {
    var documents: NSObject? = null
}

private val CAMERA = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera

private fun utType(accept: String): UTType? = when {
    accept.startsWith('.') -> UTType.typeWithFilenameExtension(accept.drop(1))
    accept == "image/*" -> UTTypeImage
    accept == "video/*" -> UTTypeMovie
    accept == "audio/*" -> UTTypeAudio
    accept.endsWith("/*") -> UTTypeItem
    else -> UTType.typeWithMIMEType(accept)
}

/** The file at [url] as a [PickedFile], with its MIME type from its extension. */
private fun pickedFile(url: NSURL): PickedFile? {
    val data = NSData.dataWithContentsOfURL(url) ?: return null
    val type = url.pathExtension?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }
    return PickedFile(url.lastPathComponent ?: "file", type ?: "application/octet-stream", data)
}

private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)

private class CameraDelegate(private val done: (List<PickedFile>?) -> Unit) :
    NSObject(),
    UIImagePickerControllerDelegateProtocol,
    UINavigationControllerDelegateProtocol {
    override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
        picker.dismissViewControllerAnimated(true, completion = null)
        val movie = didFinishPickingMediaWithInfo[UIImagePickerControllerMediaURL] as? NSURL
        val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
        val file = when {
            movie != null -> pickedFile(movie)

            image != null -> UIImageJPEGRepresentation(image, JPEG_QUALITY)?.let {
                PickedFile("photo.jpg", "image/jpeg", it)
            }

            else -> null
        }
        done(file?.let { listOf(it) })
    }

    override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
        picker.dismissViewControllerAnimated(true, completion = null)
        done(null)
    }
}

private const val JPEG_QUALITY = 0.9

private class PhotosDelegate(private val done: (List<PickedFile>?) -> Unit) :
    NSObject(),
    PHPickerViewControllerDelegateProtocol {
    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, completion = null)
        val results = didFinishPicking.filterIsInstance<PHPickerResult>()
        if (results.isEmpty()) return done(null)
        // Each file loads on a background queue, and its temporary copy is gone once its callback
        // returns, so read it there; then collect them in order on the main queue.
        val files = arrayOfNulls<PickedFile>(results.size)
        var remaining = results.size
        results.forEachIndexed { index, result ->
            val provider = result.itemProvider
            val type = provider.registeredTypeIdentifiers.filterIsInstance<String>().firstOrNull { id ->
                UTType.typeWithIdentifier(id)?.let {
                    it.conformsToType(UTTypeImage) || it.conformsToType(UTTypeMovie)
                } ==
                    true
            }
            val finish = { file: PickedFile? ->
                onMain {
                    files[index] = file
                    if (--remaining == 0) done(files.filterNotNull())
                }
            }
            if (type == null) {
                finish(null)
            } else {
                provider.loadFileRepresentationForTypeIdentifier(type) { url, _ -> finish(url?.let(::pickedFile)) }
            }
        }
    }
}

private class DocumentsDelegate(private val done: (List<PickedFile>?) -> Unit) :
    NSObject(),
    UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        done(didPickDocumentsAtURLs.filterIsInstance<NSURL>().mapNotNull(::pickedFile))
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        done(null)
    }
}

/** Picks files for the web view's file inputs, one request at a time. */
internal class FilePicker {
    /** The open picker's delegate, which UIKit holds only weakly, and the reply it owes. */
    private var active: NSObject? = null
    private var reply: ((String) -> Unit)? = null
    private var requests = 0

    fun pick(webView: WKWebView, request: FileRequest, respond: (String) -> Unit) {
        // A page can't open two pickers at once, but settle any earlier request all the same.
        finish(null)
        val presenter = webView.window?.rootViewController?.topmost() ?: return respond(pickedFilesJs(null))
        val id = ++requests
        reply = respond
        active = request.open(presenter) { files -> if (id == requests) finish(files) }
    }

    private fun finish(files: List<PickedFile>?) {
        val respond = reply ?: return
        reply = null
        active = null
        respond(pickedFilesJs(files))
    }
}

internal fun UIViewController.topmost(): UIViewController = presentedViewController?.topmost() ?: this
