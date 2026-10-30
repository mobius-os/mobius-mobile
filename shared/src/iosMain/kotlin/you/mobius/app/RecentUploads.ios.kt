package you.mobius.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.posix.memcpy

private const val THUMBNAIL_SIZE = 512.0
private const val THUMBNAIL_QUALITY = 0.8

/**
 * The files uploaded through the document picker, for the Add files screen. Its copies of them
 * are kept in Application Support, named as picked, so a newer file of the same name replaces one.
 */
@OptIn(ExperimentalForeignApi::class)
internal object RecentUploads {
    var files by mutableStateOf(UserDefaultsStore.loadRecentFiles())
        private set

    // Not cached: [clear] removes the folder, and a later upload must find it again.
    private val directory: NSURL?
        get() {
            val manager = NSFileManager.defaultManager
            return manager.URLForDirectory(NSApplicationSupportDirectory, NSUserDomainMask, null, true, null)
                ?.URLByAppendingPathComponent("RecentUploads")
                ?.also {
                    manager.createDirectoryAtURL(
                        it,
                        withIntermediateDirectories = true,
                        attributes = null,
                        error = null,
                    )
                }
        }

    private fun url(file: RecentFile): NSURL? = directory?.URLByAppendingPathComponent(file.id)

    /** Keeps copies of files just picked from the document picker, and puts them first. */
    fun add(picked: List<PickedFile>) {
        val added = picked.mapNotNull { file ->
            val recent = RecentFile(file.name, file.name, file.type)
            recent.takeIf { url(it)?.let { url -> file.data.writeToURL(url, atomically = true) } == true }
        }
        update(addRecentFiles(files, added))
    }

    /** Reads [picked] recent files for the page, and puts them first again. */
    fun read(picked: List<RecentFile>): List<PickedFile> {
        update(addRecentFiles(files, picked))
        return picked.mapNotNull { file ->
            url(file)?.let { NSData.dataWithContentsOfURL(it) }?.let { PickedFile(file.name, file.type, it) }
        }
    }

    /** Forgets files whose copies are gone, which iOS may do when storage runs low. */
    fun dropMissing() {
        val manager = NSFileManager.defaultManager
        val missing = files.filterNot { file -> url(file)?.path?.let(manager::fileExistsAtPath) == true }
        if (missing.isNotEmpty()) update(files - missing.toSet())
    }

    /**
     * Removes every copy, when the account is deleted. It deletes the whole folder rather than the
     * listed files, so no copy survives a list that was never loaded or already forgotten.
     */
    fun clear() {
        directory?.let { NSFileManager.defaultManager.removeItemAtURL(it, null) }
        files = emptyList()
        UserDefaultsStore.saveRecentFiles(emptyList())
    }

    suspend fun thumbnail(file: RecentFile): ImageBitmap? {
        if (!file.type.startsWith("image/")) return null
        val path = url(file)?.path ?: return null
        return withContext(Dispatchers.IO) {
            val full = UIImage.imageWithContentsOfFile(path) ?: return@withContext null
            // Scaled to fit, as the thumbnail takes the size it's given.
            val size = full.size.useContents {
                val scale = minOf(1.0, THUMBNAIL_SIZE / maxOf(width, height, 1.0))
                CGSizeMake(width * scale, height * scale)
            }
            val image = full.imageByPreparingThumbnailOfSize(size) ?: return@withContext null
            val jpeg = UIImageJPEGRepresentation(image, THUMBNAIL_QUALITY) ?: return@withContext null
            runCatching { Image.makeFromEncoded(jpeg.toByteArray()).toComposeImageBitmap() }.getOrNull()
        }
    }

    private fun update(new: List<RecentFile>) {
        (files - new.toSet()).forEach { gone ->
            url(gone)?.let { NSFileManager.defaultManager.removeItemAtURL(it, null) }
        }
        files = new
        UserDefaultsStore.saveRecentFiles(new)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray = ByteArray(length.toInt()).also { bytes ->
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
}
