package you.mobius.app

import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLContentModificationDateKey
import platform.Foundation.NSURLFileSizeKey
import platform.Foundation.NSURLIsDirectoryKey
import platform.Foundation.URLByAppendingPathComponent
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.darwin.NSObject
import platform.posix.memcpy

private val RESOURCE_KEYS = listOf(NSURLIsDirectoryKey, NSURLFileSizeKey, NSURLContentModificationDateKey)

/**
 * Shared folders through the Files app's folder picker. A location is a bookmark of the picked
 * folder (base64), which opens it again after a restart; each use opens the folder's security
 * scope for as long as it runs. [presenter] is the view controller to show the picker from.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosFolderAccess(private val presenter: () -> UIViewController?) : FolderAccess {
    /** The open picker's delegate, which UIKit holds only weakly. */
    private var delegate: FolderPickerDelegate? = null

    override var onLocationRenewed: (old: String, new: String) -> Unit = { _, _ -> }

    override suspend fun pick(): PickedFolder? {
        val controller = presenter() ?: return null
        val url = suspendCancellableCoroutine<NSURL?> { continuation ->
            // A page can't open two pickers at once, but settle any earlier request all the same.
            delegate?.done?.invoke(null)
            val picked = FolderPickerDelegate { url ->
                delegate = null
                if (continuation.isActive) continuation.resume(url)
            }
            delegate = picked
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder), asCopy = false)
            picker.delegate = picked
            controller.presentViewController(picker, animated = true, completion = null)
        } ?: return null
        val bookmark = url.bookmark() ?: throw FolderException("device_error", "The phone could not keep this folder.")
        return PickedFolder(bookmark, url.lastPathComponent ?: "Folder")
    }

    override fun list(location: String, path: List<String>): List<FolderEntry> = inFolder(location) { root ->
        val url = root.at(path)
        if (!url.isDirectory(path)) throw FolderException("wrong_kind", "\"${path.joinToString("/")}\" is a file.")
        val children = NSFileManager.defaultManager.contentsOfDirectoryAtURL(
            url,
            includingPropertiesForKeys = RESOURCE_KEYS,
            options = 0u,
            error = null,
        ) ?: throw FolderException("device_error", "The phone could not list \"${path.joinToString("/")}\".")
        children.filterIsInstance<NSURL>().map { it.entry() }
    }

    override fun entry(location: String, path: List<String>): FolderEntry = inFolder(location) { root ->
        val url = root.at(path)
        url.isDirectory(path)
        url.entry()
    }

    override fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes = inFolder(
        location,
    ) { root ->
        val url = root.at(path)
        if (url.isDirectory(path)) throw FolderException("wrong_kind", "\"${path.joinToString("/")}\" is a folder.")
        val size = url.entry().size ?: 0
        val handle = NSFileHandle.fileHandleForReadingFromURL(url, error = null)
            ?: throw FolderException("device_error", "The phone could not open \"${path.joinToString("/")}\".")
        // The methods with an error out-parameter: the older ones raise an Objective-C exception
        // when reading fails (say, a cloud file that isn't downloaded), which crashes the app.
        try {
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                val data = if (handle.seekToOffset(offset.coerceAtMost(size).toULong(), error.ptr)) {
                    handle.readDataUpToLength(length.toULong(), error.ptr)
                } else {
                    null
                }
                if (error.value != null) {
                    throw FolderException("device_error", "The phone could not read \"${path.joinToString("/")}\".")
                }
                FileBytes(size, data?.toByteArray() ?: ByteArray(0))
            }
        } finally {
            handle.closeAndReturnError(null)
        }
    }

    // The bookmark is all the app keeps; forgetting the folder is removing it.
    override fun release(location: String) = Unit

    private fun <T> inFolder(location: String, use: (NSURL) -> T): T {
        val needsPermission = FolderException(
            "needs_permission",
            "The phone no longer lets the app open this folder. Pick it again.",
        )
        val root = resolve(location) ?: throw needsPermission
        val scoped = root.startAccessingSecurityScopedResource()
        try {
            // A bookmark can still resolve when the app may no longer open the folder (or its
            // provider is gone); then nothing inside it can be found, and picking it again helps.
            if (!root.checkResourceIsReachableAndReturnError(null)) throw needsPermission
            return use(root)
        } finally {
            if (scoped) root.stopAccessingSecurityScopedResource()
        }
    }

    /**
     * The folder a bookmark stands for. iOS marks a bookmark stale when the folder moved or its
     * provider changed; it still opens the folder, but has to be made again or it stops working,
     * so the new one replaces it through [onLocationRenewed].
     */
    private fun resolve(location: String): NSURL? = memScoped {
        val bookmark = NSData.create(base64EncodedString = location, options = 0u) ?: return null
        val stale = alloc<BooleanVar>()
        val root = NSURL.URLByResolvingBookmarkData(
            bookmark,
            options = 0u,
            relativeToURL = null,
            bookmarkDataIsStale = stale.ptr,
            error = null,
        ) ?: return null
        if (stale.value) root.bookmark()?.let { onLocationRenewed(location, it) }
        root
    }
}

/** A bookmark of this folder (base64) that opens it again, also after a restart. */
@OptIn(ExperimentalForeignApi::class)
private fun NSURL.bookmark(): String? {
    val scoped = startAccessingSecurityScopedResource()
    try {
        return bookmarkDataWithOptions(0u, includingResourceValuesForKeys = null, relativeToURL = null, error = null)
            ?.base64EncodedStringWithOptions(0u)
    } finally {
        if (scoped) stopAccessingSecurityScopedResource()
    }
}

private fun NSURL.at(path: List<String>): NSURL = path.fold(this) { url, name ->
    url.URLByAppendingPathComponent(name) ?: url
}

/** Whether this is a folder; throws not_found if nothing is there. */
@OptIn(ExperimentalForeignApi::class)
private fun NSURL.isDirectory(path: List<String>): Boolean {
    val values = resourceValuesForKeys(listOf(NSURLIsDirectoryKey), error = null)
        ?: throw FolderException("not_found", "Nothing is at \"${path.joinToString("/")}\" in this folder.")
    return values[NSURLIsDirectoryKey].asFlag()
}

@OptIn(ExperimentalForeignApi::class)
private fun NSURL.entry(): FolderEntry {
    val values = resourceValuesForKeys(RESOURCE_KEYS, error = null).orEmpty()
    val name = lastPathComponent ?: ""
    if (values[NSURLIsDirectoryKey].asFlag()) return FolderEntry(name, isFolder = true)
    return FolderEntry(
        name = name,
        isFolder = false,
        size = values[NSURLFileSizeKey].asLong(),
        modified = (values[NSURLContentModificationDateKey] as? NSDate)?.let {
            (it.timeIntervalSince1970 * 1000).toLong()
        },
        type = pathExtension?.takeIf { it.isNotEmpty() }?.let {
            UTType.typeWithFilenameExtension(it)?.preferredMIMEType
        },
    )
}

private fun Any?.asFlag(): Boolean = when (this) {
    is Boolean -> this
    is NSNumber -> boolValue
    else -> false
}

private fun Any?.asLong(): Long? = when (this) {
    is Number -> toLong()
    is NSNumber -> longLongValue
    else -> null
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}

private class FolderPickerDelegate(val done: (NSURL?) -> Unit) :
    NSObject(),
    UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        done(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        done(null)
    }
}
