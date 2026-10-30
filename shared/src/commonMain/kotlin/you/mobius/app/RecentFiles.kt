package you.mobius.app

private const val RECENT_FILES_KEY = "recent_files"
internal const val MAX_RECENT_FILES = 30

/**
 * A file uploaded through the Files picker before, which the Add files screen offers again.
 * [id] is how the platform finds it again: a content URI on Android, a file name on iOS.
 */
internal data class RecentFile(val id: String, val name: String, val type: String)

internal fun KeyValueStore.loadRecentFiles(): List<RecentFile> = getString(RECENT_FILES_KEY)
    ?.split('\n')
    ?.mapNotNull { line -> line.split('\t').takeIf { it.size == 3 }?.let { RecentFile(it[0], it[1], it[2]) } }
    .orEmpty()

internal fun KeyValueStore.saveRecentFiles(files: List<RecentFile>) = putString(
    RECENT_FILES_KEY,
    files.joinToString("\n") { file ->
        listOf(file.id, file.name, file.type).joinToString("\t") { it.replace(Regex("[\t\r\n]"), " ") }
    },
)

/** Forgets the recent files, when the account is deleted; [LocalAccountData] removes the files themselves. */
internal fun KeyValueStore.forgetRecentFiles() = remove(RECENT_FILES_KEY)

/** [added] first, then the rest of [files], newest first and at most [MAX_RECENT_FILES]. */
internal fun addRecentFiles(files: List<RecentFile>, added: List<RecentFile>): List<RecentFile> =
    (added + files).distinctBy { it.id }.take(MAX_RECENT_FILES)

/** Whether MIME [type] fits a file input's [accepted] types, which may be wildcards; empty takes any. */
internal fun acceptsType(accepted: List<String>, type: String): Boolean = accepted.isEmpty() ||
    accepted.any { it == type || it == "*/*" || (it.endsWith("/*") && type.startsWith(it.dropLast(1))) }
