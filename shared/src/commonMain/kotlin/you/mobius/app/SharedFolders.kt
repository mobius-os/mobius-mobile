package you.mobius.app

import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The `pickFolder` message: shows the system folder picker. */
internal const val PICK_FOLDER = "pickFolder"

/** The `listFolder` message; its data has the folder's `id` and a `path` inside it. */
internal const val LIST_FOLDER = "listFolder"

/** The `folderEntry` message; its data has `id` and `path`. */
internal const val FOLDER_ENTRY = "folderEntry"

/** The `readFolderFile` message; its data has `id`, `path`, `offset` and `length`. */
internal const val READ_FOLDER_FILE = "readFolderFile"

/** The `forgetFolder` message; its data has `id`. */
internal const val FORGET_FOLDER = "forgetFolder"

internal val SHARED_FOLDER_MESSAGES = setOf(PICK_FOLDER, LIST_FOLDER, FOLDER_ENTRY, READ_FOLDER_FILE, FORGET_FOLDER)

/** The most one `readFolderFile` returns, as the web page reads files in pieces of at most this. */
internal const val MAX_FOLDER_READ_BYTES = 4 * 1024 * 1024

/** The data of a shared folder message from the page; what a message doesn't use is null. */
internal class FolderMessage(
    val id: String? = null,
    val path: String? = null,
    val offset: Double? = null,
    val length: Double? = null,
)

/** A folder the user just picked: where the platform can open it again, and its name. */
internal class PickedFolder(val location: String, val name: String)

/** A file or folder inside a shared folder. [size], [modified] (ms since the epoch) and [type] are for files. */
internal class FolderEntry(
    val name: String,
    val isFolder: Boolean,
    val size: Long? = null,
    val modified: Long? = null,
    val type: String? = null,
)

/** Part of a file: [bytes] from the asked-for offset, and the whole file's [size]. */
internal class FileBytes(val size: Long, val bytes: ByteArray)

/**
 * What went wrong, for the page: `not_found`, `wrong_kind`, `needs_permission` (the app can no
 * longer open the folder, so the user has to pick it again) or `device_error`.
 */
internal class FolderException(val code: String, message: String) : Exception(message)

/**
 * The platform's side of shared folders. [pick] shows the system folder picker; the rest run on a
 * background thread and may block. [path] is the names of the folders (and file) inside the picked
 * folder, already checked: none is empty, `.`, `..` or contains a slash.
 */
internal interface FolderAccess {
    /** The folder the user picked, keeping the right to open it again later; null if cancelled. */
    suspend fun pick(): PickedFolder?

    fun list(location: String, path: List<String>): List<FolderEntry>

    fun entry(location: String, path: List<String>): FolderEntry

    fun read(location: String, path: List<String>, offset: Long, length: Int): FileBytes

    /** Gives up the right to open the folder. */
    fun release(location: String)

    /**
     * Called with the old and the new location when the platform had to replace a stale one (an
     * iOS bookmark that still opens the folder but should be made again). Set by [SharedFolders].
     */
    var onLocationRenewed: (old: String, new: String) -> Unit
}

private const val LOCATION_KEY_PREFIX = "sharedFolder."

/** The ids the page holds, space-separated, so a folder's other ids can be found. */
private const val IDS_KEY = "sharedFolders.ids"

/**
 * Folders the user picked for the workspace page to read (`MobiusNative.pickFolder` and friends,
 * see [bridgeScript]). The page only ever sees an id; where the folder is stays in the app, until
 * the page forgets it. Files are only ever read, a piece at a time, when the page asks.
 */
internal class SharedFolders(
    private val access: FolderAccess,
    private val store: KeyValueStore,
    private val background: CoroutineDispatcher,
) {
    init {
        access.onLocationRenewed = ::renew
    }

    /** Handles one of [SHARED_FOLDER_MESSAGES] and returns the reply, as a JSON expression. */
    suspend fun handle(type: String, data: FolderMessage): String = try {
        when (type) {
            PICK_FOLDER -> pick()
            FORGET_FOLDER -> forget(data)
            else -> withContext(background) { read(type, data) }
        }.toString()
    } catch (error: CancellationException) {
        throw error
    } catch (error: FolderException) {
        errorJs(error.code, error.message.orEmpty())
    } catch (error: Exception) {
        errorJs("device_error", error.message ?: "The phone could not open that.")
    }

    private suspend fun pick(): JsonElement {
        val folder = access.pick() ?: return JsonNull
        val id = newFolderId()
        store.putString(LOCATION_KEY_PREFIX + id, folder.location)
        saveIds(ids() + id)
        return buildJsonObject {
            put("id", id)
            put("name", folder.name)
        }
    }

    private fun forget(data: FolderMessage): JsonElement {
        val id = data.id ?: return JsonNull
        val location = locationOf(id) ?: return JsonNull
        store.remove(LOCATION_KEY_PREFIX + id)
        val others = ids() - id
        saveIds(others)
        // Picking a folder again, or twice, gives it another id. On Android the right to open it
        // belongs to the folder, not the id, so it is kept while any other id still uses it.
        if (others.none { locationOf(it) == location }) runCatching { access.release(location) }
        return JsonNull
    }

    /** Points every id that used [old] at [new]. */
    private fun renew(old: String, new: String) {
        ids().filter { locationOf(it) == old }.forEach { store.putString(LOCATION_KEY_PREFIX + it, new) }
    }

    private fun ids(): List<String> = store.getString(IDS_KEY)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()

    private fun saveIds(ids: List<String>) {
        if (ids.isEmpty()) store.remove(IDS_KEY) else store.putString(IDS_KEY, ids.joinToString(" "))
    }

    private fun read(type: String, data: FolderMessage): JsonElement {
        val location = data.id?.let(::locationOf)
            ?: throw FolderException("needs_permission", "The app no longer has this folder. Pick it again.")
        val path = folderPath(data.path ?: "")
        return when (type) {
            LIST_FOLDER -> buildJsonObject {
                put("entries", buildJsonArray { access.list(location, path).forEach { add(entryJs(it)) } })
            }

            FOLDER_ENTRY -> entryJs(access.entry(location, path))

            else -> {
                val offset = data.offset?.takeIf { it.isFinite() }?.toLong()?.coerceAtLeast(0) ?: 0
                val length =
                    data.length?.takeIf { it.isFinite() }?.toLong()?.coerceIn(0, MAX_FOLDER_READ_BYTES.toLong()) ?: 0
                val file = access.read(location, path, offset, length.toInt())
                buildJsonObject {
                    put("size", file.size)
                    put("data", Base64.encode(file.bytes))
                }
            }
        }
    }

    private fun locationOf(id: String): String? = store.getString(LOCATION_KEY_PREFIX + id)?.takeIf { it.isNotEmpty() }
}

/** The names in [path] ("" for the folder itself, "a/b.txt" inside it), refusing ways out of the folder. */
internal fun folderPath(path: String): List<String> {
    if (path.isEmpty()) return emptyList()
    val names = path.split('/')
    if (names.any { it.isEmpty() || it == "." || it == ".." || '\\' in it || '\u0000' in it }) {
        throw FolderException("not_found", "\"$path\" is not a path inside this folder.")
    }
    return names
}

private fun newFolderId(): String = Random.nextBytes(12).joinToString("") {
    (it.toInt() and 0xff).toString(16).padStart(2, '0')
}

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
