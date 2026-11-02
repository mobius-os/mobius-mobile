package you.mobius.app

import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
internal actual fun rememberLocalAccountData(): LocalAccountData {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidLocalAccountData(context) }
}

private class AndroidLocalAccountData(private val context: Context) : LocalAccountData {
    override suspend fun wipe() {
        // The grants to the recent uploads and shared folders: the app keeps no others.
        val resolver = context.contentResolver
        resolver.persistedUriPermissions.forEach { permission ->
            val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { resolver.releasePersistableUriPermission(permission.uri, flags) }
        }

        // The workspace sites' sign-ins, storage and cached pages.
        val cookies = CookieManager.getInstance()
        suspendCancellableCoroutine { continuation -> cookies.removeAllCookies { continuation.resume(Unit) } }
        cookies.flush()
        WebStorage.getInstance().deleteAllData()
        WebView(context).apply {
            clearCache(true)
            destroy()
        }
    }
}
