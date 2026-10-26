package you.mobius.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [AndroidFolderAccess] with its folder picker registered for this screen. */
@Composable
internal fun rememberFolderAccess(): AndroidFolderAccess {
    val context = LocalContext.current.applicationContext
    val access = remember(context) { AndroidFolderAccess(context) }
    access.launcher = rememberLauncherForActivityResult(OpenDocumentTree(), access::onPicked)
    return access
}

/**
 * Shared folders through Android's document providers: the user picks a folder with the system
 * picker, and the app keeps a read permission for it (which survives restarts) until it's released.
 * A location is the folder's tree URI.
 */
internal class AndroidFolderAccess(context: Context) : FolderAccess {
    lateinit var launcher: ActivityResultLauncher<Uri?>
    private val resolver: ContentResolver = context.contentResolver
    private var picking: CompletableDeferred<Uri?>? = null

    // A tree URI doesn't go stale, so there is never a new location to report.
    override var onLocationRenewed: (old: String, new: String) -> Unit = { _, _ -> }

    override suspend fun pick(): PickedFolder? {
        // A page can't open two pickers at once, but settle any earlier request all the same.
        picking?.complete(null)
        val result = CompletableDeferred<Uri?>()
        picking = result
        try {
            launcher.launch(null)
        } catch (_: android.content.ActivityNotFoundException) {
            return null
        }
        val tree = result.await() ?: return null
        // Both ask the folder's provider, which may be slow (a cloud drive), so not on the main thread.
        return withContext(Dispatchers.IO) {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val root = document(tree, DocumentsContract.getTreeDocumentId(tree))
            PickedFolder(tree.toString(), root?.name ?: "Folder")
        }
    }

    fun onPicked(tree: Uri?) {
        picking?.complete(tree)
        picking = null
    }

    override fun list(location: String, path: List<String>): List<FolderEntry> {
        val tree = tree(location)
        val folder = resolve(tree, path)
        if (!folder.isFolder) throw FolderException("wrong_kind", "\"${path.joinToString("/")}\" is a file.")
        return children(tree, folder.id).map { it.entry }
    }

    override fun entry(location: String, path: List<String>): FolderEntry = resolve(tree(location), path).entry

    override fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes {
        val tree = tree(location)
        val file = resolve(tree, path)
        if (file.isFolder) throw FolderException("wrong_kind", "\"${path.joinToString("/")}\" is a folder.")
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
        val bytes = try {
            readRange(uri, offset, length)
        } catch (_: FileNotFoundException) {
            throw notFound(path)
        }
        return FileBytes(file.entry.size ?: (offset + bytes.size), bytes)
    }

    override fun release(location: String) {
        resolver.releasePersistableUriPermission(Uri.parse(location), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** The folder's tree URI, if the app may still read it. */
    private fun tree(location: String): Uri {
        val tree = Uri.parse(location)
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) {
            throw FolderException(
                "needs_permission",
                "The phone no longer lets the app open this folder. Pick it again.",
            )
        }
        return tree
    }

    /** The document at [path] inside the picked folder, walking down one folder at a time. */
    private fun resolve(tree: Uri, path: List<String>): Doc {
        var current = document(tree, DocumentsContract.getTreeDocumentId(tree)) ?: throw notFound(path)
        path.forEachIndexed { index, name ->
            if (!current.isFolder) throw notFound(path.take(index + 1))
            current = children(tree, current.id).firstOrNull { it.name == name } ?: throw notFound(path)
        }
        return current
    }

    private fun document(tree: Uri, id: String): Doc? =
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id)).firstOrNull()

    private fun children(tree: Uri, id: String): List<Doc> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id))

    private fun query(uri: Uri): List<Doc> = try {
        resolver.query(uri, COLUMNS, null, null, null)?.use { cursor ->
            buildList { while (cursor.moveToNext()) add(Doc(cursor)) }
        } ?: emptyList()
    } catch (_: SecurityException) {
        throw FolderException("needs_permission", "The phone no longer lets the app open this folder. Pick it again.")
    } catch (_: FileNotFoundException) {
        emptyList()
    }

    /** Up to [length] bytes from [offset]: by seeking where the provider allows it, else by skipping. */
    private fun readRange(uri: Uri, offset: Long, length: Int): ByteArray {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val channel = input.channel
                val seekable = runCatching { channel.position(offset) }.isSuccess
                if (seekable) {
                    val buffer = ByteBuffer.allocate(length)
                    while (buffer.hasRemaining() && channel.read(buffer) > 0) Unit
                    return buffer.array().copyOf(buffer.position())
                }
            }
        }
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException()
        return input.use {
            it.skipFully(offset)
            it.readUpTo(length)
        }
    }

    private fun notFound(path: List<String>) =
        FolderException("not_found", "Nothing is at \"${path.joinToString("/")}\" in this folder.")

    private class Doc(cursor: Cursor) {
        val id: String = cursor.getString(0)
        val name: String = cursor.getString(1) ?: id
        val isFolder = cursor.getString(2) == Document.MIME_TYPE_DIR
        val entry = FolderEntry(
            name = name,
            isFolder = isFolder,
            size = if (isFolder || cursor.isNull(3)) null else cursor.getLong(3),
            modified = if (isFolder || cursor.isNull(4)) null else cursor.getLong(4).takeIf { it > 0 },
            type = if (isFolder) null else cursor.getString(2)?.takeIf { it != GENERIC_TYPE },
        )
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
        const val GENERIC_TYPE = "application/octet-stream"
    }
}

private fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else if (read() == -1) {
            return
        } else {
            left--
        }
    }
}

private fun InputStream.readUpTo(length: Int): ByteArray {
    val bytes = ByteArray(length)
    var filled = 0
    while (filled < length) {
        val read = read(bytes, filled, length - filled)
        if (read <= 0) break
        filled += read
    }
    return bytes.copyOf(filled)
}
