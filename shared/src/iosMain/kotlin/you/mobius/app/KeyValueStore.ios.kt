package you.mobius.app

import androidx.compose.runtime.Composable
import platform.Foundation.NSUserDefaults

@Composable
actual fun rememberKeyValueStore(): KeyValueStore = UserDefaultsStore

internal object UserDefaultsStore : KeyValueStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun getString(key: String): String? = defaults.stringForKey(key)

    override fun putString(key: String, value: String) {
        defaults.setObject(value, forKey = key)
    }

    override fun remove(key: String) {
        defaults.removeObjectForKey(key)
    }
}
