package you.mobius.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

    /** Document ids found by [resolve], by [foundKey]; the most recently used few hundred. */
    private val found = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MAX_FOUND
    }

    /** A file being read from a provider that can't seek, kept open for the next piece. */
    private var streaming: StreamingRead? = null
    private val streamingLock = Any()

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
        // Not cancellable once the permission is taken: SharedFolders gives it up again when the
        // page went away meanwhile, but only if it learns of the folder.
        return withContext(Dispatchers.IO + NonCancellable) {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val root = document(tree, DocumentsContract.getTreeDocumentId(tree))
            PickedFolder(tree.toString(), root?.name)
        }
    }

    fun onPicked(tree: Uri?) {
        picking?.complete(tree)
        picking = null
    }

    override fun list(location: String, path: List<String>): List<FolderEntry> {
        val tree = tree(location)
        val folder = resolve(tree, path)
        if (!folder.isFolder) throw FolderException(FolderProblem.IsAFile, path)
        return children(tree, folder.id, path).map { it.entry }
    }

    override fun entry(location: String, path: List<String>): FolderEntry = resolve(tree(location), path).entry

    override fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes {
        val tree = tree(location)
        val file = resolve(tree, path)
        if (file.isFolder) throw FolderException(FolderProblem.IsAFolder, path)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, file.id)
        val piece = try {
            readRange(uri, offset, length)
        } catch (_: FileNotFoundException) {
            drop(tree, path)
            throw FolderException(FolderProblem.NotFound, path)
        }
        return FileBytes(file.entry.size ?: piece.size ?: (offset + piece.bytes.size), piece.bytes)
    }

    override fun release(location: String) {
        resolver.releasePersistableUriPermission(Uri.parse(location), Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** The folder's tree URI, if the app may still read it. */
    private fun tree(location: String): Uri {
        val tree = Uri.parse(location)
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) {
            throw FolderException(FolderProblem.NeedsPermission)
        }
        return tree
    }

    /**
     * The document at [path] inside the picked folder. Found by walking down one folder at a time,
     * listing each, so the document ids found are kept: the page reads a big file in many pieces,
     * and lists a folder's subfolders one after another.
     */
    private fun resolve(tree: Uri, path: List<String>): Doc {
        known(tree, path)?.let { return it }
        var current = document(tree, DocumentsContract.getTreeDocumentId(tree))
            ?: throw FolderException(FolderProblem.FolderUnavailable)
        path.forEachIndexed { index, name ->
            val at = path.take(index + 1)
            if (!current.isFolder) throw FolderException(FolderProblem.NotFound, at)
            current = known(tree, at)
                ?: children(tree, current.id, path.take(index)).firstOrNull { it.name == name }
                ?: throw FolderException(FolderProblem.NotFound, path)
            keep(tree, at, current.id)
        }
        return current
    }

    /**
     * The document found at [path] before, if it's still there under that name. Anything else,
     * including the provider refusing it (it may have moved out of the picked folder, and keep its
     * id), means looking for it again.
     */
    private fun known(tree: Uri, path: List<String>): Doc? {
        if (path.isEmpty()) return null
        val id = synchronized(found) { found[foundKey(tree, path)] } ?: return null
        val doc = try {
            document(tree, id)
        } catch (_: FolderException) {
            null
        }
        return doc?.takeIf { it.name == path.last() } ?: run {
            drop(tree, path)
            null
        }
    }

    private fun keep(tree: Uri, path: List<String>, id: String) {
        synchronized(found) { found[foundKey(tree, path)] = id }
    }

    private fun drop(tree: Uri, path: List<String>) {
        synchronized(found) { found.remove(foundKey(tree, path)) }
    }

    private fun document(tree: Uri, id: String): Doc? =
        query(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.firstOrNull()

    /** The folder [id]'s contents; [path] is where it is, for the error if it's gone. */
    private fun children(tree: Uri, id: String, path: List<String>): List<Doc> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id))
            ?: throw FolderException(FolderProblem.NotFound, path)

    /**
     * The documents [uri] stands for, or null if there's nothing there. A cloud provider may first
     * answer with what it has cached and say it's still loading the rest; then this waits (a while)
     * for it to say it has, and asks again.
     */
    private fun query(uri: Uri): List<Doc>? {
        val deadline = System.nanoTime() + LOADING_TIMEOUT_NANOS
        while (true) {
            val cursor = try {
                resolver.query(uri, COLUMNS, null, null, null)
            } catch (_: SecurityException) {
                throw FolderException(FolderProblem.NeedsPermission)
            } catch (_: FileNotFoundException) {
                return null
            } ?: throw FolderException(FolderProblem.FolderUnavailable) // The provider isn't running.
            cursor.use {
                val waitFor = deadline - System.nanoTime()
                if (cursor.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) != true || waitFor <= 0) {
                    return buildList { while (cursor.moveToNext()) add(Doc(cursor)) }
                }
                val changed = CountDownLatch(1)
                cursor.registerContentObserver(
                    object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean) = changed.countDown()
                    },
                )
                changed.await(waitFor, TimeUnit.NANOSECONDS)
            }
        }
    }

    /**
     * Up to [length] bytes from [offset], and the file's size if the provider says it. Seeks where
     * the provider allows it. Where it doesn't (it hands over a pipe), the file is read on from
     * where the last piece ended, as the page reads pieces in order; else from the start again.
     */
    private fun readRange(uri: Uri, offset: Long, length: Int): Piece {
        synchronized(streamingLock) {
            streaming?.takeIf { it.uri == uri && it.position <= offset }?.let { return Piece(it.read(offset, length)) }
        }
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException()
        val size = descriptor.statSize.takeIf { it >= 0 }
        val input = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        val channel = input.channel
        if (runCatching { channel.position(offset) }.isSuccess) {
            input.use {
                val buffer = ByteBuffer.allocate(length)
                while (buffer.hasRemaining() && channel.read(buffer) > 0) Unit
                return Piece(buffer.array().copyOf(buffer.position()), size)
            }
        }
        synchronized(streamingLock) {
            streaming?.close()
            val stream = StreamingRead(uri, input)
            streaming = stream
            return Piece(stream.read(offset, length), size)
        }
    }

    private class Piece(val bytes: ByteArray, val size: Long? = null)

    /** A file read in order, [position] bytes in. Reading the end of it closes it. */
    private inner class StreamingRead(val uri: Uri, private val input: InputStream) {
        var position = 0L
            private set

        fun read(offset: Long, length: Int): ByteArray {
            position += input.skipFully(offset - position)
            val bytes = input.readUpTo(length)
            position += bytes.size
            if (bytes.size < length) close()
            return bytes
        }

        fun close() {
            runCatching { input.close() }
            if (streaming === this) streaming = null
        }
    }

    /** A row of a document query. Columns are looked up by name: a provider may return them in its own order. */
    private class Doc(cursor: Cursor) {
        val id: String = cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID))
        val name: String = cursor.string(Document.COLUMN_DISPLAY_NAME) ?: id
        private val mimeType = cursor.string(Document.COLUMN_MIME_TYPE)
        val isFolder = mimeType == Document.MIME_TYPE_DIR
        val entry = FolderEntry(
            name = name,
            isFolder = isFolder,
            size = if (isFolder) null else cursor.long(Document.COLUMN_SIZE),
            modified = if (isFolder) null else cursor.long(Document.COLUMN_LAST_MODIFIED)?.takeIf { it > 0 },
            type = if (isFolder) null else mimeType?.takeIf { it != GENERIC_TYPE },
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
        const val MAX_FOUND = 256
        val LOADING_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(15)

        fun foundKey(tree: Uri, path: List<String>) = "$tree\u0000${path.joinToString("/")}"
    }
}

/** The index of [column] in this row, if the provider returned it and it has a value. */
private fun Cursor.valueAt(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }

private fun Cursor.string(column: String): String? = valueAt(column)?.let(::getString)

private fun Cursor.long(column: String): Long? = valueAt(column)?.let(::getLong)

/** Skips [count] bytes, or to the end; how many it skipped. */
private fun InputStream.skipFully(count: Long): Long {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else if (read() == -1) {
            break
        } else {
            left--
        }
    }
    return count - left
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
