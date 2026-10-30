package you.mobius.app

import kotlin.io.encoding.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.getString
import you.mobius.app.resources.Res
import you.mobius.app.resources.folder_cannot_keep
import you.mobius.app.resources.folder_cannot_read
import you.mobius.app.resources.folder_cannot_write
import you.mobius.app.resources.folder_changed_during_move
import you.mobius.app.resources.folder_changed_during_write
import you.mobius.app.resources.folder_exists
import you.mobius.app.resources.folder_failed
import you.mobius.app.resources.folder_is_a_file
import you.mobius.app.resources.folder_is_a_folder
import you.mobius.app.resources.folder_needs_permission
import you.mobius.app.resources.folder_no_space
import you.mobius.app.resources.folder_not_found
import you.mobius.app.resources.folder_original_kept
import you.mobius.app.resources.folder_read_only
import you.mobius.app.resources.folder_too_large
import you.mobius.app.resources.folder_unavailable
import you.mobius.app.resources.folder_unnamed

/** The `pickFolder` message: shows the system folder picker; its data has the `mode`, `read` or `edit`. */
internal const val PICK_FOLDER = "pickFolder"

/** The `listFolder` message; its data has the folder's `id` and a `path` inside it. */
internal const val LIST_FOLDER = "listFolder"

/** The `folderEntry` message; its data has `id` and `path`. */
internal const val FOLDER_ENTRY = "folderEntry"

/** The `readFolderFile` message; its data has `id`, `path`, `offset` and `length`. */
internal const val READ_FOLDER_FILE = "readFolderFile"

/** The `forgetFolder` message; its data has `id`. */
internal const val FORGET_FOLDER = "forgetFolder"

/**
 * The `writeFolderFile` message; its data has `id`, `path`, `data` (base64) and `overwrite`, and with
 * `ifUnchanged` the `size` and `modified` the file to replace must still have.
 */
internal const val WRITE_FOLDER_FILE = "writeFolderFile"

/** The `makeFolder` message; its data has `id` and `path`. */
internal const val MAKE_FOLDER = "makeFolder"

/** The `copyFolderFile` message; its data has `id`, `path` and `to`. */
internal const val COPY_FOLDER_FILE = "copyFolderFile"

/** The `moveFolderFile` message; its data has `id`, `path` and `to`. */
internal const val MOVE_FOLDER_FILE = "moveFolderFile"

/** The messages that change a folder, refused for one shared read only. */
private val FOLDER_CHANGES = setOf(WRITE_FOLDER_FILE, MAKE_FOLDER, COPY_FOLDER_FILE, MOVE_FOLDER_FILE)

internal val SHARED_FOLDER_MESSAGES =
    setOf(PICK_FOLDER, LIST_FOLDER, FOLDER_ENTRY, READ_FOLDER_FILE, FORGET_FOLDER) + FOLDER_CHANGES

/** The most one `readFolderFile` returns, as the web page reads files in pieces of at most this. */
internal const val MAX_FOLDER_READ_BYTES = 4 * 1024 * 1024

/** The most one `writeFolderFile` saves, as the web page writes at most this at a time. */
internal const val MAX_FOLDER_WRITE_BYTES = 4 * 1024 * 1024

/** The page's `mode` for a folder agents may change; any other is read only. */
internal const val EDIT_MODE = "edit"

/** The data of a shared folder message from the page; what a message doesn't use is null. */
internal class FolderMessage(
    val id: String? = null,
    val path: String? = null,
    val offset: Double? = null,
    val length: Double? = null,
    val mode: String? = null,
    val to: String? = null,
    val data: String? = null,
    val overwrite: Boolean? = null,
    val ifUnchanged: Boolean? = null,
    val size: Double? = null,
    val modified: Double? = null,
)

/**
 * A folder the user just picked: where the platform can open it again, its name if it has one, and
 * whether the app may change it (only asked for when the page wants to edit it).
 */
internal class PickedFolder(val location: String, val name: String?, val canWrite: Boolean = false)

