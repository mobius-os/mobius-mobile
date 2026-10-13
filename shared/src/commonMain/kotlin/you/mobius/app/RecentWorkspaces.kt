package you.mobius.app

import androidx.compose.runtime.Composable

private const val RECENT_WORKSPACES_KEY = "recent_workspaces"
private const val MAX_RECENT_WORKSPACES = 10

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

@Composable
expect fun rememberKeyValueStore(): KeyValueStore

fun KeyValueStore.loadRecentWorkspaces(): List<String> =
    getString(RECENT_WORKSPACES_KEY)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

fun KeyValueStore.saveRecentWorkspaces(urls: List<String>) = putString(RECENT_WORKSPACES_KEY, urls.joinToString("\n"))

fun addRecentWorkspace(urls: List<String>, url: String): List<String> =
    (listOf(url) + (urls - url)).take(MAX_RECENT_WORKSPACES)

fun displayUrl(url: String): String = url.substringAfter("://").trimEnd('/')
