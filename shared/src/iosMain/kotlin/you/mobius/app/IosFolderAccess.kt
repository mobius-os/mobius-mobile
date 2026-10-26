package you.mobius.app

import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSDataWritingWithoutOverwriting
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorWritingForReplacing
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileNoSuchFileError
import platform.Foundation.NSFileReadNoSuchFileError
import platform.Foundation.NSFileWriteFileExistsError
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLContentModificationDateKey
import platform.Foundation.NSURLFileSizeKey
import platform.Foundation.NSURLIsDirectoryKey
import platform.Foundation.NSURLIsWritableKey
import platform.Foundation.URLByAppendingPathComponent
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private val RESOURCE_KEYS = listOf(NSURLIsDirectoryKey, NSURLFileSizeKey, NSURLContentModificationDateKey)

/**
 * Shared folders through the Files app's folder picker. A location is a bookmark of the picked
 * folder (base64), which opens it again after a restart; each use opens the folder's security
 * scope for as long as it runs. [presenter] is the view controller to show the picker from.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosFolderAccess(private val presenter: () -> UIViewController?) : FolderAccess {
    /** The picker on screen, with its delegate, which UIKit holds only weakly. */
    private var open: OpenPicker? = null

    override var onLocationRenewed: (old: String, new: String) -> Unit = { _, _ -> }

    override suspend fun pick(write: Boolean): PickedFolder? {
        val url = suspendCancellableCoroutine<NSURL?> { continuation ->
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder), asCopy = false)
            lateinit var opened: OpenPicker
            opened = OpenPicker(picker) { url ->
                if (open === opened) open = null
                if (continuation.isActive) continuation.resume(url)
            }
            val earlier = open
            open = opened
            val show = {
                val controller = presenter()
                if (controller == null) {
                    opened.done(null)
                } else {
                    controller.presentViewController(picker, animated = true, completion = null)
                }
            }
            // A page can't open two pickers at once, but settle any earlier request all the same,
            // and close its picker first: a screen can't show a second one over it.
            if (earlier == null) {
                show()
            } else {
                earlier.done(null)
                earlier.close(show)
            }
            // The page went away (the web view closed): don't leave its picker on screen.
            continuation.invokeOnCancellation {
                dispatch_async(dispatch_get_main_queue()) {
                    if (open === opened) open = null
                    opened.close {}
                }
            }
        } ?: return null
        val bookmark = url.bookmark() ?: throw FolderException(FolderProblem.CannotKeep)
        return PickedFolder(bookmark, url.lastPathComponent, write && url.isWritable())
    }

    override fun list(location: String, path: List<String>): List<FolderEntry> = inFolder(location) { root ->
        val url = root.at(path)
        if (!url.isDirectory(path)) throw FolderException(FolderProblem.IsAFile, path)
        val children = NSFileManager.defaultManager.contentsOfDirectoryAtURL(
            url,
            includingPropertiesForKeys = RESOURCE_KEYS,
            options = 0u,
            error = null,
        ) ?: throw FolderException(FolderProblem.CannotRead, path)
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
        if (url.isDirectory(path)) throw FolderException(FolderProblem.IsAFolder, path)
        val handle = NSFileHandle.fileHandleForReadingFromURL(url, error = null)
            ?: throw FolderException(FolderProblem.CannotRead, path)
        // The methods with an error out-parameter: the older ones raise an Objective-C exception
        // when reading fails (say, a cloud file that isn't downloaded), which crashes the app.
        try {
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                // Some providers don't say a file's size; then the file's end does.
                val size = url.entry().size ?: alloc<ULongVar>().let { end ->
                    if (handle.seekToEndReturningOffset(end.ptr, error.ptr)) end.value.toLong() else null
                }
                val data = if (size != null && handle.seekToOffset(offset.coerceAtMost(size).toULong(), error.ptr)) {
                    handle.readDataUpToLength(length.toULong(), error.ptr)
                } else {
                    null
                }
                if (size == null || error.value != null) throw FolderException(FolderProblem.CannotRead, path)
                FileBytes(size, data?.toByteArray() ?: ByteArray(0))
            }
        } finally {
            handle.closeAndReturnError(null)
        }
    }

    override fun write(
        location: String,
        path: List<String>,
        bytes: ByteArray,
        overwrite: Boolean,
        expected: FileVersion?,
    ): Boolean =
        inFolder(location) { root ->
            folderAt(root, path.dropLast(1))
            val url = root.at(path)
            val existed = when (url.kind()) {
                null -> false
                Kind.Folder -> throw FolderException(FolderProblem.IsAFolder, path)
                Kind.File -> if (overwrite) true else throw FolderException(FolderProblem.Exists, path)
            }
            // Atomically: the old file stays whole until the new one is saved. Without overwriting, a
            // file that appeared meanwhile is kept.
            val options = if (existed) NSDataWritingAtomic else NSDataWritingWithoutOverwriting
            if (existed && expected != null) {
                // Checked and replaced in one coordinated write, so iCloud and other coordinating
                // writers can't save a newer version in between.
                var changed = false
                changing(path) { error ->
                    var written = false
                    NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(
                        url,
                        NSFileCoordinatorWritingForReplacing,
                        error,
                    ) { target ->
                        if (target != null) {
                            target.removeAllCachedResourceValues()
                            if (expected.matches(target.entry())) {
                                written = bytes.toNSData().writeToURL(target, options, error)
                            } else {
                                changed = true
                            }
                        }
                    }
                    written || changed
                }
                if (changed) throw FolderException(FolderProblem.ChangedDuringWrite, path)
            } else {
                changing(path) { error -> bytes.toNSData().writeToURL(url, options, error) }
            }
            !existed
        }

    override fun makeFolder(location: String, path: List<String>): Boolean = inFolder(location) { root ->
        folderAt(root, path.dropLast(1))
        val url = root.at(path)
        when (url.kind()) {
            Kind.Folder -> false

            Kind.File -> throw FolderException(FolderProblem.IsAFile, path)

            null -> {
                changing(path) { error ->
                    NSFileManager.defaultManager.createDirectoryAtURL(url, false, null, error)
                }
                true
            }
        }
    }

    override fun copy(location: String, path: List<String>, to: List<String>) = inFolder(location) { root ->
        val (from, into) = fileAndFreeSpot(root, path, to)
        changing(to) { error -> NSFileManager.defaultManager.copyItemAtURL(from, into, error) }
    }

    override fun move(location: String, path: List<String>, to: List<String>) = inFolder(location) { root ->
        val (from, into) = fileAndFreeSpot(root, path, to)
        changing(to) { error -> NSFileManager.defaultManager.moveItemAtURL(from, into, error) }
    }

    /** The file at [path], and [to], where nothing is yet, in a folder that is there. */
    private fun fileAndFreeSpot(root: NSURL, path: List<String>, to: List<String>): Pair<NSURL, NSURL> {
        val from = root.at(path)
        when (from.kind()) {
            null -> throw FolderException(FolderProblem.NotFound, path)
            Kind.Folder -> throw FolderException(FolderProblem.IsAFolder, path)
            Kind.File -> Unit
        }
        folderAt(root, to.dropLast(1))
        val into = root.at(to)
        if (into.kind() != null) throw FolderException(FolderProblem.Exists, to)
        return from to into
    }

    private fun folderAt(root: NSURL, path: List<String>) {
        if (!root.at(path).isDirectory(path)) throw FolderException(FolderProblem.IsAFile, path)
    }

    /** Runs a Foundation change at [path], which reports failure through its error out-parameter. */
    private fun changing(path: List<String>, change: (CPointer<ObjCObjectVar<NSError?>>) -> Boolean) = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        if (!change(error.ptr)) {
            val problem = error.value?.takeIf { it.domain == NSCocoaErrorDomain }?.code?.let {
                when (it) {
                    NSFileWriteFileExistsError -> FolderProblem.Exists
                    NSFileWriteOutOfSpaceError -> FolderProblem.NoSpace
                    NSFileNoSuchFileError, NSFileReadNoSuchFileError -> FolderProblem.NotFound
                    else -> null
                }
            }
            throw FolderException(problem ?: FolderProblem.CannotWrite, path)
        }
    }

    // The bookmark is all the app keeps; forgetting the folder is removing it.
    override fun release(location: String) = Unit

    private fun <T> inFolder(location: String, use: (NSURL) -> T): T {
        val needsPermission = FolderException(FolderProblem.NeedsPermission)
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

private enum class Kind { File, Folder }

/** What is here, or null if nothing is. */
@OptIn(ExperimentalForeignApi::class)
private fun NSURL.kind(): Kind? {
    val values = resourceValuesForKeys(listOf(NSURLIsDirectoryKey), error = null) ?: return null
    return if (values[NSURLIsDirectoryKey].asFlag()) Kind.Folder else Kind.File
}

/** Whether this is a folder; throws not_found if nothing is there. */
private fun NSURL.isDirectory(path: List<String>): Boolean =
    (kind() ?: throw FolderException(FolderProblem.NotFound, path)) == Kind.Folder

/** Whether the app may change this picked folder. */
@OptIn(ExperimentalForeignApi::class)
private fun NSURL.isWritable(): Boolean {
    val scoped = startAccessingSecurityScopedResource()
    try {
        return resourceValuesForKeys(listOf(NSURLIsWritableKey), error = null)?.get(NSURLIsWritableKey).asFlag()
    } finally {
        if (scoped) stopAccessingSecurityScopedResource()
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData = if (isEmpty()) {
    NSData()
} else {
    usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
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

/** A folder picker on screen; [done] settles its request. */
private class OpenPicker(private val picker: UIDocumentPickerViewController, done: (NSURL?) -> Unit) {
    private val delegate = FolderPickerDelegate(done)

    init {
        picker.delegate = delegate
    }

    fun done(url: NSURL?) = delegate.done(url)

    /** Takes the picker off screen, if it's still there, then runs [then]. */
    fun close(then: () -> Unit) {
        val presenter = picker.presentingViewController ?: return then()
        presenter.dismissViewControllerAnimated(true, completion = then)
    }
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