/** A file or folder inside a shared folder. [size], [modified] (ms since the epoch) and [type] are for files. */
internal class FolderEntry(
    val name: String,
    val isFolder: Boolean,
    val size: Long? = null,
    val modified: Long? = null,
    val type: String? = null,
)

/**
 * The version of a file the page saw ([FolderEntry.size] and [FolderEntry.modified]; null where the
 * provider didn't say), which a replace may require, so a newer one the page never saw isn't lost.
 */
internal class FileVersion(val size: Long?, val modified: Long?) {
    fun matches(entry: FolderEntry): Boolean = entry.size == size && entry.modified == modified
}

/** Part of a file: [bytes] from the asked-for offset, and the whole file's [size]. */
internal class FileBytes(val size: Long, val bytes: ByteArray)

/**
 * What went wrong with a shared folder. [code] is what the page sees: `not_found`, `wrong_kind`,
 * `needs_permission` (the app can no longer open the folder, so the user has to pick it again),
 * `device_error`, or for changes `exists`, `read_only`, `no_space`, `too_large`,
 * `changed_during_move`, `changed_during_write` or `original_kept`; [FolderTexts] says it in the
 * user's language.
 */
internal enum class FolderProblem(val code: String) {
    NotFound("not_found"),
    IsAFile("wrong_kind"),
    IsAFolder("wrong_kind"),
    NeedsPermission("needs_permission"),

    /** The phone couldn't list the folder, or open or read the file. */
    CannotRead("device_error"),

    /** The folder's provider isn't there now (say, its SD card was removed, or its app stopped). */
    FolderUnavailable("device_error"),

    /** The phone couldn't keep the right to open a folder the user just picked. */
    CannotKeep("device_error"),

    /** Something is already where a new file or folder should go. */
    Exists("exists"),

    /** The page wants to change a folder the user shared read only. */
    ReadOnly("read_only"),

    NoSpace("no_space"),

    /** More than [MAX_FOLDER_WRITE_BYTES] to write at once. */
    TooLarge("too_large"),

    /** The phone couldn't save the file, or make the folder. */
    CannotWrite("device_error"),

    /** A file moved by copying changed meanwhile, so the copy is made but the original is kept. */
    ChangedDuringMove("changed_during_move"),

    /** The file to replace isn't the version the page asked for any more, so nothing was written. */
    ChangedDuringWrite("changed_during_write"),

    /** A file moved by copying couldn't be removed afterwards, so both are there now. */
    OriginalKept("original_kept"),

    /** Anything else. */
    Failed("device_error"),
}

/** A [problem] with the folder or file at [path] (the names inside the picked folder). */
internal class FolderException(val problem: FolderProblem, val path: List<String> = emptyList()) :
    Exception(problem.name)

/** The text the page shows for shared folders, in the user's language. */
internal interface FolderTexts {
    /** What went wrong; [path] is "a/b.txt", or "" for the folder itself. */
    suspend fun problem(problem: FolderProblem, path: String): String

    /** The name of a picked folder the platform doesn't know the name of. */
    suspend fun unnamedFolder(): String
}

/** [FolderTexts] from the app's string resources. */
internal object ResourceFolderTexts : FolderTexts {
    override suspend fun problem(problem: FolderProblem, path: String): String = when (problem) {
        FolderProblem.NotFound -> getString(Res.string.folder_not_found, path)
        FolderProblem.IsAFile -> getString(Res.string.folder_is_a_file, path)
        FolderProblem.IsAFolder -> getString(Res.string.folder_is_a_folder, path)
        FolderProblem.NeedsPermission -> getString(Res.string.folder_needs_permission)
        FolderProblem.CannotRead -> getString(Res.string.folder_cannot_read, path)
        FolderProblem.FolderUnavailable -> getString(Res.string.folder_unavailable)
        FolderProblem.CannotKeep -> getString(Res.string.folder_cannot_keep)
        FolderProblem.Exists -> getString(Res.string.folder_exists, path)
        FolderProblem.ReadOnly -> getString(Res.string.folder_read_only)
        FolderProblem.NoSpace -> getString(Res.string.folder_no_space)
        FolderProblem.TooLarge -> getString(Res.string.folder_too_large)
        FolderProblem.CannotWrite -> getString(Res.string.folder_cannot_write, path)
        FolderProblem.ChangedDuringMove -> getString(Res.string.folder_changed_during_move, path)
        FolderProblem.ChangedDuringWrite -> getString(Res.string.folder_changed_during_write, path)
        FolderProblem.OriginalKept -> getString(Res.string.folder_original_kept, path)
        FolderProblem.Failed -> getString(Res.string.folder_failed)
    }

