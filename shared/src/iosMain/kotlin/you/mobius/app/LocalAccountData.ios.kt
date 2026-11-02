package you.mobius.app

import androidx.compose.runtime.Composable
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.WebKit.WKWebsiteDataStore

@Composable
internal actual fun rememberLocalAccountData(): LocalAccountData = IosLocalAccountData

private object IosLocalAccountData : LocalAccountData {
    override suspend fun wipe() {
        // The copies of the recent uploads. Shared folders are only bookmarks in the store, which Account forgets.
        RecentUploads.clear()

        // The workspace sites' sign-ins, storage and cached pages.
        suspendCancellableCoroutine { continuation ->
            WKWebsiteDataStore.defaultDataStore().removeDataOfTypes(
                WKWebsiteDataStore.allWebsiteDataTypes(),
                modifiedSince = NSDate.dateWithTimeIntervalSince1970(0.0),
            ) { continuation.resume(Unit) }
        }
    }
}
