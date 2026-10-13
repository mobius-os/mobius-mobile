package you.mobius.app

import androidx.compose.runtime.Composable
import platform.Foundation.NSUserDefaults

@Composable
actual fun rememberKeyValueStore(): KeyValueStore = UserDefaultsStore

private object UserDefaultsStore : KeyValueStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun getString(key: String): String? = defaults.stringForKey(key)

    override fun putString(key: String, value: String) {
        defaults.setObject(value, forKey = key)
    }
}