    override suspend fun unnamedFolder(): String = getString(Res.string.folder_unnamed)
}

/**
 * The platform's side of shared folders. [pick] shows the system folder picker; the rest run on a
 * background thread and may block. [path] (and [copy]'s and [move]'s `to`) is the names of the
 * folders (and file) inside the picked folder, already checked: none is empty, `.`, `..` or
 * contains a slash, and for the changes there is at least one.
 */
internal interface FolderAccess {
    /**
     * The folder the user picked, keeping the right to open it again later, and to change it if
     * [write]; null if cancelled.
     */
    suspend fun pick(write: Boolean): PickedFolder?

    fun list(location: String, path: List<String>): List<FolderEntry>

    fun entry(location: String, path: List<String>): FolderEntry

    fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes

    /**
     * Saves [bytes] as the file at [path], whose folder must be there; replaces a file already
     * there only if [overwrite], and with [expected] only if it is still that version (else
     * [FolderProblem.ChangedDuringWrite]). Whether the file is new.
     */
    fun write(
        location: String,
        path: List<String>,
        bytes: ByteArray,
        overwrite: Boolean,
        expected: FileVersion? = null,
    ): Boolean

    /** Makes the folder at [path], whose parent must be there. Whether it's new (not there already). */
    fun makeFolder(location: String, path: List<String>): Boolean

    /** Copies the file at [path] to [to], where nothing may be yet. */
    fun copy(location: String, path: List<String>, to: List<String>)

    /** Moves (or renames) the file at [path] to [to], where nothing may be yet. */
    fun move(location: String, path: List<String>, to: List<String>)

    /** Gives up the right to open the folder. */
    fun release(location: String)

    /**
     * Called with the old and the new location when the platform had to replace a stale one (an
     * iOS bookmark that still opens the folder but should be made again). Set by [SharedFolders];
     * it may be called from the background thread.
     */
    var onLocationRenewed: (old: String, new: String) -> Unit
}

private const val LOCATION_KEY_PREFIX = "sharedFolder."

/** Set to [EDIT_MODE] for an id agents may change; folders picked before there was editing have none. */
private const val MODE_KEY_PREFIX = "sharedFolderMode."

/** The ids the page holds, space-separated, so a folder's other ids can be found. */
private const val IDS_KEY = "sharedFolders.ids"

/**
 * Forgets every shared folder, when the account is deleted; [LocalAccountData] gives up the
 * platform's grants to open them.
 */
internal fun KeyValueStore.forgetSharedFolders() {
    getString(IDS_KEY)?.split(' ')?.filter { it.isNotEmpty() }?.forEach { id ->
        remove(LOCATION_KEY_PREFIX + id)
        remove(MODE_KEY_PREFIX + id)
    }
    remove(IDS_KEY)
}

/**
 * Folders the user picked for the workspace page to read, and change if the user shared it with
 * Read & edit (`MobiusNative.pickFolder` and friends, see [bridgeScript]). The page only ever sees
 * an id; where the folder is stays in the app, until the page forgets it. Files are only ever read,
 * a piece at a time, or changed, when the page asks; the app itself refuses changes to a folder
 * shared read only. Which changes agents may make (not in the bin, not hidden names) is the page's.
 *
 * Only [handle]'s caller's thread (the main thread) changes the store, so a renewal found while
 * reading can't put back a folder the page forgot meanwhile.
 */
