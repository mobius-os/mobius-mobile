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
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.FileNotFoundException
import java.io.IOException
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
 * picker, and the app keeps a read permission for it (which survives restarts), and a write one if
 * agents may change it, until it's released. A location is the folder's tree URI.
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

    override suspend fun pick(write: Boolean): PickedFolder? {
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
            // The picker grants writing too, but a provider may not; then the folder is read only.
            val canWrite = write && runCatching { resolver.takePersistableUriPermission(tree, READ_WRITE) }.isSuccess
            if (!canWrite) resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val root = document(tree, DocumentsContract.getTreeDocumentId(tree))
            PickedFolder(tree.toString(), root?.name, canWrite && root?.canCreate == true)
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
        val uri = documentUri(tree, file.id)
        val piece = try {
            readRange(uri, offset, length)
        } catch (_: FileNotFoundException) {
            drop(tree, path)
            throw FolderException(FolderProblem.NotFound, path)
        }
        return FileBytes(file.entry.size ?: piece.size ?: (offset + piece.bytes.size), piece.bytes)
    }

    override fun write(
        location: String,
        path: List<String>,
        bytes: ByteArray,
        overwrite: Boolean,
        expected: FileVersion?,
    ): Boolean {
        val tree = tree(location, write = true)
        val folder = folderAt(tree, path.dropLast(1))
        val old = childAt(tree, folder, path)
        if (old != null) {
            if (old.isFolder) throw FolderException(FolderProblem.IsAFolder, path)
            if (!overwrite) throw FolderException(FolderProblem.Exists, path)
            // Looked up just now; the provider has no write-if-unchanged, so this is as close as it gets.
            if (expected != null && !expected.matches(old.entry)) {
                throw FolderException(FolderProblem.ChangedDuringWrite, path)
            }
        }
        if (old != null) {
            replace(tree, folder, old, path, bytes, expected)
            return false
        }
        val uri = create(tree, folder, path, mimeTypeOf(path.last()))
        try {
            writeBytes(uri, path, bytes)
        } catch (error: FolderException) {
            remove(tree, path, uri)
            throw error
        }
        return true
    }

    /**
     * Replaces [old], at [path] in [folder], with [bytes] so that a failed write can't leave it cut
     * short, as iOS's atomic write doesn't: the bytes go to a hidden file next to it first, which
     * then takes its name. The old file is renamed away until then, so if the app is stopped half
     * way, both versions are still in the folder under hidden names.
     *
     * Where the provider can't rename or delete, the bytes are written over the old file, which a
     * failed write leaves cut short; the page has put a copy of it in the Möbius bin first.
     */
    private fun replace(
        tree: Uri,
        folder: Doc,
        old: Doc,
        path: List<String>,
        bytes: ByteArray,
        expected: FileVersion?,
    ) {
        val oldUri = documentUri(tree, old.id)
        endStreaming(oldUri)
        val canSwap =
            folder.canCreate && listOf(Document.FLAG_SUPPORTS_RENAME, Document.FLAG_SUPPORTS_DELETE).all(old::can)
        if (!canSwap) return writeBytes(oldUri, path, bytes)

        val newPath = path.dropLast(1) + scratchName(path.last(), "new")
        val new = create(tree, folder, newPath, mimeTypeOf(path.last()))
        try {
            writeBytes(new, path, bytes)
            // Again, as writing may have taken a while.
            if (expected != null && document(tree, old.id)?.entry?.let(expected::matches) != true) {
                throw FolderException(FolderProblem.ChangedDuringWrite, path)
            }
        } catch (error: FolderException) {
            remove(tree, newPath, new)
            throw error
        }
        val aside = renameTo(oldUri, scratchName(path.last(), "old"), path.last())
        if (aside == null) {
            remove(tree, newPath, new)
            throw FolderException(FolderProblem.CannotWrite, path)
        }
        drop(tree, path)
        val replaced = renameTo(new, path.last(), newPath.last())
        if (replaced == null) {
            // Put the old file back where it was.
            renameTo(aside, path.last(), null)
            remove(tree, newPath, new)
            throw FolderException(FolderProblem.CannotWrite, path)
        }
        drop(tree, newPath)
        keep(tree, path, DocumentsContract.getDocumentId(replaced))
        // If this fails, the old version stays in the folder under its hidden name.
        runCatching { DocumentsContract.deleteDocument(resolver, aside) }
    }

    private fun writeBytes(uri: Uri, path: List<String>, bytes: ByteArray) = writing(path) {
        // "wt" empties the file first, where "w" may leave the end of a longer old one.
        (resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException()).use { it.write(bytes) }
    }

    override fun makeFolder(location: String, path: List<String>): Boolean {
        val tree = tree(location, write = true)
        val parent = folderAt(tree, path.dropLast(1))
        childAt(tree, parent, path)?.let { there ->
            if (!there.isFolder) throw FolderException(FolderProblem.IsAFile, path)
            return false
        }
        create(tree, parent, path, Document.MIME_TYPE_DIR)
        return true
    }

    override fun copy(location: String, path: List<String>, to: List<String>) {
        val tree = tree(location, write = true)
        copyFile(tree, fileAt(tree, path), path, to)
    }

    /**
     * Renames the file where it is, or moves it under its own name, where the provider can;
     * else copies it and removes the original, as the page's browser folders do.
     */
    override fun move(location: String, path: List<String>, to: List<String>) {
        val tree = tree(location, write = true)
        val file = fileAt(tree, path)
        val from = resolve(tree, path.dropLast(1))
        val into = folderAt(tree, to.dropLast(1))
        if (childAt(tree, into, to) != null) throw FolderException(FolderProblem.Exists, to)
        val uri = documentUri(tree, file.id)
        endStreaming(uri)
        val moved = when {
            from.id == into.id && file.can(Document.FLAG_SUPPORTS_RENAME) ->
                renameTo(uri, to.last(), path.last()) != null

            path.last() == to.last() && file.can(Document.FLAG_SUPPORTS_MOVE) ->
                runCatching {
                    DocumentsContract.moveDocument(
                        resolver,
                        uri,
                        documentUri(tree, from.id),
                        documentUri(tree, into.id),
                    )
                }.getOrNull() != null

            else -> false
        }
        drop(tree, path)
        if (moved) return
        copyFile(tree, file, path, to)
        // Only an unchanged original of a finished copy is removed: removing a changed one would
        // lose that newer version.
        val now = try {
            document(tree, file.id)
        } catch (_: FolderException) {
            null
        } ?: return // Already gone.
        if (now.entry.size != file.entry.size || now.entry.modified != file.entry.modified) {
            throw FolderException(FolderProblem.ChangedDuringMove, path)
        }
        val removed = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
        if (!removed) throw FolderException(FolderProblem.OriginalKept, path)
    }

    override fun release(location: String) {
        // Releasing writing too, which a read-only folder never had, is allowed.
        resolver.releasePersistableUriPermission(Uri.parse(location), READ_WRITE)
    }

    /** The folder's tree URI, if the app may still read it, and change it if [write]. */
    private fun tree(location: String, write: Boolean = false): Uri {
        val tree = Uri.parse(location)
        val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == tree }
        if (permission?.isReadPermission != true || (write && !permission.isWritePermission)) {
            throw FolderException(FolderProblem.NeedsPermission)
        }
        return tree
    }

    /** The file at [path], which must be one. */
    private fun fileAt(tree: Uri, path: List<String>): Doc =
        resolve(tree, path).also { if (it.isFolder) throw FolderException(FolderProblem.IsAFolder, path) }

    /** The folder at [path], which must be one. */
    private fun folderAt(tree: Uri, path: List<String>): Doc =
        resolve(tree, path).also { if (!it.isFolder) throw FolderException(FolderProblem.IsAFile, path) }

    /** What is at [path] in [folder] (the folder [path] is in), or null if nothing is. */
    private fun childAt(tree: Uri, folder: Doc, path: List<String>): Doc? =
        children(tree, folder.id, path.dropLast(1)).firstOrNull { it.name == path.last() }
            ?.also { keep(tree, path, it.id) }

    /** A new, empty document at [path] in [folder]. */
    private fun create(tree: Uri, folder: Doc, path: List<String>, mimeType: String): Uri {
        val uri = writing(path) {
            DocumentsContract.createDocument(resolver, documentUri(tree, folder.id), mimeType, path.last())
        } ?: throw FolderException(FolderProblem.CannotWrite, path)
        // A provider may change the name (say, add an extension it likes better); the page would
        // then not find what it made.
        val made = query(uri)?.firstOrNull()
        if (made == null || made.name != path.last()) {
            remove(tree, path, uri)
            throw FolderException(FolderProblem.CannotWrite, path)
        }
        keep(tree, path, made.id)
        return uri
    }

    /** Copies [file], at [path], to [to], where nothing may be yet. A failed copy leaves nothing behind. */
    private fun copyFile(tree: Uri, file: Doc, path: List<String>, to: List<String>) {
        val into = folderAt(tree, to.dropLast(1))
        if (childAt(tree, into, to) != null) throw FolderException(FolderProblem.Exists, to)
        val copy = create(tree, into, to, mimeTypeOf(to.last()))
        try {
            val input = try {
                resolver.openInputStream(documentUri(tree, file.id)) ?: throw FileNotFoundException()
            } catch (_: IOException) {
                throw FolderException(FolderProblem.CannotRead, path)
            }
            input.use {
                writing(to) {
                    (resolver.openOutputStream(copy, "wt") ?: throw FileNotFoundException()).use { input.copyTo(it) }
                }
            }
        } catch (error: Exception) {
            remove(tree, to, copy)
            throw error
        }
    }

    /**
     * Renames the document at [uri] to [name], in the same folder; its new URI, or null if the
     * provider couldn't. If the provider changed the name it was given, it gets [oldName] back.
     */
    private fun renameTo(uri: Uri, name: String, oldName: String?): Uri? {
        val renamed = runCatching { DocumentsContract.renameDocument(resolver, uri, name) }.getOrNull() ?: return null
        val given = runCatching { query(renamed)?.firstOrNull()?.name }.getOrNull()
        if (given == name) return renamed
        if (oldName != null) runCatching { DocumentsContract.renameDocument(resolver, renamed, oldName) }
        return null
    }

    private fun remove(tree: Uri, path: List<String>, uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        drop(tree, path)
    }

    /**
     * Runs a change at [path], with the provider's failures as [FolderException]s. Providers report
     * what they can't do in many ways, often as a plain runtime exception.
     */
    private inline fun <T> writing(path: List<String>, change: () -> T): T = try {
        change()
    } catch (error: FolderException) {
        throw error
    } catch (_: SecurityException) {
        throw FolderException(FolderProblem.NeedsPermission)
    } catch (error: IOException) {
        throw FolderException(if (error.isOutOfSpace()) FolderProblem.NoSpace else FolderProblem.CannotWrite, path)
    } catch (_: RuntimeException) {
        throw FolderException(FolderProblem.CannotWrite, path)
    }

    /** Stops reading on from [uri] where the last piece ended, as the file is about to change. */
    private fun endStreaming(uri: Uri) {
        synchronized(streamingLock) { streaming?.takeIf { it.uri == uri }?.close() }
    }

    private fun documentUri(tree: Uri, id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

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

    private fun document(tree: Uri, id: String): Doc? = query(documentUri(tree, id))?.firstOrNull()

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
        private val flags = cursor.long(Document.COLUMN_FLAGS) ?: 0
        val isFolder = mimeType == Document.MIME_TYPE_DIR

        /** Whether new files and folders can be made in this folder. */
        val canCreate = isFolder && can(Document.FLAG_DIR_SUPPORTS_CREATE)

        val entry = FolderEntry(
            name = name,
            isFolder = isFolder,
            size = if (isFolder) null else cursor.long(Document.COLUMN_SIZE),
            modified = if (isFolder) null else cursor.long(Document.COLUMN_LAST_MODIFIED)?.takeIf { it > 0 },
            type = if (isFolder) null else mimeType?.takeIf { it != GENERIC_TYPE },
        )

        fun can(flag: Int) = flags and flag.toLong() != 0L
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
        const val GENERIC_TYPE = "application/octet-stream"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val MAX_FOUND = 256
        val LOADING_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(15)

        fun foundKey(tree: Uri, path: List<String>) = "$tree\u0000${path.joinToString("/")}"
    }
}

/**
 * A hidden name next to [name] for a file in the middle of being replaced ([role] is "new" or
 * "old"), keeping its extension so the provider gives it the same type and keeps the name.
 */
private fun scratchName(name: String, role: String): String {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return ".${name.substring(0, dot)}.mobius-$role-${randomToken(SCRATCH_TOKEN_BYTES)}${name.substring(dot)}"
}

private const val SCRATCH_TOKEN_BYTES = 6

/**
 * The type a new file named [name] is made with: the one its extension stands for, which a provider
 * keeps the name as it is for (given another, it may add that type's extension), or else the generic one.
 */
private fun mimeTypeOf(name: String): String = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }
    ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase()) }
    ?: "application/octet-stream"

/** Whether the device ran out of space, which providers report only through the error's cause or text. */
private fun IOException.isOutOfSpace(): Boolean =
    (cause as? ErrnoException)?.errno == OsConstants.ENOSPC || message?.contains("ENOSPC") == true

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
