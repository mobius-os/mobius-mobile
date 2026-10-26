package you.mobius.app

import androidx.compose.runtime.Composable

interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)

    fun remove(key: String)
}

@Composable
expect fun rememberKeyValueStore(): KeyValueStore