internal class SharedFolders(
    private val access: FolderAccess,
    private val store: KeyValueStore,
    private val background: CoroutineDispatcher,
    private val texts: FolderTexts = ResourceFolderTexts,
) {
    /** Renewed locations from the background thread, saved by [handle] on its own. */
    private val renewals = Channel<Pair<String, String>>(Channel.UNLIMITED)

    /**
     * Picks under way, and folders forgotten meanwhile: one of the picks may be of the same
     * folder, which isn't saved yet, so they are only given up once the picks are done.
     */
    private var picking = 0
    private val releaseAfterPicks = mutableSetOf<String>()

    init {
        access.onLocationRenewed = { old, new -> renewals.trySend(old to new) }
    }

    /** Handles one of [SHARED_FOLDER_MESSAGES] and returns the reply, as a JSON expression. */
    suspend fun handle(type: String, data: FolderMessage): String = try {
        saveRenewals()
        when (type) {
            PICK_FOLDER -> pick(data)
            FORGET_FOLDER -> forget(data)
            in FOLDER_CHANGES -> withContext(background) { change(type, data) }.also { saveRenewals() }
            else -> withContext(background) { read(type, data) }.also { saveRenewals() }
        }.toString()
    } catch (error: CancellationException) {
        throw error
    } catch (error: FolderException) {
        errorJs(error.problem.code, texts.problem(error.problem, error.path.joinToString("/")))
    } catch (_: Exception) {
        errorJs(FolderProblem.Failed.code, texts.problem(FolderProblem.Failed, ""))
    }

    private suspend fun pick(data: FolderMessage): JsonElement {
        picking++
        try {
            val folder = access.pick(write = data.mode == EDIT_MODE) ?: return JsonNull
            // The folder's provider may not allow changes; then it's shared read only.
            val edit = data.mode == EDIT_MODE && folder.canWrite
            val name = try {
                (folder.name?.takeIf { it.isNotEmpty() } ?: texts.unnamedFolder())
                    .also { currentCoroutineContext().ensureActive() }
            } catch (cancelled: CancellationException) {
                // The page went away while the user picked: it will never have the id to forget it by.
                releaseAfterPicks += folder.location
                throw cancelled
            }
            val id = randomToken(FOLDER_ID_BYTES)
            store.putString(LOCATION_KEY_PREFIX + id, folder.location)
            if (edit) store.putString(MODE_KEY_PREFIX + id, EDIT_MODE)
            saveIds(ids() + id)
            return buildJsonObject {
                put("id", id)
                put("name", name)
                put("mode", if (edit) EDIT_MODE else "read")
            }
        } finally {
            if (--picking == 0) {
                releaseAfterPicks.forEach(::releaseUnlessUsed)
                releaseAfterPicks.clear()
            }
        }
    }

    private fun forget(data: FolderMessage): JsonElement {
        val id = data.id ?: return JsonNull
        val location = locationOf(id) ?: return JsonNull
        store.remove(LOCATION_KEY_PREFIX + id)
        store.remove(MODE_KEY_PREFIX + id)
        saveIds(ids() - id)
        if (picking > 0) releaseAfterPicks += location else releaseUnlessUsed(location)
        return JsonNull
    }

    /**
     * Picking a folder again, or twice, gives it another id. On Android the right to open it
     * belongs to the folder, not the id, so it is kept while any other id still uses it.
     */
    private fun releaseUnlessUsed(location: String) {
        if (ids().none { locationOf(it) == location }) runCatching { access.release(location) }
    }

    /** Points every id that used an old location at its new one. */
    private fun saveRenewals() {
        while (true) {
            val (old, new) = renewals.tryReceive().getOrNull() ?: return
            ids().filter { locationOf(it) == old }.forEach { store.putString(LOCATION_KEY_PREFIX + it, new) }
        }
    }

    private fun ids(): List<String> = store.getString(IDS_KEY)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()

    private fun saveIds(ids: List<String>) {
        if (ids.isEmpty()) store.remove(IDS_KEY) else store.putString(IDS_KEY, ids.joinToString(" "))
    }

    private fun read(type: String, data: FolderMessage): JsonElement {
        val location = locationOf(data)
        val path = folderPath(data.path ?: "")
        return when (type) {
            LIST_FOLDER -> buildJsonObject {
                put("entries", buildJsonArray { access.list(location, path).forEach { add(entryJs(it)) } })
            }

            FOLDER_ENTRY -> entryJs(access.entry(location, path))

            else -> {
                val offset = data.offset?.takeIf { it.isFinite() }?.toLong()?.coerceAtLeast(0) ?: 0
                val length =
                    data.length?.takeIf { it.isFinite() }?.toLong()?.coerceIn(0, MAX_FOLDER_READ_BYTES.toLong())
                        ?: MAX_FOLDER_READ_BYTES.toLong()
                val file = access.read(location, path, offset, length.toInt())
                buildJsonObject {
                    put("size", file.size)
                    put("data", Base64.encode(file.bytes))
                }
            }
        }
    }

    private fun change(type: String, data: FolderMessage): JsonElement {
        val location = locationOf(data)
        if (store.getString(MODE_KEY_PREFIX + data.id) != EDIT_MODE) throw FolderException(FolderProblem.ReadOnly)
        val path = folderPath(data.path ?: "")
        if (type == MAKE_FOLDER) {
            // The picked folder itself is always there.
            return buildJsonObject { put("created", path.isNotEmpty() && access.makeFolder(location, path)) }
        }
        if (path.isEmpty()) throw FolderException(FolderProblem.IsAFolder)
        return when (type) {
            WRITE_FOLDER_FILE -> {
                val base64 = data.data ?: ""
                // Checked before decoding too, so a huge message isn't decoded only to be refused.
                if (base64.length > (MAX_FOLDER_WRITE_BYTES + 2) / 3 * 4) throw FolderException(FolderProblem.TooLarge)
                val bytes = Base64.decode(base64)
                if (bytes.size > MAX_FOLDER_WRITE_BYTES) throw FolderException(FolderProblem.TooLarge)
                val expected = if (data.ifUnchanged == true) {
                    FileVersion(
                        size = data.size?.takeIf { it.isFinite() }?.toLong(),
                        modified = data.modified?.takeIf { it.isFinite() }?.toLong(),
                    )
                } else {
                    null
                }
                val created = access.write(location, path, bytes, overwrite = data.overwrite == true, expected)
                buildJsonObject {
                    put("size", bytes.size)
                    put("created", created)
                }
            }

            else -> {
                val to = folderPath(data.to ?: "")
                if (to.isEmpty()) throw FolderException(FolderProblem.Exists)
                if (type == COPY_FOLDER_FILE) access.copy(location, path, to) else access.move(location, path, to)
                JsonNull
            }
        }
    }

    private fun locationOf(data: FolderMessage): String =
        data.id?.let(::locationOf) ?: throw FolderException(FolderProblem.NeedsPermission)

    private fun locationOf(id: String): String? = store.getString(LOCATION_KEY_PREFIX + id)?.takeIf { it.isNotEmpty() }
}

/** The names in [path] ("" for the folder itself, "a/b.txt" inside it), refusing ways out of the folder. */
internal fun folderPath(path: String): List<String> {
    if (path.isEmpty()) return emptyList()
    val names = path.split('/')
    if (names.any { it.isEmpty() || it == "." || it == ".." || '\\' in it || '\u0000' in it }) {
        throw FolderException(FolderProblem.NotFound, listOf(path))
    }
    return names
}

/** A folder id is the page's handle to the user's files, so it's random like the app's other tokens. */
private const val FOLDER_ID_BYTES = 12

private fun entryJs(entry: FolderEntry): JsonObject = buildJsonObject {
    put("name", entry.name)
    put("kind", if (entry.isFolder) "folder" else "file")
    if (!entry.isFolder) {
        put("size", entry.size)
        put("modified", entry.modified)
        put("type", entry.type)
    }
}

private fun errorJs(code: String, message: String): String = buildJsonObject {
    put(
        "error",
        buildJsonObject {
            put("code", code)
            put("message", message)
        },
    )
}.toString()
